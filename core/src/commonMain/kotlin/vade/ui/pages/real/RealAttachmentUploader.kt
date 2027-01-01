package vade.ui.pages.real

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import vade.ui.chat.AttachmentUploader
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.chat.checkPickedImageDigest
import vade.ui.data.BlobByteSource
import vade.ui.data.BlobHttpChannel
import vade.ui.data.BlobHttpRequest
import vade.ui.data.BlobHttpResponse
import vade.ui.data.Sha256
import vade.ui.protocol.VadeClientConfig
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.VadeJson
import vade.ui.protocol.arr
import vade.ui.protocol.bool
import vade.ui.protocol.lng
import vade.ui.protocol.platformHttpClient
import vade.ui.protocol.str

/**
 * 第 11 棒 · 附件上传的**唯一凭据来源**：一次 `ui/blob.token` 换来的设备 Bearer。
 *
 * 形状是 `suspend` 的而不是 `String`，因为真凭据是**按需铸**的（`BlobUploadGate` 在
 * `expires_at` 前 30 s 内复用、越过余量就重铸，见 `data/BlobUploadCapability.kt`）；
 * 把 token 塞进构造参数会让一次上传拿着可能过期的凭据跑完整条链。生产形态是
 * `BlobCredentials { session.blobToken() }`（组合根唯一一处铸发点），测试注入常量。
 */
fun interface BlobCredentials {
    suspend fun token(): String
}

/**
 * `/ui/blob*` 六条路由的**真 HTTP 执行器**（RFC-0004 §4.1，与 `/ws` 同一个监听器）。
 *
 * 每条交换都带 `Authorization: Bearer <token>`（设备模式；cookie 模式要求
 * `__Host-ac_ui` + `Origin` + `Sec-Fetch-Site` + `x-vade-csrf` 四道闸，原生端拿不到，
 * 也不需要 —— `ui/blob.token` 铸的就是给这条通道用的）。凭据只在 [exchange] 的栈帧里
 * 存在：不进字段、不进 `toString`、不进异常文案。
 *
 * `Content-Type` 由调用方逐请求给定，且**必须**是 JSON 或 octet-stream —— core 的
 * `_require_content_type` 对 `multipart/form-data` / `text/plain` / 表单编码一律 415
 * （它们是 CORS simple request，会跳过保护 cookie 凭据的 preflight，§8.2）。
 *
 * 超时用协程级的 [withTimeout] 而不是 Ktor 的 `HttpTimeout`：`platformHttpClient()` 不装
 * 那个插件（装不上就等于每次构造都改全局客户端），而这里的语义只需要「一次交换不许
 * 无限挂着」。**只把自己的超时翻成 `TIMEOUT`**：外层作用域被取消时协程已不是 active，
 * 原样重抛，绝不把「页面切走了」误报成网络故障。
 */
