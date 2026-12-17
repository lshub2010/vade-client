package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

private const val CONFIG = "/admin/api/config"
private const val MODEL = "llm.default_model"
private const val REVIEW = "evolve.nudge_interval"
private const val EVOLVE = "evolve.enabled"
private const val DAILY = "evolve.daily_token_budget"
private const val THRESHOLD = "compaction.threshold"
private const val TARGET = "compaction.target_ratio"

private const val RESTART_GROUP = "需重启"

private enum class ValueType { COUNT, RATIO, SWITCH, MODEL, LABEL, RESTART }

private data class Rule(
    val key: String, val group: String, val name: String,
    val min: Number? = null, val max: Number? = null,
    val type: ValueType = ValueType.COUNT, val version: String? = "limit",
    val delivery: Boolean = false,
) {
    val range get() = min?.let { "$it–$max" }
}

// FR-9.68 is an inspection group even if a legacy server accepts overrides.
private fun restartRule(key: String, name: String) =
    Rule(key, RESTART_GROUP, name, type = ValueType.RESTART, version = null)

// Only these exact fields have local controls. A newly added key, an arbitrary
// URL or a wider server range must never expand what this client can submit.
private val policyRules = listOf(
    Rule(MODEL, "模型", "默认模型", type = ValueType.MODEL, version = "model"),
    Rule("skills.l0_token_budget", "模型", "技能目录的 token 上限", 1000, 8000),
    Rule("memory.session_inject_char_limit", "记忆", "会话注入字符上限", 600, 20000, version = "inject"),
    Rule("memory.recall_k_max", "记忆", "每轮召回条数", 1, 20, delivery = true),
    Rule("memory.recall_token_limit", "记忆", "每轮召回 token 上限", 200, 2000, delivery = true),
    Rule(EVOLVE, "演化", "自动演化", type = ValueType.SWITCH),
    Rule(REVIEW, "演化", "复查间隔（轮）", 5, 50),
    Rule("evolve.flush_min_turns", "演化", "生成快照的最少轮数", 2, 20, delivery = true),
    Rule("evolve.session_char_limit", "演化", "快照字符上限", 600, 20000, delivery = true),
    Rule(DAILY, "演化", "每日 token 上限", 0, 1_000_000, delivery = true),
    Rule("evolve.daily_budget_skills", "演化", "每日技能数量上限", 0, 20, delivery = true),
    Rule("evolve.session_budget_skills", "演化", "每个会话的技能数量上限", 0, 3, delivery = true),
    Rule(THRESHOLD, "上下文", "触发压缩的占比", 0.3, 0.9, ValueType.RATIO, "compact"),
    Rule(TARGET, "上下文", "压缩后的目标占比", 0.1, 0.4, ValueType.RATIO, "compact"),
    Rule("compaction.protect_last_n", "上下文", "保留最近消息数", 5, 50, version = "compact"),
    Rule("policy.approval_timeout_s", "运行", "审批超时（秒）", version = null),
    Rule("audit.retention_days", "运行", "审计保留天数", version = null),
    Rule("core.log_level", "运行", "日志级别", type = ValueType.LABEL, version = null),
    restartRule("memory.global_capacity", "全局记忆上限（条）"),
    restartRule("memory.ttl_days", "记忆保留天数"),
    restartRule("memory.embedding_model", "记忆向量模型"),
    restartRule("memory.embedding_dim", "记忆向量维度"),
    restartRule("compaction.tail_mode", "上下文尾部模式"),
    restartRule("skills.body_max_chars", "技能正文字符上限"),
    restartRule("skills.active_limit", "启用技能数量上限"),
).associateBy { it.key }

private fun JsonElement?.str() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonElement?.flag() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun JsonElement?.numeric() = (this as? JsonPrimitive)?.takeUnless { it.isString }
private fun modelName(name: String): Boolean = name.isEmpty() || (name.length <= 256 && name == name.trim() &&
    name.none { it.isISOControl() || it in '\u2028'..'\u202E' || it in '\u2066'..'\u2069' } &&
    name.substringBefore('/').isNotBlank() && name.substringAfter('/', "").isNotBlank() && !name.endsWith('/'))

