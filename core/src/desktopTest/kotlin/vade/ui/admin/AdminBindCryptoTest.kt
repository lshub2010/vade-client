package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.XDH
import java.math.BigInteger
import java.security.SecureRandom
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.io.encoding.Base64

/**
 * B7 · [AdminBindCrypto] 的行为验收。
 *
 * 断言分两类，刻意分开写：
 *
 *  1. **黄金向量**（[GOLDEN_*]）。这些字节是在**本仓之外**算出来的 —— Python 的
 *     `hashlib` / `hmac` / `cryptography`（也就是 core 自己用的那套库）——所以它们验证的是
 *     "Kotlin 实现和 core 的字节契约一致"，而不是"我自己和自己一致"。这正是这类代码最容易
 *     骗过测试的地方：往返测试两边都用同一个库，四段全写错也能过。
 *  2. **性质测试**。low-S 归一化拿 [java.math.BigInteger] 当独立裁判（commonMain 里没有
 *     `java.math`，所以生产代码是手写的大端减法；这里用任意精度整数重算一遍，200 组随机值）。
 *
 * 不验证的事情：这套测试跑在 JVM 上，用的是 JDK provider。Android（BC 后端）与 wasmJs
 * （WebCrypto 后端）的**算法可用性**不在这里断言 —— 那需要真机/浏览器，CI 编译只证明符号存在。
 */
class AdminBindCryptoTest {

    // ------------------------------------------------------------ 黄金向量
    // 固定输入：core 的 fp8 是 16 位小写 hex（`identity.py:92` `sha256(pub)[:16]`）。
    private val fp8 = "9f2c4b7e1a3d5c60"

    // 26 字符、取自 core 的 ticket 字母表（`bind.py:95`，没有 I/O/0/1）。
    private val ticket = "ABCD2345EFGH6789JKLM2345PQ"

    // hello 的 challenge，32 字节（`bind.py:138` `secrets.token_bytes(32)`）。
    private val challenge = hex("a1".repeat(16) + "5c".repeat(16))

    // 固定 X25519 密钥：srv_priv 是 core 的 kex 私钥（`60` × 32），srv_pub 由它导出。
    private val serverPrivate = hex("60".repeat(32))
    private val serverPublic = hex("199bea70e109c6967244583589615474eb7042a0e8d2ca6ccd8f56c086621f06")
    private val ephemeralPublic = hex("7a1a4e709bf085ac494aba0469b9b1eda0ab1f78b16aabb79ffeda90623e8522")
    private val nonce = hex("000102030405060708090a0b")
    private val sharedSecret = hex(
            "f4146c6c" +
            "1a930ed6" +
            "e450a1c2" +
            "1457a003" +
            "f4e18234" +
            "3820255f" +
            "62720817" +
            "390a6a17",
    )
    private val envelopeKey = hex(
            "b95ec9a1" +
            "7bbc784d" +
            "ca3b61d2" +
            "4530f4a7" +
            "c980a87e" +
            "046ecbac" +
            "38dc3bed" +
            "19931e82",
    )

    /** `HKDF-SHA256(shared, salt="vade-bind-v1", info="aes-256-gcm", 32)` 的输入明文。 */
    private val envelopePlaintext =
        """{"password":"correct-horse","device_pub":"AA==","alg":"p256","ts":1765000000}"""

    /**
     * Python `AESGCM(envelopeKey).encrypt(nonce, envelopePlaintext, aad)` 的结果，
     * `ct || tag`，**不含 IV**（93 字节 = 77 字节明文 + 16 字节 tag）。
     */
    private val envelopeCiphertext = hex(
        "62a181c362c48406361f8a8aae84c5a6f2ed52a69b88fe95922d523174f60410" +
            "cf09e125944d51addfa76c9c302eacc89d5a48d98ae2b05ef1bbfa068f8f376d" +
            "dc5ae2e01473d1e1860bc0434b08de1cb3995e2cc0378088a9125f8251",
    )

    /**
     * `bind_aad(fp8, ticket, challenge, kex_pub)`，124 字节 = 12 + 16 + 32 + 32 + 32。
     * 手算顺序：「vade-bind-v1」→ fp8 ascii → SHA256(ticket) 原始摘要 → challenge → kex_pub。
     */
    private val bindAad = hex(
        "766164652d62696e642d763139663263346237653161336435633630f63a4c20" +
            "e5708cf3804d581092ebc10b373da08c15dac00aead0dee1ac5e441ea1a1a1a1" +
            "a1a1a1a1a1a1a1a1a1a1a1a15c5c5c5c5c5c5c5c5c5c5c5c5c5c5c5c199bea70" +
            "e109c6967244583589615474eb7042a0e8d2ca6ccd8f56c086621f06",
    )

