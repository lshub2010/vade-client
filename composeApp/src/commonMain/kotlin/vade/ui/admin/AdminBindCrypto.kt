/*
 * B7 · `/admin/bind` 的客户端加密层：设备密钥 + 封包 + 签名。
 *
 * 这里**不含** HTTP、不含扫码、不含存储 —— 只把 core 的字节契约搬到客户端，一个字节都不许漂。
 * 每个常量与顺序都对着 `core/vade/admin/bind.py` 的行号写，改动前先回去读那段代码。
 *
 * ## 协议（逐行对应 core）
 *
 * ```
 * 1. 客户端生成临时 X25519 密钥对                       （客户端侧，core 只收 eph_pub）
 * 2. shared = X25519(eph_priv, kex_pub)                 （bind.py:320-322，方向相反、交换律相同）
 * 3. key    = HKDF-SHA256(shared, salt="vade-bind-v1",
 *                         info="aes-256-gcm") → 32B      （bind.py:109-113）
 * 4. aad    = "vade-bind-v1" || fp8.ascii()
 *             || SHA256(ticket utf-8) || challenge || kex_pub
 *                                                       （bind.py:98-106）
 * 5. ct     = AES-256-GCM(key, nonce 12B, plaintext, aad)
 *             → ciphertext || tag；nonce 单独传          （bind.py:70,181,330）
 * 6. sig    = P-256 ECDSA/SHA-256(challenge) → r||s 64B，
 *             low-S 归一化                            （auth.py:676-700）
 * ```
 *
 * ## 方向：客户端**封**，不是解
 *
 * `bind.complete()` 收的是 `{ticket, eph_pub, nonce, ct}`，临时私钥在**客户端**手里，
 * core 用 `X25519(kex_priv, eph_pub)` 算出同一把密钥（bind.py:315-334）。所以本模块的主路径是
 * [sealEnvelope]；[openEnvelope] 是它的镜像（`kex_pub` 换成自己的公钥、临时公钥换成对端的），
 * 存在的理由是**可被测试往返**，以及 core 将来若改成双向封包时不用重写一遍。
 *
 * ## 两个必须显式处理的坑
 *
 * 1. **AES-GCM 的 IV 不能进输出**。库的 `cipher().encrypt(...)` 会返回 `IV || ct || tag`
 *    （`IvAuthenticatedCipher` 的 KDoc 写得很清楚），而 core 要 `ct || tag` 且 nonce 单独一个
 *    字段。因此这里只用 `encryptWithIv` / `decryptWithIv`，并因此需要 opt-in
 *    [DelicateCryptographyApi]：nonce 由本模块自己生成，不能交给库隐式管理。
 * 2. **签名必须是 low-S**。core 在验签前显式拒绝 `s > n/2` 的孪生签名
 *    （auth.py:692-695，理由是 challenge 的一次性）。JCA 的 ECDSA 不做归一化（库里
 *    `DssRawSignatureGenerator` 只做 DER→r||s），所以约一半的签名会被 core 判成 401 ——
 *    必须在签名返回后自己归一化，见 [lowSNormalize]。
 *
 * ## 为什么 digest 传 SHA256 而不是 null
 *
 * core 用 `ec.ECDSA(hashes.SHA256())` 验的是**原始 challenge 字节**（auth.py:696），也就是
 * "先 SHA-256 再验"。库的 `signatureGenerator(digest = SHA256, ...)` 语义完全相同；
 * 传 `digest = null` 才是"把输入当成已经 hash 过的摘要"，那会和 core 对不上。
 *
 * ## 平台
 *
 * commonMain 只声明 `cryptography-core` + `cryptography-provider-optimal`；Android 额外加
 * `cryptography-provider-jdk-bc`，因为 XDH 是 API 33+ 才有的 JCA 算法，而本项目 minSdk=24。
 * 所有操作都是 `suspend`：WebCrypto 后端把整条链路传染成异步。
 */
@file:OptIn(DelicateCryptographyApi::class)

package vade.ui.admin

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.algorithms.HKDF
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.XDH
import dev.whyoleg.cryptography.operations.IvAuthenticatedCipher
import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlin.io.encoding.Base64

/**
 * B7 · 设备绑定的密码学原语（P-256 设备密钥、X25519/HKDF/AES-GCM 封包）。
 *
 * 全部是 `suspend`：provider 的公开 API 在 WebCrypto 后端上是异步的，为了让同一份代码能在
 * wasmJs 上编译，这里不提供阻塞重载（`*Blocking` 版本是平台相关的，不能进 commonMain）。
 *
 * 这个对象**不缓存任何密钥**：临时 X25519 私钥用完即丢，设备私钥从调用方传进来、原样还回去。
 */
object AdminBindCrypto {