// C-18 permits arbitrary model strings. Never keep an unexpected value (path,
// URL, etc.) in the editable policy model, even from an older server.
private fun restartValue(key: String, raw: JsonElement?): String = when (key) {
    "memory.embedding_model" -> when (raw.str()) {
        "" -> "未指定"
        "[redacted]" -> "已配置（名称已隐藏）"
        else -> null
    }
    "compaction.tail_mode" -> raw.str()?.takeIf { it == "lean" || it == "full" }
    else -> {
        val minimum = when (key) {
            "memory.ttl_days" -> 0L
            "skills.body_max_chars" -> 256L
            else -> 1L
        }
        raw.numeric()?.longOrNull?.takeIf { it >= minimum }?.toString()
    }
} ?: "未能核验"

/** FR-9.67: use the same typed targets for native warnings and the confirmation bit. */
enum class PolicyRisk(val explanation: String, val confirmLabel: String) {
    NoDailyLimit("这将取消 Core 的每日 token 上限，可能增加费用。模块自己的限制仍然有效。", "确认取消每日上限"),
    PauseEvolution("这将暂停生成新记忆和提案。", "确认停用自动演化"),
    FrequentReview("这是最高复查频率，可能增加费用。", "确认每 5 轮复查"),
}

private fun policyRisk(key: String, value: JsonPrimitive): PolicyRisk? = when {
    value.isString -> null
    key == DAILY && value.intOrNull == 0 -> PolicyRisk.NoDailyLimit
    key == EVOLVE && value.booleanOrNull == false -> PolicyRisk.PauseEvolution
    key == REVIEW && value.intOrNull == 5 -> PolicyRisk.FrequentReview
    else -> null
}

/** A safe projection of one C-08 setting. Raw responses and arbitrary metadata are not retained. */
class AdminPolicy internal constructor(
    internal val key: String, val value: String, internal val tag: String?,
    val choices: List<String>, val source: String, val writable: Boolean,
    val currentRisk: PolicyRisk?,
) {
    private val rule get() = policyRules.getValue(key)
    val name get() = rule.name
    val group get() = rule.group
    val range get() = rule.range
    val summary get() = "$name · ${format()} · $source" + when {
        rule.type == ValueType.RESTART -> " · 只读 · 需重启"
        !writable -> " · 只读"
        else -> ""
    }
    val isChoice get() = rule.type == ValueType.SWITCH || rule.type == ValueType.MODEL
    internal val needsDelivery get() = rule.delivery
    fun format(raw: String = value): String = when {
        key == EVOLVE -> if (raw == "true") "已启用" else "已停用"
        key == MODEL && raw.isEmpty() -> "按优先级自动选择"
        key == DAILY && raw == "0" -> "Core 不限制"
        else -> raw
    }
    internal fun proposal(value: String): JsonPrimitive? {
        if (!writable || tag == null) return null
        val low = rule.min?.toDouble() ?: 0.0
        val high = rule.max?.toDouble() ?: 0.0
        return when (rule.type) {
            ValueType.COUNT -> value.toIntOrNull()?.takeIf { it.toString() == value && it.toDouble() in low..high }
                ?.let { JsonPrimitive(it) }
            ValueType.RATIO -> value.takeIf { Regex("0[.][0-9]{1,6}").matches(it) }?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it in low..high }?.let { JsonPrimitive(it) }
            ValueType.SWITCH -> value.toBooleanStrictOrNull()?.let { JsonPrimitive(it) }
            ValueType.MODEL -> value.takeIf { it in choices }?.let { JsonPrimitive(it) }
            ValueType.LABEL, ValueType.RESTART -> null
        }
    }
    internal fun matches(value: JsonPrimitive) = when (rule.type) {
        ValueType.RATIO -> this.value.toDoubleOrNull() == value.doubleOrNull
        else -> this.value == value.content
    }
}

