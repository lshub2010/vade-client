package vade.ui.pages.real

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.data.BlobByteSource
import vade.ui.data.RealSessionSource
import vade.ui.data.Sha256
import vade.ui.protocol.VadeClientConfig
import vade.ui.protocol.waitUntil
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 第 11 棒 · [RealAttachmentUploader] 对着**真 Ktor 栈**（`MockEngine`）跑 RFC-0004 §4 的
 * 分块协议。
 *
 * 为什么是 MockEngine 而不是又一个 `BlobHttpChannel` 假实现：本棒新增的是「HTTP + 凭据 +
 * base URL」这三件**只在这一层存在**的东西。用 mock client 跑，断言里能真的看到 method /
 * path / query / `Authorization` / `Content-Type` / 请求体字节 —— 这是 `BlobUploaderRealTest`
 * 的录制通道看不见的那一半。字节与摘要仍是真算的（`vade.ui.data.Sha256`）。
 *
 * [FakeCore] 不是「按脚本回包」，而是一个**记账**的小服务端：它按 core 的 `chunks.py`
 * 语义维护已收区间、校验 offset 是否落在 part_size 边界上、长度是否超分片，并把 begin 的
 * `offset_next` / HEAD 的 `received` 从同一份账算出来。于是「续传只补缺口」是被真的验证，
 * 而不是被断言里的常量对齐出来的。
 */

/** `respond` 的 JSON 便捷形态；顶层声明，FakeCore（非 inner 类）也能用。 */
private fun MockRequestHandleScope.json(status: Int, body: String): HttpResponseData =
    respond(
        content = body,
        status = HttpStatusCode.fromValue(status),
        headers = headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8"),
    )

class RealAttachmentUploaderTest {

    @Test
    fun changedNormalizedImageCannotOpenANativeUpload(): Unit = runBlocking {
        val core = FakeCore(size = 2, partSize = 1024)
        val expected = Sha256.hex(Sha256.digest(byteArrayOf(9, 1)))
        val pick = PendingAttachment("image.png", "image/png", 2, 1, 1, expected)
        assertFailsWith<UploadFailedException> { uploader(core, byteArrayOf(9, 2)).upload(pick, "current") {} }
        assertTrue(core.calls.isEmpty())
    }

    // ------------------------------------------------------------------ fake core

    /** 一次出网的完整指纹（断言 method/path/query/凭据/内容类型/字节都要看得见）。 */
    private data class Call(
        val method: String,
        val path: String,
        val offset: Long?,
        val authorization: String?,
        val contentType: String?,
        val bytes: ByteArray?,
        val json: String?,
    )

