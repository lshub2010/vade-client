package vade.ui.chat

import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Real, generated test bytes standing in for the picker's already-normalized output. */
internal class VerifiedImageFixture(asset: String, name: String, mime: String, size: Long, width: Int, height: Int) {
    private val bytes = requireNotNull(javaClass.getResourceAsStream("/attachments/$asset")).use { it.readBytes() }
    private fun digest() = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    init {
        val decoded = assertNotNull(ImageIO.read(bytes.inputStream()))
        assertEquals(size, bytes.size.toLong())
        assertEquals(width, decoded.width)
        assertEquals(height, decoded.height)
    }

    val pick = PendingAttachment(name, mime, size, width, height, imageSha256 = digest())

    fun verifyUpload(request: PendingAttachment) {
        assertEquals(bytes.size.toLong(), request.sizeBytes)
        // Simulate the real upload buffer check; a missing digest must not satisfy the fixture.
        val actual = digest()
        assertEquals(actual, request.imageSha256)
        request.checkPickedImageDigest(actual)
    }
}
