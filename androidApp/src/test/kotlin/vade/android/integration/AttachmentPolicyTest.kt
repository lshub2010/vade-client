package vade.android.integration

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.UploadFailedException

class AttachmentPolicyTest {
    @Test fun validateIdsBeforeBuildingDownloadUrls() {
        val id = "blb_" + "a1".repeat(13)
        assertTrue(blobId.matches(id))
        for (bad in listOf("$id\n", "$id?v=thumb", "../$id", id.uppercase(), id.replace("blb", "upl"))) {
            assertFalse(blobId.matches(bad))
        }
    }

    @Test fun typeLimits() {
        assertEquals(IMAGE_LIMIT, attachmentLimit("image/jpeg"))
        assertEquals(FILE_LIMIT, attachmentLimit("text/markdown"))
        for (bad in listOf("text/", "text/x\n", "application/octet-stream", "image/svg+xml", "image/gif")) {
            assertThrows(UploadFailedException::class.java) { attachmentLimit(bad) }
        }
    }

    @Test fun exactStreamSize() {
        val bytes = ByteArray(66_001) { it.toByte() }
        runBlocking {
            assertArrayEquals(bytes, bytes.inputStream().readExact(bytes.size))
            assertEquals(bytes.size.toLong(), bytes.inputStream().measureBounded(bytes.size))
        }
        for (delta in listOf(-1, 1)) {
            assertThrows(UploadFailedException::class.java) {
                runBlocking { bytes.inputStream().readExact(bytes.size + delta) }
            }
        }
        assertThrows(UploadFailedException::class.java) {
            runBlocking { bytes.inputStream().measureBounded(bytes.size - 1) }
        }
    }
}