    // ------------------------------------------------------------------ 常量
    //: AAD 前缀 / KDF 的 salt（`bind.py:67-68`）。同一个字面量，两处用途，别合并成一个变量 ——
    //: core 就是两个独立的常量，将来任何一个改动都不该悄悄带动另一个。
    const val BIND_PREFIX: String = "vade-bind-v1"

    //: HKDF salt（`bind.py:68`）。
    const val KDF_SALT: String = "vade-bind-v1"

    //: HKDF info（`bind.py:69`）—— 固定成 AES-256-GCM，不是自由参数。
    const val KDF_INFO: String = "aes-256-gcm"

    //: GCM nonce 长度，core 按 12 字节校验（`bind.py:70`，`_raw_field(body, "nonce", NONCE_LEN)`）。
    const val NONCE_LEN: Int = 12

    //: GCM tag 长度：core 用 `len(ciphertext) < 16` 做**第一个**拒绝条件（`bind.py:181`）。
    const val GCM_TAG_LEN: Int = 16

    //: X25519 公钥/私钥都是 32 字节 raw（`bind.py:132-134` 用 `PublicFormat.Raw` 导出）。
    const val X25519_KEY_LEN: Int = 32

    //: P-256 一个坐标的字节数（r、s、私钥标量同宽）。
    const val P256_COORD_LEN: Int = 32

    //: AES-256 密钥长度（`bind.py:112` 的 `length=32`）。
    const val AES_KEY_LEN: Int = 32

    //: 设备公钥必须是**未压缩点** `0x04 || X || Y`，core 逐字节检查（`bind.py:355-357`）。
    const val P256_PUB_KEY_LEN: Int = 65

    //: ECDSA 签名，RAW = IEEE P1363 `r || s`（`auth.py:686-689` 只在 `len == 64` 时按 raw 解析）。
    const val P256_SIG_LEN: Int = 64

    //: hello 的 challenge 是 32 字节随机（`bind.py:138`）。
    const val CHALLENGE_LEN: Int = 32

    //: ticket 长度，26 个大写/数字字符（`bind.py:71,176`）。
    const val TICKET_LEN: Int = 26

    //: 未压缩点的首字节（SEC 1 §2.3.3；core 只认 `raw[:1] == b"\x04"`）。
    const val UNCOMPRESSED_POINT_TAG: Byte = 0x04

    /**
     * 签名算法名，进内层 JSON 的 `alg` 字段。
     *
     * core 的 `_device_key()`（`bind.py:347-355`）接受 `p256` / `es256` / `ecdsa-p256`，
     * 统一归一化成 `p256`。我们发 `p256` —— 最短、且是 core 自己的规范名。
     *
     * **不要发 `ed25519`**：见主仓 `docs/design/client-device-crypto-survey.md` §10，
     * Android 上没有可用的 Ed25519 密钥生成。
     */
    const val BIND_ALG: String = "p256"

    //: P-256 的阶 n（`auth.py:692` 的 `_P256_N`）。十六进制只是为了和 core 对照方便。
    const val P256_ORDER_HEX: String =
        "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"

    /**
     * P-256 的阶 n，32 字节大端。
     *
     * **`internal` 不是 `private`**：测试要拿它做独立裁判（`BigInteger` 比对），但生产
     * 调用方不该碰得到。原因是 `ByteArray` 可变 —— 一句 `P256_ORDER[0] = 0` 就能让
     * 全进程的 low-S 判定失效，而这类改动没有任何编译期提示。`isLowS` / `lowSNormalize`
     * 已经提供了调用方需要的全部能力。
     */
    internal val P256_ORDER: ByteArray = hexToBytes(P256_ORDER_HEX)

    /**
     * `floor(n / 2)`，32 字节大端 —— core 用 `s > _P256_N // 2` 判定 malleable twin
     * （`auth.py:692`）。从 [P256_ORDER] 右移一位得到，不写第二份字面量。
     *
     * 可见性理由同 [P256_ORDER]。
     */
    internal val P256_HALF_ORDER: ByteArray = halfOf(P256_ORDER)

    // ------------------------------------------------------------- 结果类型
    /**
     * 一台设备的两半密钥（**都是 raw**，base64 由调用方在发请求时做）。
     *
     * [publicKeyRaw] 是 65 字节未压缩点，直接 base64 就是 core 的 `device_pub`；
     * [privateKeyRaw] 是 32 字节私钥标量，只能进平台安全存储，**永远不进 [toString]**。
     */
    data class DeviceKeyPair(
        val publicKeyRaw: ByteArray,
        val privateKeyRaw: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is DeviceKeyPair &&
                publicKeyRaw.contentEquals(other.publicKeyRaw) &&
                privateKeyRaw.contentEquals(other.privateKeyRaw)

        override fun hashCode(): Int = 31 * publicKeyRaw.contentHashCode() + privateKeyRaw.contentHashCode()

        /** 只报形状，不报私钥内容（和 `AdminClient` 的 token 脱敏同一个纪律）。 */
        override fun toString(): String =
            "DeviceKeyPair(publicKeyRaw=${publicKeyRaw.size}B, privateKeyRaw=<redacted>)"
    }

