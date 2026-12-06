package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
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
import io.ktor.http.content.TextContent
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import vade.ui.skin.InMemoryPreferenceStore
import vade.ui.skin.Preferences
import vade.ui.testutil.IsolatedPreferencesTest

/**
 * B8 · [AdminBindFlow] 与 [AdminTokenStore] 的行为验收。
 *
 * 每条断言都落在**具体状态**上：解析结果的具体字段、`BindError` 的具体成员、请求的具体
 * URL/方法/header/body、以及内层 JSON 的具体值。没有“不崩就算过”的用例。
 *
 * ## 成功路径为什么要反向解包
 *
 * 只断言“发了两个 POST”证明不了信封是对的 —— 服务器（core）此刻不在测试里。所以
 * `/admin/bind` 的处理器扮演 core：用测试自己生成的 X25519 私钥 + `AdminBindCrypto.openEnvelope`
 * 把请求里的 `ct` 解开，再断言内层 JSON 的 `alg` / `device_pub` / `sig` / `ts` / `password`。
 * 这是 B7 信封契约与 B8 编排之间唯一真正的接缝，必须真的走一遍。
 *
 * ## 不启动 socket
 *
 * 全部用 `MockEngine`。`BindError.Network` 那条用一个直接抛异常的 engine 产生 —— 那正是
 * “传输层失败”在客户端的真实形态。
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
    private val corePub = ByteArray(32) { (it * 7 + 11).toByte() }

    /** `fp8 = SHA-256(core_pub)[:16]`，用生产同一个 provider 算，**不是写死的字面量**。 */
    private val fp8: String = runBlocking {
        val digest = CryptographyProvider.Default.get(SHA256).hasher().hash(corePub)
        digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }.take(16)
    }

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
        info: Pair<HttpStatusCode, String> = HttpStatusCode.OK to infoJson(),
        submit: Pair<HttpStatusCode, String> = HttpStatusCode.OK to sessionJson,
        now: Long = fixedNow,
        onRequest: (HttpRequestData) -> Unit = {},
    ): AdminBindFlow {
        val engine = MockEngine { request ->
            onRequest(request)
            val (status, body) = when (request.url.encodedPath) {
                "/admin/bind/info" -> info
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

    /** `POST /admin/bind/info` 的 200 响应（`app.py:1189-1195`）。 */
    private fun infoJson(
        fp8Value: String = fp8,
        kexPub: ByteArray = serverKexPub,
        challengeValue: ByteArray = challenge,
        corePubValue: ByteArray = corePub,
    ): String = buildJsonObject {
        put("core_pub", Base64.Default.encode(corePubValue))
        put("fp8", fp8Value)
        put("kex_pub", Base64.Default.encode(kexPub))
        put("challenge", Base64.Default.encode(challengeValue))
        put("setup_required", false)
        put("expires_at", fixedNow + 600)
        put("hello_sig", Base64.Default.encode(ByteArray(64) { 2 }))
    }.toString()

    private fun errorJson(code: String, message: String = "boom"): String = buildJsonObject {
        put("code", code)
        put("message", message)
        put("retriable", false)
    }.toString()

    private suspend fun bindWith(
        info: Pair<HttpStatusCode, String> = HttpStatusCode.OK to infoJson(),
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
    fun optionalParametersAreIgnoredButRequiredOnesAreRequired() {
        // schema 里 `tls` 是可选参数；本棒不用它，但不能因此拒绝一条合法的 URI。
        assertNotNull(
            parseBindUri("vade://bind?h=$host&fp=$fp8&t=$ticket&v=1&tls=0123456789abcdef"),
            "未知/可选参数应当被忽略",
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
    fun bindPostsInfoThenBindAndEncryptsTheContractPayload() = runBlocking {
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
        assertEquals(HttpMethod.Post, infoRequest.method)
        assertEquals(HttpMethod.Post, submitRequest.method)
        assertEquals("https://192.168.1.10:8444/admin/bind/info", infoRequest.url.toString())
        assertEquals("https://192.168.1.10:8444/admin/bind", submitRequest.url.toString())

        // ---- info：ticket 在 header、body 是 {}、不带 Origin --------------------
        assertEquals(ticket, infoRequest.headers["x-bind-ticket"], "info 的 ticket 必须走 header")
        // 诊断：core 的 preauth_gate 读的是 HTTP header（app.py:1045），
        // 而 Ktor 把 Content-Type 从 headers 挪到 body.contentType（探针实测：
        // 即使显式 header(...) 也读不到）。所以这里同时看两处，并把现场打进消息。
        val infoCt = contentTypeOf(infoRequest)
        assertEquals(
            "application/json",
            infoCt,
            "Content-Type 必须可读；现场：body.contentType=${infoRequest.body.contentType} " +
                "headers=${infoRequest.headers.entries().map { it.key to it.value }} " +
                "bodyClass=${infoRequest.body::class.simpleName}",
        )
        assertEquals("{}", requestBody(infoRequest))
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

    @Test
    fun aMalformedBindSuccessBodyIsProtocol() = runBlocking {
        val result = bindWith(submit = HttpStatusCode.OK to """{"device_id":"dev_01"}""")

        val failure = assertIs<BindResult.Failure>(result)
        assertIs<BindError.Protocol>(failure.error)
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
    fun storeWritesAllFourKeysWithAnAbsoluteExpiry() {
        val session = storedSession()

        val stored = AdminTokenStore.store(session, nowSeconds = 1_000L)

        assertEquals(1_900L, stored.expiresAtEpochSeconds, "过期时间 = 绑定时刻 + expires_in")
        assertEquals(
            mapOf(
                AdminTokenStore.KEY_DEVICE_ID to "dev_store_1",
                AdminTokenStore.KEY_ACCESS_TOKEN to "acc_store_token_1",
                AdminTokenStore.KEY_REFRESH_TOKEN to "ref_store_token_1",
                AdminTokenStore.KEY_EXPIRES_AT to "1900",
            ),
            storedSnapshot(),
            "四个键是一份记录，键名是已发布的契约",
        )
    }

    @Test
    fun storedTokensReadBackEqual() {
        val session = storedSession()

        AdminTokenStore.store(session, nowSeconds = 1_000L)

        assertEquals(
            AdminTokens(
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
        val tokens = assertNotNull(AdminTokenStore.store(storedSession(), nowSeconds = 1_000L))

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
        AdminTokenStore.store(storedSession(), nowSeconds = 1_000L)
        Preferences.write(AdminTokenStore.KEY_EXPIRES_AT, "not-a-number")

        assertNull(AdminTokenStore.load())
    }

    @Test
    fun clearRemovesAllFourKeys() {
        AdminTokenStore.store(storedSession(), nowSeconds = 1_000L)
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
}