internal fun parseAdminPolicies(config: JsonObject): List<AdminPolicy>? {
    val items = config["items"] as? JsonArray ?: return null
    val rows = mutableMapOf<String, AdminPolicy>()
    for (entry in items) {
        val item = entry as? JsonObject ?: return null
        val key = item["key"].str() ?: return null
        val rule = policyRules[key] ?: continue
        if (key in rows) return null
        val raw = item["value"]
        val current = when (rule.type) {
            ValueType.COUNT -> raw.numeric()?.intOrNull?.toString()
            ValueType.RATIO -> raw.numeric()?.doubleOrNull?.takeIf { it.isFinite() }?.toString()
            ValueType.MODEL -> raw.str()?.takeIf(::modelName)
            ValueType.SWITCH -> raw.flag()?.toString()
            ValueType.RESTART -> restartValue(key, raw)
            ValueType.LABEL -> raw.str()?.takeIf { Regex("[A-Za-z]{1,20}").matches(it) }
        } ?: return null
        val choices = when (rule.type) {
            ValueType.MODEL -> (item["values"] as? JsonArray).orEmpty().mapNotNull {
                it.str()?.takeIf(::modelName)
            }.distinct()
            ValueType.SWITCH -> listOf("true", "false")
            else -> emptyList()
        }
        val source = item["source"].str()
        val label = when (source) {
            "default" -> "默认值"
            "core.toml" -> "部署配置"
            "overrides" -> "管理配置"
            "env" -> "环境变量"
            "cli" -> "启动参数"
            else -> "来源未知"
        }
        val tag = rule.version?.let { family ->
            item["etag"].str()?.takeIf { Regex("\"${family}-v1-[0-9a-f]{32}\"").matches(it) }
        }
        // A protected range may be narrower than the deployment schema; keep
        // the local bound as well as the authoritative per-key write gate.
        fun bound(field: String, number: Number?): Boolean {
            if (number == null) return true
            if (field !in item) return rule.version == "compact"
            val actual = item[field].numeric()?.doubleOrNull?.takeIf { it.isFinite() } ?: return false
            if (rule.version == "compact")
                return if (field == "min") actual <= number.toDouble() else actual >= number.toDouble()
            return actual == number.toDouble()
        }
        val validBounds = bound("min", rule.min) && bound("max", rule.max)
        val writable = tag != null && item["writable"].flag() == true && item["mode"].str() == "hot" &&
            validBounds && source in setOf("default", "core.toml", "overrides") &&
            (rule.type != ValueType.MODEL || choices.isNotEmpty())
        val risk = (raw as? JsonPrimitive)?.let { policyRisk(key, it) }
        rows[key] = AdminPolicy(key, current, tag, choices, label, writable, risk)
    }
    return policyRules.keys.mapNotNull { rows[it] }
}

class PolicyAccess internal constructor(internal val client: AdminClient)

/** Screen-local staged, confirmed edits. Never move a read or a mutation to a newer login. */
class PolicyEditor(private val access: PolicyAccess, private val current: () -> Boolean) {
    var rows by mutableStateOf<List<AdminPolicy>>(emptyList())
        private set
    var selected by mutableStateOf<AdminPolicy?>(null)
        private set
    var draft by mutableStateOf("")
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var question by mutableStateOf<String?>(null)
        private set
    private var disposed = false
    private val active get() = !disposed && current()

    fun sectionNote(section: String?): String? = if (section == RESTART_GROUP)
        "以下是 Core 读取的配置，修改后需重启相关服务。模块实际使用的值可能不同。" else null

    fun dispose() {
        disposed = true
        rows = emptyList()
        clear()
    }
    private fun clear() {
        selected = null
        draft = ""
        question = null
    }
    fun edit(row: AdminPolicy) {
        if (!active || busy || !row.writable || rows.none { it === row }) return
        draft = row.value
        selected = row
        question = null
        notice = null
    }
    fun update(value: String) {
        val row = selected ?: return
        if (!active || busy) return
        question = null
        draft = if (row.isChoice) value else value.trim().take(16)
    }
    fun cancel() {
        if (!busy) clear()
    }