    /**
     * 一个封好的信封，字段名对齐 `bind.complete()` 读的 body（`bind.py:178-180`）：
     * `eph_pub` / `nonce` / `ct`。三个字段都必须 base64 后放进 POST body，**顺序无关**。
     *
     * ## 编码契约（审查 P1-6：这段以前没人管，踩中就是静默 401）
     *
     * core 的 `_b64()`（`bind.py:419`）是 `base64.b64decode(value, validate=True)` ——
     * **标准 base64 字母表**（`+` `/` `=`）。用 URL-safe 变体（`-` `_`）会被直接判
     * `BIND_UNAUTHORIZED`，而且错误信息里不会告诉你是编码问题。
     *
     * 所以**不要**自己调 `Base64.UrlSafe`；用 [buildBindPayload] / [encodeField]，
     * 那里把字母表和 `alg` 一起钉死了。
     */
    data class BindEnvelope(
        val ephPub: ByteArray,
        val nonce: ByteArray,
        val ciphertext: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is BindEnvelope &&
                ephPub.contentEquals(other.ephPub) &&
                nonce.contentEquals(other.nonce) &&
                ciphertext.contentEquals(other.ciphertext)

        override fun hashCode(): Int =
            31 * (31 * ephPub.contentHashCode() + nonce.contentHashCode()) + ciphertext.contentHashCode()

        override fun toString(): String =
            "BindEnvelope(ephPub=${ephPub.size}B, nonce=${nonce.size}B, ciphertext=${ciphertext.size}B)"
    }

    /**
     * `POST /admin/bind/complete` 的 body，**每个字段都已经是 core 能直接读的形态**。
     *
     * 四个字段名对齐 `bind.py:176-180` 的读取点。除 `ticket` 外全部是**标准 base64**
     * （见 [encodeField]）。
     *
     * 为什么单独一个类型而不是 `Map<String, String>`：字段名和编码一旦写错就是静默 401，
     * 用类型把「哪些字段、什么编码」固定在编译期，比在调用点拼 map 安全。
     */
    data class BindPayload(
        val ticket: String,
        val ephPub: String,
        val nonce: String,
        val ct: String,
    ) {
        /** 直接可序列化成 JSON body 的形态（顺序不影响 core）。 */
        fun toJsonObject(): Map<String, String> = mapOf(
            "ticket" to ticket,
            "eph_pub" to ephPub,
            "nonce" to nonce,
            "ct" to ct,
        )
    }

    /** 平台默认 provider（桌面/Android = JDK 后端，浏览器 = WebCrypto），首次调用才解析。 */
    private val provider: CryptographyProvider by lazy { CryptographyProvider.Default }

    // ------------------------------------------------------- 设备密钥 (P-256)
    /**
     * 生成一台设备的 P-256 密钥对。
     *
     * 公钥固定导出成**未压缩点**（65B，`0x04` 开头），因为 core 只接受这一种编码
     * （`bind.py:357`）；私钥导出成 32 字节标量（`EC.PrivateKey.Format.RAW`）。
     * 这里不做任何压缩/ASN.1 的"方便"转换 —— 任何一次都意味着 core 侧 400。
     */
    suspend fun generateDeviceKeyPair(): DeviceKeyPair {
        val ecdsa = provider.get(ECDSA)
        val keyPair = ecdsa.keyPairGenerator(EC.Curve.P256).generateKey()
        val publicKeyRaw = keyPair.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        val privateKeyRaw = keyPair.privateKey.encodeToByteArray(EC.PrivateKey.Format.RAW)
        require(publicKeyRaw.size == P256_PUB_KEY_LEN) {
            "P-256 public key must be a 65-byte uncompressed point, got ${publicKeyRaw.size}B"
        }
        require(publicKeyRaw[0] == UNCOMPRESSED_POINT_TAG) {
            "P-256 public key must start with 0x04, got 0x${(publicKeyRaw[0].toInt() and 0xFF).toString(16)}"
        }
        require(privateKeyRaw.size == P256_COORD_LEN) {
            "P-256 private scalar must be 32 raw bytes, got ${privateKeyRaw.size}B"
        }
        return DeviceKeyPair(publicKeyRaw, privateKeyRaw)
    }

