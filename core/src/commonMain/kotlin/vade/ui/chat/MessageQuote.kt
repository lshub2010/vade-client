package vade.ui.chat

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow
import vade.ui.protocol.quoteExcerpt
import vade.ui.protocol.quoteIdValid

/** Draft RFC-0019. Always render text literally, independently of the Markdown body. */
@Immutable
data class MessageQuote(val messageId: String, val text: String, val changed: Boolean = false)

/** No process-wide quote draft/cache: the write path belongs to the client that read the row. */
class QuoteChannel internal constructor(
    internal val sessionId: String,
    internal val activeSession: StateFlow<String?>,
    internal val resolveAssistant: suspend (String, String, Long, () -> Boolean) -> MessageQuote?,
    internal val send: suspend (MessageQuote, List<ContentPart>, String) -> SubmitReceipt,
)

internal fun quoteFrom(id: String, text: String): MessageQuote? {
    if (!quoteIdValid(id)) return null
    return MessageQuote(id, quoteExcerpt(text) ?: return null)
}

internal fun MessageQuote?.markChanged(id: String): MessageQuote? =
    if (this != null && messageId == id && !changed) copy(changed = true) else this
