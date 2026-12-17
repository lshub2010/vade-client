package vade.ui.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.chat.ApprovalDeadline

/** Safe to show outside the active chat. No grant, tool, parameters, turn result, or approval RPC. */
class ApprovalNotice(
    val sessionId: String,
    internal val turnId: String,
    internal val requestId: String,
    val expiresAt: Long,
) {
    private val deadline = ApprovalDeadline(expiresAt)
    fun expired(now: Long) = deadline.expired(now)
    fun seconds(now: Long): Long = if (expired(now)) 0L else (expiresAt - now - 1L) / 1000L + 1L
    override fun toString() = "ApprovalNotice(<redacted>)"
}

/** Mutations are serialized with VadeClient's attach ticket and event cursor. */
internal class ApprovalNotices {
    private val mutable = MutableStateFlow<List<ApprovalNotice>>(emptyList())
    val rows: StateFlow<List<ApprovalNotice>> = mutable.asStateFlow()
    private val retired = LinkedHashSet<Pair<String, String>>()
    private val watermark = mutableMapOf<String, Long>()

    fun clear(session: String) {
        mutable.value = mutable.value.filterNot { it.sessionId == session }
    }

    fun attached(session: String, snapshot: VadeSnapshot?, resetCursor: Boolean = false) {
        if (snapshot == null) return // replay follows the original event stream
        if (snapshot.session?.id != session || snapshot.session.state == "closed") {
            clear(session)
            return
        }
        if (!resetCursor && snapshot.fromSeq < (watermark[session] ?: -1L)) return
        watermark[session] = snapshot.fromSeq
        val previous = mutable.value.associateBy { it.sessionId to it.requestId }
        val rows = snapshot.uniquePendingRows(session).mapNotNull { p ->
            if (p.sessionId != session) return@mapNotNull null
            val fresh = notice(session, p) ?: return@mapNotNull null
            previous[session to p.requestId]?.takeIf {
                it.expiresAt == fresh.expiresAt && it.turnId == fresh.turnId
            } ?: fresh
        }
        mutable.value = rows.take(256)
    }

    fun record(session: String, event: VadeEvent) {
        if (event !is TurnApprovalRequired && event !is TurnApprovalResolved) return
        if (event.sessionId != session || session.isBlank() || event.seq <= (watermark[session] ?: -1L)) return
        watermark[session] = event.seq
        when (event) {
            is TurnApprovalRequired -> {
                val new = notice(session, event.payload) ?: return
                val current = mutable.value
                if (current.none { it.sessionId == session && it.requestId == new.requestId }) {
                    mutable.value = (current + new).takeLast(256)
                }
            }
            is TurnApprovalResolved -> {
                val p = event.payload
                if (p.sessionId != null && p.sessionId != session || p.requestId.isBlank() || p.turnId.isBlank() ||
                    p.decision !in setOf("approve", "deny")) return
                val item = mutable.value.find { it.sessionId == session && it.requestId == p.requestId }
                if (item != null && item.turnId != p.turnId) return
                retired += session to p.requestId
                while (retired.size > 2048) retired.remove(retired.first())
                if (item != null) mutable.value = mutable.value - item
            }
            else -> Unit
        }
    }

    private fun notice(session: String, p: TurnApprovalRequiredPayload): ApprovalNotice? {
        if (session.isBlank() || p.sessionId != null && p.sessionId != session ||
            p.requestId.isBlank() || p.turnId.isBlank() || p.turnId.startsWith("page:") ||
            p.expiresAt <= 0L || (session to p.requestId) in retired) return null
        return ApprovalNotice(session, p.turnId, p.requestId, p.expiresAt)
    }
}
