package vade.android.features.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ContentPart

class AttachmentSelectionTest {
    @Test fun selectionBindsExactMessagePartPositionAndProjection() {
        val file = ContentPart.File("blob", "same.txt", 10, "text/plain")
        val body = ContentPart.Text("note")
        val message = ChatMessage("m1", ChatRole.User, listOf(body, file))
        val selected = AttachmentSelection("m1", 1, file)
        assertTrue(selected.matches(message))
        assertFalse(selected.matches(message.copy(id = "m2")))
        assertFalse(selected.matches(message.copy(parts = listOf(file, body))))
        assertFalse(selected.matches(message.copy(parts = listOf(body, file.copy(size = 11)))))
        assertFalse(selected.matches(message.copy(parts = listOf(body, file.copy(fileId = "other")))))
        assertFalse(selected.matches(message.copy(incompleteProjection = true)))
        assertNull(selected.spec.sha256)
    }

    @Test fun imageCarriesOnlyTheChecksumFromItsMessagePart() {
        val image = ContentPart.Image("blob", "photo.jpg", 10, 10, 10, sha256 = "a".repeat(64))
        assertEquals(image.sha256, AttachmentSelection("m", 0, image).spec.sha256)
        assertNull(AttachmentSelection("m", 0, image.copy(sha256 = "")).spec.sha256)
        assertEquals("image/jpeg", AttachmentSelection("m", 0, image).spec.mediaType)
    }
}
