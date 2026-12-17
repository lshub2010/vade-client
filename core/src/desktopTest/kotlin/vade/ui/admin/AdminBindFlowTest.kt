package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EdDSA
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.XDH
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import vade.ui.platform.InMemoryPreferenceStore
import vade.ui.platform.Preferences
import vade.ui.testutil.IsolatedPreferencesTest

/**
 * B8 · [AdminBindFlow] 与 [AdminTokenStore] 的行为验收。
 *
 * 每条断言都落在**具体状态**上：解析结果的具体字段、`BindError` 的具体成员、请求的具体
 * URL/方法/header/body、以及内层 JSON 的具体值。没有“不崩就算过”的用例。
 *
 * ## 成功路径为什么要反向解包
 *
 * 只断言“完成了两跳”证明不了信封是对的 —— 服务器（core）此刻不在测试里。所以
 * `/admin/bind` 的处理器扮演 core：用测试自己生成的 X25519 私钥 + `AdminBindCrypto.openEnvelope`
 * 把请求里的 `ct` 解开，再断言内层 JSON 的 `alg` / `device_pub` / `sig` / `ts` / `password`。
 * 这是 B7 信封契约与 B8 编排之间唯一真正的接缝，必须真的走一遍。
 *
 * ## 不启动 socket
 *
 * 全部用 `MockEngine`。`BindError.Network` 用一个直接抛异常的 engine 产生 —— 那正是
 * “传输层失败”在客户端的真实形态；两跳各有一条（第一跳 `<info>` 抛 → `BeforeBind`，第二跳
 * `<bind>` 抛 → `AfterBindSent`），见 §⑦。
 */
class AdminBindFlowTest : IsolatedPreferencesTest() {

    // ------------------------------------------------------------------ 夹具

    /**
     * core 的 Ed25519 公钥（`identity.py:50-56` 的 `core_pub`），32 字节固定值。
     *
     * **必须是真字节而不是随便填**：`fp8` 的定义是 `SHA-256(core_pub)[:16]`
     * （`identity.py:92`），生产代码现在会拿响应里的 `core_pub` 重算 fp8 并比对。
     * fixture 里两者对不上，所有成功路径都会红在「fp8 与 core_pub 不符」。
     */
    /**
     * core 的 Ed25519 密钥对（`identity.py:47-56`）。
     *
     * **必须是真密钥**：`hello_sig` 现在真验签，`core_pub` 必须能验开它对
     * `"vade-bind-hello-v1" / kex_pub_b64 / challenge_b64 / SHA256(ticket).hexdigest() / admin_host`
     * 的签名。填假字节会让所有成功路径红在「hello_sig 验不过」。
     */
    private val coreKeyPair = runBlocking {
        CryptographyProvider.Default.get(EdDSA)
            .keyPairGenerator(EdDSA.Curve.Ed25519)
            .generateKey()
    }

    private val corePub: ByteArray = runBlocking {
        coreKeyPair.publicKey.encodeToByteArray(EdDSA.PublicKey.Format.RAW)
    }