    private class FakeCore(
        private val size: Long,
        private val partSize: Long,
        private val fileId: String = "blb_real_1",
        private val token: String = "tok-real",
    ) {
        val calls = mutableListOf<Call>()
        private val received = mutableListOf<LongRange>()

        /** begin 回「去重命中」而不是开会话。 */
        var dedupe = false

        /** HEAD 是否给 body（真 core 的 body 常被 HTTP 服务端对 HEAD 抑制）。 */
        var headBody = true
        var headStatus = HttpStatusCode.OK

        /** 这个 offset 的 PUT 回 400（别的分片照收）。 */
        var failPartAt: Long? = null

        /** 不为 null 时，PUT 会先挂在这里（并发/取消用例的闸门）。 */
        var partGate: CompletableDeferred<Unit>? = null

        fun partOffsets(): List<Long> = calls.filter { it.method == "PUT" }.mapNotNull { it.offset }
        fun methods(): List<String> = calls.map { it.method }
        fun aborts(): Int = calls.count { it.method == "DELETE" }

        fun confirm(range: LongRange) {
            received += range
        }

        private fun merged(): List<LongRange> {
            val sorted = received.sortedBy { it.first }
            val out = mutableListOf<LongRange>()
            for (range in sorted) {
                if (out.isNotEmpty() && range.first <= out.last().last + 1) {
                    out[out.size - 1] = out.last().first..maxOf(out.last().last, range.last)
                } else {
                    out += range
                }
            }
            return out
        }

        private fun offsetNext(): Long {
            var cursor = 0L
            for (range in merged()) {
                if (range.first > cursor) break
                cursor = maxOf(cursor, range.last + 1)
            }
            return cursor
        }

        private fun rangesJson(): String =
            merged().joinToString(prefix = "[", postfix = "]") { "[${it.first},${it.last + 1}]" }

        private fun progressJson(): String {
            val confirmed = merged().sumOf { it.last + 1 - it.first }
            return """{"upload_id":"upl_1","size":$size,"part_size":$partSize,""" +
                """"received":${rangesJson()},"offset_next":${offsetNext()},""" +
                """"confirmed_bytes":$confirmed,"expires_at":1700000000000,"state":"open"}"""
        }

        private fun beginJson(status: Int): String {
            val confirmed = merged().sumOf { it.last + 1 - it.first }
            return """{"file_id":null,"upload_id":"upl_1","dedupe":false,"size":$size,""" +
                """"mime":"text/plain","pinned":false,"expires_at":1700000000000,""" +
                """"part_size":$partSize,"received":${rangesJson()},""" +
                """"offset_next":${offsetNext()},"confirmed_bytes":$confirmed,""" +
                """"max_bytes":104857600,"_status":$status}"""
        }

        private fun dedupeJson(): String =
            """{"file_id":"$fileId","upload_id":null,"dedupe":true,"size":$size,""" +
                """"mime":"text/plain","pinned":false,"expires_at":1700000000000,"part_size":$partSize}"""

        suspend fun handle(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData {
            val path = request.url.encodedPath
            val method = request.method.value
            val offset = request.url.parameters["offset"]?.toLongOrNull()
            val json = (request.body as? TextContent)?.text
            val bytes = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()
            // Ktor 把 Content-Type 挂在 body 的 `contentType` 上、渲染时才并进头部；
            // MockEngine 看到的正是渲染前的那一态，所以两处都要看。
            val declared = request.headers[HttpHeaders.ContentType]
                ?: request.body.contentType?.toString()?.substringBefore(';')?.trim()
            calls += Call(
                method = method,
                path = path,
                offset = offset,
                authorization = request.headers[HttpHeaders.Authorization],
                contentType = declared,
                bytes = bytes,
                json = json,
            )

            return when {
                method == "POST" && path == "/ui/blob" -> {
                    if (dedupe) {
                        scope.json(200, dedupeJson())
                    } else {
                        scope.json(if (offsetNext() > 0) 200 else 201, beginJson(201))
                    }
                }

                method == "HEAD" -> {
                    if (headStatus != HttpStatusCode.OK) {
                        if (headStatus == HttpStatusCode.NotFound) {
                            // core 的 404 带 C-04 错误体；客户端的映射依赖它，别回空 body。
                            scope.json(404, """{"code":"NOT_FOUND","message":"upload session expired"}""")
                        } else {
                            scope.respond("", headStatus)
                        }
                    } else if (!headBody) {
                        scope.respond("", HttpStatusCode.OK) // 服务端对 HEAD 抑制了 body
                    } else {
                        scope.json(200, progressJson())
                    }
                }

                method == "PUT" -> {
                    partGate?.await()
                    val start = assertNotNull(offset, "PUT must carry ?offset=")
                    val part = assertNotNull(bytes, "PUT must carry raw bytes")
                    // core 的两条硬规则：偏移落在分片边界、长度不超过 part_size。
                    assertEquals(0L, start % partSize, "offset $start is not on a part boundary")
                    assertTrue(part.size <= partSize, "part ${part.size} exceeds part_size $partSize")
                    if (failPartAt == start) {
                        scope.json(400, """{"code":"INVALID_ARGUMENT","message":"part rejected by core"}""")
                    } else {
                        confirm(start until start + part.size)
                        scope.json(200, progressJson())
                    }
                }

                method == "POST" && path.endsWith("/complete") -> scope.json(
                    201,
                    """{"file_id":"$fileId","sha256":"aa","size":$size,""" +
                        """"mime":"text/plain","name":"notes.txt","width":null,"height":null,""" +
                        """"pinned":false,"expires_at":1700000000000,"thumb":null,"status":"clean"}""",
                )

                method == "DELETE" -> scope.respond("", HttpStatusCode.NoContent)

                else -> scope.json(404, """{"code":"NOT_FOUND","message":"no such route"}""")
            }
        }
    }

    // -------------------------------------------------------------------- helpers

    private fun uploader(
        core: FakeCore,
        byteSource: BlobByteSource,
        token: String = "tok-real",
    ): RealAttachmentUploader {
        val engine = MockEngine { request -> core.handle(this, request) }
        val channel = KtorBlobChannel(
            baseUrl = "http://127.0.0.1:8444",
            credentials = BlobCredentials { token },
            http = HttpClient(engine),
        )
        return RealAttachmentUploader(byteSource, channel)
    }

    private fun uploader(core: FakeCore, bytes: ByteArray): RealAttachmentUploader =
        uploader(core, BlobByteSource { bytes })

    private fun attachment(
        name: String = "notes.txt",
        mime: String = "text/plain",
        size: Long,
        width: Int? = null,
        height: Int? = null,
    ) = PendingAttachment(name = name, mime = mime, sizeBytes = size, width = width, height = height)

    private fun bytes(count: Int): ByteArray = ByteArray(count) { (it * 31 % 251).toByte() }

    // ---------------------------------------------------------------- 1. 正常分片

    @Test
    fun chunkedUploadWalksPartsOnPartBoundariesAndReturnsTheFileId() = runBlocking {
        val payload = bytes(10)
        val core = FakeCore(size = 10, partSize = 4)
        val progress = mutableListOf<Float>()
        val uploader = uploader(core, payload)

        val fileId = uploader.upload(attachment(size = 10), "u-1") { progress += it }

        assertEquals("blb_real_1", fileId)
        // begin 的路由是 POST /ui/blob（不是 /ui/blob/upload —— core 的 ROUTES 表原话）。
        assertEquals("POST", core.calls.first().method)
        assertEquals("/ui/blob", core.calls.first().path)
        // 分片按 offset 升序、最后一片只有 2 字节。
        assertEquals(listOf(0L, 4L, 8L), core.partOffsets())
        assertEquals(listOf(4, 4, 2), core.calls.filter { it.method == "PUT" }.map { it.bytes!!.size })
        // complete 在最后一片之后。
        val complete = core.calls.last()
        assertEquals("POST", complete.method)
        assertEquals("/ui/blob/upload/upl_1/complete", complete.path)
        assertContains(complete.json.orEmpty(), "\"size\":10")
        // 进度：4/10、8/10，然后 1f（1f 只在成功返回前出现一次）。
        assertEquals(listOf(0.4f, 0.8f, 1f), progress)
        assertEquals(0, core.aborts())
    }

    @Test
    fun beginCarriesTheDeclaredDigestAndTheImageDimensions() = runBlocking {
        val payload = bytes(12)
        val core = FakeCore(size = 12, partSize = 4)
        val uploader = uploader(core, payload)

        uploader.upload(
            attachment(name = "IMG_0042.jpg", mime = "image/jpeg", size = 12, width = 2048, height = 1536),
            "u-img",
        ) { }

        val begin = assertNotNull(core.calls.first().json, "begin must be a JSON body")
        assertContains(begin, "\"kind\":\"image\"")
        assertContains(begin, "\"width\":2048")
        assertContains(begin, "\"height\":1536")
        assertContains(begin, "\"sha256\":\"${Sha256.hex(Sha256.digest(payload))}\"")
    }

    // ------------------------------------------------------------------ 2. 去重

    @Test
    fun dedupeHitMovesNoBytesAndReportsFullProgress() = runBlocking {
        val core = FakeCore(size = 10, partSize = 4)
        core.dedupe = true
        val progress = mutableListOf<Float>()

        val fileId = uploader(core, bytes(10)).upload(attachment(size = 10), "u-2") { progress += it }

        assertEquals("blb_real_1", fileId)
        assertEquals(listOf("POST"), core.methods(), "a dedupe hit must not PUT/HEAD/complete")
        assertEquals(listOf(1f), progress)
    }

    // ------------------------------------------------------------------ 3. 续传

    @Test
    fun headResumeSendsOnlyTheGapsAndStartsProgressFromTheServersBytes() = runBlocking {
        // 服务端已有 [0,4) 与 [8,10)：前缀只到 4，但 8..10 也已收。照 offset_next 重发会
        // 白传 4 个字节；HEAD 的 received 让本类只补 [4,8)。
        val core = FakeCore(size = 10, partSize = 4)
        core.confirm(0L until 4L)
        core.confirm(8L until 10L)
        val progress = mutableListOf<Float>()

        val fileId = uploader(core, bytes(10)).upload(attachment(size = 10), "u-3") { progress += it }

        assertEquals("blb_real_1", fileId)
        assertEquals(listOf(4L), core.partOffsets(), "only the gap [4,8) may be re-sent")
        assertEquals(4, core.calls.first { it.method == "PUT" }.bytes!!.size)
        // 起点是服务端已确认的 6 字节（0.6），不是 0。
        assertEquals(listOf(0.6f, 1f), progress)
        assertContains(core.calls.first { it.method == "HEAD" }.path, "/ui/blob/upload/upl_1")
    }

    @Test
    fun headWithSuppressedBodyFallsBackToBeginOffsetNext() = runBlocking {
        // 真 core 的 HEAD 会走 `_json` 写 body，但 HTTP 服务端对 HEAD 一律抑制 —— 这条路径
        // 是常态，必须靠 begin 的 offset_next 继续，而不是把上传判死。
        val core = FakeCore(size = 10, partSize = 4)
        core.confirm(0L until 8L)
        core.headBody = false
        val progress = mutableListOf<Float>()

        val fileId = uploader(core, bytes(10)).upload(attachment(size = 10), "u-4") { progress += it }

        assertEquals("blb_real_1", fileId)
        assertEquals(listOf(8L), core.partOffsets())
        assertEquals(2, core.calls.first { it.method == "PUT" }.bytes!!.size)
        assertEquals(listOf(0.8f, 1f), progress)
    }

    @Test
    fun headServerErrorAlsoFallsBackToBeginInsteadOfFailingTheUpload() = runBlocking {
        val core = FakeCore(size = 10, partSize = 4)
        core.confirm(0L until 8L)
        core.headStatus = HttpStatusCode.InternalServerError

        val fileId = uploader(core, bytes(10)).upload(attachment(size = 10), "u-5") { }

        assertEquals("blb_real_1", fileId)
        assertEquals(listOf(8L), core.partOffsets())
    }

    @Test
    fun headNotFoundFailsLoudlyAndStillAbortsTheSession() = runBlocking {
        // 会话在 begin 与 HEAD 之间过期/被 GC：不能当「没有进度信息」继续发分片
        // （那会在第一个 PUT 上再撞一次 404，白传一片）。
        val core = FakeCore(size = 10, partSize = 4)
        core.headStatus = HttpStatusCode.NotFound

        val failure = assertFailsWith<UploadFailedException> {
            uploader(core, bytes(10)).upload(attachment(size = 10), "u-6") { }
        }

        assertContains(failure.message.orEmpty(), "NOT_FOUND")
        assertTrue(core.partOffsets().isEmpty(), "no part may be sent after HEAD 404")
        assertEquals(1, core.aborts(), "the dead session must still be DELETEd (idempotent 204)")
    }

    // ------------------------------------------------------------------ 4. 失败中止

    @Test
    fun aRejectedPartAbortsTheSessionAndSurfacesTheCoreCode() = runBlocking {
        val core = FakeCore(size = 12, partSize = 4)
        core.failPartAt = 4L
        val progress = mutableListOf<Float>()

        val failure = assertFailsWith<UploadFailedException> {
            uploader(core, bytes(12)).upload(attachment(size = 12), "u-7") { progress += it }
        }

        assertContains(failure.message.orEmpty(), "INVALID_ARGUMENT")
        assertContains(failure.message.orEmpty(), "part rejected by core")
        assertEquals(1, core.aborts())
        assertEquals(
            "/ui/blob/upload/upl_1",
            core.calls.last { it.method == "DELETE" }.path,
        )
        assertTrue(1f !in progress, "a failed upload must never report 1f")
    }

    @Test
    fun cancellationAbortsTheSessionAndRethrowsInsteadOfFailing() = runBlocking {
        val core = FakeCore(size = 8, partSize = 4)
        core.partGate = CompletableDeferred()
        val uploader = uploader(core, bytes(8))

        val job = launch(Dispatchers.Default) {
            uploader.upload(attachment(size = 8), "u-8") { }
        }
        waitUntil { core.calls.any { it.method == "PUT" } }
        job.cancelAndJoin()

        waitUntil { core.aborts() == 1 }
        assertTrue(job.isCancelled)
        // 取消**之后**才发 DELETE —— 顺序是「先取消，再清服务端会话」，不是反过来。
        assertEquals("DELETE", core.methods().last())
    }

    @Test
    fun completeFailureAbortsAndNeverHandsBackAFileId() = runBlocking {
        val core = FakeCore(size = 4, partSize = 4)
        val engine = MockEngine { request ->
            if (request.method.value == "POST" && request.url.encodedPath.endsWith("/complete")) {
                respond(
                    content = """{"code":"INVALID_ARGUMENT","message":"recomputed sha256 does not match"}""",
                    status = HttpStatusCode.BadRequest,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            } else {
                core.handle(this, request)
            }
        }
        val channel = KtorBlobChannel(
            baseUrl = "http://127.0.0.1:8444",
            credentials = BlobCredentials { "tok-real" },
            http = HttpClient(engine),
        )
        val uploader = RealAttachmentUploader(BlobByteSource { bytes(4) }, channel)

        val failure = assertFailsWith<UploadFailedException> {
            uploader.upload(attachment(size = 4), "u-9") { }
        }
        assertContains(failure.message.orEmpty(), "INVALID_ARGUMENT")
        assertEquals(1, core.aborts())
    }

    // -------------------------------------------------------- 5. 凭据 / 内容类型

    @Test
    fun everyExchangeCarriesTheDeviceBearerAndTheContractContentType() = runBlocking {
        val core = FakeCore(size = 8, partSize = 4)
        uploader(core, BlobByteSource { bytes(8) }, token = "tok-abc")
            .upload(attachment(size = 8), "u-10") { }

        assertEquals(
            listOf("POST", "HEAD", "PUT", "PUT", "POST"),
            core.methods(),
            "the whole chain is begin → HEAD → parts → complete",
        )
        for (call in core.calls) {
            assertEquals("Bearer tok-abc", call.authorization, "${call.method} ${call.path} lost its bearer")
        }
        val byMethod = core.calls.groupBy { it.method }
        assertEquals("application/json", byMethod.getValue("POST").first().contentType, "begin/complete are JSON")
        assertEquals(
            "application/octet-stream",
            byMethod.getValue("PUT").first().contentType,
            "parts must be octet-stream (multipart/form is 415 by design)",
        )
    }

    // -------------------------------------------------------------- 6. 预检与形状

    @Test
    fun declaredSizeMismatchNeverTouchesTheNetwork() = runBlocking {
        val core = FakeCore(size = 10, partSize = 4)

        val failure = assertFailsWith<UploadFailedException> {
            // 声明 10 字节，实际只有 6：这个请求不该发出任何一帧。
            uploader(core, bytes(6)).upload(attachment(size = 10), "u-11") { }
        }

        assertContains(failure.message.orEmpty(), "INVALID_ARGUMENT")
        assertTrue(core.calls.isEmpty(), "no HTTP may happen for a request that cannot be valid")
    }

    @Test
    fun beginWithoutUploadIdOrDedupeIsAProtocolMismatch() = runBlocking {
        val engine = MockEngine {
            respond(
                content = """{"file_id":null,"upload_id":null,"dedupe":false,"size":4,"part_size":4}""",
                status = HttpStatusCode.Created,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val channel = KtorBlobChannel(
            baseUrl = "http://127.0.0.1:8444",
            credentials = BlobCredentials { "tok" },
            http = HttpClient(engine),
        )
        val uploader = RealAttachmentUploader(BlobByteSource { bytes(4) }, channel)

        val failure = assertFailsWith<UploadFailedException> {
            uploader.upload(attachment(size = 4), "u-12") { }
        }
        assertContains(failure.message.orEmpty(), "PROTOCOL_MISMATCH")
    }

    @Test
    fun theBaseUrlOnlyFollowsTheTlsFlagAndKeepsTheWsPort() {
        // /ui/blob* 与 /ws 是同一个监听器：scheme 由 tls 决定，host/port 一个字不改。
        assertEquals(
            "http://127.0.0.1:8444",
            RealAttachmentUploader.baseUrlOf(VadeClientConfig(host = "127.0.0.1", port = 8444)),
        )
        assertEquals(
            "https://core.example:9443",
            RealAttachmentUploader.baseUrlOf(
                VadeClientConfig(host = "core.example", port = 9443, tls = true),
            ),
        )
    }

    // ------------------------------------------------ 7. 没有选择器时的字节来源

    @Test
    fun noPickerByteSourceFailsBeforeAnyNetworkCallAndSaysWhy() = runBlocking {
        val core = FakeCore(size = 10, partSize = 4)

        val failure = assertFailsWith<UploadFailedException> {
            uploader(core, NoPickerByteSource).upload(attachment(size = 10), "u-13") { }
        }

        assertEquals(NoPickerByteSource.MESSAGE, failure.message)
        assertTrue(core.calls.isEmpty())
    }

    // ------------------------------------------------------------- 8. 空 body 的 HEAD

    @Test
    fun aCompletedSessionWithEveryRangeReceivedOnlyCompletes() = runBlocking {
        // 极端续传：HEAD 说全部都收到了（上一次上传其实已经传完，只是 complete 没发出去）。
        val core = FakeCore(size = 8, partSize = 4)
        core.confirm(0L until 8L)
        val progress = mutableListOf<Float>()

        val fileId = uploader(core, bytes(8)).upload(attachment(size = 8), "u-14") { progress += it }

        assertEquals("blb_real_1", fileId)
        assertTrue(core.partOffsets().isEmpty(), "nothing left to send")
        assertEquals(listOf(1f), progress)
        assertEquals("POST", core.calls.last().method)
        assertContains(core.calls.last().path, "/complete")
    }

    @Test
    fun headIsOnlyRequestedWithTheSessionIdItJustGot() = runBlocking {
        val core = FakeCore(size = 4, partSize = 4)
        uploader(core, bytes(4)).upload(attachment(size = 4), "u-15") { }

        val head = core.calls.first { it.method == "HEAD" }
        assertEquals("/ui/blob/upload/upl_1", head.path)
        assertNull(head.offset, "HEAD carries no offset query")
    }

    // ------------------------------------------------------------------- 9. 接线

    @Test
    fun realSourcesHandsTheChatARealUploaderWhoseByteSourceIsTheUnwiredPicker() = runBlocking {
        // 组合根那一行的回归：真源分支必须交出一个**真**上传器（不是 InMemory 假实现），
        // 而本棒没有选择器 ⇒ 它在发出任何 HTTP 之前就以「选文件需后续棒次」失败。
        val sources = assertNotNull(
            RealSources.of(RealSessionSource(host = "127.0.0.1", port = 8444), admin = null),
            "a RealSessionSource must wrap into RealSources",
        )
        try {
            val uploader = sources.uploader
            assertTrue(uploader is RealAttachmentUploader, "the real branch must not fall back to the fake")

            val failure = assertFailsWith<UploadFailedException> {
                uploader.upload(attachment(size = 4), "u-16") { }
            }
            assertEquals(NoPickerByteSource.MESSAGE, failure.message)
        } finally {
            sources.close()
        }
    }
}