    /**
     * 从 32 字节私钥标量重新导出 65 字节公钥。
     *
     * ## 当前行为（CI 实测）
     *
     * 桌面 / Wasm 上调用会抛 `IllegalStateException: Getting public key from private key
     * for EC is not supported in JDK without BouncyCastle APIs`。**Android 可用**（带了 BC）。
     *
     * ## 这不是库的硬限制，是我们的取舍（审查 P1-1 纠正过一次）
     *
     * 库**自带** `G·d` 的实现：`cryptography-provider-jdk` 的
     * `internal/BouncyCastleBridge.deriveEcPublicKey()` 字节码就是
     * `ECNamedCurveTable.getParameterSpec(curve).getG().multiply(privateKey.s).normalize()`，
     * 而它的开关只有一条：`isAvailable = Class.forName("org.bouncycastle.jce.ECNamedCurveTable")`
     * 能不能加载。换句话说 —— **桌面只要 classpath 上有 bcprov，这个方法立刻就能用**，
     * 不需要我们自己写点乘。
     *
     * 我们**没有**给桌面加 bcprov，因为那会让桌面安装包多 8.2MB，而当前零生产调用点
     * 撑不起这个代价。所以现状是「桌面缺一个依赖」，不是「库做不到」。
     *
     * 顺带纠正一个容易传开的误解：给桌面加 bcprov **不会**触发 `provider-jdk` 的
     * `size > 1` 检查 —— 实测 `cryptography-provider-jdk-jvm-0.6.0.jar` 的
     * `META-INF/services/` 下只有 `CryptographyProviderContainer`，没有
     * `DefaultJdkSecurityProvider`。那个检查针对的是同时存在两个 *SecurityProvider*
     * 实现（例如 JDK 自带 + BC provider 包），不是 bcprov 这个纯算法库。
     *
     * ## 为什么还留着
     *
     * 唯一需要它的场景是「用户重装 App、本地只剩私钥标量，需要重新算出 device_pub」。
     * 那个场景依赖设备密钥的持久化，而持久化还没做（属于后续批次）。所以现在**没有任何
     * 生产调用点**。保留它是为了那条路走通时不必重新设计，也让「桌面暂不支持」这个
     * 已知状态有代码位置可挂。
     *
     * ## 要让它三端都能用，只需
     *
     * `desktopMain` 加 `implementation("org.bouncycastle:bcprov-jdk18on:1.83")`，然后把
     * `AdminBindCryptoTest.devicePublicKeyFailsLoudlyOnTheJdkBackend` 换成
     * 「重算出的 65 字节 == `generateDeviceKeyPair` 的公钥」。Wasm 侧另说（WebCrypto 的
     * EC 私钥自带 x/y，但库有没有暴露那条路还没验）。
     */
    suspend fun devicePublicKey(privateKeyRaw: ByteArray): ByteArray {
        require(privateKeyRaw.size == P256_COORD_LEN) {
            "P-256 private scalar must be 32 raw bytes, got ${privateKeyRaw.size}B"
        }
        val ecdsa = provider.get(ECDSA)
        val privateKey = ecdsa.privateKeyDecoder(EC.Curve.P256)
            .decodeFromByteArray(EC.PrivateKey.Format.RAW, privateKeyRaw)
        val publicKey = privateKey.getPublicKey()
        val publicKeyRaw = publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        require(publicKeyRaw.size == P256_PUB_KEY_LEN) { "re-derived public key is not a 65-byte point" }
        return publicKeyRaw
    }

    // ------------------------------------------------------------ 设备签名
    /**
     * 用设备私钥对 `challenge` **原始字节**签名，返回 64 字节 `r || s`（已 low-S 归一化）。
     *
     * `digest = SHA256` 是"库先 SHA-256 再签"，和 core 的 `ec.ECDSA(hashes.SHA256())`
     * （`auth.py:696`）是同一件事；传 `null` 会把输入当摘要，签出来的东西 core 一律验不过。
     *
     * 归一化不是可选项：core 在验签前直接拒绝 `s > n/2`（`auth.py:692-695`），而 JCA
     * 返回的 s 是均匀的，不归一化等于掷硬币。
     */
    suspend fun signChallenge(privateKeyRaw: ByteArray, challenge: ByteArray): ByteArray {
        require(privateKeyRaw.size == P256_COORD_LEN) {
            "P-256 private scalar must be 32 raw bytes, got ${privateKeyRaw.size}B"
        }
        require(challenge.size == CHALLENGE_LEN) {
            "challenge must be ${CHALLENGE_LEN} bytes, got ${challenge.size}B"
        }
        val ecdsa = provider.get(ECDSA)
        val privateKey = ecdsa.privateKeyDecoder(EC.Curve.P256)
            .decodeFromByteArray(EC.PrivateKey.Format.RAW, privateKeyRaw)
        val signature = privateKey
            .signatureGenerator(digest = SHA256, format = ECDSA.SignatureFormat.RAW)
            .generateSignature(challenge)
        require(signature.size == P256_SIG_LEN) {
            "P-256 RAW signature must be 64 bytes, got ${signature.size}B"
        }
        return lowSNormalize(signature)
    }