    /** `fp8 = SHA-256(core_pub)[:16]`，用生产同一个 provider 算，**不是写死的字面量**。 */
    private val fp8: String = runBlocking {
        val digest = CryptographyProvider.Default.get(SHA256).hasher().hash(corePub)
        digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }.take(16)
    }

    /** token 绑定的管理面地址（P1-6）。 */
    private val testEndpoint = "https://127.0.0.1:8444"

    /** 26 字符，全部取自 core 的 ticket 字母表（无 0/O/1/I）。 */
    private val ticket = "ABCD2345EFGH6789JKLM2345PQ"

    private val password = "correct-horse-battery-staple"

    /** `bind.begin_hello` 的 challenge：32 字节固定值，便于反向解包时当裁判。 */
    private val challenge = ByteArray(32) { (it * 7 + 3).toByte() }

    /** 测试钉死的“现在”；`bind()` 用它填内层 JSON 的 `ts`。 */
    private val fixedNow = 1_765_000_000L

    private val host = "192.168.1.10:8444"

    private val sessionJson = """
        {"device_id":"dev_01","label":"device",
         "access_token":"acc_live_secret","refresh_token":"ref_live_secret",
         "refresh_jti":"jti_1","expires_in":900,"mode":"device",
         "csrf_token":"csrf_live_secret"}
    """.trimIndent()

    /** core 那一侧的 X25519 密钥（`bind.begin_hello`，`bind.py:126-134`）。 */
    private val serverKeys: Pair<ByteArray, ByteArray> = runBlocking { newX25519KeyPair() }

    private val serverKexPub: ByteArray get() = serverKeys.first

    private val serverKexPriv: ByteArray get() = serverKeys.second

    // ---------------------------------------------------------- mock 服务器
    /**
     * 一个按路径脚本化的 core：`/admin/bind/info` 与 `/admin/bind` 各自一份 (状态, body)。
     *
     * `onRequest` 在应答前调用，用来记录/断言实际发出的请求。
     */
    private fun scriptedCore(
        info: Pair<HttpStatusCode, String>? = null,
        submit: Pair<HttpStatusCode, String> = HttpStatusCode.OK to sessionJson,
        now: Long = fixedNow,
        onRequest: (HttpRequestData) -> Unit = {},
    ): AdminBindFlow {
        // `infoJson()` 要真签 hello_sig（suspend），所以默认值不能在参数位算；
        // 这里用 runBlocking 在构造时补上，语义等价。
        val resolvedInfo = info ?: (HttpStatusCode.OK to runBlocking { infoJson() })
        val engine = MockEngine { request ->
            onRequest(request)
            val (status, body) = when (request.url.encodedPath) {
                "/admin/bind/info" -> if (request.method == HttpMethod.Get && request.body is OutgoingContent.NoContent)
                    resolvedInfo else HttpStatusCode.MethodNotAllowed to "{}"
                "/admin/bind" -> submit
                else -> throw AssertionError("unexpected path: ${request.url.encodedPath}")
            }
            respond(
                content = body,
                status = status,
                headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
            )
        }
        return AdminBindFlow(http = HttpClient(engine), nowSeconds = { now })
    }

    /** `GET /admin/bind/info` 的 200 响应（`app.py:1189-1195`）。 */
    private suspend fun infoJson(
        fp8Value: String = fp8,
        kexPub: ByteArray = serverKexPub,
        challengeValue: ByteArray = challenge,
        corePubValue: ByteArray = corePub,
        setupRequired: Boolean = false,
        adminHostValue: String = host,
        // 签 hello_sig 时用的 kex_pub/challenge，默认与实际发出的一致；
        // 造「签名对 A、实际发 B」的中间人包时单独指定。
        signedKexPub: ByteArray = kexPub,
        signedChallenge: ByteArray = challengeValue,
    ): String = buildJsonObject {
        put("core_pub", Base64.Default.encode(corePubValue))
        put("fp8", fp8Value)
        put("kex_pub", Base64.Default.encode(kexPub))
        put("challenge", Base64.Default.encode(challengeValue))
        put("setup_required", setupRequired)
        put("expires_at", fixedNow + 600)
        // hello_sig 必须用真 core 私钥签，且覆盖本响应**实际发出的** kex_pub/challenge 原文。
        put("hello_sig", signHello(signedKexPub, signedChallenge, adminHostValue))
    }.toString()

    /**
     * 按 `identity.py:50-56` 签 `hello_sig`：真 core 会这么签，测试要能造出可验的包。
     *
     * 用 base64 **原文**（不是解码字节）——core 签的就是它写进 JSON 的那个字符串。
     */
    private suspend fun signHello(
        kexPub: ByteArray,
        challengeValue: ByteArray,
        adminHostValue: String,
    ): String {
        val ticketHash = hexOfSha256(ticket)
        val message = listOf(
            "vade-bind-hello-v1",
            Base64.Default.encode(kexPub),
            Base64.Default.encode(challengeValue),
            ticketHash,
            adminHostValue,
        ).joinToString("\n").encodeToByteArray()
        val sig = coreKeyPair.privateKey.signatureGenerator().generateSignature(message)
        return Base64.Default.encode(sig)
    }

    private suspend fun hexOfSha256Bytes(bytes: ByteArray): String {
        val d = CryptographyProvider.Default.get(SHA256).hasher().hash(bytes)
        return d.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    private suspend fun hexOfSha256(text: String): String {
        val d = CryptographyProvider.Default.get(SHA256).hasher().hash(text.encodeToByteArray())
        return d.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    private fun errorJson(code: String, message: String = "boom"): String = buildJsonObject {
        put("code", code)
        put("message", message)
        put("retriable", false)
    }.toString()

    private suspend fun bindWith(
        info: Pair<HttpStatusCode, String>? = null,
        submit: Pair<HttpStatusCode, String> = HttpStatusCode.OK to sessionJson,
        ticketInput: String = ticket,
        expectedFp8: String? = fp8,
        hostValue: String = host,
        scheme: String = "https",
    ): BindResult = scriptedCore(info = info, submit = submit).bind(
        host = hostValue,
        ticket = ticketInput,
        password = password,
        deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
        expectedFp8 = expectedFp8,
        scheme = scheme,
    )

    private fun requestBody(request: HttpRequestData): String =
        (request.body as? TextContent)?.text ?: ""

    private fun bodyJson(request: HttpRequestData): JsonObject =
        AdminJson.parseToJsonElement(requestBody(request)).jsonObject

    private suspend fun newX25519KeyPair(): Pair<ByteArray, ByteArray> {
        val xdh = CryptographyProvider.Default.get(XDH)
        val keyPair = xdh.keyPairGenerator(XDH.Curve.X25519).generateKey()
        return keyPair.publicKey.encodeToByteArray(XDH.PublicKey.Format.RAW) to
            keyPair.privateKey.encodeToByteArray(XDH.PrivateKey.Format.RAW)
    }

    // ============================================================ ① URI 解析

    @Test
    fun aWellFormedBindUriIsParsedIntoItsParts() {
        val parsed = parseBindUri("vade://bind?h=192.168.1.10:8444&fp=$fp8&t=$ticket&v=1")

        assertEquals(BindUri(host = host, fp8 = fp8, ticket = ticket, version = 1), parsed)
        assertEquals(1, parsed?.version)
    }

    @Test
    fun surroundingWhitespaceIsTrimmedButTheUriIsNotGuessed() {
        assertEquals(
            BindUri(host = host, fp8 = fp8, ticket = ticket, version = 1),
            parseBindUri("\n  vade://bind?h=192.168.1.10:8444&fp=$fp8&t=$ticket&v=1  \n"),
        )
    }

    @Test
    fun optionalPinIsPreservedAndRequiredFieldsAreRequired() {
        assertEquals("0123456789abcdef",
            parseBindUri("vade://bind?h=$host&fp=$fp8&t=$ticket&v=1&tls=0123456789abcdef")?.tlsPin,
        )

        val required = listOf("h", "fp", "t", "v")
        for (missing in required) {
            val query = listOfNotNull(
                "h=$host".takeIf { missing != "h" },
                "fp=$fp8".takeIf { missing != "fp" },
                "t=$ticket".takeIf { missing != "t" },
                "v=1".takeIf { missing != "v" },
            ).joinToString("&")
            assertNull(parseBindUri("vade://bind?$query"), "缺 '$missing' 必须拒绝")
        }
        assertNull(parseBindUri("vade://bind?"))
    }

    @Test
    fun aWrongUriVersionIsRejected() {
        for (version in listOf("2", "0", "01", "", "one")) {
            assertNull(
                parseBindUri("vade://bind?h=$host&fp=$fp8&t=$ticket&v=$version"),
                "v='$version' 不是契约里的 1",
            )
        }
        assertNull(parseBindUri("vade://bind?h=$host&fp=$fp8&t=$ticket"), "缺 v 也要拒绝")
    }

    @Test
    fun aMalformedFingerprintIsRejected() {
        val malformed = listOf(
            fp8.dropLast(1),          // 15 位
            fp8 + "0",                // 17 位
            "zzzzzzzzzzzzzzzz",       // 非 hex
            "9F2C4B7E1A3D5C6",        // 15 位大写
            "",
        )
        for (value in malformed) {
            assertNull(
                parseBindUri("vade://bind?h=$host&fp=$value&t=$ticket&v=1"),
                "fp='$value' 必须拒绝",
            )
        }
    }

    /**
     * **Unicode 大小写扩展不能把非法输入变成合法 ticket**。
     *
     * `String.uppercase()` 不是逐字符等长映射：`ß`(U+00DF) → `SS`（1→2 字符）。修之前是
     * 先 uppercase 再查长度，所以「24 个合法字符 + 一个 `ß`」（25 字符）会扩展成 26 字符
     * 并通过字母表检查 —— 用户粘进一个非法输入，却静默绑定到**另一个** ticket 上。
     *
     * 用 kotlinc 实跑确认过旧实现会返回 `ABCD…2345SS`；现在必须先按 ASCII 拒掉 `ß`。
     */
    @Test
    fun unicodeCaseFoldingCannotGrowAnIllegalTicketIntoALegalOne() {
        val head = ticket.dropLast(2)                    // 24 字符合法
        assertNull(
            normalizeTicket(head + "\u00df"),            // 25 字符，ß 会变成 SS
            "ß 是 1→2 的大小写扩展，必须拒，不能凑成 26 位",
        )
        assertNull(normalizeTicket(ticket.dropLast(1) + "\u212a"), "Kelvin 符号不是 ASCII K")
        assertNull(normalizeTicket(head + "\u0131"), "土耳其无点 ı 不是 ASCII i")
        assertNull(normalizeTicket(head + "\u03b1"), "希腊字母 α 必须拒")
        Unit
    }

    /** ticket 是单次凭据，但不该出现在日志里 —— `BindUri` / `TicketOnly` 都要脱敏。 */
    @Test
    fun neitherBindUriNorTicketOnlyLeaksTheTicketInToString() {
        val uri = assertNotNull(parseBindUri("vade://bind?h=$host&fp=$fp8&t=$ticket&v=1"))
        val uriText = uri.toString()
        assertFalse(uriText.contains(ticket), "BindUri.toString() 不许带 ticket，实际：$uriText")
        assertTrue(uriText.contains("<redacted>"), "要显式标出脱敏位")

        val only = BindInput.TicketOnly(ticket)
        val onlyText = only.toString()
        assertFalse(onlyText.contains(ticket), "TicketOnly.toString() 不许带 ticket，实际：$onlyText")
        Unit
    }

    @Test
    fun uppercaseHexInTheFingerprintIsNormalisedToLowercase() {
        // 用夹具 fp8 的大写形式，而不是写死的字面量 —— fp8 现在是 core_pub 的哈希算出来的。
        val upper = fp8.uppercase()
        val parsed = assertNotNull(parseBindUri("vade://bind?h=$host&fp=$upper&t=$ticket&v=1"))
        assertEquals(fp8, parsed.fp8, "hex 大小写不敏感；进 BindUri 的必须是规范小写")
    }

    @Test
    fun aMalformedTicketInsideTheUriIsRejected() {
        val malformed = listOf(
            ticket.dropLast(1),                                  // 25 位
            ticket + "A",                                        // 27 位
            ticket.replaceRange(0, 1, "0"),                      // 0 不在字母表
            ticket.replaceRange(0, 1, "O"),                      // O 不在字母表
            "ABCD2345EFGH6789JKLM2345P!",                        // 标点
            "",
        )
        for (value in malformed) {
            assertNull(
                parseBindUri("vade://bind?h=$host&fp=$fp8&t=$value&v=1"),
                "t='$value' 必须拒绝",
            )
        }
    }

    @Test
    fun aHostWithoutAPortGetsTheCoreDefaultAndIpv6KeepsItsBrackets() {
        val plain = assertNotNull(parseBindUri("vade://bind?h=core.local&fp=$fp8&t=$ticket&v=1"))
        assertEquals("core.local:8444", plain.host, "缺端口补 core 的 admin 默认端口")

        val ipv6 = assertNotNull(parseBindUri("vade://bind?h=[::1]:9443&fp=$fp8&t=$ticket&v=1"))
        assertEquals("[::1]:9443", ipv6.host)
    }

    @Test
    fun anInvalidHostInsideTheUriIsRejected() {
        for (badHost in listOf("", ":", "8444", "a b:8444", "http://h:8444/admin")) {
            assertNull(
                parseBindUri("vade://bind?h=$badHost&fp=$fp8&t=$ticket&v=1"),
                "h='$badHost' 必须拒绝",
            )
        }
    }

    @Test
    fun duplicateParametersAreRejected() {
        assertNull(
            parseBindUri("vade://bind?h=$host&h=evil:8444&fp=$fp8&t=$ticket&v=1"),
            "重复参数是歧义输入，不挑一个用",
        )
    }

    @Test
    fun nonBindUrisAreRejected() {
        val wrong = listOf(
            "https://192.168.1.10:8444/admin",
            "vade://pair?h=$host",
            "vade://bind",
            "vade://bind/?h=$host&fp=$fp8&t=$ticket&v=1",
            "",
        )
        for (text in wrong) {
            assertNull(parseBindUri(text), "'$text' 不是 vade://bind 邀请链接")
        }
    }

    // ======================================================== ② normalizeTicket

    @Test
    fun lowercaseTicketIsUppercased() {
        assertEquals(ticket, normalizeTicket(ticket.lowercase()))
    }

    @Test
    fun spacesAndHyphensAreRemoved() {
        assertEquals(ticket, normalizeTicket("abcd 2345-efgh 6789-jklm-2345-pq"))
        assertEquals(ticket, normalizeTicket("  $ticket  "))
        assertEquals(ticket, normalizeTicket("ABCD-2345-EFGH-6789-JKLM-2345-PQ"))
    }

    @Test
    fun ambiguousCharactersOutsideTheCoreAlphabetAreRejected() {
        // core 的字母表排除了 0/O/1/I；不做“0 大概是 O”的猜测。
        for (ambiguous in listOf("0", "O", "1", "I")) {
            val candidate = ambiguous + ticket.drop(1)
            assertNull(normalizeTicket(candidate), "'$ambiguous' 不在 ticket 字母表里")
        }
    }

    @Test
    fun punctuationIsRejected() {
        assertNull(normalizeTicket(ticket.dropLast(1) + "!"))
        assertNull(normalizeTicket("$ticket?"))
    }

    @Test
    fun aWrongLengthIsRejected() {
        assertNull(normalizeTicket(""))
        assertNull(normalizeTicket(ticket.dropLast(1)))
        assertNull(normalizeTicket(ticket + "A"))
        assertNull(normalizeTicket("---   ---"))
    }

    @Test
    fun normalisationIsIdempotent() {
        val once = normalizeTicket("abcd-2345-efgh-6789-jklm-2345-pq")
        assertEquals(ticket, once)
        assertEquals(once, once?.let(::normalizeTicket))
    }

    // ==================================================== ③ 手输 ticket 分流

    @Test
    fun aBareTicketIsAcceptedByParseBindInput() {
        assertEquals(
            BindInput.TicketOnly(ticket),
            parseBindInput("abcd 2345-efgh 6789-jklm-2345-pq"),
        )
        assertNull(parseBindInput("not a ticket"))
    }

    @Test
    fun aUriIsTaggedAsFromUriAndABareTicketIsNotAUri() {
        val input = assertIs<BindInput.FromUri>(
            parseBindInput("vade://bind?h=$host&fp=$fp8&t=$ticket&v=1"),
        )
        assertEquals(host, input.uri.host)

        assertNull(parseBindUri(ticket), "parseBindUri 只认 URI；ticket 由 parseBindInput 分流")
    }

    // ========================================================= ④ bind 成功路径

    @Test
    fun infoRedirectCannotForwardTheTicketOrFallbackToPost() = runBlocking {
        val calls = mutableListOf<String>()
        val engine = MockEngine { request ->
            calls += "${request.method.value} ${request.url}"
            respond("", HttpStatusCode.Found, Headers.build {
                append(HttpHeaders.Location, "https://different.invalid/redirect")
            })
        }
        val flow = AdminBindFlow(HttpClient(engine))
        try {
            assertIs<BindResult.Failure>(flow.bind(host = host, ticket = ticket, password = password,
                deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(), expectedFp8 = fp8))
            assertEquals(listOf("GET https://$host/admin/bind/info"), calls)
        } finally { flow.close() }
    }

    @Test
    fun bindGetsInfoThenPostsTheEncryptedContractPayload() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val keys = AdminBindCrypto.generateDeviceKeyPair()
        val flow = scriptedCore(onRequest = { requests += it })

        val result = flow.bind(
            host = host,
            // 故意用小写 + 连字符：bind() 内部必须自己归一化，而不是把这个串当 header 发出去。
            ticket = "abcd-2345-efgh-6789-jklm-2345-pq",
            password = password,
            deviceKeyPair = keys,
            expectedFp8 = fp8,
        )

        val success = assertIs<BindResult.Success>(result, "合法信封必须成功，实际 $result")
        assertEquals("dev_01", success.session.deviceId)
        assertEquals("device", success.session.label)
        assertEquals("acc_live_secret", success.session.accessToken)
        assertEquals("ref_live_secret", success.session.refreshToken)
        assertEquals(900L, success.session.expiresIn)
        assertEquals("csrf_live_secret", success.session.csrfToken)

        // ---- 两个请求的顺序、URL、方法 ----------------------------------------
        assertEquals(listOf("/admin/bind/info", "/admin/bind"), requests.map { it.url.encodedPath })
        val infoRequest = requests[0]
        val submitRequest = requests[1]
        assertEquals(HttpMethod.Get, infoRequest.method)
        assertEquals(HttpMethod.Post, submitRequest.method)
        assertEquals("https://192.168.1.10:8444/admin/bind/info", infoRequest.url.toString())
        assertEquals("https://192.168.1.10:8444/admin/bind", submitRequest.url.toString())

        // ---- info：ticket 仅在 header，GET 无 body 或 Content-Type ----------------
        assertEquals(listOf(ticket), infoRequest.headers.getAll("X-Bind-Ticket"))
        assertIs<OutgoingContent.NoContent>(infoRequest.body)
        assertNull(contentTypeOf(infoRequest))
        assertEquals("no-store", infoRequest.headers[HttpHeaders.CacheControl])
        assertNull(infoRequest.headers[HttpHeaders.Origin], "裸客户端不该伪造 Origin")
        assertNull(submitRequest.headers[HttpHeaders.Origin])

        // ---- bind：ticket 只在 body，header 里不再重复 -------------------------
        assertNull(submitRequest.headers["x-bind-ticket"])
        assertEquals("application/json", contentTypeOf(submitRequest))
        val outer = bodyJson(submitRequest)
        assertEquals(setOf("ticket", "eph_pub", "nonce", "ct"), outer.keys)
        assertEquals(ticket, outer.getValue("ticket").jsonPrimitive.content)

        // ---- 用 core 的视角打开信封，断言内层契约 -----------------------------
        val ephPub = Base64.Default.decode(outer.getValue("eph_pub").jsonPrimitive.content)
        val nonce = Base64.Default.decode(outer.getValue("nonce").jsonPrimitive.content)
        val ciphertext = Base64.Default.decode(outer.getValue("ct").jsonPrimitive.content)
        val plaintext = AdminBindCrypto.openEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverKexPub,
            recipientPrivateRaw = serverKexPriv,
            ephPub = ephPub,
            nonce = nonce,
            ciphertext = ciphertext,
        )
        val inner = AdminJson.parseToJsonElement(plaintext.decodeToString()).jsonObject
        assertEquals("p256", inner.getValue("alg").jsonPrimitive.content, "core 的规范 alg")
        assertEquals(password, inner.getValue("password").jsonPrimitive.content)
        assertEquals("device", inner.getValue("label").jsonPrimitive.content)
        assertFalse(inner.getValue("hardware_backed").jsonPrimitive.boolean)
        assertEquals(fixedNow, inner.getValue("ts").jsonPrimitive.long, "ts 来自注入的时钟")

        val devicePub = Base64.Default.decode(inner.getValue("device_pub").jsonPrimitive.content)
        assertEquals(AdminBindCrypto.P256_PUB_KEY_LEN, devicePub.size, "device_pub 必须是 65B")
        assertEquals(AdminBindCrypto.UNCOMPRESSED_POINT_TAG, devicePub[0], "未压缩点必须以 0x04 开头")
        assertContentEquals(keys.publicKeyRaw, devicePub, "device_pub 必须是本次生成的公钥")

        val signature = Base64.Default.decode(inner.getValue("sig").jsonPrimitive.content)
        assertEquals(AdminBindCrypto.P256_SIG_LEN, signature.size, "sig 必须是 64B r||s")
        assertTrue(AdminBindCrypto.isLowS(signature), "core 只接受 low-S 签名")
    }

    /**
     * 手输 ticket 没有 fp 可钉；AAD 必须用 **info 返回的 fp8**，而不是客户端猜的值。
     *
     * 这条以前只 `assertIs<Success>` —— 假绿。信封解不开、AAD 用错 fp8 都会「成功」。
     * 现在真把 `ct` 解开，断言内层 JSON 的 `password` / `ts`，并验证**用错 fp8 解不开**。
     */
    @Test
    fun aTicketOnlyBindSealsTheEnvelopeWithTheFp8FromInfo() = runBlocking {
        val keys = AdminBindCrypto.generateDeviceKeyPair()
        val captured = mutableListOf<String>()
        var submitBody: String? = null
        val flow = scriptedCore(
            onRequest = { request ->
                captured += request.url.encodedPath
                if (request.url.encodedPath == "/admin/bind") {
                    submitBody = (request.body as? TextContent)?.text
                }
            },
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = keys,
            expectedFp8 = null,
        )

        val success = assertIs<BindResult.Success>(result, "没有 expectedFp8 也应当能绑定，实际 $result")
        assertEquals(listOf("/admin/bind/info", "/admin/bind"), captured)
        assertTrue(success.session.accessToken.isNotEmpty(), "成功必须带回 access token")

        // 用生产同一个 openEnvelope 反解 —— 光看「有 ct 字段」等于没验。
        val body = assertNotNull(submitBody, "第二个请求必须带 body")
        val outer = AdminJson.parseToJsonElement(body).jsonObject
        val ephPub = Base64.Default.decode(outer.getValue("eph_pub").jsonPrimitive.content)
        val nonce = Base64.Default.decode(outer.getValue("nonce").jsonPrimitive.content)
        val ciphertext = Base64.Default.decode(outer.getValue("ct").jsonPrimitive.content)

        val plaintext = AdminBindCrypto.openEnvelope(
            fp8 = fp8,
            ticket = ticket,
            challenge = challenge,
            kexPub = serverKexPub,
            recipientPrivateRaw = serverKexPriv,
            ephPub = ephPub,
            nonce = nonce,
            ciphertext = ciphertext,
        )
        val inner = AdminJson.parseToJsonElement(plaintext.decodeToString()).jsonObject
        assertEquals(password, inner.getValue("password").jsonPrimitive.content, "内层必须带对密码")
        assertEquals(
            AdminBindCrypto.P256_PUB_KEY_LEN,
            Base64.Default.decode(inner.getValue("device_pub").jsonPrimitive.content).size,
            "内层必须带 65B 设备公钥",
        )
        assertEquals("p256", inner.getValue("alg").jsonPrimitive.content)

        // 反向证明 AAD 真的用了 info 的 fp8：换一个 fp8 就解不开。
        var failedWithWrongFp8 = false
        try {
            AdminBindCrypto.openEnvelope(
                fp8 = "0000000000000000",
                ticket = ticket,
                challenge = challenge,
                kexPub = serverKexPub,
                recipientPrivateRaw = serverKexPriv,
                ephPub = ephPub,
                nonce = nonce,
                ciphertext = ciphertext,
            )
        } catch (expected: Throwable) {
            failedWithWrongFp8 = true
        }
        assertTrue(failedWithWrongFp8, "AAD 里必须钉住 info 的 fp8，换掉就该解不开")
        Unit
    }

    @Test
    fun aSchemeOtherThanHttpOrHttpsIsRejectedBeforeAnyRequest() = runBlocking {
        var calls = 0
        val flow = scriptedCore(onRequest = { calls += 1 })

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            scheme = "ftp",
        )

        assertEquals(
            BindResult.Failure(BindError.Protocol(null, "scheme 只支持 http / https，收到 'ftp'")),
            result,
        )
        assertEquals(0, calls, "本地校验失败时一个请求都不许发")
    }

    @Test
    fun anInvalidTicketIsRejectedBeforeAnyRequest() = runBlocking {
        var calls = 0
        val flow = scriptedCore(onRequest = { calls += 1 })

        val result = flow.bind(
            host = host,
            ticket = "too-short",
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
        )

        val failure = assertIs<BindResult.Failure>(result)
        assertIs<BindError.Protocol>(failure.error, "本地 ticket 校验失败是 Protocol，不是 Unauthorized")
        assertEquals(0, calls)
        Unit
    }

    // =========================================================== ⑤ 错误码映射

    @Test
    fun bindUnauthorizedFromInfoMapsToUnauthorized() = runBlocking {
        val result = bindWith(
            info = HttpStatusCode.Unauthorized to errorJson("BIND_UNAUTHORIZED"),
        )

        assertEquals(BindResult.Failure(BindError.Unauthorized), result)
    }

    @Test
    fun clockSkewMapsToClockSkewNotUnauthorized() = runBlocking {
        val result = bindWith(
            submit = HttpStatusCode.BadRequest to errorJson("BIND_CLOCK_SKEW"),
        )

        assertEquals(
            BindResult.Failure(BindError.ClockSkew),
            result,
            "BIND_CLOCK_SKEW 的下一步是改系统时间，不能折叠成 401",
        )
    }

    @Test
    fun deviceLimitMapsToDeviceLimit() = runBlocking {
        val result = bindWith(
            submit = HttpStatusCode.Conflict to errorJson("BIND_DEVICE_LIMIT"),
        )

        assertEquals(BindResult.Failure(BindError.DeviceLimit), result)
    }

    @Test
    fun setupLockedMapsToSetupLockedAndIsDistinguishableFromDeviceLimit() = runBlocking {
        val locked = bindWith(
            submit = HttpStatusCode(423, "Locked") to errorJson("BIND_SETUP_LOCKED"),
        )
        assertEquals(BindResult.Failure(BindError.SetupLocked), locked)

        val limit = bindWith(
            submit = HttpStatusCode.Conflict to errorJson("BIND_DEVICE_LIMIT"),
        )
        assertEquals(BindResult.Failure(BindError.DeviceLimit), limit, "423 与 409 是两种不同的处置")
    }

    @Test
    fun keyUnsupportedMapsToKeyUnsupported() = runBlocking {
        val result = bindWith(
            submit = HttpStatusCode.BadRequest to errorJson("BIND_KEY_UNSUPPORTED"),
        )

        assertEquals(BindResult.Failure(BindError.KeyUnsupported), result)
    }

    @Test
    fun overloadedMapsToOverloaded() = runBlocking {
        val result = bindWith(
            info = HttpStatusCode.TooManyRequests to errorJson("OVERLOADED"),
        )

        assertEquals(BindResult.Failure(BindError.Overloaded), result)
    }

    @Test
    fun authFailedMapsToAuthFailed() = runBlocking {
        val result = bindWith(
            submit = HttpStatusCode.Unauthorized to errorJson("AUTH_FAILED"),
        )

        assertEquals(BindResult.Failure(BindError.AuthFailed), result)
    }

    @Test
    fun originMismatchMapsToOriginMismatch() = runBlocking {
        val result = bindWith(
            info = HttpStatusCode.Forbidden to errorJson("ORIGIN_MISMATCH"),
        )

        assertEquals(BindResult.Failure(BindError.OriginMismatch), result)
    }

    @Test
    fun anUnknownErrorCodeIsAProtocolErrorThatKeepsTheCode() = runBlocking {
        val result = bindWith(
            submit = HttpStatusCode.BadRequest to errorJson("SOMETHING_NEW", "future"),
        )

        val failure = assertIs<BindResult.Failure>(result)
        val protocol = assertIs<BindError.Protocol>(failure.error)
        assertEquals("SOMETHING_NEW", protocol.code, "未知码原样保留，便于排障")
        assertEquals("future", protocol.message)
        Unit
    }

    /**
     * `INVALID_ARGUMENT`（`schema/errors.json:12`，HTTP 400）。
     *
     * core 在 `bind.py:370`（解不开信封）、`app.py:789-796`（body 不是 JSON object）、
     * `app.py:1533`（未知字段）都会抛它。修之前客户端没有这条，会落进 `Protocol(code=...)`
     * 那条兜底 —— 调用方拿不到「是我们发错了」这个信号。
     */
    @Test
    fun invalidArgumentMapsToItsOwnError() = runBlocking {
        val flow = scriptedCore(
            info = HttpStatusCode.BadRequest to errorJson("INVALID_ARGUMENT", "envelope malformed"),
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = null,
        )

        assertEquals(BindResult.Failure(BindError.InvalidArgument), result)
        Unit
    }

    /** 没有 `code` 字段的裸 400 也要认成 [BindError.InvalidArgument]，不能落进 Protocol。 */
    @Test
    fun aBare400WithoutACodeStillMeansInvalidArgument() = runBlocking {
        val flow = scriptedCore(
            info = HttpStatusCode.BadRequest to "not json at all",
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = null,
        )

        assertEquals(BindResult.Failure(BindError.InvalidArgument), result)
        Unit
    }

    /**
     * **P0-2 回归 · 中间人换 `kex_pub`**。
     *
     * 这是 `hello_sig` 存在的唯一理由，也是复审用探针实测跑通的那条链：
     *
     * 1. 攻击者转发 `/admin/bind/info`，`core_pub` / `fp8` **全真**（所以指纹自证和 URI
     *    的 `fp` pin 都通过）；
     * 2. 只把 `kex_pub` 换成攻击者自己的 X25519 公钥；
     * 3. 客户端若照单全收，就会用攻击者的密钥加密密码 —— 攻击者解出明文。
     *
     * 修之前这条会返回 `Success`。现在 `hello_sig` 覆盖了 `kex_pub`，签名必须对不上。
     */
    @Test
    fun aMitmThatSwapsKexPubIsRejectedByHelloSig() = runBlocking {
        val paths = mutableListOf<String>()
        val attackerKex = newX25519KeyPair().first
        // core_pub / fp8 都是真的（真 core 签的），只有 kex_pub 被换。
        // 真 core 签的是**真** kex_pub；攻击者把响应里的 kex_pub 换成自己的，签名原样转发。
        val flow = scriptedCore(
            info = HttpStatusCode.OK to infoJson(kexPub = attackerKex, signedKexPub = serverKexPub),
            onRequest = { paths += it.url.encodedPath },
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,          // 二维码里钉的是真 fp8 —— 照样能过
        )

        val failure = assertIs<BindResult.Failure>(result, "换 kex_pub 必须被拒，实际 $result")
        val protocol = assertIs<BindError.Protocol>(failure.error, "应报协议不符（hello_sig），实际 ${failure.error}")
        assertTrue(
            protocol.message.contains("hello_sig"),
            "错误信息要指明是 hello_sig 验不过，实际：${protocol.message}",
        )
        assertEquals(listOf("/admin/bind/info"), paths, "验签失败时不许把密码发出去")
        Unit
    }

    /**
     * 同上，但换的是 `challenge` —— `hello_sig` 也覆盖它。
     *
     * 单独一条的理由：`kex_pub` 与 `challenge` 是签名里两个独立的段，只测一个不能证明
     * 另一个也被钉住（比如拼接时漏掉一段，只测 kex_pub 会漏）。
     */
    @Test
    fun aMitmThatSwapsTheChallengeIsRejectedByHelloSig() = runBlocking {
        val attackerChallenge = ByteArray(AdminBindCrypto.CHALLENGE_LEN) { 0x33 }
        // 同样：签的是真 challenge，发的是被换过的。
        val flow = scriptedCore(
            info = HttpStatusCode.OK to infoJson(
                challengeValue = attackerChallenge,
                signedChallenge = challenge,
            ),
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,
        )

        val failure = assertIs<BindResult.Failure>(result)
        assertIs<BindError.Protocol>(failure.error, "换 challenge 必须被拒，实际 ${failure.error}")
        Unit
    }

    /** 换了 `kex_pub` 但攻击者用**自己的**密钥重签 —— 只能靠 `core_pub` 挡住。 */
    @Test
    fun aSelfConsistentForgedHelloIsRejectedBecauseCorePubIsPinned() = runBlocking {
        // 攻击者自造一套完整身份：自己的 Ed25519 密钥签自己的包，内部完全自洽。
        val attackerEd = CryptographyProvider.Default.get(EdDSA)
            .keyPairGenerator(EdDSA.Curve.Ed25519).generateKey()
        val attackerCorePub = attackerEd.publicKey.encodeToByteArray(EdDSA.PublicKey.Format.RAW)
        val attackerKex = newX25519KeyPair().first
        val attackerChallenge = ByteArray(AdminBindCrypto.CHALLENGE_LEN) { 0x44 }

        // 攻击者按 core 的格式签一条**合法**的 hello_sig。
        val msg = listOf(
            "vade-bind-hello-v1",
            Base64.Default.encode(attackerKex),
            Base64.Default.encode(attackerChallenge),
            hexOfSha256(ticket),
            host,
        ).joinToString("\n").encodeToByteArray()
        val forgedSig = attackerEd.privateKey.signatureGenerator().generateSignature(msg)

        // 但响应里的 fp8 必须与 attackerCorePub 自洽，否则会先被 fp8 自证拦下 —— 攻击者
        // 当然会算对。真正的防线是 URI 里钉的真 fp8。
        val attackerFp8 = hexOfSha256Bytes(attackerCorePub).take(16)
        val flow = scriptedCore(
            info = HttpStatusCode.OK to infoJson(
                fp8Value = attackerFp8,
                corePubValue = attackerCorePub,
                kexPub = attackerKex,
                challengeValue = attackerChallenge,
            ),
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,   // 真 core 的 fp8
        )

        // 攻击者的包内部自洽（fp8 是它自己 core_pub 的哈希），所以**不会**在 fp8 自证那步
        // 失败；挡下它的是 URI 里钉的真 fp8（FingerprintMismatch），或在验签之前/之后的
        // 任一环节。这里只要求「必须失败」，并断言不是 Success。
        val failure = assertIs<BindResult.Failure>(result, "自洽的伪造身份必须被挡下，实际 $result")
        val err = failure.error
        val protocolErr = err as? BindError.Protocol
        assertTrue(
            err == BindError.FingerprintMismatch || protocolErr?.message?.contains("hello_sig") == true,
            "应是指纹不符或 hello_sig 验不过，实际：$err",
        )
        Unit
    }

    /** `setup_required` 必须透传到调用方（P1-1）—— 首次初始化与 step-up 的密码语义不同。 */
    @Test
    fun setupRequiredIsSurfacedOnSuccess() = runBlocking {
        val firstTime = bindWith(info = HttpStatusCode.OK to infoJson(setupRequired = true))
        val success = assertIs<BindResult.Success>(firstTime)
        assertTrue(success.session.setupRequired, "首次初始化必须告诉调用方")

        val again = bindWith(info = HttpStatusCode.OK to infoJson(setupRequired = false))
        assertFalse(assertIs<BindResult.Success>(again).session.setupRequired, "step-up 不是首次")
        Unit
    }

    /**
     * URI 里的 `fp`（二维码带来，可信）与响应里的 `fp8` 不符 → 中止。
     *
     * 注意这里响应里的 `fp8` 本身是**自洽**的（就是 `core_pub` 的哈希），不符的是 URI 里的
     * `expectedFp8`。这才是「扫的码和连上的 core 不是同一台」。
     */
    @Test
    fun aPinnedFingerprintMismatchAbortsBeforeTheSecondRequest() = runBlocking {
        val paths = mutableListOf<String>()
        val flow = scriptedCore(
            info = HttpStatusCode.OK to infoJson(),
            onRequest = { paths += it.url.encodedPath },
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = "0123456789abcdef",
        )

        assertEquals(BindResult.Failure(BindError.FingerprintMismatch), result)
        assertEquals(listOf("/admin/bind/info"), paths, "指纹不符时不许提交密码封装")
    }

    /**
     * **P0 回归**：`fp8` 必须真的是 `SHA-256(core_pub)[:16]`（`identity.py:92`）。
     *
     * 修之前这里只比「URI 的 fp」和「响应的 fp8」两个**服务端可控字符串** —— 中间人同时
     * 伪造 `fp8` 与 `kex_pub` 就能过，指纹钉形同虚设。现在必须拿 `core_pub` 重算。
     *
     * 这条测试造一个**自洽的假身份**：`core_pub` 是攻击者的公钥，`fp8` 也按它算 ——
     * 响应内部完全自洽，只有「URI 里钉的 fp 属于真 core」这一层能挡住。
     */
    @Test
    fun aResponseWhoseFp8DoesNotMatchItsOwnCorePubIsRejected() = runBlocking {
        val paths = mutableListOf<String>()
        // 攻击者公钥 + 声称的 fp8 是**真 core 的** fp8 → 内部矛盾，必须拒。
        val attackerCorePub = ByteArray(32) { 0x5A }
        val flow = scriptedCore(
            info = HttpStatusCode.OK to infoJson(corePubValue = attackerCorePub, fp8Value = fp8),
            onRequest = { paths += it.url.encodedPath },
        )

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,
        )

        assertTrue(
            result is BindResult.Failure,
            "fp8 与 core_pub 不符必须在 info 阶段就失败，实际：$result",
        )
        assertEquals(listOf("/admin/bind/info"), paths, "指纹自证失败时不许提交密码封装")
        Unit
    }

    // ========================================================= ⑥ Network / Protocol

    @Test
    fun aTransportFailureMapsToNetworkNotProtocol() = runBlocking {
        val engine = MockEngine { throw IllegalStateException("connection reset by peer") }
        val flow = AdminBindFlow(http = HttpClient(engine), nowSeconds = { fixedNow })

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,
        )

        val failure = assertIs<BindResult.Failure>(result)
        val network = assertIs<BindError.Network>(failure.error, "传输失败不是协议不符")
        assertTrue(network.message.contains("connection reset"), "保留底层原因，便于排障")
        // 这个 engine 对**每一个**请求都抛，所以失败的是第一跳 —— 必须标 BeforeBind，
        // 否则用户会被那句「别重试」劝退，而实际上 core 连 ticket 都没看见。
        assertEquals(
            BindError.Network.Stage.BeforeBind,
            network.stage,
            "第一跳失败 = core 没看到 ticket，重试安全",
        )
        Unit
    }

    // ============================================== ⑦ 两跳的传输失败不是一回事

    /**
     * 第一跳：`/admin/bind/info` 就失败了。
     *
     * 这一跳**不消费 ticket**（`/admin/bind` 从未发出），所以重试是安全的。文案必须真的说
     * 「重试」，并且小标题仍是「绑定没有成功」—— 这是一个已确定的结局。
     *
     * 但「重试安全」不等于「没连上 core」：超时与首跳应答读到一半断掉都在这一跳，而那时 core
     * 明明在。所以标题是中性句，下一步也不再让用户去查「core 是否在运行」—— 见
     * `AdminBindFormTest.theBeforeBindCopyNeverClaimsTheCoreIsUnreachable`。
     */
    @Test
    fun aTransportFailureBeforeBindIsSafelyRetryable() = runBlocking {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/admin/bind/info" ->
                    throw IOException("Connection refused: 192.168.1.10:8444")
                "/admin/bind" -> throw AssertionError("第一跳失败就不该发第二跳")
                else -> throw AssertionError("unexpected path: ${request.url.encodedPath}")
            }
        }
        val flow = AdminBindFlow(http = HttpClient(engine), nowSeconds = { fixedNow })

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,
        )

        val failure = assertIs<BindResult.Failure>(result)
        val network = assertIs<BindError.Network>(failure.error)
        assertEquals(
            BindError.Network.Stage.BeforeBind,
            network.stage,
            "第一跳失败：ticket 没被消费，重试安全",
        )
        assertTrue(network.message.contains("Connection refused"), "保留传输层原话：${network.message}")

        // 文案：这里**可以**直接让用户重试，因为那句话是真的。
        val nextStep = adminBindErrorNextStep(network)
        assertTrue(nextStep.contains("重试"), "第一跳失败要直接说可以重试：$nextStep")
        assertTrue(nextStep.contains("地址"), "先查地址 / 端口：$nextStep")
        assertEquals("绑定没有成功", adminBindErrorSectionLabel(network), "这一跳是确定的失败")
        Unit
    }

    /**
     * 第二跳：`/admin/bind` **已经发出**，响应在回程丢了。
     *
     * 这是本棒要修的那个缺陷：core 可能已经消费掉 ticket、把这台设备登记进 5 台上限里，只是回复
     * 丢了。所以它**不是**「失败」，而是「结果未知」—— 文案不能说「重试」，否则用户会拿一个可能
     * 已用掉的码去撞 `BIND_UNAUTHORIZED`，页面再说「密码不对 / 码已用过」，而两者其实都是对的。
     */
    @Test
    fun aTransportFailureAfterBindWasSentIsUnknownNotFailed() = runBlocking {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/admin/bind/info" -> respond(
                    content = infoJson(),
                    status = HttpStatusCode.OK,
                    headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
                )
                // 请求已经到 engine 了（core 会收到它），但回程断了。
                "/admin/bind" -> throw IOException("Connection reset by peer")
                else -> throw AssertionError("unexpected path: $path")
            }
        }
        val flow = AdminBindFlow(http = HttpClient(engine), nowSeconds = { fixedNow })

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,
        )

        val failure = assertIs<BindResult.Failure>(result)
        val network = assertIs<BindError.Network>(failure.error)
        assertEquals(
            BindError.Network.Stage.AfterBindSent,
            network.stage,
            "第二跳失败：ticket 可能已被 core 消费，结果未知",
        )
        assertEquals(
            listOf("/admin/bind/info", "/admin/bind"),
            paths,
            "前提：第二跳真的发出去了（否则这条测的不是 AfterBindSent）",
        )

        // 小标题与标题都不能说「失败 / 没有成功」。
        assertEquals("结果未知", adminBindErrorSectionLabel(network))
        val headline = adminBindErrorHeadline(network)
        assertTrue(headline.contains("没收到回复"), "只能说没收到回复：$headline")
        assertFalse(headline.contains("绑定失败"), "结果未知不能说成绑定失败：$headline")
        assertFalse(headline.contains("网络不通"), "这一跳网络是通的（请求发出去了）：$headline")

        // 下一步：必须点名「不要直接重试」，并且除了那句否定之外**没有**任何「重试」字样 ——
        // 「才可以用同一个码重试」这种条件句会被读成许可，所以文案里改成了「再试一次」。
        val nextStep = adminBindErrorNextStep(network)
        assertTrue(nextStep.contains("不要直接重试"), nextStep)
        assertTrue(nextStep.contains("管理面"), "先把用户送去管理面确认设备列表：$nextStep")
        assertFalse(
            nextStep.replace("不要直接重试", "").contains("重试"),
            "「重试」只允许出现在否定句里：$nextStep",
        )
        // 与第一跳的下一步必须不同：同一句话在两跳里说，等于把区别抹平。
        assertNotEquals(
            adminBindErrorNextStep(
                BindError.Network("x", BindError.Network.Stage.BeforeBind),
            ),
            nextStep,
        )
        Unit
    }

    @Test
    fun aMalformedInfoResponseIsProtocolNotNetwork() = runBlocking {
        // 200，但缺 kex_pub / challenge / fp8：这是 core 侧契约问题，重试没有意义。
        val result = bindWith(info = HttpStatusCode.OK to """{"setup_required":false}""")

        val failure = assertIs<BindResult.Failure>(result)
        assertIs<BindError.Protocol>(failure.error)
        Unit
    }

    /**
     * 2xx 但响应体读不出会话：**core 已经绑成功了**，只是本机读不懂回复。
     *
     * 这一条原来断言 [BindError.Protocol]（b12 及以前）。那是错的：core 用 2xx 表示 ticket 已
     * 消费、设备已登记、token 已签发；把它报成 Protocol 会让页面说「绑定没有成功 / 确认这个地址
     * 上跑的是 Vade core」—— 用户会去查一个根本没问题的地址，下次拿同一个码重试还会得到
     * 「码已用过」。b13 起它必须是 [BindError.BoundButUnreadable]。
     */
    @Test
    fun aMalformedBindSuccessBodyIsBoundButUnreadableNotProtocol() = runBlocking {
        val result = bindWith(submit = HttpStatusCode.OK to """{"device_id":"dev_01"}""")

        val failure = assertIs<BindResult.Failure>(result)
        assertFalse(
            failure.error is BindError.Protocol,
            "2xx 解析失败不是 Protocol（core 已经绑成功了），实际 ${failure.error}",
        )
        val unreadable = assertIs<BindError.BoundButUnreadable>(failure.error)
        assertEquals("响应缺字段 'label'", unreadable.detail, "保留解析失败的具体原因，便于排障")
        assertFalse(unreadable.setupRequired, "默认夹具是 step-up（setup_required=false）")
        Unit
    }

    /**
     * P2-6：首绑（`setup_required = true`）时 core 在设备入册**之前**就写下了 `admin.json`
     * （`core/vade/admin/bind.py:279-283`：先 `begin_initialize_bound`，再 `devices.add`）——
     * 密码那一步已经提交，不随「本机读不懂回复」回滚（回滚只覆盖入册 / 发 token 抛异常那条路，
     * 而 2xx 说明整笔事务跑完了）。
     *
     * 所以这个标志必须在**失败**里也带下去：`BoundButUnreadable` 的 detail 里没有它，绑定又已经
     * 结束，之后再没有第二次机会问 core。丢了它，卡片就只会说「删设备、取新码」，用户换个密码
     * 重绑，得到「密码不对」。
     */
    @Test
    fun aFirstBindThatCannotBeReadCarriesTheSetupFlagSoTheCopyCanWarnAboutThePassword() = runBlocking {
        val result = bindWith(
            info = HttpStatusCode.OK to infoJson(setupRequired = true),
            submit = HttpStatusCode.OK to """{"device_id":"dev_01"}""",
        )

        val failure = assertIs<BindResult.Failure>(result)
        val unreadable = assertIs<BindError.BoundButUnreadable>(failure.error)
        assertTrue(
            unreadable.setupRequired,
            "首绑读不懂回复时密码已经在 core 侧生效，flag 不能丢",
        )
        val nextStep = adminBindErrorNextStep(unreadable)
        assertTrue(nextStep.contains("密码"), "首绑的下一步必须说清密码：$nextStep")
        assertTrue(nextStep.contains("已经生效"), "要说「已经生效」，不是「可能生效」：$nextStep")

        // 同一夹具里的 step-up：用户输的是已有密码，一个字都不许提密码。
        val stepUp = bindWith(submit = HttpStatusCode.OK to """{"device_id":"dev_01"}""")
        val stepUpUnreadable = assertIs<BindError.BoundButUnreadable>(
            assertIs<BindResult.Failure>(stepUp).error,
        )
        assertFalse(stepUpUnreadable.setupRequired, "默认夹具是 step-up")
        assertFalse(
            adminBindErrorNextStep(stepUpUnreadable).contains("密码"),
            "step-up 时密码没变，提它就是假消息",
        )
        Unit
    }

    /**
     * T4-1：**200 但 body 是垃圾**时，绝不能报成一次「绑定没有成功」。
     *
     * MockEngine 的第二跳返回 200 + `{"garbage": 1}`。断言三件事：
     * 1. 失败类型是 [BindError.BoundButUnreadable]，不是 [BindError.Protocol]；
     * 2. 小标题不含「绑定没有成功」（core 已经绑上了）；
     * 3. 技术上确实走完了两跳（否则测的不是这个位置）。
     */
    @Test
    fun aSuccessStatusWithAnUnreadableBodyIsNotReportedAsAFailure() = runBlocking {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            paths += path
            val body = when (path) {
                "/admin/bind/info" -> infoJson()
                "/admin/bind" -> """{"garbage": 1}"""
                else -> throw AssertionError("unexpected path: $path")
            }
            respond(
                content = body,
                status = HttpStatusCode.OK,
                headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
            )
        }
        val flow = AdminBindFlow(http = HttpClient(engine), nowSeconds = { fixedNow })

        val result = flow.bind(
            host = host,
            ticket = ticket,
            password = password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = fp8,
        )

        assertEquals(
            listOf("/admin/bind/info", "/admin/bind"),
            paths,
            "前提：两跳都真的发出了（ticket 才会被消费、设备才会被登记）",
        )
        val failure = assertIs<BindResult.Failure>(result)
        assertFalse(
            failure.error is BindError.Protocol,
            "core 已经绑成功（2xx），不许报成 Protocol：${failure.error}",
        )
        val unreadable = assertIs<BindError.BoundButUnreadable>(failure.error)
        assertTrue(unreadable.detail.contains("device_id"), "细节要指向缺失的字段：${unreadable.detail}")

        val label = adminBindErrorSectionLabel(unreadable)
        assertFalse(label.contains("绑定没有成功"), "小标题不许说「绑定没有成功」：$label")
        assertTrue(label.contains("已绑定"), "要说清 core 侧已经绑定：$label")
        Unit
    }

    // =============================================================== ⑦ 不泄漏 token

    @Test
    fun bindSessionToStringNeverContainsAnyToken() {
        val session = BindSession(
            deviceId = "dev_01",
            label = "device",
            accessToken = "acc_RAW_SECRET",
            refreshToken = "ref_RAW_SECRET",
            expiresIn = 900,
            csrfToken = "csrf_RAW_SECRET",
        )

        val text = session.toString()

        assertFalse(text.contains("acc_RAW_SECRET"), "access token 不能进 toString")
        assertFalse(text.contains("ref_RAW_SECRET"), "refresh token 不能进 toString")
        assertFalse(text.contains("csrf_RAW_SECRET"), "csrf token 不能进 toString")
        assertTrue(text.contains("<redacted>"), "被抹掉的位置要有可见标记")
        assertTrue(text.contains("dev_01"), "非秘密字段保留，便于排障")
    }

    @Test
    fun adminTokensToStringNeverContainsAnyToken() {
        val tokens = AdminTokens(
            endpoint = testEndpoint,
            deviceId = "dev_01",
            accessToken = "acc_RAW_SECRET",
            refreshToken = "ref_RAW_SECRET",
            expiresAtEpochSeconds = fixedNow + 900,
        )

        val text = tokens.toString()

        assertFalse(text.contains("acc_RAW_SECRET"))
        assertFalse(text.contains("ref_RAW_SECRET"))
        assertTrue(text.contains("<redacted>"))
    }

    // ============================================================ ⑧ TokenStore

    private fun storedSnapshot(): Map<String, String> =
        (Preferences.store as InMemoryPreferenceStore).snapshot()

    private fun storedSession(
        access: String = "acc_store_token_1",
        refresh: String = "ref_store_token_1",
        expiresIn: Long = 900,
    ): BindSession = BindSession(
        deviceId = "dev_store_1",
        label = "device",
        accessToken = access,
        refreshToken = refresh,
        expiresIn = expiresIn,
        csrfToken = "csrf_store_token_1",
    )

    @Test
    fun storeWritesAllKeysWithAnAbsoluteExpiry() {
        val session = storedSession()

        val stored = AdminTokenStore.store(session, endpoint = testEndpoint, nowSeconds = 1_000L)

        assertEquals(1_900L, stored.expiresAtEpochSeconds, "过期时间 = 绑定时刻 + expires_in")
        assertEquals(
            mapOf(
                // P1-6 新增：凭据必须记住它属于哪台 core，否则换地址会把旧 token 发出去。
                AdminTokenStore.KEY_ENDPOINT to testEndpoint,
                AdminTokenStore.KEY_DEVICE_ID to "dev_store_1",
                AdminTokenStore.KEY_ACCESS_TOKEN to "acc_store_token_1",
                AdminTokenStore.KEY_REFRESH_TOKEN to "ref_store_token_1",
                AdminTokenStore.KEY_EXPIRES_AT to "1900",
            ),
            storedSnapshot(),
            "这五个键是一份记录，键名是已发布的契约",
        )
    }

    @Test
    fun storedTokensReadBackEqual() {
        val session = storedSession()

        AdminTokenStore.store(session, endpoint = testEndpoint, nowSeconds = 1_000L)

        assertEquals(
            AdminTokens(
                endpoint = testEndpoint,
                deviceId = "dev_store_1",
                accessToken = "acc_store_token_1",
                refreshToken = "ref_store_token_1",
                expiresAtEpochSeconds = 1_900L,
            ),
            AdminTokenStore.load(),
        )
        assertEquals("acc_store_token_1", AdminTokenStore.accessToken())
    }

    @Test
    fun isExpiredIsInclusiveAtTheBoundary() {
        val tokens = assertNotNull(AdminTokenStore.store(storedSession(), endpoint = testEndpoint, nowSeconds = 1_000L))

        assertFalse(tokens.isExpired(1_899L))
        assertTrue(tokens.isExpired(1_900L), "到点即过期")
        assertTrue(tokens.isExpired(1_901L))
    }

    @Test
    fun aPartialRecordReadsAsNothing() {
        // 只写 access token：这要么是写了一半，要么是被人改过；不能当有效会话。
        Preferences.write(AdminTokenStore.KEY_ACCESS_TOKEN, "acc_orphan")

        assertNull(AdminTokenStore.load())
        assertNull(AdminTokenStore.accessToken(), "缺 device_id/refresh/expiry 的 token 不许溜进 AdminClient")
    }

    @Test
    fun aCorruptExpiryReadsAsNothing() {
        AdminTokenStore.store(storedSession(), endpoint = testEndpoint, nowSeconds = 1_000L)
        Preferences.write(AdminTokenStore.KEY_EXPIRES_AT, "not-a-number")

        assertNull(AdminTokenStore.load())
    }

    @Test
    fun clearRemovesAllFourKeys() {
        AdminTokenStore.store(storedSession(), endpoint = testEndpoint, nowSeconds = 1_000L)
        assertNotNull(AdminTokenStore.load())

        AdminTokenStore.clear()

        assertNull(AdminTokenStore.load())
        assertTrue(storedSnapshot().isEmpty(), "clear 要删键，不是写空串")
    }

    @Test
    fun clearOnAnEmptyStoreIsHarmless() {
        AdminTokenStore.clear()

        assertNull(AdminTokenStore.load())
        assertTrue(storedSnapshot().isEmpty())
    }

    // ---------------------------------------------------------------- helpers
    /**
     * 请求实际会带上的 Content-Type。
     *
     * Ktor 把 `contentType(...)` 记在 `OutgoingContent.contentType` 上，**不一定**复制进
     * `HttpRequestData.headers`（MockEngine 看到的就是这样）。只看 header 会把一个正确的
     * 请求判成“没有 Content-Type”，所以先读 body 的 contentType，再退回 header。
     */
    private fun contentTypeOf(request: HttpRequestData): String? =
        request.body.contentType?.withoutParameters()?.toString()
            ?: request.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim()

    // ==================================================== P1-6 · token 绑 endpoint

    /**
     * **换管理面地址后，旧 token 不许发出去**。
     *
     * `AdminClient` 的 `tokenProvider` 是无参 lambda，拿不到 baseUrl。修之前
     * `AdminTokenStore::accessToken` 会把 core A 的 `acc_…` 原样发给 core B —— 一份还能
     * 用 15 分钟的凭据被交给了另一台机器。
     */
    @Test
    fun aTokenIssuedForOneEndpointIsNotHandedToAnother() = runBlocking {
        AdminTokenStore.store(storedSession(), endpoint = testEndpoint, nowSeconds = 1_000L)

        assertEquals(
            "acc_store_token_1",
            AdminTokenStore.accessTokenFor(testEndpoint),
            "同一地址必须能取到",
        )
        assertNull(
            AdminTokenStore.accessTokenFor("https://10.0.0.9:8444"),
            "换了地址就不许再给 token",
        )
        Unit
    }

    /** 老记录没有 endpoint 键时按「未绑定」处理 —— 无法判断它属于谁，宁可重绑。 */
    @Test
    fun aRecordWithoutEndpointIsTreatedAsNotBound() = runBlocking {
        // 模拟老版本写下的四个键（没有 endpoint）。
        Preferences.write(AdminTokenStore.KEY_DEVICE_ID, "dev_01")
        Preferences.write(AdminTokenStore.KEY_ACCESS_TOKEN, "acc_legacy")
        Preferences.write(AdminTokenStore.KEY_REFRESH_TOKEN, "ref_legacy")
        Preferences.write(AdminTokenStore.KEY_EXPIRES_AT, "9999999999")

        assertNull(AdminTokenStore.load(), "缺 endpoint 的旧记录必须当未绑定")
        assertNull(AdminTokenStore.accessToken(), "同上，不许把来历不明的 token 交出去")
        Unit
    }

    /** `clear()` 连 endpoint 一起清，避免留下「有地址没凭据」的半条记录。 */
    @Test
    fun clearRemovesTheEndpointToo() = runBlocking {
        AdminTokenStore.store(storedSession(), endpoint = testEndpoint, nowSeconds = 1_000L)
        assertNotNull(AdminTokenStore.load())

        AdminTokenStore.clear()

        assertNull(AdminTokenStore.load())
        assertNull(Preferences.read(AdminTokenStore.KEY_ENDPOINT), "endpoint 键也要清掉")
        Unit
    }

    // ============================================== P1-3 · 明文 http 只允许回环

    /**
     * 明文 http 只放行回环地址。
     *
     * 信封本身不提供身份认证（靠 `hello_sig` 钉 kex_pub），而明文信道上攻击者可以整段
     * 替换响应、连自洽的 hello_sig 一起伪造；ticket-only 路径连 fp 都没有先验。
     * core 自己也拒绝在非回环跑明文管理面（`server.py:70-86`）。
     */
    @Test
    fun plainHttpIsRejectedForNonLoopbackHostsBeforeAnyRequest() = runBlocking {
        val nonLoopback = listOf("192.168.1.5:8444", "core.example.com:8444", "[2001:db8::1]:8444")
        for (h in nonLoopback) {
            var calls = 0
            val flow = scriptedCore(onRequest = { calls += 1 })

            val result = flow.bind(
                host = h,
                ticket = ticket,
                password = password,
                deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
                scheme = "http",
            )

            val failure = assertIs<BindResult.Failure>(result, "http + '$h' 必须被拒，实际 $result")
            assertIs<BindError.Protocol>(failure.error)
            assertEquals(0, calls, "'$h' 一个请求都不许发")
        }
        Unit
    }

    /**
     * 回环地址允许明文 http（core 的 `admin_host` 默认就是 127.0.0.1）。
     *
     * 注意每个 host 都要单独签 `hello_sig` —— 签名覆盖 `admin_host`，用别的 host 的签名
     * 会先被验签拦下，那就测不到 scheme 校验了。
     */
    @Test
    fun plainHttpIsAllowedOnLoopback() = runBlocking {
        for (h in listOf("127.0.0.1:8444", "localhost:8444", "[::1]:8444")) {
            val flow = scriptedCore(
                info = HttpStatusCode.OK to infoJson(adminHostValue = h),
            )
            val result = flow.bind(
                host = h,
                ticket = ticket,
                password = password,
                deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
                scheme = "http",
            )
            assertIs<BindResult.Success>(result, "回环 + http 应当放行（$h），实际 $result")
        }
        Unit
    }

}
