package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.SHA256

/**
 * B7 探针：只验证「Kotlin 2.4.20 能消费 cryptography-kotlin 0.6.0」这一件事。
 *
 * 为什么是 SHA256：它是这个库最小、provider 差异最小的算法（JDK / WebCrypto / Apple /
 * OpenSSL3 全支持），不需要 BouncyCastle、不需要 WebCrypto 的 secure context。如果连它
 * 都编不过，那就是版本/metadata 问题，与具体算法无关——这正是探针要区分的。
 *
 * 探针通过后这个文件会被真正的 `AdminBindCrypto` 取代；它不承载任何业务逻辑。
 *
 * API 形状来自官方 Getting Started（`provider.get(SHA256).hasher().hash(bytes)`），
 * 不是猜的。
 */
internal object CryptoProbe {

    /** 返回 SHA-256 摘要（32 字节）。 */
    fun sha256(input: ByteArray): ByteArray =
        CryptographyProvider.Default.get(SHA256).hasher().hash(input)
}
