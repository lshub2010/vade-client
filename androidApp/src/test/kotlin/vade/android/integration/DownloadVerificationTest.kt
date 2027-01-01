package vade.android.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import vade.ui.chat.UploadFailedException

class DownloadVerificationTest {
    private val three = byteArrayOf(97, 98, 99)
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val tag = "\"sha256:$digest\""
    private val text = BlobDownloadSpec("blb_" + "a".repeat(26), 3, "text/plain")

    @Test fun fullStrongEtagBindsBytesAndMessageMetadata() {
        assertEquals(digest, expectedBlobDigest(text, "3", "text/plain; charset=utf-8", tag))
        assertEquals(digest, expectedBlobDigest(text.copy(sha256 = digest), "3", "text/plain", tag))
        val verify = DownloadVerifier(3, digest)
        verify.include(three.copyOfRange(0, 1), 1)
        verify.include(three.copyOfRange(1, 3), 2)
        verify.finish()
    }

    @Test fun neverTreatOpaqueWeakOrThumbnailTagsAsContentDigests() {
        for (bad in listOf(null, "W/$tag", "\"attachment\"", "\"sha256:$digest-thumb\"", tag + "," + tag)) {
            assertThrows(UploadFailedException::class.java) { expectedBlobDigest(text, "3", "text/plain", bad) }
        }
        assertThrows(UploadFailedException::class.java) {
            expectedBlobDigest(text.copy(sha256 = "0".repeat(64)), "3", "text/plain", tag)
        }
    }

    @Test fun lengthMimeBoundsAreCheckedBeforeAnyPublication() {
        for (bad in listOf(null, "0", "4", "+3", "3, 3", "2147483648")) {
            assertThrows(UploadFailedException::class.java) { expectedBlobDigest(text, bad, "text/plain", tag) }
        }
        assertThrows(UploadFailedException::class.java) { expectedBlobDigest(text, "3", "application/pdf", tag) }
        val large = BlobDownloadSpec(text.fileId, IMAGE_LIMIT + 1L, "image/jpeg")
        assertThrows(UploadFailedException::class.java) {
            expectedBlobDigest(large, large.size.toString(), "image/jpeg", tag)
        }
    }

    @Test fun permitsLegalMimeTokensWithoutWideningKindOrLengthLimits() {
        val legal = "text/x-\$notes"
        assertEquals(digest, expectedBlobDigest(text.copy(mime = legal), "3", legal, tag))
        val longLegal = "text/" + "x".repeat(100)
        assertEquals(digest, expectedBlobDigest(text.copy(mime = longLegal), "3", longLegal, tag))
        for (bad in listOf("audio/mpeg", "text/" + "x".repeat(101), "text/x/y", "text/not a token", "text/x\u212A")) {
            assertThrows(UploadFailedException::class.java) {
                expectedBlobDigest(text.copy(mime = bad), "3", bad, tag)
            }
        }
    }

    @Test fun thumbnailUsesOnlyWebpAndAtMostTheConfiguredProtocolEdge() {
        requireThumbnailMime("image/webp")
        requireThumbnailMime("image/webp; charset=binary")
        requireThumbnailBounds("image/webp", 320, 180)
        requireThumbnailBounds("image/webp", 1024, 1024)
        for (bad in listOf(null, "image/jpeg", "image/png", "image/webp, image/webp", "application/octet-stream")) {
            assertThrows(UploadFailedException::class.java) { requireThumbnailMime(bad) }
        }
        for ((width, height) in listOf(0 to 1, 1 to -1, 1025 to 1, 1 to Int.MAX_VALUE)) {
            assertThrows(UploadFailedException::class.java) {
                requireThumbnailBounds("image/webp", width, height)
            }
        }
        assertThrows(UploadFailedException::class.java) { requireThumbnailBounds("image/jpeg", 320, 320) }
    }

    @Test fun rejectsWrongSameSizeBytesTruncationAndExcess() {
        val tampered = DownloadVerifier(3, digest)
        tampered.include(byteArrayOf(97, 98, 100), 3)
        assertThrows(UploadFailedException::class.java) { tampered.finish() }
        val short = DownloadVerifier(3, digest)
        short.include(three, 2)
        assertThrows(UploadFailedException::class.java) { short.finish() }
        assertThrows(UploadFailedException::class.java) { DownloadVerifier(2, digest).include(three, 3) }
    }
}