    /**
     * P-256 的阶 n（`auth.py:692`）与 `floor(n/2)`，用来给 low-S 判定做独立参照。
     *
     * **用十进制写，不用十六进制**：这两个值的十六进制形态和生产常量 `P256_ORDER_HEX`
     * 一模一样，抄过来就是「A == A'」——常量被改错照样绿，而断言消息还在说「必须等于
     * NIST 的 n」。换成十进制表示，两串字面量不可能同时被同一个手误改坏。
     */
    private val nDec =
        "115792089210356248762697446949407573529996955224135760342422259061068512044369"
    private val halfDec =
        "57896044605178124381348723474703786764998477612067880171211129530534256022184"

    /** `floor(n/2)` 的十六进制形态，给「构造边界签名」那些测试用（它们要拼字节）。 */
    private val halfHex = "7fffffff800000007fffffffffffffffde737d56d38bcf4279dce5617e3192a8"

    /**
     * core 风格签名的一份样本：P-256/SHA-256 over [challenge]，raw `r || s`，已 low-S。
     * `DEV_PUB` 是它的公钥（65 字节未压缩点）；`DEV_SIG_HIGH` 是同一个签名的 high-S 孪生
     * （`s' = n - s`），两者在数学上都有效 —— core 只因为 `s > n/2` 才拒绝后者。
     */
    private val devicePublic = hex(
        "04471c3e758c4904285bba7e53118ed0f524adeb0757d25bd2f8e7b0d76dfa71" +
            "4cdd520f7aca8a8b917acc37f51de8f0c9bbe3ad858382e702dc25a12d09f7a858",
    )
    private val deviceSignatureLow = hex(
        "bc290bb7596763c89deba27b6afc32937a4d779dd7ae5f905b280500aa1abd19" +
            "01fb751e60fcd0fbd70354b870ab5c8120f6d5aeab346f88eb181edce72fd2e8",
    )
    private val deviceSignatureHigh = hex(
        "bc290bb7596763c89deba27b6afc32937a4d779dd7ae5f905b280500aa1abd19" +
            "fe048ae09f032f0528fcab478f54a37e9bf024fefbe32efc08a1abe615335269",
    )

    // ---------------------------------------------------------------- low-S
    @Test
    fun lowSLeavesASignatureAtTheBoundaryAlone() {
        // s == n/2 是 core 判据的边界（`s > n // 2` 才拒绝），必须原样保留。
        val signature = hex("11".repeat(32)) + hex(halfHex)
        assertTrue(AdminBindCrypto.isLowS(signature), "s == n/2 必须算 low-S")
        assertContentEquals(signature, AdminBindCrypto.lowSNormalize(signature))
    }

    @Test
    fun lowSFlippedTheSmallestHighSTwinToTheHalfBoundary() {
        // s = n/2 + 1 是最小的 high-S；n - s 恰好等于 n/2。
        val r = hex("22".repeat(32))
        val high = r + hex(halfHex.replaceRange(halfHex.length - 1, halfHex.length, "9"))
        val normalized = AdminBindCrypto.lowSNormalize(high)

        assertContentEquals(r, normalized.copyOfRange(0, 32), "r 不许被改动")
        assertContentEquals(hex(halfHex), normalized.copyOfRange(32, 64))
        assertTrue(AdminBindCrypto.isLowS(normalized))
        assertEquals(64, normalized.size)
    }

    @Test
    fun lowSMapsTheLargestHighSScalarToOne() {
        // s = n - 1 → n - s = 1：边界的另一半。
        val r = hex("33".repeat(32))
        val high = r + hex("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632550")
        val normalized = AdminBindCrypto.lowSNormalize(high)

        val expectedS = ByteArray(32).also { it[31] = 1 }
        assertContentEquals(expectedS, normalized.copyOfRange(32, 64))
    }

    @Test
    fun lowSIsIdempotent() {
        repeat(64) {
            val signature = randomSignature()
            val once = AdminBindCrypto.lowSNormalize(signature)
            val twice = AdminBindCrypto.lowSNormalize(once)
            assertContentEquals(once, twice, "归一化第二次必须不再改变任何字节")
        }
    }