    /**
     * 用设备公钥验一个 `r || s` 签名。
     *
     * 这是库的数学验证，**不含** core 的 low-S 策略：孪生签名在这里一样能过
     * （它们本来就是同一个有效签名）。要复刻 core 的判定请继续看 [isLowS]；
     * [signChallenge] 的输出天然满足它，所以正常路径不需要额外判断。
     */
    suspend fun verifyChallenge(
        publicKeyRaw: ByteArray,
        challenge: ByteArray,
        signature: ByteArray,
    ): Boolean {
        require(publicKeyRaw.size == P256_PUB_KEY_LEN && publicKeyRaw[0] == UNCOMPRESSED_POINT_TAG) {
            "P-256 public key must be a 65-byte uncompressed point"
        }
        if (signature.size != P256_SIG_LEN) return false
        val ecdsa = provider.get(ECDSA)
        val publicKey = ecdsa.publicKeyDecoder(EC.Curve.P256)
            .decodeFromByteArray(EC.PublicKey.Format.RAW, publicKeyRaw)
        return publicKey
            .signatureVerifier(digest = SHA256, format = ECDSA.SignatureFormat.RAW)
            .tryVerifySignature(data = challenge, signature = signature)
    }

    /**
     * `s <= n/2` —— core 的 low-S 判据（`auth.py:692`），单独暴露是为了让上层能对**收到的**
     * 签名复刻同一条策略，而不是重复写一遍比较逻辑。
     */
    fun isLowS(signature: ByteArray): Boolean {
        require(signature.size == P256_SIG_LEN) {
            "P-256 RAW signature must be 64 bytes, got ${signature.size}B"
        }
        return compareUnsigned(signature, P256_COORD_LEN, P256_HALF_ORDER) <= 0
    }

    /**
     * 把 64 字节 `r || s` 归一化成 low-S：`s > n/2` 时取 `n - s`，否则原样返回一份拷贝。
     *
     * 纯函数（不碰 provider、不碰 IO），所以它是这个文件里唯一能脱离加密库单测的部分。
     *
     * 幂等：`s > n/2` ⟹ `0 < n - s < n/2`，第二次调用走原样返回。`r` 永远不动 ——
     * `(r, n - s)` 与 `(r, s)` 才是同一个签名的孪生，改 r 就变成另一个（无效的）签名了。
     *
     * 输入 `s` 必须是合法标量（`1 <= s < n`）；`s >= n` 抛 [IllegalArgumentException]，
     * 因为对越界值做减法只会得到一个看起来正常、实际无意义的 s。
     *
     * 这里的运算**不是**常数时间的：`s` 已经是公开的签名分量，没有秘密可泄漏。
     */
    fun lowSNormalize(sig64: ByteArray): ByteArray {
        require(sig64.size == P256_SIG_LEN) {
            "P-256 RAW signature must be ${P256_SIG_LEN} bytes, got ${sig64.size}B"
        }
        if (compareUnsigned(sig64, P256_COORD_LEN, P256_HALF_ORDER) <= 0) {
            // 已经是 low-S（含 s == n/2 这个不可达但安全的边界）：返回拷贝，调用方拿不到别名。
            return sig64.copyOf()
        }
        val negated = orderMinus(sig64, P256_COORD_LEN)
        return sig64.copyOf(P256_COORD_LEN) + negated
    }

