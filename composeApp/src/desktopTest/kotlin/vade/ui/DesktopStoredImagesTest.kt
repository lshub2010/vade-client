package vade.ui

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import vade.ui.app.StoredImageSaveResult
import vade.ui.app.canonicalServerThumbnailDimensions
import vade.ui.app.serverThumbnailLength
import vade.ui.app.expectedStoredImageDigest
import vade.ui.app.storedImage
import vade.ui.app.storedImageName
import vade.ui.app.verifyStoredImage
import vade.ui.chat.ContentPart
import vade.ui.chat.UploadFailedException
import vade.ui.data.Sha256

class DesktopStoredImagesTest {
    private val png = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jY1sAAAAASUVORK5CYII=")
    private val file = ContentPart.File("blb_" + "0".repeat(26), "copy.png", png.size.toLong(), "image/png")
    private val digest = Sha256.hex(Sha256.digest(png))

    @Test
    fun downgradedStoredImageDoesNotNeedNativeImagePartAndRejectsUnrelatedFiles() {
        val fromDowngrade = assertNotNull(file.storedImage())
        assertNull(file.copy(mime = "application/pdf").storedImage())
        assertNull(file.copy(fileId = "https://example.test/image.png").storedImage())
        assertNull(file.copy(fileId = "blb_../../image.png").storedImage())
        assertNull(file.copy(size = 5L * 1024L * 1024L + 1L).storedImage())
        val valid = expectedStoredImageDigest(fromDowngrade, png.size.toString(), "image/png", "\"sha256:$digest\"")
        verifyStoredImage(fromDowngrade, png, valid)
        val name = storedImageName(fromDowngrade.copy(name = "../../CON\\X\r\n.png"))
        assertTrue(name.startsWith("Vade-") && name.endsWith(".png"))
        assertFalse(name.contains('/') || name.contains('\\') || name.any { it.isISOControl() })
    }

    @Test
    fun lengthTypeDigestAndByteMismatchRefuseBeforeSave() {
        val image = assertNotNull(file.storedImage())
        assertFailsWith<UploadFailedException> {
            expectedStoredImageDigest(image, "3", "image/png", "\"sha256:$digest\"")
        }
        assertFailsWith<UploadFailedException> {
            expectedStoredImageDigest(image, png.size.toString(), "text/html", "\"sha256:$digest\"")
        }
        assertFailsWith<UploadFailedException> {
            expectedStoredImageDigest(image, png.size.toString(), "image/png", "W/\"sha256:$digest\"")
        }
        assertFailsWith<UploadFailedException> {
            expectedStoredImageDigest(image.copy(sha256 = "0".repeat(64)), png.size.toString(),
                "image/png", "\"sha256:$digest\"")
        }
        assertFailsWith<UploadFailedException> {
            verifyStoredImage(image, png.copyOf().also { it[it.lastIndex] = 1 }, digest)
        }
    }

    @Test
    fun exactBytesSaveWithoutClobberingAndStaleSaveDoesNotPublish() = runBlocking {
        val image = assertNotNull(file.storedImage())
        val folder = Files.createTempDirectory("vade-owner-image").toRealPath()
        try {
            val existing = folder.resolve("existing.png")
            Files.writeString(existing, "keep")
            assertEquals(StoredImageSaveResult.Exists, writeDesktopStoredImage(existing, image, png) {})
            assertEquals("keep", Files.readString(existing))
            val destination = folder.resolve("selection.png")
            assertEquals(StoredImageSaveResult.Saved, writeDesktopStoredImage(destination, image, png) {})
            assertContentEquals(png, Files.readAllBytes(destination))
            val stale = folder.resolve("stale.png")
            var count = 0
            assertFailsWith<UploadFailedException> {
                writeDesktopStoredImage(stale, image, png) {
                    if (++count == 3) throw UploadFailedException("stale")
                }
            }
            assertFalse(Files.exists(stale))
            Files.list(folder).use { assertEquals(2L, it.count()) }
        } finally {
            Files.list(folder).use { p -> p.forEach { Files.deleteIfExists(it) } }
            Files.delete(folder)
        }
    }

    @Test
    fun thumbnailHeadersAndCanonicalWebpRejectBadVariantsAndOversizedDimensions() {
        val image = assertNotNull(file.storedImage())
        val webp = java.util.Base64.getDecoder().decode(
            "UklGRjgAAABXRUJQVlA4ICwAAACQAQCdASoBAAEAAUAmJaACdLoAA5gA/uSI/62vbeG8f/3Bx/2Dj/sHH7pgAA==")
        assertEquals(1 to 1, canonicalServerThumbnailDimensions(webp))
        assertEquals(webp.size, serverThumbnailLength(image.copy(sha256 = digest), webp.size.toString(),
            "image/webp", "\"sha256:$digest-thumb\""))
        assertNull(serverThumbnailLength(image, webp.size.toString(), "image/png", "\"sha256:$digest-thumb\""))
        assertNull(serverThumbnailLength(image, webp.size.toString(), "image/webp", "\"sha256:$digest\""))
        assertNull(serverThumbnailLength(image.copy(sha256 = "0".repeat(64)), webp.size.toString(),
            "image/webp", "\"sha256:$digest-thumb\""))
        assertNull(serverThumbnailLength(image, "5242881", "image/webp", "\"sha256:$digest-thumb\""))
        assertNull(canonicalServerThumbnailDimensions(webp.copyOf().also { it[27] = 8 }))
        assertNull(canonicalServerThumbnailDimensions(webp.copyOf(webp.size - 1)))
        assertNull(canonicalServerThumbnailDimensions(webp + byteArrayOf(0)))
    }

    @Test
    fun finalOwnerGuardRefusesCommitAndSymlinkedDestinationIsNeverFollowed() = runBlocking {
        val folder = Files.createTempDirectory("vade-owner-image").toRealPath()
        val real = Files.createDirectory(folder.resolve("real"))
        try {
            val image = assertNotNull(file.storedImage())
            val path = real.resolve("should-not-exist.png")
            assertFailsWith<UploadFailedException> {
                writeDesktopStoredImage(path, image, png, finalCommit = {
                    throw UploadFailedException("lost access in final UI event")
                }, guard = {})
            }
            assertFalse(Files.exists(path))
            Files.list(real).use { assertEquals(0L, it.count()) }
            val alias = folder.resolve("alias")
            // Normal unprivileged Windows may not permit creating a symlink.
            // The final callback and independently verified real save run either way.
            if (runCatching { Files.createSymbolicLink(alias, real) }.isSuccess) {
                assertEquals(StoredImageSaveResult.Failed, writeDesktopStoredImage(alias.resolve("wrong.png"), image, png) {})
                assertFalse(Files.exists(real.resolve("wrong.png")))
                Files.delete(alias)
            }
        } finally {
            Files.delete(real)
            Files.delete(folder)
        }
    }

}
