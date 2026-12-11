package vade.ui.pages.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.data.dataTestConfig
import vade.ui.data.json
import vade.ui.protocol.ApprovalDecision
import vade.ui.protocol.ApprovalScope
import vade.ui.protocol.FakeTransport
import vade.ui.protocol.FakeTransportFactory
import vade.ui.protocol.InputValue
import vade.ui.protocol.TurnToolCall
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeEvent
import vade.ui.protocol.VadeException
import vade.ui.protocol.eventFrame
import vade.ui.protocol.idOf
import vade.ui.protocol.requestOf
import vade.ui.protocol.responseFrame
import vade.ui.protocol.waitUntil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 第 9 棒 · [RealChatTurnGateway] 的**帧级**验证：每个动作真的落到哪个 RPC、参数是否逐字、
 * 回包是否按契约字段落进 UI 回执；读侧是否一次 `ui/attach` 拿到消息、事件是否走**原始**
 * 协议流而不是有损投影。
 *
 * 全部走协议层的内存 [FakeTransportFactory]（与 `RealSessionActionsTest` 同一套夹具），
 * 不开真 socket。
 *
 * 有一条断言专门钉「同一个 core 只有一条连接」：读 + 写混跑之后
 * `factory.connectAttempts.size == 1` —— 这是本棒最容易悄悄破的约束（任何一个动作自己
 * `connect()` 一次就会变成两条 WebSocket）。
 */
class RealChatTurnGatewayTest {

    // ------------------------------------------------------------------ 夹具

    /** 连上一条真源（client 已 Connected）并把它的 transport 交出来。 */
    private suspend fun connected(factory: FakeTransportFactory): Pair<RealSessionSource, FakeTransport> {
        val source = RealSessionSource(dataTestConfig(), factory)
        source.connect()
        waitUntil { source.state.value == RealSessionState.Connected }
        return source to factory.transports[0]
    }

    private fun paramsOf(frame: String): JsonObject = json(requestOf(frame).second)

    private fun JsonObject.str(key: String): String = (this[key] as JsonPrimitive).content

    private fun JsonObject.part(index: Int): JsonObject = (this["content"] as JsonArray)[index] as JsonObject

    /** `ui/attach` 的快照回包（`tasks` 键在：RFC-0007 之后的 core 形状）。 */
    private fun attachJson(sessionId: String, fromSeq: Long, messages: String = "[]"): String =
        """{"session_id":"$sessionId","from_seq":$fromSeq,"snapshot":{"from_seq":$fromSeq,""" +
            """"session":{"id":"$sessionId"},"messages":$messages,"turns":[],""" +
            """"queue":{"running":null,"pending":[]},"tasks":[]}}"""

    private fun firstFrameWith(transport: FakeTransport, method: String): String =
        transport.record.first { requestOf(it).first == method }

    // ------------------------------------------------------------------ 写：submit