    // ---------------------------------------------------------------- 封包
    /**
     * 客户端**封包**：对 `kex_pub`（`/admin/bind/info` 给的 core 临时公钥）协商出 AES 密钥，
     * 把 [plaintext] 封成 core `complete()` 能解的信封。
     *
     * 每次调用生成一对新的 X25519 临时密钥，私钥只活在这个函数里。`nonce` 默认由平台 CSPRNG
     * 生成；参数化只是为了测试向量（生产调用不要自己传）。
     *
     * 返回的 [BindEnvelope.ciphertext] 是 `ct || tag`（长度 = 明文 + 16），**不含 IV** ——
     * 这正是 core 的 `AESGCM(...).decrypt(nonce, ciphertext, aad)` 期望的形状
     * （`bind.py:330`）。
     */
    suspend fun sealEnvelope(
        fp8: String,
        ticket: String,
        challenge: ByteArray,
        kexPub: ByteArray,
        plaintext: ByteArray,
        nonce: ByteArray = randomNonce(),
    ): BindEnvelope {
        require(kexPub.size == X25519_KEY_LEN) {
            "kex_pub must be ${X25519_KEY_LEN} raw bytes, got ${kexPub.size}B"
        }
        require(challenge.size == CHALLENGE_LEN) {
            "challenge must be ${CHALLENGE_LEN} bytes, got ${challenge.size}B"
        }
        require(nonce.size == NONCE_LEN) { "nonce must be ${NONCE_LEN} bytes, got ${nonce.size}B" }

        val xdh = provider.get(XDH)
        val ephemeral = xdh.keyPairGenerator(XDH.Curve.X25519).generateKey()
        val peerKey = xdh.publicKeyDecoder(XDH.Curve.X25519)
            .decodeFromByteArray(XDH.PublicKey.Format.RAW, kexPub)
        val sharedSecret = ephemeral.privateKey.sharedSecretGenerator()
            .generateSharedSecretToByteArray(peerKey)
        val ephemeralPub = ephemeral.publicKey.encodeToByteArray(XDH.PublicKey.Format.RAW)
        require(ephemeralPub.size == X25519_KEY_LEN) {
            "ephemeral X25519 public key must be 32 raw bytes, got ${ephemeralPub.size}B"
        }

        val aad = bindAad(fp8 = fp8, ticket = ticket, challenge = challenge, kexPub = kexPub)
        val key = envelopeKey(sharedSecret)
        val ciphertext = aesGcmCipher(key).encryptWithIv(
            iv = nonce,
            plaintext = plaintext,
            associatedData = aad,
        )
        require(ciphertext.size == plaintext.size + GCM_TAG_LEN) {
            "AES-GCM output must be ciphertext||tag, got ${ciphertext.size}B for ${plaintext.size}B plaintext"
        }
        return BindEnvelope(ephPub = ephemeralPub, nonce = nonce.copyOf(), ciphertext = ciphertext)
    }

