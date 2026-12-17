package vade.ui.module

import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import vade.ui.data.Sha256
import vade.ui.data.epochNowMs
import vade.ui.protocol.*

/** C-19 counts Unicode scalars. The parser's zero means no per-control limit, not zero input. */
fun boundedModuleInput(value: String, declaredLimit: Int): String {
    var remaining = declaredLimit.takeIf { it in 1..ModulePageParser.MAX_TEXT_FIELD_LENGTH }
        ?: ModulePageParser.MAX_TEXT_FIELD_LENGTH
    var end = 0
    while (remaining-- > 0 && end < value.length) {
        val c = value[end]
        when {
            c.isHighSurrogate() && value.getOrNull(end + 1)?.isLowSurrogate() == true -> end += 2
            c.isSurrogate() -> break
            else -> end++
        }
    }
    return value.substring(0, end)
}

// Python's json.dumps(sort_keys=True, ensure_ascii=False) orders Unicode code points,
// not UTF-16 code units. UTF-8 is lexicographically ordered by scalar value.
private val keyOrder = Comparator<String> { a, b ->
    val left = a.encodeToByteArray(throwOnInvalidSequence = true)
    val right = b.encodeToByteArray(throwOnInvalidSequence = true)
    for (i in 0 until minOf(left.size, right.size)) {
        val cmp = left[i].toUByte().compareTo(right[i].toUByte())
        if (cmp != 0) return@Comparator cmp
    }
    left.size.compareTo(right.size)
}

private fun canonicalPageJson(value: JsonElement, depth: Int): String {
    require(depth <= 64)
    return when (value) {
        is JsonObject -> value.keys.sortedWith(keyOrder).joinToString(",", "{", "}") { key ->
            JsonPrimitive(key).toString() + ":" + canonicalPageJson(value.getValue(key), depth + 1)
        }
        is JsonArray -> value.joinToString(",", "[", "]") { canonicalPageJson(it, depth + 1) }
        is JsonPrimitive -> value.toString()
    }
}

internal fun pageArgsDigest(args: JsonObject): String {
    val bytes = canonicalPageJson(args, 0).encodeToByteArray(throwOnInvalidSequence = true)
    return "sha256:" + Sha256.hex(Sha256.digest(bytes))
}

/** Match the exact immutable first-stage request. Never accept a suffix or a partial preview. */
fun matchesPageApproval(params: ToolCallParams, offer: ApprovalOffer, now: Long): Boolean =
    !params.sessionId.isNullOrBlank() && !params.callId.isNullOrBlank() &&
        params.approvalId == offer.requestId && offer.requestId.isNotBlank() &&
        params.moduleId.isNotBlank() && params.tool.isNotBlank() &&
        '/' !in params.moduleId && '/' !in params.tool &&
        offer.tool == params.moduleId + "/" + params.tool &&
        offer.args == params.args && offer.risk in setOf("low", "medium", "high") &&
        offer.expiresAt?.let { it > now } == true &&
        runCatching { pageArgsDigest(params.args) == offer.argsDigest }.getOrDefault(false)

private fun invalidPageCall(): Nothing =
    throw VadeException(VadeErrorCodes.PROTOCOL_MISMATCH, "无法核对模块调用回执")

fun verifiedPageResult(result: ToolCallResult, expectedId: String): ToolCallResult {
    if (expectedId.isBlank() || result.callId != expectedId || result.approval != null) invalidPageCall()
    when (result.statusEnum) {
        ToolCallStatus.OK -> if (result.result == null || result.error != null) invalidPageCall()
        ToolCallStatus.DENIED, ToolCallStatus.FAILED -> if (result.result != null) invalidPageCall()
        else -> invalidPageCall()
    }
    return result
}

/** One request on one specific session and socket. This object must never be persisted. */
class PageReview private constructor(
    private val client: VadeClient,
    private val receipt: ToolCallParams,
    private val offer: ApprovalOffer,
    private val token: Any,
) {
    private val consumed = Mutex()
    private val session = checkNotNull(receipt.sessionId)
    private val deadline = vade.ui.chat.ApprovalDeadline(checkNotNull(offer.expiresAt))

    fun current(now: Long = epochNowMs()): Boolean =
        !consumed.isLocked && client.currentApprovalLease(session) === token && !deadline.expired(now)

    fun details(): String? = if (current()) listOf(
        "会话：" + session, "操作：" + offer.tool, "风险：" + offer.risk,
        "截止时间（UTC）：" + kotlin.time.Instant.fromEpochMilliseconds(deadline.at),
        "完整参数：" + offer.args,
    ).joinToString("\n") else null

    /** Entered only from an explicit user action. A rejection never redeems a receipt. */
    suspend fun decide(decision: ApprovalDecision): ToolCallResult? {
        if (!current() || !consumed.tryLock()) unavailable()
        validate()
        client.approvalDecideAuthorized(session, ApprovalDecideParams(offer.requestId, decision), token)
        if (decision != ApprovalDecision.APPROVE) return null
        validate()
        return verifiedPageResult(client.uiToolCallAuthorized(receipt, token), checkNotNull(receipt.callId))
    }

    private fun validate() {
        val now = epochNowMs()
        if (deadline.expired(now) || client.currentApprovalLease(session) !== token ||
            !matchesPageApproval(receipt, offer, now))
            unavailable()
    }

    companion object {
        private fun unavailable(): Nothing =
            throw VadeException(VadeErrorCodes.APPROVER_INVALID, "仅当前获授权的原生会话可审批，请重新发起调用")

        fun from(client: VadeClient, token: Any?, first: ToolCallParams, result: ToolCallResult): PageReview {
            if (token == null || client.currentApprovalLease(first.sessionId) !== token) unavailable()
            if (first.callId != null || first.approvalId != null || first.clientCallId.isBlank() ||
                result.statusEnum != ToolCallStatus.APPROVAL_REQUIRED || result.result != null || result.error != null)
                invalidPageCall()
            val offer = result.approval ?: invalidPageCall()
            val receipt = first.copy(callId = result.callId, approvalId = offer.requestId)
            if (!matchesPageApproval(receipt, offer, epochNowMs())) invalidPageCall()
            return PageReview(client, receipt, offer, token)
        }
    }
}
