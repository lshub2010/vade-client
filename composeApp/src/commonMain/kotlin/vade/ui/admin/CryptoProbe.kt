package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.SHA256

/**
 * B7 探针：验证「Kotlin 2.4.20 能消费 cryptography-kotlin 0.6.0」+「API 形状」。
 *
 * ## 探针发现的第一件事：**所有操作都是 suspend**
 *
 * 第一次跑 CI 报 `e: Suspend function 'suspend fun hash(data: ByteArray): ByteArray'
 * can only be called from a coroutine`。原因是 WebCrypto 的 `crypto.subtle` 全异步，
 * 库为了三端一个 API，把操作统一成了 suspend。
 *
 * 这直接决定接口设计：`AdminBindCrypto` 的每个方法（X25519 协商 / HKDF / AES-GCM /
 * ECDSA 签名）都必须是 `suspend`。`expect/actual` 那条路也会有同样的约束（Wasm
 * 侧本来就要 await），所以这不是选它的代价，而是这个功能的固有形状。
 *
 * ## 为什么用 SHA256 做探针
 *
 * 它是 provider 差异最小的算法（JDK / WebCrypto / Apple / OpenSSL3 全支持），不需要
 * BouncyCastle、不需要 WebCrypto 的 secure context。如果连它都编不过，那就是版本 /
 * metadata 问题，与具体算法无关。
 *
 * 探针通过后这个文件会被真正的 `AdminBindCrypto` 取代；它不承载业务逻辑。
 */
internal object CryptoProbe {

    /** 返回 SHA-256 摘要（32 字节）。suspend 是库的固有形状，不是我们的选择。 */
    suspend fun sha256(input: ByteArray): ByteArray =
        CryptographyProvider.Default.get(SHA256).hasher().hash(input)
}