    /**
     * **解包**：core `_open_envelope()`（`bind.py:315-334`）的镜像，用来把 [sealEnvelope] 的
     * 结果解回来（测试往返、以及将来 core 反向封包时的接收端）。
     *
     * 与 [sealEnvelope] 的参数差别是**视角**：这里 [kexPub] 是自己的 X25519 公钥
     * （它进 AAD），`shared = X25519(recipientPrivateRaw, ephPub)`。
     *
     * 认证失败（tag 错 / AAD 错 / nonce 错）由库抛异常；core 会把它们一律映射成
     * `BIND_UNAUTHORIZED`（`bind.py:331-334`），上层不需要区分原因。
     */
    suspend fun openEnvelope(
        fp8: String,
        ticket: String,
        challenge: ByteArray,
        kexPub: ByteArray,
        recipientPrivateRaw: ByteArray,
        ephPub: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray {
        require(kexPub.size == X25519_KEY_LEN) {
            "kex_pub must be ${X25519_KEY_LEN} raw bytes, got ${kexPub.size}B"
        }
        require(recipientPrivateRaw.size == X25519_KEY_LEN) {
            "X25519 private key must be ${X25519_KEY_LEN} raw bytes, got ${recipientPrivateRaw.size}B"
        }
        require(ephPub.size == X25519_KEY_LEN) {
            "eph_pub must be ${X25519_KEY_LEN} raw bytes, got ${ephPub.size}B"
        }
        require(nonce.size == NONCE_LEN) { "nonce must be ${NONCE_LEN} bytes, got ${nonce.size}B" }
        require(ciphertext.size >= GCM_TAG_LEN) { "ciphertext is shorter than the GCM tag" }

        val xdh = provider.get(XDH)
        val ownKey = xdh.privateKeyDecoder(XDH.Curve.X25519)
            .decodeFromByteArray(XDH.PrivateKey.Format.RAW, recipientPrivateRaw)
        val peerKey = xdh.publicKeyDecoder(XDH.Curve.X25519)
            .decodeFromByteArray(XDH.PublicKey.Format.RAW, ephPub)
        val sharedSecret = ownKey.sharedSecretGenerator().generateSharedSecretToByteArray(peerKey)

        val aad = bindAad(fp8 = fp8, ticket = ticket, challenge = challenge, kexPub = kexPub)
        return aesGcmCipher(envelopeKey(sharedSecret)).decryptWithIv(
            iv = nonce,
            ciphertext = ciphertext,
            associatedData = aad,
        )
    }

    // ------------------------------------------------------------ AAD / KDF
    /**
     * `"vade-bind-v1" || fp8.ascii() || SHA256(ticket) || challenge || kex_pub`，逐字节照抄
     * `bind.py:98-106`。
     *
     * 顺序是契约本身：core 用同一段 bytes 做 GCM 的 associated data，任何一段换位置都会让
     * 解包以 `InvalidTag` 失败（`bind.py:331-333`）。这里刻意写成一次 `+` 串起来而不是
     * `buildList`，就是为了让读者能一眼和 core 的五行对照。
     *
     * `SHA256(ticket)` 是 **utf-8** 编码后的 32 字节原始摘要（不是 hex）——
     * `bind.py:103` 的 `hashlib.sha256(ticket.encode("utf-8")).digest()`。
     */
    suspend fun bindAad(
        fp8: String,
        ticket: String,
        challenge: ByteArray,
        kexPub: ByteArray,
    ): ByteArray {
        require(challenge.size == CHALLENGE_LEN) {
            "challenge must be ${CHALLENGE_LEN} bytes, got ${challenge.size}B"
        }
        require(kexPub.size == X25519_KEY_LEN) {
            "kex_pub must be ${X25519_KEY_LEN} raw bytes, got ${kexPub.size}B"
        }
        require(fp8.isNotEmpty() && fp8.all { it.code in 0x01..0x7F }) {
            // core 是 fp8.encode("ascii")：非 ASCII 在 core 侧会直接抛，这里提前拒绝。
            "fp8 must be non-empty ASCII, got ${fp8.length} chars"
        }
        val ticketHash = provider.get(SHA256).hasher().hash(ticket.encodeToByteArray())
        return BIND_PREFIX.encodeToByteArray() +
            fp8.encodeToByteArray() +
            ticketHash +
            challenge +
            kexPub
    }

    /**
     * `HKDF-SHA256(shared_secret, salt="vade-bind-v1", info="aes-256-gcm", 32B)` ——
     * `bind.py:109-113`。
     *
     * salt/info 是**写死的**：core 没有把它们放在 hello 里传，就不可能协商。
     * `outputSize = 256.bits` 是 AES-256 的密钥长度。
     */
    suspend fun envelopeKey(sharedSecret: ByteArray): ByteArray {
        require(sharedSecret.size == X25519_KEY_LEN) {
            "X25519 shared secret must be ${X25519_KEY_LEN} bytes, got ${sharedSecret.size}B"
        }
        val key = provider.get(HKDF)
            .secretDerivation(
                digest = SHA256,
                outputSize = 256.bits,
                salt = KDF_SALT.encodeToByteArray(),
                info = KDF_INFO.encodeToByteArray(),
            )
            .deriveSecretToByteArray(sharedSecret)
        require(key.size == AES_KEY_LEN) { "HKDF output must be ${AES_KEY_LEN} bytes, got ${key.size}B" }
        return key
    }

    // ------------------------------------------------------- 编码契约（P1-6）

    /**
     * 字节 → **标准 base64** 字符串，core 的 `_b64()` 唯一接受的形态。
     *
     * core 是 `base64.b64decode(value, validate=True)`（`bind.py:419`）：字母表必须是
     * `A-Za-z0-9+/`，填充必须是 `=`。`Base64.UrlSafe` 产出的 `-` / `_` 会被直接判
     * `BIND_UNAUTHORIZED`，而且 core 的错误信息里**不会**提示这是编码问题 —— 排障成本极高。
     *
     * 这个函数存在的唯一目的就是把「用哪个字母表」从每个调用点收回到一处。
     */
    fun encodeField(raw: ByteArray): String = Base64.Default.encode(raw)

    /**
     * 组装 `bind.complete()` 的 POST body（`bind.py:173-220`）。
     *
     * ## 两层结构（容易搞错的地方）
     *
     * 外层是**明文**字段：`ticket` / `eph_pub` / `nonce` / `ct`。
     * 内层是被 AES-GCM 封住的 JSON：`password` / `device_pub` / `alg` / `sig` / `ts` /
     * `label` / `hardware_backed`。**`device_pub` 和 `sig` 都在密文里面**，不在外层 ——
     * core 是 `payload.get("device_pub")`（`bind.py:199`），`payload` 来自
     * `_open_envelope()` 解出的明文。
     *
     * ## 签名签什么
     *
     * 签的是 **`session["challenge"]`**（`bind.py:212`），不是这份 JSON、也不是 ts。
     * challenge 来自 `/admin/bind/hello`，绑定到 `(ticket_hash, 来源 IP /24)` 且 60s 过期
     * （`bind.py:117-123`）。
     *
     * @param ts Unix 秒。core 容忍 ±120s（`MAX_SKEW_S`），超了返回 `BIND_CLOCK_SKEW`。
     */
    suspend fun buildBindPayload(
        fp8: String,
        ticket: String,
        password: String,
        deviceKeyPair: DeviceKeyPair,
        challenge: ByteArray,
        kexPub: ByteArray,
        ts: Long,
        label: String = "device",
        hardwareBacked: Boolean = false,
        nonce: ByteArray = randomNonce(),
    ): BindPayload {
        require(ticket.isNotEmpty()) { "ticket must not be empty" }
        require(password.isNotEmpty()) { "password must not be empty" }
        require(challenge.size == CHALLENGE_LEN) {
            "challenge must be ${CHALLENGE_LEN} bytes, got ${challenge.size}B"
        }
        val signature = signChallenge(deviceKeyPair.privateKeyRaw, challenge)
        require(isLowS(signature)) { "signChallenge must always produce a low-S signature" }

        // 内层 JSON。键名和 core 的读取点一一对应，顺序不影响（core 是 dict 取值）。
        // 手写而不是引 kotlinx.serialization：这个 payload 只有 7 个字段、全是标量，
        // 为它拉一个序列化框架不值得，而且手写能让「键名对齐 bind.py:196-220」这件事
        // 直接可见。
        val inner = buildString {
            append('{')
            append("\"password\":").append(jsonString(password))
            append(",\"device_pub\":").append(jsonString(encodeField(deviceKeyPair.publicKeyRaw)))
            append(",\"alg\":").append(jsonString(BIND_ALG))
            append(",\"sig\":").append(jsonString(encodeField(signature)))
            append(",\"ts\":").append(ts)
            append(",\"label\":").append(jsonString(label))
            append(",\"hardware_backed\":").append(hardwareBacked)
            append('}')
        }.encodeToByteArray()

        val envelope = sealEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = kexPub,
            plaintext = inner,
            nonce = nonce,
        )

        // 外层：明文四字段，全部标准 base64（ticket 是 ASCII 原样，不是 base64）。
        return BindPayload(
            ticket = ticket,
            ephPub = encodeField(envelope.ephPub),
            nonce = encodeField(envelope.nonce),
            ct = encodeField(envelope.ciphertext),
        )
    }

