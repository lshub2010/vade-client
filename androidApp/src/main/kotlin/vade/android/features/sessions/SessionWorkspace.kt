package vade.android.features.sessions

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import java.util.Calendar
import java.util.TimeZone
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatRole
import vade.ui.chat.MessageState
import vade.ui.pages.sessions.SessionGroup
import vade.ui.pages.sessions.SessionItem
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.SessionSearchHit

/** Ephemeral, owned by a single pairing. Do not put conversation text or searches in a saved Bundle. */
internal class SessionWorkspace {
    var tab by mutableIntStateOf(0)
    val lists = List(3) { LazyListState() }
    var collapsed by mutableStateOf(emptySet<String>())
    var search by mutableStateOf(SessionSearchState())
    var returnToSearch by mutableStateOf(false)
    var match by mutableStateOf<SessionSearchHit?>(null)
    var localOnly by mutableStateOf(false)
    val index = SessionIndex()

    fun beginSearch() {
        search = SessionSearchState()
        returnToSearch = false
        match = null
    }

    fun visit(hit: SessionSearchHit) {
        returnToSearch = true
        match = hit.takeIf { it.matchedIn == "body" }
    }
}

internal class SessionSearchState {
    var query by mutableStateOf("")
    var page by mutableStateOf<SearchPage?>(null)
    var failure by mutableStateOf<SessionsState.Failed?>(null)
    var list by mutableStateOf(LazyListState())

    fun change(value: String) {
        if (query == value || value.codePointCount(0, value.length) > 200) return
        query = value
        page = null
        list = LazyListState()
        failure = null
    }
}

internal const val SEARCH_DEBOUNCE_MS = 180L

internal fun automaticSearch(term: String): Boolean =
    term.trim().let { it.codePointCount(0, it.length) >= 3 }

/** Local calendar days, not periods of 24 hours (DST can change the length of a day). */
internal fun chronologicalGroups(
    active: List<SessionGroup>, now: Long, zone: TimeZone = TimeZone.getDefault(),
): List<SessionGroup> {
    val midnight = Calendar.getInstance(zone).apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val today = midnight.timeInMillis
    midnight.add(Calendar.DATE, -1)
    val yesterday = midnight.timeInMillis
    midnight.add(Calendar.DATE, -5)
    val week = midnight.timeInMillis
    val sections = listOf("置顶", "今天", "昨天", "7 天内", "更早")
    val buckets = active.flatMap { it.sessions }.groupBy { row ->
        when {
            row.pinned -> 0
            row.updatedAt >= today -> 1
            row.updatedAt >= yesterday -> 2
            row.updatedAt >= week -> 3
            else -> 4
        }
    }
    return sections.mapIndexedNotNull { index, title ->
        val rows = buckets[index] ?: return@mapIndexedNotNull null
        SessionGroup("time:$index", title, isDefault = true,
            sessions = rows.sortedByDescending { it.updatedAt })
    }
}

private data class CachedMessage(val id: String, val text: String)

/**
 * Old Cores: index only rendered, accepted messages of sessions still in this pairing's list.
 * Never cache an outbox, tool argument, draft or permission failure. One session cannot
 * displace every other session. Keep the newest 24 × 32 Ki UTF-16 units, RAM only.
 */
internal class SessionIndex(private val limit: Int = 24, private val unitsPerSession: Int = 32_768) {
    init { require(limit > 0 && unitsPerSession > 0) }
    private val histories = linkedMapOf<String, List<CachedMessage>>()

    fun forget(id: String) { histories.remove(id) }

    fun index(id: String, items: List<ChatItem>) {
        var room = unitsPerSession
        val rows = mutableListOf<CachedMessage>()
        for (item in items.asReversed()) {
            val message = (item as? ChatItem.Message)?.message ?: continue
            if (message.role == ChatRole.System || message.superseded || message.id.isBlank() ||
                (message.clientMsgId != null && message.id == "m-$id-${message.clientMsgId}") ||
                message.state !in listOf(MessageState.Completed, MessageState.Interrupted)) continue
            val text = message.projection
            if (text.isBlank()) continue
            if (text.length > room) {
                if (rows.isEmpty()) {
                    val start = (text.length - room).let { if (text[it].isLowSurrogate()) it + 1 else it }
                    rows += CachedMessage(message.id, text.substring(start))
                }
                break
            }
            rows += CachedMessage(message.id, text)
            room -= text.length
            if (room == 0 || rows.size == 200) break
        }
        histories.remove(id)
        if (rows.isNotEmpty()) histories[id] = rows
        while (histories.size > limit) histories.remove(histories.keys.first())
    }

    fun find(term: String, groups: List<SessionGroup>): SearchPage {
        if (term.isBlank()) return SearchPage()
        val rows = groups.flatMap { it.sessions }.asSequence().filter { it.id.isNotBlank() && !it.isDraft }
            .distinctBy { it.id }.sortedByDescending { it.updatedAt }
        val hits = rows.mapNotNull { row ->
            if (row.title.contains(term, ignoreCase = true)) return@mapNotNull row.hit()
            val message = histories[row.id]?.firstOrNull { it.text.contains(term, ignoreCase = true) }
                ?: return@mapNotNull null
            val text = message.text
            val at = text.indexOf(term, ignoreCase = true)
            val after = at + term.length
            val start = text.offsetByCodePoints(at, -minOf(30, text.codePointCount(0, at)))
            val end = text.offsetByCodePoints(after, minOf(60, text.codePointCount(after, text.length)))
            val snippet = (if (start == 0) "" else "…") + text.substring(start, end) +
                if (end == text.length) "" else "…"
            row.hit(message.id, snippet)
        }.toList()
        return SearchPage(hits, hits.size)
    }

    private fun SessionItem.hit(message: String? = null, snippet: String? = null) =
        SessionSearchHit(id, title, updatedAt, if (message == null) "title" else "body",
            message, snippet, null, archived)
}