    @Test
    fun submitCarriesTheCallersIdempotencyKeyAndPartOrder() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)
            assertFalse(gateway.synthetic, "真通道必须保持接口默认的 synthetic = false")

            val parts = listOf<ContentPart>(
                ContentPart.Text("看这张图"),
                ContentPart.Image(
                    fileId = "f-1",
                    name = "a.png",
                    size = 12,
                    width = 640,
                    height = 480,
                    mime = "image/png",
                    sha256 = "abc",
                ),
            )
            val deferred = async(Dispatchers.Default) {
                runCatching { gateway.submit("s-1", parts, "cm-42") }
            }
            waitUntil { transport.record.any { requestOf(it).first == "ui/submit" } }
            val params = paramsOf(firstFrameWith(transport, "ui/submit"))
            assertEquals("s-1", params.str("session_id"))
            assertEquals(
                "cm-42",
                params.str("client_msg_id"),
                "调用方（ChatState）的幂等键必须原样上帧：本地气泡/排队条目都靠它对齐",
            )
            assertEquals("text", params.part(0).str("type"))
            assertEquals("看这张图", params.part(0).str("text"))
            assertEquals("image", params.part(1).str("type"), "parts 按显示顺序上帧")
            assertEquals("f-1", params.part(1).str("file_id"))

            transport.push(
                responseFrame(idOf(firstFrameWith(transport, "ui/submit")), """{"turn_id":"t-9","queue_pos":3}"""),
            )
            val receipt = deferred.await().getOrThrow()
            assertEquals("t-9", receipt.turnId)
            assertEquals(3, receipt.queuePos, "queue_pos 必须来自回包（不用本地计数）")
            source.disconnect()
        }
    }

    // ------------------------------------------------------------------ 写：edit_resubmit / regenerate

    @Test
    fun editResubmitTravelsTheOriginalMessageIdVerbatim() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val deferred = async(Dispatchers.Default) {
                runCatching { gateway.editResubmit("s-1", "msg:user-1", listOf(ContentPart.Text("改过的话")), "cm-edit") }
            }
            waitUntil { transport.record.any { requestOf(it).first == "message/edit_resubmit" } }
            val frame = firstFrameWith(transport, "message/edit_resubmit")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertEquals(
                "msg:user-1",
                params.str("message_id"),
                "必须是**原始**用户消息 id：行不可变，core 自己铸新 id 并在回包里给出",
            )
            assertEquals("cm-edit", params.str("client_msg_id"))
            assertEquals("改过的话", params.part(0).str("text"))

            transport.push(
                responseFrame(
                    idOf(frame),
                    """{"turn_id":"t-2","message_id":"msg:user-2","supersedes_turn_id":"t-1",""" +
                        """"root_turn_id":"t-2","version":2,"queue_pos":0}""",
                ),
            )
            val receipt = deferred.await().getOrThrow()
            assertEquals("t-2", receipt.turnId)
            assertEquals("msg:user-2", receipt.newMessageId, "回执里的新 id 是 core 铸的，不是请求里那个")
            assertEquals("t-1", receipt.supersedesTurnId)
            assertEquals("t-2", receipt.rootTurnId)
            assertEquals(2, receipt.version)
            source.disconnect()
        }
    }

    @Test
    fun regenerateMapsToTurnRegenerate() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val deferred = async(Dispatchers.Default) { runCatching { gateway.regenerate("s-1", "t-run", "cm-regen") } }
            waitUntil { transport.record.any { requestOf(it).first == "turn/regenerate" } }
            val frame = firstFrameWith(transport, "turn/regenerate")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertEquals("t-run", params.str("turn_id"))
            assertEquals("cm-regen", params.str("client_msg_id"))

            transport.push(
                responseFrame(
                    idOf(frame),
                    """{"turn_id":"t-new","root_turn_id":"t-run","version":3,"supersedes_turn_id":"t-run","queue_pos":1}""",
                ),
            )
            val receipt = deferred.await().getOrThrow()
            assertEquals("t-new", receipt.turnId)
            assertEquals("t-run", receipt.rootTurnId)
            assertEquals(3, receipt.version)
            assertEquals("t-run", receipt.supersedesTurnId)
            assertEquals(1, receipt.queuePos)
            source.disconnect()
        }
    }

    // ------------------------------------------------------------------ 写：stop / queue.cancel

    @Test
    fun interruptMapsToUiInterrupt() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val job = launch(Dispatchers.Default) { runCatching { gateway.interrupt("s-1", "t-run") } }
            waitUntil { transport.record.any { requestOf(it).first == "ui/interrupt" } }
            val frame = firstFrameWith(transport, "ui/interrupt")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertEquals("t-run", params.str("turn_id"))
            transport.push(responseFrame(idOf(frame), """{"ok":true}"""))
            job.join()
            source.disconnect()
        }
    }

    @Test
    fun cancelQueuedMapsToUiQueueCancel() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val job = launch(Dispatchers.Default) { runCatching { gateway.cancelQueued("s-1", "t-queued") } }
            waitUntil { transport.record.any { requestOf(it).first == "ui/queue.cancel" } }
            val frame = firstFrameWith(transport, "ui/queue.cancel")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertEquals("t-queued", params.str("turn_id"), "取消排队的 turn_id 来自创建该条目的回包")
            transport.push(responseFrame(idOf(frame), """{"ok":true}"""))
            job.join()
            source.disconnect()
        }
    }

    // ------------------------------------------------------------------ 写：approval / input

    @Test
    fun decideApprovalGoesThroughTheSingleApprovalDecideChannel() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val job = launch(Dispatchers.Default) {
                runCatching { gateway.decideApproval("req-7", ApprovalDecision.APPROVE, ApprovalScope.ONCE) }
            }
            waitUntil { transport.record.any { requestOf(it).first == "approval/decide" } }
            val frame = firstFrameWith(transport, "approval/decide")
            val params = paramsOf(frame)
            assertEquals("req-7", params.str("request_id"), "request_id 必须来自 turn.approval_required")
            assertEquals("approve", params.str("decision"))
            assertEquals("once", params.str("scope"))
            transport.push(responseFrame(idOf(frame), """{"ok":true}"""))
            job.join()
            source.disconnect()
        }
    }

    @Test
    fun answerInputMapsToTurnInput() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val job = launch(Dispatchers.Default) {
                runCatching { gateway.answerInput("s-1", "in-3", InputValue.Text("第三个")) }
            }
            waitUntil { transport.record.any { requestOf(it).first == "turn/input" } }
            val frame = firstFrameWith(transport, "turn/input")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertEquals("in-3", params.str("input_id"))
            assertEquals("第三个", (params["value"] as JsonPrimitive).content)
            transport.push(responseFrame(idOf(frame), """{"ok":true,"turn_id":"t-1","status":"submitted"}"""))
            job.join()
            source.disconnect()
        }
    }

    @Test
    fun cancelInputMapsToTurnInputCancel() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val job = launch(Dispatchers.Default) { runCatching { gateway.cancelInput("s-1", "in-3", "user_cancel") } }
            waitUntil { transport.record.any { requestOf(it).first == "turn/input.cancel" } }
            val frame = firstFrameWith(transport, "turn/input.cancel")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertEquals("in-3", params.str("input_id"))
            assertEquals("user_cancel", params.str("reason"))
            transport.push(responseFrame(idOf(frame), """{"ok":true,"turn_id":"t-1","status":"cancelled"}"""))
            job.join()
            source.disconnect()
        }
    }

    // ------------------------------------------------------------------ 读：快照

    @Test
    fun transcriptSnapshotIsOneUiAttachThatCarriesMessagesAndPendingInputs() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val transcript = RealChatTurnGateway(source).transcript()

            val deferred = async(Dispatchers.Default) { runCatching { transcript.snapshot("s-1") } }
            waitUntil { transport.record.any { requestOf(it).first == "ui/attach" } }
            val frame = firstFrameWith(transport, "ui/attach")
            val params = paramsOf(frame)
            assertEquals("s-1", params.str("session_id"))
            assertFalse(
                params.containsKey("last_seq"),
                "读历史必须省略 last_seq：带 0 会被 core 读成 replay 请求，回包没有 snapshot",
            )
            // force_snapshot / resume 是客户侧指令（不上线），断言它们的作用：同会话 re-attach 也回快照。

            transport.push(
                responseFrame(
                    idOf(frame),
                    """{"session_id":"s-1","from_seq":9,"snapshot":{"from_seq":9,"messages":[
                        {"id":"msg:1","role":"user","content":"第一句","parts":[{"type":"text","text":"第一句"}]},
                        {"id":"msg:2","role":"assistant","content":"回答","parts":[{"type":"text","text":"回答"}]}],
                        "turns":[],"queue":{"running":null,"pending":[]},
                        "pending_inputs":[{"input_id":"in-9","turn_id":"t-1","kind":"confirm","prompt":"继续吗？"}],
                        "tasks":[]}}""",
                ),
            )
            val history = deferred.await().getOrThrow()
            assertEquals(listOf("msg:1", "msg:2"), history.messages.map { it.id })
            assertEquals("第一句", history.messages.first().bodyText)
            assertEquals(1, history.pendingInputs.size, "快照里的 pending_inputs 必须一起带回来（否则问答卡永不回来）")
            assertEquals("in-9", history.pendingInputs.single().inputId)
            source.disconnect()
        }
    }

    // ------------------------------------------------------------------ 读：事件

    @Test
    fun transcriptEventsCarryFramesTheLossyProjectionDrops() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val transcript = RealChatTurnGateway(source).transcript()

            // 先 attach：协议层只把「当前可见会话」的帧投到 events 上。
            val attach = async(Dispatchers.Default) { runCatching { transcript.snapshot("s-1") } }
            waitUntil { transport.record.any { requestOf(it).first == "ui/attach" } }
            transport.push(responseFrame(idOf(firstFrameWith(transport, "ui/attach")), attachJson("s-1", 7)))
            attach.await().getOrThrow()

            val received = Channel<VadeEvent>(Channel.CONFLATED)
            val pump = launch(Dispatchers.Default) { transcript.events().collect { received.trySend(it) } }

            // SharedFlow 无 replay：订阅之前推的帧会丢。用一个递增 seq 的重推把
            // 「订阅已生效」变成一个可观测事实（收到即证明这一帧是走真事件流上来的），
            // 断流时以 10s 超时失败而不是挂死。
            val event = withTimeout(10_000) {
                var seq = 8L
                var got: VadeEvent? = null
                while (got == null) {
                    transport.push(
                        eventFrame(
                            type = "turn.tool_call",
                            seq = seq,
                            sessionId = "s-1",
                            payload = """{"turn_id":"t-1","call_id":"c-1","tool":"shell.run",""" +
                                """"args_digest":"sha256:aa","args_preview":"{\"cmd\":\"ls\"}"}""",
                        ),
                    )
                    got = withTimeoutOrNull(100) { received.receive() }
                    seq += 1
                }
                got
            }
            val call = assertIs<TurnToolCall>(
                event,
                "事件必须是原始协议类型：turn.tool_call 正是 observeEvents 的有损投影会丢掉的那一类",
            )
            assertEquals("c-1", call.payload.callId)
            assertEquals("s-1", call.sessionId, "帧的归属来自信封 session_id（ChatState 靠它过滤）")
            pump.cancel()
            source.disconnect()
        }
    }

    // ------------------------------------------------------------------ 连接复用

    @Test
    fun everyCallRunsOnTheSingleConnectionTheSourceOpened() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val gateway = RealChatTurnGateway(source)

            val snapshot = async(Dispatchers.Default) { runCatching { gateway.transcript().snapshot("s-1") } }
            waitUntil { transport.record.any { requestOf(it).first == "ui/attach" } }
            transport.push(responseFrame(idOf(firstFrameWith(transport, "ui/attach")), attachJson("s-1", 0)))
            snapshot.await().getOrThrow()

            val submit = async(Dispatchers.Default) {
                runCatching { gateway.submit("s-1", listOf(ContentPart.Text("一")), "cm-1") }
            }
            waitUntil { transport.record.any { requestOf(it).first == "ui/submit" } }
            transport.push(responseFrame(idOf(firstFrameWith(transport, "ui/submit")), """{"turn_id":"t-1","queue_pos":0}"""))
            submit.await().getOrThrow()

            val stop = launch(Dispatchers.Default) { runCatching { gateway.interrupt("s-1", "t-1") } }
            waitUntil { transport.record.any { requestOf(it).first == "ui/interrupt" } }
            transport.push(responseFrame(idOf(firstFrameWith(transport, "ui/interrupt")), """{"ok":true}"""))
            stop.join()

            assertEquals(1, factory.connectAttempts.size, "同一个 core 只许一条连接（读 + 写共用 RealSources.session）")
            assertEquals(1, factory.transports.size)
            source.disconnect()
        }
    }

    @Test
    fun writesFailLoudlyInsteadOfOpeningASecondConnection() {
        val factory = FakeTransportFactory()
        runBlocking {
            // 从未 connect()：没有 client。
            val source = RealSessionSource(dataTestConfig(), factory)
            val gateway = RealChatTurnGateway(source)

            val error = assertFailsWith<VadeException> {
                gateway.submit("s-1", listOf(ContentPart.Text("hi")), "cm-1")
            }
            assertEquals(VadeErrorCodes.UNAVAILABLE, error.code, "没连上必须响亮失败，不静默假成功")
            assertTrue(
                factory.connectAttempts.isEmpty(),
                "写动作不许自己开连接（连接归 RealSessionSource.connect / 读侧的 attach）",
            )
            assertEquals(null, source.client)
        }
    }

    // ------------------------------------------------------------------ 端到端：ChatState 用的是真通道

    @Test
    fun chatStateLoadsTheCoreThreadThroughTheRealGateway() {
        val factory = FakeTransportFactory()
        runBlocking {
            val (source, transport) = connected(factory)
            val chat = ChatState("s-1", turns = RealChatTurnGateway(source))
            try {
                assertTrue(chat.isRealSource, "真 gateway ⇒ 真源模式：一条夹具消息都不播种")
                assertEquals(0, chat.items.size)

                val load = async(Dispatchers.Default) { runCatching { chat.loadHistory() } }
                waitUntil { transport.record.any { requestOf(it).first == "ui/attach" } }
                transport.push(
                    responseFrame(
                        idOf(firstFrameWith(transport, "ui/attach")),
                        attachJson(
                            "s-1",
                            3,
                            """[{"id":"msg:1","role":"user","content":"core 里唯一的一条",""" +
                                """"parts":[{"type":"text","text":"core 里唯一的一条"}]}]""",
                        ),
                    ),
                )
                assertTrue(load.await().getOrThrow())

                assertEquals(ChatPhase.Ready, chat.phase)
                assertEquals(listOf("msg:1"), chat.messages.map { it.id })
                assertEquals("core 里唯一的一条", chat.messages.single().bodyText)
            } finally {
                chat.dispose()
                source.disconnect()
            }
        }
    }
}
