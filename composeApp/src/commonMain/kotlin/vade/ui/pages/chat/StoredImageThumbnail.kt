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
import vade.ui.app.WorkspaceStoredImage
import vade.ui.app.canonicalServerThumbnailDimensions
import vade.ui.app.storedImage
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart

private val persistedId = Regex("[0-9a-f]{32}")
internal sealed interface ServerThumbnail {
    data class Ready(val bitmap: ImageBitmap) : ServerThumbnail
    data object Unavailable : ServerThumbnail
}
private data class BoundThumbnail(
    val owner: WorkspaceImageDownloadRoute,
    val origin: Any,
    val thumbnail: ServerThumbnail,
)

internal fun containsExactSentImage(rows: List<ChatMessage>, messageId: String, part: ContentPart.Image): Boolean =
    persistedId.matches(messageId) && rows.any {
        it.id == messageId && it.role == ChatRole.User && !it.incompleteProjection && part in it.parts
    }

private data class PostedThumbOrigin(val chat: ChatState, val messageId: String, val part: ContentPart.Image)

/** Render fallback only for a server-backed history row and still-current paired data source. */
@Composable
internal fun storedImageThumbnail(state: ChatState, messageId: String, part: ContentPart.Image): ServerThumbnail? {
    val image = part.storedImage() ?: return null
    if (!state.isRealSource || !persistedId.matches(messageId)) return null
    return rememberServerThumbnail(image, part.width, part.height, PostedThumbOrigin(state, messageId, part)) {
        !state.isDisposed && containsExactSentImage(state.messages, messageId, part)
    }
}

@Composable
internal fun rememberServerThumbnail(
    image: WorkspaceStoredImage, sourceWidth: Int, sourceHeight: Int, origin: Any,
    displayed: () -> Boolean,
): ServerThumbnail? {
    val source = LocalWorkspaceImageSource.current ?: return null
    val phase by source.session.connectionState.collectAsState()
    val client = remember(source, phase) { source.session.client } ?: return null
    val socket by client.catalogOwner.collectAsState()
    val route = remember(source, client, socket, origin, image) {
        source.platform.bind(source.session)
    } ?: return null
    val result by produceState<BoundThumbnail?>(null, route, origin, image) {
        value = null
        if (!displayed() || !route.isCurrent()) return@produceState
        fun unavailable() {
            if (displayed() && route.isCurrent()) value = BoundThumbnail(route, origin, ServerThumbnail.Unavailable)
        }
        try {
            val bytes = route.thumbnail(image, displayed) ?: run { unavailable(); return@produceState }
            try {
                if (displayed() && route.isCurrent()) {
                    val expected = canonicalServerThumbnailDimensions(bytes)
                    if (expected == null || expected.first > sourceWidth || expected.second > sourceHeight) {
                        unavailable()
                        return@produceState
                    }
                    val decoded = bytes.decodeToImageBitmap()
                    if (decoded.width == expected.first && decoded.height == expected.second) {
                        if (displayed() && route.isCurrent()) value =
                            BoundThumbnail(route, origin, ServerThumbnail.Ready(decoded))
                    } else unavailable()
                }
            } finally {
                bytes.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An absent, malformed or denied thumbnail keeps the normal type icon.
            unavailable()
        }
    }
    return result?.takeIf {
        it.owner === route && it.origin == origin && displayed() && route.isCurrent()
    }?.thumbnail
}
