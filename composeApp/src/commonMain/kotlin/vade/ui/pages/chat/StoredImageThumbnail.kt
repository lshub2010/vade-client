package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import kotlinx.coroutines.CancellationException
import vade.ui.app.LocalWorkspaceImageSource
import vade.ui.app.WorkspaceImageDownloadRoute
import vade.ui.app.canonicalServerThumbnailDimensions
import vade.ui.app.storedImage
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart

private val persistedId = Regex("[0-9a-f]{32}")
private data class BoundThumbnail(val owner: WorkspaceImageDownloadRoute, val bitmap: ImageBitmap)

/** Render fallback only for a server-backed history row and still-current paired data source. */
@Composable
internal fun storedImageThumbnail(state: ChatState, messageId: String, part: ContentPart.Image): ImageBitmap? {
    val source = LocalWorkspaceImageSource.current ?: return null
    val image = part.storedImage() ?: return null
    if (!state.isRealSource || !persistedId.matches(messageId)) return null
    val phase by source.session.connectionState.collectAsState()
    val client = remember(source, phase) { source.session.client } ?: return null
    val socket by client.catalogOwner.collectAsState()
    val route = remember(source, client, socket, state, messageId, part) {
        source.platform.bind(source.session)
    } ?: return null
    fun displayed() = !state.isDisposed && state.messages.any {
        it.id == messageId && it.role == ChatRole.User && !it.incompleteProjection && part in it.parts
    }
    val result by produceState<BoundThumbnail?>(null, route, state, messageId, part) {
        value = null
        if (!displayed() || !route.isCurrent()) return@produceState
        try {
            val bytes = route.thumbnail(image, ::displayed) ?: return@produceState
            try {
                if (displayed() && route.isCurrent()) {
                    val expected = canonicalServerThumbnailDimensions(bytes) ?: return@produceState
                    if (expected.first > part.width || expected.second > part.height) return@produceState
                    val decoded = bytes.decodeToImageBitmap()
                    if (decoded.width == expected.first && decoded.height == expected.second &&
                        displayed() && route.isCurrent()) value = BoundThumbnail(route, decoded)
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
    return result?.takeIf { it.owner === route && displayed() && route.isCurrent() }?.bitmap
}