class KtorBlobChannel(
    private val baseUrl: String,
    private val credentials: BlobCredentials,
    private val http: HttpClient = platformHttpClient(),
    private val requestTimeoutMs: Long = DEFAULT_BLOB_REQUEST_TIMEOUT_MS,
) : BlobHttpChannel {

    override suspend fun exchange(request: BlobHttpRequest): BlobHttpResponse {
        val token = credentials.token()
        val response = try {
            withTimeout(requestTimeoutMs) {
                http.request(baseUrl.trimEnd('/') + request.path) {
                    method = HttpMethod(request.method)
                    header(HttpHeaders.Authorization, "Bearer $token")
                    header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                    contentType(ContentType.parse(request.contentType))
                    when {
                        request.bytesBody != null -> setBody(request.bytesBody)
                        request.jsonBody != null -> setBody(request.jsonBody.toString())
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            // 外层被取消（页面切走 / 调用方自己的 withTimeout）→ 原样抛，不是网络故障。
            if (!currentCoroutineContext().isActive) throw timeout
            throw VadeException(
                VadeErrorCodes.TIMEOUT,
                "blob ${request.method} ${request.path} timed out after ${requestTimeoutMs}ms",
            )
        }
        val body = try {
            response.bodyAsBytes()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // HEAD 的响应体常被服务端抑制（uvicorn 对 HEAD 一律不发 body）：这里只有
            // 「读不到」这一种结论，交给上层按「没有进度信息」处理，不猜。
            ByteArray(0)
        }
        return BlobHttpResponse(status = response.status.value, body = body)
    }

    /** 关闭底层 [http]（默认构造的客户端归本类所有；注入的共享客户端不要调）。 */
    fun close() {
        http.close()
    }
}

/**
 * 第 11 棒 · **真** [AttachmentUploader]：RFC-0004 §4 的分块上传，端到端。
 *
 * ## 六条路由（逐条对着 `core/vade/blob/http.py` 的 `_dispatch` 读出来，不是猜的）
 *
 * | 动作 | 线上形状 | 请求体 |
 * |---|---|---|
 * | 创建 / 续传 | `POST /ui/blob` | JSON `{kind, sha256, size, mime, name[, width, height]}` |
 * | 分片 | `PUT /ui/blob/upload/{upload_id}?offset=N` | `application/octet-stream` 原始字节（可选 `x-vade-chunk-sha256`） |
 * | 探进度 / 续传 | `HEAD /ui/blob/upload/{upload_id}` | 无 |
 * | 完成 | `POST /ui/blob/upload/{upload_id}/complete` | JSON `{sha256, size}` |
 * | 中止 | `DELETE /ui/blob/upload/{upload_id}` | 无（204，幂等） |
 * | 取文件 | `GET\|HEAD /ui/blob/{file_id}[?v=thumb]` | 无（本类不上传后回读，留给渲染侧） |
 *
 * 注意 begin 的路由是 **`POST /ui/blob`**，不是 `/ui/blob/upload` —— core 的
 * `ROUTES` 表与 `blob/rpc.py` 的 `BLOB_TOKEN_ENDPOINTS` 两处都这么写。
 *
 * ## 续传：begin 是权威，HEAD 是**更细的**进度
 *
 * `begin` 对同一个 `(device, sha256, size)` 会复用未完成的会话，并在回包里带
 * `offset_next` / `received` / `part_size` —— 所以「重试不重传」在只有 begin 的
 * 情况下也成立（`offset_next` 之前的字节服务端已经有了）。
 *
 * 本类额外发一次 `HEAD`，因为 `offset_next` 只是**连续前缀**的终点：三个并发分片乱序
 * 落地时，前缀之后还可能已有字节，照 `offset_next` 重发会白白传一遍（服务端会按
 * 「同摘要幂等重试」收下，但流量是真的花了）。HEAD 回的是**全部已收区间**
 * （`received: [[start, end), …]`），本类按它算缺口、只 POST 缺口里的分片。
 *
 * HEAD 是**优化**，不是正确性来源：
 *  - 响应体缺失（服务端对 HEAD 抑制 body，这是常态）或形状不认识 → 退回 begin 的
 *    `offset_next`，上传照常完成；
 *  - `404` / `410`（会话在 begin 与 HEAD 之间过期或被 GC）→ 直接失败（下一次重试会
 *    重新 begin 一个新的会话，这正是「可重试 chip」的意义）；
 *  - `401` / `403`（凭据/来源问题）→ 直接失败，不能假装续传成功。
 *
 * ## 进度
 *
 * 按**已确认字节 / 总字节**回调：起点是服务端已收的字节数（续传不会从 0 重报），每收
 * 下一个分片的 200/201 就加上该分片的长度。单调递增，`1f` 只在成功返回前发一次
 * （[AttachmentUploader] 的契约）。
 *
 * ## 失败
 *
 * 任何失败或取消都会先 best-effort `DELETE` 掉服务端会话（`NonCancellable`：协程已经
 * 被取消也要把脏 upload 清掉，否则它要白占 15 min 的临时配额），然后：
 *  - [CancellationException] 原样重抛（结构化取消不是「上传失败」）；
 *  - 其它一律包成 [UploadFailedException]（[ChatState] 据此把 chip 变成「可重试」），
 *    core 的 C-04 码留在消息里（`UploadFailedException` 只有一个 message 形参）。
 *
 * 本类无状态、可重入：一次上传的全部状态（服务端会话 id、字节游标、分片缓冲）都在
 * [upload] 的栈帧里，同一个实例可以同时服务多条传输。
 */
class RealAttachmentUploader(
    private val byteSource: BlobByteSource,
    private val channel: BlobHttpChannel,
) : AttachmentUploader {

    constructor(
        byteSource: BlobByteSource,
        credentials: BlobCredentials,
        baseUrl: String,
        http: HttpClient = platformHttpClient(),
        requestTimeoutMs: Long = DEFAULT_BLOB_REQUEST_TIMEOUT_MS,
    ) : this(byteSource, KtorBlobChannel(baseUrl, credentials, http, requestTimeoutMs))

    override suspend fun upload(
        request: PendingAttachment,
        uploadId: String,
        onProgress: (Float) -> Unit,
    ): String {
        // ---- 预检：形状不对的请求一个字节都不出网（服务端会 400，但那是浪费一次往返）----
        if (uploadId.isBlank()) throw invalidArgument("uploadId is required and must be non-blank")
        if (request.name.isBlank()) throw invalidArgument("params.name is required and must be non-blank")
        if (request.mime.isBlank()) throw invalidArgument("params.mime is required and must be non-blank")
        if (request.sizeBytes <= 0) {
            throw invalidArgument("params.size must be a positive integer, got: ${request.sizeBytes}")
        }
        val width = request.width
        val height = request.height
        val isImage = width != null || height != null
        if (isImage && (width == null || height == null || width <= 0 || height <= 0)) {
            throw invalidArgument(
                "params.width/height must both be positive integers for an image, got: ${width}x$height",
            )
        }

        // 字节来源是 shell 的缝（文件选择器 / 平台 IO）；读一次，之后只认这份字节。
        // 它在 begin 之前：读不到字节就不该在服务端留下一个空 upload 会话。
        val bytes = try {
            byteSource.bytes(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // 还没有会话可中止（这是整条链的第一步），失败直接落到可重试 chip 上。
            if (failure is UploadFailedException) throw failure
            throw UploadFailedException(
                failure.message?.takeIf { it.isNotBlank() } ?: "attachment bytes are unavailable",
            )
        }
        currentCoroutineContext().ensureActive()
        if (bytes.size.toLong() != request.sizeBytes) {
            throw invalidArgument(
                "declared size ${request.sizeBytes} does not match the actual byte count ${bytes.size}",
            )
        }
        val size = bytes.size.toLong()
        val sha256 = Sha256.hex(Sha256.digest(bytes))
        request.checkPickedImageDigest(sha256)

        var serverUploadId: String? = null
        var reported = -1f
        val report: (Float) -> Unit = { value ->
            val clamped = value.coerceIn(0f, 0.999f)
            if (clamped > reported) {
                reported = clamped
                onProgress(clamped)
            }
        }

        try {
            // ---- 1. begin：创建 / 去重 / 续传（三者同一个回包形状）----------------------
            val begin = expectObject(
                channel.exchange(
                    BlobHttpRequest(
                        method = "POST",
                        path = "/ui/blob",
                        contentType = "application/json",
                        jsonBody = buildJsonObject {
                            put("kind", if (isImage) "image" else "file")
                            put("sha256", sha256)
                            put("size", size)
                            put("mime", request.mime)
                            put("name", request.name)
                            if (isImage) {
                                put("width", width!!)
                                put("height", height!!)
                            }
                        },
                    ),
                ),
                "begin",
            )
            val dedupeFileId = begin.str("file_id")
            if (begin.bool("dedupe") == true && dedupeFileId != null) {
                // (device, sha256, size) 已在库里：零字节出网，直接拿 file_id。
                onProgress(1f)
                return dedupeFileId
            }
            val session = begin.str("upload_id")
                ?: throw protocolMismatch("begin reply has no upload_id and is not a dedupe hit")
            serverUploadId = session
            val partSize = (begin.lng("part_size") ?: throw protocolMismatch("begin reply has no part_size"))
                .coerceAtLeast(1L)
            val declaredSize = begin.lng("size")
            if (declaredSize != null && declaredSize != size) {
                throw protocolMismatch(
                    "begin reply size $declaredSize does not match the declared $size",
                )
            }
            val beginOffset = (begin.lng("offset_next") ?: 0L).coerceIn(0L, size)

            // ---- 2. HEAD：把「连续前缀」修正成「全部已收区间」，只补缺口 ----------------
            val plan = headPlan(session, size, partSize) ?: Plan(
                ranges = if (beginOffset < size) listOf(beginOffset until size) else emptyList(),
                confirmed = beginOffset,
                partSize = partSize,
            )
            var confirmed = plan.confirmed
            // 只在「还有字节要发」时回调基线：全部已收（上一次只差 complete）就直接走到 1f。
            if (confirmed in 1 until size) report(confirmed.toFloat() / size)

            // ---- 3. 分片：偏移落在 part_size 边界上，长度 ≤ part_size -------------------
            for (gap in plan.ranges) {
                var offset = gap.first
                while (offset <= gap.last) {
                    currentCoroutineContext().ensureActive()
                    val end = minOf(offset + plan.partSize, gap.last + 1)
                    val part = bytes.copyOfRange(offset.toInt(), end.toInt())
                    val reply = channel.exchange(
                        BlobHttpRequest(
                            method = "PUT",
                            path = "/ui/blob/upload/$session?offset=$offset",
                            contentType = "application/octet-stream",
                            bytesBody = part,
                        ),
                    )
                    if (reply.status !in 200..299) throw reply.asError()
                    confirmed += part.size.toLong()
                    if (confirmed < size) report(confirmed.toFloat() / size)
                    offset = end
                }
            }

            // ---- 4. complete：core 重新量尺寸、重算摘要、解析容器头，才给 file_id --------
            val complete = expectObject(
                channel.exchange(
                    BlobHttpRequest(
                        method = "POST",
                        path = "/ui/blob/upload/$session/complete",
                        contentType = "application/json",
                        jsonBody = buildJsonObject {
                            put("sha256", sha256)
                            put("size", size)
                        },
                    ),
                ),
                "complete",
            )
            val fileId = complete.str("file_id")
                ?: throw protocolMismatch("complete reply has no required file_id")
            onProgress(1f)
            return fileId
        } catch (cancelled: CancellationException) {
            abort(serverUploadId)
            throw cancelled
        } catch (failure: Exception) {
            abort(serverUploadId)
            throw when (failure) {
                is UploadFailedException -> failure
                is VadeException -> UploadFailedException(
                    "upload $uploadId failed: ${failure.code} ${failure.message.orEmpty()}".trim(),
                )
                else -> UploadFailedException(
                    "upload $uploadId failed: " +
                        (failure.message?.takeIf { it.isNotBlank() } ?: failure.toString()),
                )
            }
        }
    }

    // ---------------------------------------------------------------- resume probe

    /** 服务端已收的区间 + 还需要发的缺口 + 这次会话的分片大小。 */
    private class Plan(
        val ranges: List<LongRange>,
        val confirmed: Long,
        val partSize: Long,
    )

    /**
     * `HEAD /ui/blob/upload/{id}` → 缺口计划；`null` = 「没有可用进度信息，退回 begin」。
     *
     * 只认**可靠的失败**（会话没了 / 凭据不对），其余（body 被抑制、5xx）都退回 begin：
     * HEAD 是省流量的优化，不该把一次本来能成的上传判死。
     */
    private suspend fun headPlan(session: String, size: Long, partSize: Long): Plan? {
        val reply = channel.exchange(
            BlobHttpRequest(
                method = "HEAD",
                path = "/ui/blob/upload/$session",
                contentType = "application/json",
            ),
        )
        if (reply.status == 401 || reply.status == 403) throw reply.asError()
        if (reply.status == 404 || reply.status == 410) throw reply.asError()
        if (reply.status !in 200..299) return null

        val body = runCatching { VadeJson.default.parseToJsonElement(reply.body.decodeToString()) }
            .getOrNull() as? JsonObject ?: return null // HEAD 的 body 常被服务端抑制
        val ranges = parseRanges(body.arr("received"), size) ?: return null
        val confirmed = ranges.sumOf { it.last + 1 - it.first }
        val serverPart = (body.lng("part_size") ?: partSize).coerceAtLeast(1L)
        return Plan(ranges = gapsOf(ranges, size), confirmed = confirmed, partSize = serverPart)
    }

    /** `[[start, end), …]` → 区间表；任何形状不对都返回 `null`（上层退回 begin）。 */
    private fun parseRanges(array: JsonArray?, size: Long): List<LongRange>? {
        if (array == null) return null
        val ranges = mutableListOf<LongRange>()
        for (element in array) {
            val pair = element as? JsonArray ?: return null
            if (pair.size != 2) return null
            val start = (pair[0] as? JsonPrimitive)?.longOrNull ?: return null
            val end = (pair[1] as? JsonPrimitive)?.longOrNull ?: return null
            if (start < 0 || end <= start || end > size) return null
            ranges += start until end
        }
        return ranges.sortedBy { it.first }
    }

    /** 已收区间的补集（半开区间，最后一个缺口止于 `size`）。 */
    private fun gapsOf(ranges: List<LongRange>, size: Long): List<LongRange> {
        val gaps = mutableListOf<LongRange>()
        var cursor = 0L
        for (range in ranges) {
            if (range.first > cursor) gaps += cursor until range.first
            if (range.last + 1 > cursor) cursor = range.last + 1
        }
        if (cursor < size) gaps += cursor until size
        return gaps
    }

    // -------------------------------------------------------------------- abort

    /**
     * best-effort `DELETE /ui/blob/upload/{id}`（204，幂等；已完成的 blob 不受影响 ——
     * abort 只碰上传会话）。跑在 [NonCancellable] 里：协程被取消也要把服务端会话清掉。
     */
    private suspend fun abort(session: String?) {
        val id = session ?: return
        withContext(NonCancellable) {
            runCatching {
                channel.exchange(
                    BlobHttpRequest(
                        method = "DELETE",
                        path = "/ui/blob/upload/$id",
                        contentType = "application/json",
                    ),
                )
            }
        }
    }

    // ------------------------------------------------------------------ decoding

    private fun expectObject(reply: BlobHttpResponse, stage: String): JsonObject {
        if (reply.status !in 200..299) throw reply.asError()
        val parsed = runCatching { VadeJson.default.parseToJsonElement(reply.body.decodeToString()) }
            .getOrNull()
        return parsed as? JsonObject ?: throw protocolMismatch(
            "blob $stage reply is not a JSON object (status ${reply.status})",
        )
    }

    /** 线上错误体 `{code, message, data}` → [VadeException]（只会有 C-04 码）。 */
    private fun BlobHttpResponse.asError(): VadeException {
        val parsed = runCatching { VadeJson.default.parseToJsonElement(body.decodeToString()) }.getOrNull()
        val obj = parsed as? JsonObject
        val code = obj?.str("code")
            ?: return VadeException(
                VadeErrorCodes.UNAVAILABLE,
                "blob endpoint returned status $status without a C-04 error body",
            )
        return VadeException(
            code = code,
            message = obj.str("message").orEmpty(),
            data = obj["data"] as? JsonObject,
        )
    }

    /**
     * 预检/形状错误也走 [UploadFailedException]（[AttachmentUploader] 的唯一失败形状）：
     * 这两类错误都发生在**同一个 chip 的生命周期里**，让调用方按异常类型分支只会多一处
     * 分叉。C-04 码留在消息里（该异常只有一个 message 形参）。
     */
    private fun protocolMismatch(message: String): UploadFailedException =
        UploadFailedException("${VadeErrorCodes.PROTOCOL_MISMATCH} $message")

    private fun invalidArgument(message: String): UploadFailedException =
        UploadFailedException("${VadeErrorCodes.INVALID_ARGUMENT} $message")

    companion object {
        /**
         * `VadeClientConfig` → 数据面 base URL。scheme 只由 `tls` 决定，与 `/ws` 的
         * `websocketUrl()` 同一条规则（`wss` ⟺ `https`）；`/ui/blob*` 与 `/ws` 是同一个
         * 监听器，所以这里**不能**另配端口或地址。
         */
        fun baseUrlOf(config: VadeClientConfig): String =
            "${if (config.tls) "https" else "http"}://${config.host}:${config.port}"
    }
}

/** 一次 blob 交换的超时。分片最大 20 MiB，30 s 对本地/局域网 core 足够宽。 */
const val DEFAULT_BLOB_REQUEST_TIMEOUT_MS: Long = 30_000L

/**
 * 还没有文件选择器时的字节来源 —— **明说没接线，绝不编造字节**。
 *
 * 本棒的三端文件选择器仍是后续工作（桌面 / Android / 浏览器各一套）。在那之前，真源
 * 下点回形针走的仍会是夹具的 `PendingAttachment`（名字/大小是假的），而这个来源会让
 * 上传在**发出任何在线请求之前**变成一条可重试的失败 chip，detail 就是下面这句话 ——
 * 用户看到「选文件还没接线」，而不是一次假成功。
 */
object NoPickerByteSource : BlobByteSource {

    const val MESSAGE: String = "还没有文件选择器：附件字节来源未接线（选文件需后续棒次），本次上传未发出"

    override suspend fun bytes(request: PendingAttachment): ByteArray = throw UploadFailedException(MESSAGE)
}
