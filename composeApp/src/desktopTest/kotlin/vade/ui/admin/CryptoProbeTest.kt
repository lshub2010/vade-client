package vade.ui.admin

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * B7 探针的行为断言：不只要求「能编译」，还要求**真能算对**。
 *
 * 只编译通过的话，`CryptographyProvider.Default` 在某个 target 上找不到 provider
 * 也会等到运行期才炸。这里用空输入的 SHA-256 标准值（`e3b0c442...`）钉住
 * 「provider 真的被找到、算法真的执行了」。
 */
class CryptoProbeTest {

    @Test
    fun sha256OfEmptyInputMatchesTheStandardVector() = runBlocking {
        val digest = CryptoProbe.sha256(ByteArray(0))

        assertEquals(32, digest.size, "SHA-256 必须是 32 字节")
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            digest.toHex(),
            "空输入的 SHA-256 标准值（FIPS 180-4）",
        )
    }

    @Test
    fun sha256OfAbcMatchesTheStandardVector() = runBlocking {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CryptoProbe.sha256("abc".encodeToByteArray()).toHex(),
        )
    }

    @Test
    fun theHasherIsDeterministicAndDoesNotAccumulate() = runBlocking {
        val first = CryptoProbe.sha256("vade".encodeToByteArray())
        val second = CryptoProbe.sha256("vade".encodeToByteArray())

        assertTrue(first.contentEquals(second), "同一输入必须给同一摘要")
        assertEquals(32, first.size)
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { byte ->
            val v = byte.toInt() and 0xFF
            v.toString(16).padStart(2, '0')
        }
}
