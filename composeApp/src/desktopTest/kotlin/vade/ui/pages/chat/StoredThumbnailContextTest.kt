package vade.ui.pages.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart

class StoredThumbnailContextTest {
    @Test
    fun sameBlobInTwoPostsUsesClickedOriginAndNeverSubstitutesTheOtherPost() {
        val first = "1".repeat(32)
        val second = "2".repeat(32)
        val image = ContentPart.Image("blb_" + "a".repeat(26), "photo.png", 128, 64, 32, "image/png")
        val postedA = ChatMessage(first, ChatRole.User, listOf(image))
        val postedB = ChatMessage(second, ChatRole.User, listOf(image))
        val chat = ChatState("duplicate-image-fixture")
        try {
            chat.openMessagePreview(second, image)
            assertEquals(second, chat.previewOriginMessageId)
            assertEquals(image, chat.preview)
            assertTrue(containsExactSentImage(listOf(postedA, postedB), second, image))
            assertFalse(containsExactSentImage(listOf(postedA), second, image))
            assertFalse(containsExactSentImage(listOf(postedA, postedB.copy(incompleteProjection = true)), second, image))
            assertFalse(containsExactSentImage(listOf(postedB), second, image.copy(fileId = "blb_" + "b".repeat(26))))
            assertFalse(containsExactSentImage(listOf(postedB.copy(id = "draft")), "draft", image))
            chat.closePreview()
            assertNull(chat.previewOriginMessageId)
            chat.openPreview(image) // Local-only card/preset must not inherit the old post authority.
            assertNull(chat.previewOriginMessageId)
        } finally {
            chat.dispose()
        }
    }
}
