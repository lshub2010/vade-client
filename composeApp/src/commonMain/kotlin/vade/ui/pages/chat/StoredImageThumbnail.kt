package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import kotlinx.coroutines.CancellationException
import vade.ui.app.LocalWorkspaceImageSource
import vade.ui.app.LocalWorkspaceImages
import vade.ui.app.storedImage
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart

private val persistedId = Regex("[0-9a-f]{32}")

/** Render fallback only for a server-backed history row and still-current paired data source. */
@Composable
internal fun storedImageThumbnail(state: ChatState, messageId: String, part: ContentPart.Image): ImageBitmap? {
    val source = LocalWorkspaceImageSource.current ?: return null
    val image = part.storedImage() ?: return null
    val local = LocalWorkspaceImages.current?.get(part.fileId)
    if (!state.isRealSource || !persistedId.matches(messageId) || local != null) return null
    val route = remember(source, state, messageId, part) { source.platform.bind(source.session) } ?: return null
    fun displayed() = !state.isDisposed && state.messages.any {
        it.id == messageId && it.role == ChatRole.User && !it.incompleteProjection && part in it.parts
    }
    val bitmap by produceState<ImageBitmap?>(null, route, state, messageId, part) {
        value = null
        if (!displayed() || !route.isCurrent()) return@produceState
        try {
            val bytes = route.thumbnail(image, ::displayed) ?: return@produceState
            try {
                if (displayed() && route.isCurrent()) {
                    // Platform validates compressed length, MIME and decoded bounds before returning.
                    val decoded = bytes.decodeToImageBitmap()
                    if (displayed() && route.isCurrent()) value = decoded
                }
            } finally {
                bytes.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An absent, malformed or denied thumbnail keeps the normal type icon.
            value = null
        }
    }
    return bitmap.takeIf { displayed() && route.isCurrent() }
}
