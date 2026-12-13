package vade.android.integration

import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.UploadFailedException

class SelectedImageTest {
    @Test fun compressedBoundsKeepAspectAndSeparateInputAndUploadCaps() {
        assertEquals(ImageBounds(2048, 1024), compressedBounds(6000, 3000))
        assertEquals(ImageBounds(1024, 2048), compressedBounds(4000, 8000))
        assertEquals(ImageBounds(60, 100), compressedBounds(60, 100))
        assertEquals(10 * 1024 * 1024, mobilePickLimit("image/jpeg"))
        assertEquals(5 * 1024 * 1024, attachmentLimit("image/jpeg"))
        assertEquals(20 * 1024 * 1024, mobilePickLimit("application/pdf"))
        for (v in listOf(8001, 0, Int.MAX_VALUE, -1))
            assertThrows(UploadFailedException::class.java) { compressedBounds(v, 20) }
    }

    @Test fun rejectDisguisedFilesAndMalformedUtf8BeforeBlobUpload() {
        for (name in listOf("bad.EXE", "bad.dll ", "bad.msi", "bad.BAT", "bad.cmd.")) {
            assertThrows(UploadFailedException::class.java) { checkPickedName(name) }
        }
        assertThrows(UploadFailedException::class.java) {
            validateSelection("MZ".encodeToByteArray(), "image/jpeg")
        }
        assertThrows(UploadFailedException::class.java) {
            validateSelection("%PDF-".encodeToByteArray(), "text/plain")
        }
        assertThrows(UploadFailedException::class.java) {
            validateSelection(byteArrayOf(-1), "text/plain")
        }
        validateSelection("测试 UTF-8 😀".repeat(1000).encodeToByteArray(), "text/plain")
        validateSelection("%PDF-".encodeToByteArray(), "application/pdf")
    }
}