    private fun candidate(row: AdminPolicy): JsonPrimitive? {
        val proposed = row.proposal(draft) ?: return null
        if (row.matches(proposed)) return null
        if (row.key == THRESHOLD || row.key == TARGET) {
            fun ratio(key: String) = if (key == row.key) proposed.doubleOrNull
                else rows.singleOrNull { it.key == key }?.value?.toDoubleOrNull()
            val threshold = ratio(THRESHOLD) ?: return null
            val target = ratio(TARGET) ?: return null
            if (target >= threshold) return null
        }
        return proposed
    }
    val canPropose get() = active && !busy && selected?.let(::candidate) != null

    val proposedRisk: PolicyRisk? get() {
        val row = selected ?: return null
        return candidate(row)?.let { policyRisk(row.key, it) }
    }
    fun propose() {
        val row = selected ?: return
        if (!canPropose) return
        val proposal = candidate(row) ?: return
        val warning = policyRisk(row.key, proposal)?.let { " ${it.explanation}" }.orEmpty()
        question = "将「${row.name}」从 ${row.format()} 改为 ${row.format(draft)}？$warning"
    }

    private suspend fun read(): List<AdminPolicy>? {
        val result = access.client.get(CONFIG, JsonObject.serializer())
        return (result as? AdminResult.Ok)?.value?.let(::parseAdminPolicies)
    }
    suspend fun refresh() {
        if (!active || busy) return
        busy = true
        clear()
        rows = emptyList()
        notice = null
        try {
            val latest = read()
            if (active) {
                rows = latest.orEmpty()
                if (rows.isEmpty()) notice = "无法读取可核验的管理设置，请检查管理登录与 Core 版本。"
            }
        } finally { busy = false }
    }

    suspend fun confirm() {
        val row = selected ?: return
        if (question == null || !canPropose || rows.none { it === row }) return
        val value = candidate(row) ?: return
        val body = buildJsonObject {
            put("key", row.key)
            put("value", value)
            if (policyRisk(row.key, value) != null) put("confirm", true)
        }
        val tag = row.tag ?: return
        busy = true
        clear()
        rows = emptyList()
        notice = null
        val uncertain = "未确认保存结果，请刷新核对，不要重复提交。"
        try {
            val reply = access.client.send(HttpMethod.Put, CONFIG, JsonObject.serializer(), body, ifMatch = tag)
            if (!active) return
            if (reply is AdminResult.Failure && reply.code == "TOOL_CONFLICT") {
                val latest = read()
                if (active) {
                    rows = latest.orEmpty()
                    notice = "此项已被其他管理员修改，请重新核对。没有重试写入。"
                }
                return
            }
            if (reply !is AdminResult.Ok) {
                notice = when (reply) {
                    AdminResult.Forbidden -> "此设置由部署配置控制或当前管理身份不可修改。"
                    AdminResult.Unauthorized -> "管理登录已失效，请重新登录。"
                    is AdminResult.Failure -> if (reply.code == "INVALID_ARGUMENT") "此值不符合管理设置范围，请刷新。" else uncertain
                    else -> uncertain
                }
                return
            }
            val receipt = reply.value
            val applied = receipt["applied"].flag()
            val validated = applied != null && receipt["needs_restart"].flag() == !applied
            val status = when {
                !validated -> uncertain
                row.needsDelivery && applied == true && receipt["delivery"].str() == "sent_unconfirmed" ->
                    "已向模块发送通知，尚无模块回执。放宽限制需核对模块自身设置并重启模块。"
                row.needsDelivery && applied == false && receipt["delivery"].str() == "not_sent" ->
                    "尚未送达模块，请核对模块状态并重启后验证。"
                row.needsDelivery -> uncertain
                applied == true && row.key in setOf(EVOLVE, REVIEW) -> "通知已发送，尚无模块回执。"
                applied == true -> "Core 已确认热更新。"
                else -> "需要重启相关服务后验证。"
            }
            val audit = if (receipt["audit_unavailable"].flag() == true) " 审计记录不可用。" else ""
            val latest = read()
            if (!active) return
            rows = latest.orEmpty()
            notice = if (rows.singleOrNull { it.key == row.key }?.matches(value) == true)
                "已回读「${row.name}」：${row.format(value.content)}。$status$audit"
            else "回读结果与提交值不一致或未能核验，请刷新确认。$audit"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (active) notice = uncertain
        } finally { busy = false }
    }
}
