package vade.android.features.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import vade.android.features.sessions.sessionFailure
import vade.ui.chat.ChatHistory
import vade.ui.chat.ChatTranscriptSource
import vade.ui.pages.sessions.SessionsState

/** Keep the typed reason that ChatState otherwise reduces to a display string. Never re-attach here. */
internal class HistoryPresentation(private val source: ChatTranscriptSource) : ChatTranscriptSource by source {
    val frames = TranscriptFrames()
    override fun events() = frames.project(source.events())

    var failure by mutableStateOf<SessionsState.Failed?>(null)
        private set

    override suspend fun snapshot(sessionId: String): ChatHistory {
        failure = null
        return try {
            source.snapshot(sessionId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failure = sessionFailure(error, "无法读取会话")
            throw error
        }
    }
}

internal const val MAX_TEXT = 32_000

/** Never send just the text while an attachment is still being checked or has failed. */
internal fun canSendDraft(
    ready: Boolean, busy: Boolean, sendable: Boolean, codePoints: Int, hasUnsentFiles: Boolean,
): Boolean = ready && !busy && sendable && !hasUnsentFiles &&
    codePoints <= MAX_TEXT


/** Ignore completed history: only announce a final count for a stream seen on this screen. */
internal class StreamTicker {
    private var current: String? = null
    private var last: Long? = null

    fun observe(message: vade.ui.chat.ChatMessage, now: Long): String? {
        if (message.role != vade.ui.chat.ChatRole.Assistant) return null
        if (message.isStreaming) {
            if (current != message.id) {
                current = message.id
                last = null
            }
            if (last?.let { now - it < 3_000L } == true) return null
            last = now
        } else {
            if (current != message.id) return null
            current = null
        }
        val status = when (message.state) {
            vade.ui.chat.MessageState.Running -> "正在生成"
            vade.ui.chat.MessageState.Completed -> "生成完成"
            vade.ui.chat.MessageState.Interrupted -> "已停止"
            vade.ui.chat.MessageState.Cancelled -> "已取消"
            else -> return null
        }
        val body = message.bodyText
        return "$status，已生成 ${body.codePointCount(0, body.length)} 字"
    }
}
