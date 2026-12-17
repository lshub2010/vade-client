package vade.ui.chat

import kotlinx.serialization.json.JsonObject
import vade.ui.protocol.VadeSnapshot
import vade.ui.protocol.pendingTurnApprovals
import vade.ui.protocol.ApprovalDecision
import vade.ui.protocol.ApprovalScope
import vade.ui.protocol.TurnApprovalRequiredPayload

/**
 * This separate opt-in is deliberately absent from all ordinary chat gateways.
 * Never infer a lease from a transport name, a browser login or a paired module.
 * Implementations must replace the opaque identity on each authenticated attach,
 * drop it on disconnect, and re-check that identity in the actual send lock.
 */
interface ReviewBoundApprovals {
    fun currentApprovalLease(sessionId: String): Any?
    fun eventApprovalLease(event: vade.ui.protocol.TurnApprovalRequired): Any? = event.approvalLeaseToken
    suspend fun decideReviewedApproval(
        sessionId: String,
        requestId: String,
        decision: ApprovalDecision,
        scope: ApprovalScope,
        lease: Any,
    )
}

/** Deliberately not a data class. Never log, persist or export the full review. */
class ApprovalReview internal constructor(
    internal val request: TurnApprovalRequiredPayload,
    internal val lease: Any,
) {
    val tool: String get() = request.tool
    val risk: String get() = request.risk
    val deadlineUtc: String get() = kotlin.time.Instant.fromEpochMilliseconds(request.expiresAt).toString()
    val args: JsonObject get() = request.args as JsonObject
}

/** A non-exportable, single-attach snapshot. Only an authenticated transport may supply it. */
class ApprovalSnapshot internal constructor(
    internal val sessionId: String,
    internal val lease: Any,
    snapshot: VadeSnapshot,
    now: Long,
    internal val resetCursor: Boolean = false,
    internal val announced: vade.ui.protocol.AttachResult.SnapshotHeader? = null,
) {
    internal val cursor = snapshot.fromSeq
    internal val requests = snapshot.pendingTurnApprovals(sessionId, now)
}

/** A wall-clock adjustment cannot revive an already observed expiration. */
internal class ApprovalDeadline(val at: Long) {
    @kotlin.concurrent.Volatile private var elapsed = false
    fun expired(now: Long): Boolean {
        if (now >= at) elapsed = true
        return elapsed
    }
}