    @Test
    fun lowSAgreesWithBigIntegerOnRandomScalars() {
        // 独立裁判：任意精度整数。生产代码是手写大端减法（commonMain 没有 java.math），
        // 这里用 BigInteger 重算同一个定义并在 200 组随机值上逐一比对。
        val order = BigInteger(1, AdminBindCrypto.P256_ORDER)
        val half = order.shiftRight(1)
        // 三条都要真承重：期望值是十进制字面量，被测值是生产常量。
        assertEquals(nDec, BigInteger(1, AdminBindCrypto.P256_ORDER).toString(), "P256_ORDER 必须等于 NIST 的 n")
        assertEquals(nDec, order.toString(), "nDec 自检：十进制字面量要能解析回同一个 n")
        assertEquals(
            halfDec,
            BigInteger(1, AdminBindCrypto.P256_HALF_ORDER).toString(),
            "P256_HALF_ORDER 必须等于 floor(n/2)",
        )
        assertEquals(halfDec, half.toString(), "floor(n/2) 的十进制自检")

        repeat(200) {
            val r = ByteArray(32).also(SECURE_RANDOM::nextBytes)
            val s = BigInteger(1, ByteArray(32).also(SECURE_RANDOM::nextBytes))
                .mod(order.subtract(BigInteger.ONE))
                .add(BigInteger.ONE) // 1 .. n-1
            val signature = r + s.toFixed32()

            val normalized = AdminBindCrypto.lowSNormalize(signature)
            val expected = if (s > half) order.subtract(s) else s

            assertContentEquals(r, normalized.copyOfRange(0, 32), "r 必须原样保留")
            assertContentEquals(
                expected.toFixed32(),
                normalized.copyOfRange(32, 64),
                "s=$s 的归一化结果与 BigInteger 不一致",
            )
            assertTrue(
                BigInteger(1, normalized.copyOfRange(32, 64)) <= half,
                "归一化后 s 必须 <= n/2",
            )
        }
    }

    @Test
    fun lowSRejectsMalformedScalars() {
        assertFailsWith<IllegalArgumentException>("长度不是 64 就必须直接拒绝") {
            AdminBindCrypto.lowSNormalize(hex("00".repeat(63)))
        }
        assertFailsWith<IllegalArgumentException> {
            AdminBindCrypto.lowSNormalize(ByteArray(0))
        }
        // s == n 与 s > n 都不是合法标量：减法会绕回，得到一个"看着正常"的假结果。
        assertFailsWith<IllegalArgumentException>("s == n 必须拒绝") {
            AdminBindCrypto.lowSNormalize(hex("11".repeat(32)) + AdminBindCrypto.P256_ORDER)
        }
        assertFailsWith<IllegalArgumentException>("s > n 必须拒绝") {
            AdminBindCrypto.lowSNormalize(hex("11".repeat(32)) + hex("ff".repeat(32)))
        }
    }

    // ------------------------------------------------------------------ AAD
    @Test
    fun bindAadMatchesTheCoreByteSequenceExactly() = runBlocking {
        val actual = AdminBindCrypto.bindAad(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPublic,
        )
        assertContentEquals(bindAad, actual, "AAD 必须逐字节等于 core 的 bind_aad()")
        assertEquals(124, actual.size)
        // 前 12 字节是前缀，第 12..27 是 fp8 的 ascii —— 顺序错了这两段就不在这里。
        assertContentEquals("vade-bind-v1".encodeToByteArray(), actual.copyOfRange(0, 12))
        assertContentEquals(fp8.encodeToByteArray(), actual.copyOfRange(12, 28))
    }

    @Test
    fun bindAadCarriesTheRawTicketDigestNotItsHexForm() = runBlocking {
        val actual = AdminBindCrypto.bindAad(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPublic,
        )
        // SHA256("ABCD2345EFGH6789JKLM2345PQ") = f63a4c20…441e；core 放进去的是 **32 字节原始
        // 摘要**（`bind.py:103` .digest()），不是 64 个 hex 字符。
        val digest = hex("f63a4c20e5708cf3804d581092ebc10b373da08c15dac00aead0dee1ac5e441e")
        assertContentEquals(digest, actual.copyOfRange(28, 60))
        assertContentEquals(challenge, actual.copyOfRange(60, 92))
        assertContentEquals(serverPublic, actual.copyOfRange(92, 124))
    }

    @Test
    fun bindAadChangesWhenAnySegmentChanges() = runBlocking {
        val base = AdminBindCrypto.bindAad(fp8, ticket, challenge, serverPublic)

        val otherFp8 = AdminBindCrypto.bindAad("0000000000000000", ticket, challenge, serverPublic)
        val otherTicket = AdminBindCrypto.bindAad(fp8, "ABCD2345EFGH6789JKLM2345PZ", challenge, serverPublic)
        val otherChallenge = AdminBindCrypto.bindAad(fp8, ticket, hex("a1".repeat(32)), serverPublic)
        val otherKex = AdminBindCrypto.bindAad(fp8, ticket, challenge, hex("11".repeat(32)))

        for ((name, other) in listOf(
            "fp8" to otherFp8,
            "ticket" to otherTicket,
            "challenge" to otherChallenge,
            "kex_pub" to otherKex,
        )) {
            assertFalse(base.contentEquals(other), "$name 变了，AAD 必须跟着变")
        }
    }

