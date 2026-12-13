package vade.android.features.secondary

import java.security.MessageDigest
import kotlinx.serialization.json.*
import vade.ui.protocol.TaskListParams
import vade.android.integration.DraftCipher
import vade.ui.pages.profile.NotificationKind
import vade.ui.protocol.TaskView

internal const val LAUNCH = "vade.android.NOTICE."
internal const val TAP_LIFETIME = 24 * 60 * 60 * 1000L
private val ticketPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

/** The exported launcher accepts an opaque ticket only. Neither data nor extras are routing input. */
internal fun noticeActionOf(action: String?): String? =
    action?.takeIf { it.length == LAUNCH.length + 36 && it.startsWith(LAUNCH) &&
        ticketPattern.matches(it.substring(LAUNCH.length)) }

// Android exposes tags to notification listeners. Never use the launch secret itself as a tag.
internal fun noticeTag(ticket: String): String = "vade.activity." +
    MessageDigest.getInstance("SHA-256").digest(ticket.encodeToByteArray()).toHexString()

internal const val RESTORE_WINDOW = 30_000L
internal enum class TapStage { Wait, Resolve, Unavailable }
internal fun tapStage(online: Boolean, restoring: Boolean, elapsed: Long): TapStage = when {
    elapsed !in 0 until RESTORE_WINDOW -> TapStage.Unavailable
    online -> TapStage.Resolve
    restoring -> TapStage.Wait
    else -> TapStage.Unavailable
}

internal enum class NoticeGrant { Enable, Request, Settings }
internal fun noticeGrant(ready: Boolean, runtimeMissing: Boolean, asked: Boolean): NoticeGrant = when {
    ready -> NoticeGrant.Enable
    runtimeMissing && !asked -> NoticeGrant.Request
    else -> NoticeGrant.Settings
}

internal fun TaskSelection.query(): TaskListParams {
    require(terminal == null || finishedNotice() != null) // no unscoped task/list via a notice
    return TaskListParams(sessionId = sessionId, limit = 50, states = terminal?.let { TaskFilter.History.states })
}

internal fun TaskSelection.findDetail(rows: List<TaskView>): TaskView? =
    if (terminal == null) rows.firstOrNull { it.taskId == taskId } // ordinary in-app selection
    else rows.singleOrNull { it.taskId == taskId && it.sessionId == sessionId && it.state == terminal }

private fun String?.safeId(): Boolean = !isNullOrBlank() && length <= 128 && none(Char::isISOControl)

internal fun TaskSelection.finishedNotice(): EventNotice? {
    if (!taskId.safeId() || !sessionId.safeId() || terminal !in TaskFilter.History.states) return null
    val kind = if (terminal == "failed") NotificationKind.Failure else NotificationKind.TaskDone
    return EventNotice("task:$taskId", kind, "后台任务" + taskLabel(terminal), task = this)
}

/**
 * One bounded, authenticated row per current owner. Durable routes are exclusively terminal tasks,
 * never a command, text, log, approval, proposal, link or an inferred session. All calls share the
 * serial notice IO lane. Persist consumption before returning; an IO failure cannot become a tap.
 */
internal class NoticeRecovery(private val cipher: DraftCipher, private val current: () -> Boolean) {
    private class Record(val issued: Long, val ticket: String, val task: TaskSelection)

    private fun load(now: Long): List<Record> {
        val text = cipher.read(ROW) ?: return emptyList()
        return Json.parseToJsonElement(text).jsonArray.mapNotNull { element ->
            val item = element.jsonArray
            val issued = item[0].jsonPrimitive.long
            if (issued < 0 || now < issued || now - issued >= TAP_LIFETIME) null
            else Record(issued, item[1].jsonPrimitive.content, TaskSelection(
                item[2].jsonPrimitive.content, item[3].jsonPrimitive.content, item[4].jsonPrimitive.content))
        }
    }

    private fun save(records: List<Record>): Boolean {
        val text = buildJsonArray {
            records.forEach { row ->
                addJsonArray {
                    add(row.issued); add(row.ticket); add(row.task.taskId)
                    add(requireNotNull(row.task.sessionId)); add(requireNotNull(row.task.terminal))
                }
            }
        }.toString()
        var live = true
        cipher.write(ROW, text) { current().also { if (!it) live = false } }
        return live && current()
    }

    fun issue(ticket: String, task: TaskSelection, now: Long): Boolean {
        if (!current() || !ticketPattern.matches(ticket) || task.finishedNotice() == null || now < 0) return false
        val records = load(now)
        if (records.any { it.task.taskId == task.taskId || it.ticket == ticket }) return false
        return save(records.takeLast(199) + Record(now, ticket, task))
    }

    fun take(ticket: String, now: Long, enabled: (NotificationKind) -> Boolean): EventNotice? {
        if (!current() || !ticketPattern.matches(ticket)) return null
        val records = load(now)
        val hit = records.singleOrNull { it.ticket == ticket } ?: return null
        val notice = hit.task.finishedNotice() ?: return null
        if (!enabled(notice.kind)) return null
        // A spent ticket stays in the deduplication window, but is no longer navigable.
        return notice.takeIf { save(records.map { if (it === hit) Record(it.issued, "", it.task) else it }) }
    }

    private companion object { const val ROW = "task.tickets.v1" }
}