    /** 最小的 JSON 字符串转义。只处理 JSON 规范要求转义的字符，不做美化。 */
    private fun jsonString(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch.code < 0x20) {
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    /**
     * 12 字节 CSPRNG nonce。
     *
     * 用 provider 自己的随机源（桌面 = `SecureRandom`，浏览器 = `crypto.getRandomValues`），
     * 不用 `kotlin.random.Random` —— 后者不是密码学安全的，拿它做 GCM nonce 是直接的事故。
     * 严格说每次绑定的 AES 密钥都是新的（临时 X25519），nonce 唯一性压力不大，但 GCM 的
     * nonce 复用事故没有任何补救手段，不值得在这里省。
     */
    fun randomNonce(): ByteArray = CryptographyRandom.Default.nextBytes(NONCE_LEN)

    // --------------------------------------------------------------- internals
    /** `AES-256-GCM` 的 `IvAuthenticatedCipher`：tag 默认 128 bit，和 core 一致。 */
    private suspend fun aesGcmCipher(keyRaw: ByteArray): IvAuthenticatedCipher {
        require(keyRaw.size == AES_KEY_LEN) { "AES-256 key must be ${AES_KEY_LEN} bytes, got ${keyRaw.size}B" }
        val key = provider.get(AES.GCM)
            .keyDecoder()
            .decodeFromByteArray(AES.Key.Format.RAW, keyRaw)
        return key.cipher()
    }

    /**
     * `a[offset until offset+32]` 与 `b` 的无符号大端比较。相等返回 0，前者大返回正数。
     *
     * 手写而不是转 `BigInteger`：commonMain 没有 `java.math`，wasm 也没有。
     */
    private fun compareUnsigned(a: ByteArray, offset: Int, b: ByteArray): Int {
        for (i in b.indices) {
            val ai = a[offset + i].toInt() and 0xFF
            val bi = b[i].toInt() and 0xFF
            if (ai != bi) return ai - bi
        }
        return 0
    }

    /** `n - s`（32 字节大端），要求 `s < n`；否则减法会借位溢出，得到无意义的标量。 */
    private fun orderMinus(signature: ByteArray, offset: Int): ByteArray {
        require(compareUnsigned(signature, offset, P256_ORDER) < 0) {
            "signature scalar s must be < n (P-256 order)"
        }
        val out = ByteArray(P256_COORD_LEN)
        var borrow = 0
        for (i in P256_COORD_LEN - 1 downTo 0) {
            val diff = (P256_ORDER[i].toInt() and 0xFF) - (signature[offset + i].toInt() and 0xFF) - borrow
            if (diff < 0) {
                out[i] = (diff + 256).toByte()
                borrow = 1
            } else {
                out[i] = diff.toByte()
                borrow = 0
            }
        }
        check(borrow == 0) { "n - s underflowed; s should have been rejected by the range check" }
        return out
    }

    /** `floor(n / 2)`：整个 32 字节大端数右移一位（n 为奇数，所以就是商）。 */
    private fun halfOf(order: ByteArray): ByteArray {
        val out = ByteArray(order.size)
        var carry = 0
        for (i in order.indices) {
            val value = order[i].toInt() and 0xFF
            out[i] = ((value shr 1) or (carry shl 7)).toByte()
            carry = value and 1
        }
        return out
    }

    /** 十六进制 → bytes，只给 [P256_ORDER] 这种编译期常量用。 */
    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex string must have an even length" }
        return ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