    @Test
    fun bindAadRejectsNonAsciiFingerprint() = runBlocking {
        // core 是 fp8.encode("ascii")，非 ASCII 在 core 侧直接抛；这里提前拒绝而不是产生乱码 AAD。
        assertFailsWith<IllegalArgumentException> {
            AdminBindCrypto.bindAad("指纹", ticket, challenge, serverPublic)
        }
        assertFailsWith<IllegalArgumentException> {
            AdminBindCrypto.bindAad("", ticket, challenge, serverPublic)
        }
        assertFailsWith<IllegalArgumentException>("challenge 必须是 32 字节") {
            AdminBindCrypto.bindAad(fp8, ticket, hex("a1".repeat(16)), serverPublic)
        }

        Unit
    }

    // ------------------------------------------------------------------ HKDF
    @Test
    fun envelopeKeyMatchesTheIndependentHkdfVector() = runBlocking {
        val key = AdminBindCrypto.envelopeKey(sharedSecret)
        assertContentEquals(envelopeKey, key)
        assertEquals(32, key.size, "AES-256 的密钥长度必须是 32 字节")
    }

    @Test
    fun envelopeKeyRejectsAChunkThatIsNotAnX25519Secret() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            AdminBindCrypto.envelopeKey(ByteArray(16))
        }

        Unit
    }

    // -------------------------------------------------- 跨实现：解 Python 封的信封
    @Test
    fun openEnvelopeDecryptsAnEnvelopeSealedByTheCorePrimitives() = runBlocking {
        // 这份 ciphertext 是 Python cryptography 生成的：同一份 shared secret、同一段 AAD、
        // 同一个 nonce。能解开就意味着 X25519 方向、HKDF salt/info、AAD 五段顺序、GCM 的
        // `ct || tag` 形状**同时**对齐了 —— 任何一段错都只会得到 tag 校验失败。
        val plaintext = AdminBindCrypto.openEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPublic,
            recipientPrivateRaw = serverPrivate,
            ephPub = ephemeralPublic,
            nonce = nonce,
            ciphertext = envelopeCiphertext,
        )
        assertEquals(envelopePlaintext, plaintext.decodeToString())
    }

    @Test
    fun sealedCiphertextIsTaggedCiphertextWithoutTheNonce() = runBlocking {
        val (serverPub, _) = newX25519KeyPair()
        val plaintext = "vade-bind-v1".encodeToByteArray()
        val envelope = AdminBindCrypto.sealEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPub,
            plaintext = plaintext,
            nonce = nonce,
        )
        // 用 `cipher().encrypt(...)`（隐式 IV）会是 12 + 明文 + 16；core 只接受 明文 + 16。
        assertEquals(
            plaintext.size + AdminBindCrypto.GCM_TAG_LEN,
            envelope.ciphertext.size,
            "ciphertext 必须是 ct||tag，不能把 IV 前置进去",
        )
        assertContentEquals(nonce, envelope.nonce, "nonce 必须原样交回给调用方")
        assertEquals(32, envelope.ephPub.size, "eph_pub 是 32 字节 raw X25519 公钥")
        assertFalse(
            envelope.ciphertext.copyOf(nonce.size).contentEquals(nonce),
            "ciphertext 的前 12 字节不应等于 nonce（那就是隐式 IV 的布局）",
        )
    }

    @Test
    fun sealThenOpenRoundTripsWithFreshKeys() = runBlocking {
        val (serverPub, serverPriv) = newX25519KeyPair()
        val plaintext = """{"label":"Pixel 9","hardware_backed":true}""".encodeToByteArray()

        val envelope = AdminBindCrypto.sealEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPub,
            plaintext = plaintext,
            nonce = nonce,
        )
        val opened = AdminBindCrypto.openEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPub,
            recipientPrivateRaw = serverPriv,
            ephPub = envelope.ephPub,
            nonce = envelope.nonce,
            ciphertext = envelope.ciphertext,
        )
        assertContentEquals(plaintext, opened)
    }

    @Test
    fun eachSealUsesAFreshEphemeralKey() = runBlocking {
        val (serverPub, _) = newX25519KeyPair()
        val first = AdminBindCrypto.sealEnvelope(fp8, ticket, challenge, serverPub, "a".encodeToByteArray())
        val second = AdminBindCrypto.sealEnvelope(fp8, ticket, challenge, serverPub, "a".encodeToByteArray())
        assertFalse(first.ephPub.contentEquals(second.ephPub), "每次封包都必须换临时密钥")
        assertFalse(first.ciphertext.contentEquals(second.ciphertext))
    }

    @Test
    fun openEnvelopeRefusesEveryTamperedField() = runBlocking {
        val (serverPub, serverPriv) = newX25519KeyPair()
        val envelope = AdminBindCrypto.sealEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPub,
            plaintext = "ok".encodeToByteArray(),
            nonce = nonce,
        )

        suspend fun tryOpen(
            fp8Value: String = fp8,
            challengeValue: ByteArray = challenge,
            kexPubValue: ByteArray = serverPub,
            privateValue: ByteArray = serverPriv,
            ephValue: ByteArray = envelope.ephPub,
            nonceValue: ByteArray = envelope.nonce,
            ciphertextValue: ByteArray = envelope.ciphertext,
        ): Boolean = runCatching {
            AdminBindCrypto.openEnvelope(
                fp8 = fp8Value,
                ticket = ticket,
                challenge = challengeValue,
                kexPub = kexPubValue,
                recipientPrivateRaw = privateValue,
                ephPub = ephValue,
                nonce = nonceValue,
                ciphertext = ciphertextValue,
            )
        }.isSuccess

        val flipped = envelope.ciphertext.copyOf()
        flipped[0] = (flipped[0].toInt() xor 0x01).toByte()

        assertTrue(tryOpen(), "原样的信封必须能解开（否则下面的用例没有意义）")
        assertFalse(tryOpen(ciphertextValue = flipped), "改动 ciphertext 必须认证失败")
        assertFalse(tryOpen(fp8Value = "0000000000000000"), "fp8 变了 → AAD 变了 → 必须失败")
        assertFalse(tryOpen(challengeValue = hex("a1".repeat(32))), "challenge 变了 → AAD 变了 → 必须失败")
        assertFalse(tryOpen(nonceValue = hex("0f".repeat(12))), "nonce 变了 → 必须失败")
        assertFalse(
            tryOpen(privateValue = hex("42".repeat(32))),
            "换一把 X25519 私钥 → 密钥不同 → 必须失败",
        )
        assertFalse(tryOpen(ephValue = hex("43".repeat(32))), "换 eph_pub → 密钥不同 → 必须失败")
        assertFalse(tryOpen(kexPubValue = hex("44".repeat(32))), "换 kex_pub → AAD 变了 → 必须失败")
    }

    @Test
    fun openEnvelopeValidatesTheEnvelopeLengthsBeforeTouchingTheProvider() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            AdminBindCrypto.openEnvelope(
                fp8 = fp8, ticket = ticket, challenge = challenge, kexPub = hex("11".repeat(31)),
                recipientPrivateRaw = hex("22".repeat(32)), ephPub = hex("33".repeat(32)),
                nonce = nonce, ciphertext = hex("44".repeat(16)),
            )
        }
        assertFailsWith<IllegalArgumentException>("nonce 不是 12 字节") {
            AdminBindCrypto.openEnvelope(
                fp8 = fp8, ticket = ticket, challenge = challenge, kexPub = hex("11".repeat(32)),
                recipientPrivateRaw = hex("22".repeat(32)), ephPub = hex("33".repeat(32)),
                nonce = hex("00".repeat(11)), ciphertext = hex("44".repeat(16)),
            )
        }
        assertFailsWith<IllegalArgumentException>("ciphertext 比 tag 还短") {
            AdminBindCrypto.openEnvelope(
                fp8 = fp8, ticket = ticket, challenge = challenge, kexPub = hex("11".repeat(32)),
                recipientPrivateRaw = hex("22".repeat(32)), ephPub = hex("33".repeat(32)),
                nonce = nonce, ciphertext = hex("44".repeat(15)),
            )
        }

        Unit
    }

    // ------------------------------------------------------------ 设备密钥
    @Test
    fun generateDeviceKeyPairExportsA65ByteUncompressedPoint() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()

        assertEquals(65, keyPair.publicKeyRaw.size, "core 只接受 65 字节未压缩点（bind.py:357）")
        assertEquals(0x04.toByte(), keyPair.publicKeyRaw[0], "首字节必须是 0x04")
        assertEquals(32, keyPair.privateKeyRaw.size, "私钥标量是 32 字节 raw")
        assertFalse(
            keyPair.toString().contains(keyPair.privateKeyRaw.hex()),
            "toString 不许泄漏私钥",
        )
    }

    @Test
    fun generateDeviceKeyPairReturnsDistinctKeysEveryTime() = runBlocking {
        val first = AdminBindCrypto.generateDeviceKeyPair()
        val second = AdminBindCrypto.generateDeviceKeyPair()
        assertNotEquals(first, second)
        assertFalse(first.publicKeyRaw.contentEquals(second.publicKeyRaw))
    }

    /**
     * `devicePublicKey` 在 JDK 后端上**明确不支持**（库抛 IllegalStateException）。
     *
     * 这条测试钉的是「它不会悄悄返回错的值」：桌面 CI 上必须抛，而不是给出一个
     * 看起来正常的 65 字节。Android（带 BC）上能真算出来，那条路由真机验。
     *
     * 为什么不写成「断言能算出正确公钥」：JDK 上根本做不到，写了就是必红。
     * 也不删这个测试：删了等于「这个已知限制没有任何测试守着」。
     */
    @Test
    fun devicePublicKeyFailsLoudlyOnTheJdkBackend() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()

        val error = assertFailsWith<IllegalStateException> {
            AdminBindCrypto.devicePublicKey(keyPair.privateKeyRaw)
        }

        // 必须是库的「不支持」错误，不是别的（比如空指针）——后者说明我们调用方式错了。
        assertTrue(
            error.message?.contains("not supported") == true,
            "期望库的 not-supported 错误，实际：${error.message}",
        )

        Unit
    }

    // ------------------------------------------------------------------ 签名
    @Test
    fun signChallengeProducesAVerifiableLowSSignature() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()
        val signature = AdminBindCrypto.signChallenge(keyPair.privateKeyRaw, challenge)

        assertEquals(64, signature.size, "raw 签名是 r||s，64 字节（auth.py:686-689）")
        assertTrue(AdminBindCrypto.isLowS(signature), "签名必须 low-S，否则 core 直接 401")
        assertTrue(
            AdminBindCrypto.verifyChallenge(keyPair.publicKeyRaw, challenge, signature),
            "自己的签名必须能用自己的公钥验过",
        )
    }

    @Test
    fun everySignatureIsLowS() = runBlocking {
        // 不归一化的话，这里平均一半会红 —— 这是本测试存在的全部理由。
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()
        repeat(24) { index ->
            val message = ByteArray(32) { (index + it).toByte() }
            val signature = AdminBindCrypto.signChallenge(keyPair.privateKeyRaw, message)
            assertTrue(
                AdminBindCrypto.isLowS(signature),
                "第 $index 个签名的 s 超过了 n/2：low-S 归一化没有生效",
            )
            assertTrue(AdminBindCrypto.verifyChallenge(keyPair.publicKeyRaw, message, signature))
        }
    }

    @Test
    fun verifyChallengeRejectsAWrongMessageOrAScrumbledSignature() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()
        val signature = AdminBindCrypto.signChallenge(keyPair.privateKeyRaw, challenge)

        assertFalse(
            AdminBindCrypto.verifyChallenge(keyPair.publicKeyRaw, hex("a1".repeat(32)), signature),
            "换了 challenge 必须验不过",
        )
        val crumbled = signature.copyOf()
        crumbled[0] = (crumbled[0].toInt() xor 0x01).toByte() // 只动 r：翻 s 可能正好翻成孪生
        assertFalse(
            AdminBindCrypto.verifyChallenge(keyPair.publicKeyRaw, challenge, crumbled),
            "改了 r 必须验不过",
        )
        assertFalse(
            AdminBindCrypto.verifyChallenge(keyPair.publicKeyRaw, challenge, signature.copyOf(63)),
            "长度不是 64 的签名一律 false，不能抛",
        )
    }

    @Test
    fun verifyChallengeAcceptsThePythonSignedVectorAndItsHighTwin() = runBlocking {
        // 这两个签名是 Python（core 用的同一套库）产出的：
        //  - low 版是 core 会接受的那份；
        //  - high 版是它的 `n - s` 孪生，**数学上同样有效**。
        // 因此即使这里都返回 true，core 仍然只会放行第一个 —— 差别只在 low-S 策略。
        assertTrue(AdminBindCrypto.verifyChallenge(devicePublic, challenge, deviceSignatureLow))
        assertTrue(AdminBindCrypto.verifyChallenge(devicePublic, challenge, deviceSignatureHigh))

        assertTrue(AdminBindCrypto.isLowS(deviceSignatureLow))
        assertFalse(AdminBindCrypto.isLowS(deviceSignatureHigh), "孪生签名必须被 isLowS 判为 high")
        assertContentEquals(
            deviceSignatureLow,
            AdminBindCrypto.lowSNormalize(deviceSignatureHigh),
            "归一化孪生签名必须回到原签名：r 不变，s 换成 n - s",
        )
    }

    @Test
    fun verifyChallengeRejectsACompressedOrTruncatedPublicKey() = runBlocking {
        assertFailsWith<IllegalArgumentException>("65 字节被截断成 64 字节后必须先被长度检查挡住") {
            AdminBindCrypto.verifyChallenge(devicePublic.copyOf(64), challenge, deviceSignatureLow)
        }
        val wrongTag = devicePublic.copyOf()
        wrongTag[0] = 0x03.toByte()
        assertFailsWith<IllegalArgumentException> {
            AdminBindCrypto.verifyChallenge(wrongTag, challenge, deviceSignatureLow)
        }

        Unit
    }

    @Test
    fun signChallengeValidatesItsInputs() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()
        assertFailsWith<IllegalArgumentException>("私钥不是 32 字节") {
            AdminBindCrypto.signChallenge(keyPair.privateKeyRaw.copyOf(31), challenge)
        }
        assertFailsWith<IllegalArgumentException>("challenge 不是 32 字节") {
            AdminBindCrypto.signChallenge(keyPair.privateKeyRaw, hex("a1".repeat(31)))
        }

        Unit
    }

    // ----------------------------------------------------------------- 工具
    private fun randomSignature(): ByteArray {
        val order = BigInteger(1, AdminBindCrypto.P256_ORDER)
        val r = ByteArray(32).also(SECURE_RANDOM::nextBytes)
        val s = BigInteger(1, ByteArray(32).also(SECURE_RANDOM::nextBytes))
            .mod(order.subtract(BigInteger.ONE))
            .add(BigInteger.ONE)
        return r + s.toFixed32()
    }

    /** 造一对 X25519 密钥，扮演 core 那一侧（`bind.begin_hello`，`bind.py:126-134`）。 */
    private suspend fun newX25519KeyPair(): Pair<ByteArray, ByteArray> {
        val xdh = CryptographyProvider.Default.get(XDH)
        val keyPair = xdh.keyPairGenerator(XDH.Curve.X25519).generateKey()
        val publicKey = keyPair.publicKey.encodeToByteArray(XDH.PublicKey.Format.RAW)
        val privateKey = keyPair.privateKey.encodeToByteArray(XDH.PrivateKey.Format.RAW)
        return publicKey to privateKey
    }
    // ------------------------------------------------- 编码契约（审查 P1-6）
    // core 的 _b64 是 base64.b64decode(validate=True)：只认标准字母表。
    // 这组测试钉住「我们发出去的每个字段 core 都能解」。

    @Test
    fun encodeFieldUsesTheStandardAlphabetNotUrlSafe() {
        // 0xFB 0xFF 0xBF -> 标准字母表产出 "+/+/"，URL-safe 会产出 "-_-_"
        val raw = byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xBF.toByte())
        val encoded = AdminBindCrypto.encodeField(raw)

        assertEquals("+/+/", encoded, "必须是标准 base64（+ /），不是 URL-safe（- _）")
        assertFalse(encoded.contains('-'), "不能出现 URL-safe 的 '-'")
        assertFalse(encoded.contains('_'), "不能出现 URL-safe 的 '_'")
    }

    @Test
    fun encodeFieldRoundTripsEveryByteValue() {
        val raw = ByteArray(256) { it.toByte() }
        val encoded = AdminBindCrypto.encodeField(raw)
        assertContentEquals(raw, Base64.Default.decode(encoded), "标准 base64 必须能无损往返")
    }

    @Test
    fun bindPayloadFieldsAreAllStandardBase64AndTicketIsVerbatim() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()
        val payload = AdminBindCrypto.buildBindPayload(
            fp8 = fp8,
            ticket = ticket,
            password = "correct horse battery staple",
            deviceKeyPair = keyPair,
            challenge = challenge,
            kexPub = serverPublic,
            ts = 1_760_000_000L,
            nonce = hex("0f".repeat(12)),
        )

        // ticket 原样，不进 base64（core 是 body.get("ticket") 直接比字母表）
        assertEquals(ticket, payload.ticket)
        // 三个二进制字段必须是标准 base64，且长度符合各自原长
        assertEquals(32, Base64.Default.decode(payload.ephPub).size, "eph_pub 必须解出 32B")
        assertEquals(12, Base64.Default.decode(payload.nonce).size, "nonce 必须解出 12B")
        assertTrue(Base64.Default.decode(payload.ct).size > 16, "ct 必须包含密文 + 16B tag")
        for ((name, value) in payload.toJsonObject()) {
            if (name == "ticket") continue
            assertFalse(value.contains('-'), "$name 不能含 URL-safe '-'")
            assertFalse(value.contains('_'), "$name 不能含 URL-safe '_'")
        }

        Unit
    }

    @Test
    fun bindPayloadSealsAJsonThatDecryptsBackToTheCoreFieldNames() = runBlocking {
        val keyPair = AdminBindCrypto.generateDeviceKeyPair()
        val nonce = hex("2a".repeat(12))
        val payload = AdminBindCrypto.buildBindPayload(
            fp8 = fp8,
            ticket = ticket,
            password = "hunter2",
            deviceKeyPair = keyPair,
            challenge = challenge,
            kexPub = serverPublic,
            ts = 1_760_000_000L,
            nonce = nonce,
        )

        // 用服务端视角解开（openEnvelope 的镜像），确认内层 JSON 的键名与 core 读取点一致
        val plaintext = AdminBindCrypto.openEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverPublic,
            recipientPrivateRaw = serverPrivate,
            ephPub = Base64.Default.decode(payload.ephPub),
            nonce = Base64.Default.decode(payload.nonce),
            ciphertext = Base64.Default.decode(payload.ct),
        ).decodeToString()

        for (key in listOf("password", "device_pub", "alg", "sig", "ts", "label", "hardware_backed")) {
            assertTrue(plaintext.contains("\"$key\":"), "内层 JSON 必须有 core 读的 $key 字段，实际：$plaintext")
        }
        assertTrue(plaintext.contains("\"alg\":\"p256\""), "alg 必须是 p256")
        // device_pub 在密文里，且是 65B 点的标准 base64
        assertTrue(
            plaintext.contains(AdminBindCrypto.encodeField(keyPair.publicKeyRaw)),
            "device_pub 必须是设备公钥的标准 base64",
        )

        Unit
    }

    @Test
    fun jsonStringEscapesWhatJsonRequires() {
        // 通过 buildBindPayload 间接验证转义：密码里塞引号、反斜杠、换行、控制字符
        runBlocking {
            val keyPair = AdminBindCrypto.generateDeviceKeyPair()
            val nasty = "a\"b\\c\nd\te\u0001f"
            val payload = AdminBindCrypto.buildBindPayload(
                fp8 = fp8,
                ticket = ticket,
                password = nasty,
                deviceKeyPair = keyPair,
                challenge = challenge,
                kexPub = serverPublic,
                ts = 1_760_000_000L,
                nonce = hex("3b".repeat(12)),
            )
            val plaintext = AdminBindCrypto.openEnvelope(
                fp8 = fp8,
                ticket = ticket,
                challenge = challenge,
                kexPub = serverPublic,
                recipientPrivateRaw = serverPrivate,
                ephPub = Base64.Default.decode(payload.ephPub),
                nonce = Base64.Default.decode(payload.nonce),
                ciphertext = Base64.Default.decode(payload.ct),
            ).decodeToString()

            // 解出来必须能被 Python 的 json.loads 吃下 —— 这里用最简单的结构性检查：
            // 引号必须成对且转义正确，控制字符必须以 \u00XX 出现。
            val rawControl = 0x01.toChar()
            assertFalse(
                plaintext.contains(rawControl),
                "0x01 必须转义，不能以原始控制字符出现在 JSON 里",
            )
            assertTrue(
                plaintext.contains("\\u0001"),
                "0x01 必须以 \\u0001 形式出现，实际：$plaintext",
            )

            Unit
        }
    }


}

// 文件私有的小工具：测试要自己读/写 hex（生产侧那两个是 private，不该为了测试开放）。
private val SECURE_RANDOM = SecureRandom()

private fun hex(text: String): ByteArray {
    require(text.length % 2 == 0) { "hex string must have an even length" }
    return ByteArray(text.length / 2) { index ->
        text.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

private fun ByteArray.hex(): String =
    joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** 32 字节大端、左补零；`toByteArray()` 会带符号位字节，所以不能直接用。 */
private fun BigInteger.toFixed32(): ByteArray {
    val raw = toByteArray()
    val magnitude = if (raw.size > 32 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    require(magnitude.size <= 32) { "value does not fit in 32 bytes" }
    return ByteArray(32 - magnitude.size) + magnitude
}
