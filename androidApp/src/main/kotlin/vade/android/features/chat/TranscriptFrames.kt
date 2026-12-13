package vade.android.features.chat

import androidx.compose.runtime.*
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import vade.ui.chat.*
import vade.ui.protocol.TurnDelta
import vade.ui.protocol.VadeEvent

/** Main-thread display gate. Never buffers, transforms, samples or delays protocol events. */
internal class TranscriptFrames {
    private class Held(val base: List<ChatItem>, val latest: List<ChatItem>)
    private var held by mutableStateOf<Held?>(null, referentialEqualityPolicy())
    private var reader: (() -> List<ChatItem>)? = null

    suspend fun collect(chat: ChatState) {
        if (coroutineContext[MonotonicFrameClock] == null) return chat.collectLiveEvents()
        val read = { chat.items.toList() } // O(1) immutable snapshots, stable until a list write
        reader = read
        held = null
        try { chat.collectLiveEvents() } finally { if (reader === read) reader = null }
    }

    /** Local edits, fresh snapshots and tool changes must never be hidden behind a delta. */
    fun visible(current: List<ChatItem>): List<ChatItem> =
        held?.takeIf { it.latest === current }?.base ?: current

    /** Keep the expensive grouping outside the per-delta invalidation scope. */
    fun render(read: () -> List<ChatItem>, group: (List<ChatItem>) -> List<TranscriptRow>): State<List<TranscriptRow>> {
        val displayed = derivedStateOf(referentialEqualityPolicy()) { visible(read()) }
        return derivedStateOf { group(displayed.value) }
    }

    fun project(upstream: Flow<VadeEvent>): Flow<VadeEvent> {
        val read = reader ?: return upstream
        return flow {
            coroutineScope {
                var request: Job? = null
                var painted: Long? = null
                try {
                    upstream.collect { event ->
                        val delta = (event as? TurnDelta)?.takeIf { it.payload.kind == "text" }
                        val before = if (delta == null) null else read()
                        if (delta == null && reader === read) held = null
                        // Downstream applies the unmodified event and advances its own seq first.
                        emit(event)
                        if (delta == null || before == null || reader !== read) return@collect
                        val after = read()
                        if (before === after) return@collect // duplicate, buffered gap, other session
                        if (!tailTextOnly(before, after, delta.payload.turnId)) {
                            held = null
                            return@collect
                        }
                        held = Held(visible(before), after)
                        if (request?.isActive != true) request = launch(start = CoroutineStart.UNDISPATCHED) {
                            while (held != null && reader === read) {
                                withFrameNanos { now ->
                                    val prior = painted
                                    // On 90/120Hz screens skip redundant sub-16ms paints, never poll.
                                    if (held != null && reader === read &&
                                        (prior == null || now < prior || now - prior >= 16_000_000L)) {
                                        held = null
                                        painted = now
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    request?.cancel()
                    if (reader === read) held = null // EOF, cancellation or reconnect: reveal the tail
                }
            }
        }
    }

    /** A gap-closing delta can release several earlier events. Coalesce only a plain
     * replacement of one already-running assistant tail, never a structural update. */
    private fun tailTextOnly(old: List<ChatItem>, new: List<ChatItem>, turn: String): Boolean {
        if (old.size != new.size) return false
        val a = (old.lastOrNull() as? ChatItem.Message)?.message ?: return false
        val b = (new.lastOrNull() as? ChatItem.Message)?.message ?: return false
        if (!a.isStreaming || a.role != ChatRole.Assistant || a.id != LiveTranscript.liveRowId(turn) ||
            a.copy(parts = b.parts) != b || b.parts.any { it !is ContentPart.Text }) return false
        for (index in 0 until old.lastIndex) if (old[index] !== new[index]) return false
        return true
    }
}
