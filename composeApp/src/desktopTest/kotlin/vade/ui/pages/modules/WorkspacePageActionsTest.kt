package vade.ui.pages.modules

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.*
import vade.ui.data.Sha256
import vade.ui.module.*
import vade.ui.protocol.*

/** Only a benign, local preview tool. Exercise real VadeClient framing and lease checks. */
internal class PageWire(override val verifiedNativePeer: Boolean = true) : VadeTransportFactory, VadeTransport {
    private val replies = Channel<String>(Channel.UNLIMITED)
    override val incoming = replies.receiveAsFlow()
    override suspend fun connect() = this
    override suspend fun close() { replies.close() }
    val records = java.util.concurrent.CopyOnWriteArrayList<Pair<String, JsonObject>>()
    val methods get() = records.map { it.first }
    var transform: (String) -> String = { it }
    var decisionResponse = """{"ok":true}"""
    var direct = false
    var denied = false
    var readOnly = false

    val route = UiModulesResult(2, listOf(UiModuleEntry(
        "com.example.handoff", "handoff-1", "预览", "1", true,
        listOf(UiModulePage("home", "测试", "none", "auto", 1, listOf("session"), 0)),
    ))).workspaceRoutes().single()
    val attach = AttachParams(sessionId = "s", nativeApprovalV1 = true, forceSnapshot = true)
    val client = VadeClient(VadeClientConfig("localhost", 443, tls = true, keepaliveIntervalMs = null, autoReattach = false), this)

    suspend fun start() {
        client.connect()
        client.state.first { it == VadeConnectionState.Connected }
        client.uiAttach(attach)
    }

    override suspend fun send(frame: String) {
        val request = Json.parseToJsonElement(frame).jsonObject
        val method = request.getValue("method").jsonPrimitive.content
        val params = request.getValue("params").jsonObject
        records.add(method to params)
        val id = request.getValue("id")
        if (readOnly && method == "ui/submit") {
            replies.send("""{"jsonrpc":"2.0","id":$id,"error":{"code":"READ_ONLY_SESSION","message":"closed"}}""")
            return
        }
        val result = when (method) {
            "ui/attach" -> """{"session_id":"s","from_seq":3,"native_approval_v1":true,"approval_lease":"${"abcd".repeat(8)}",
                "snapshot":{"from_seq":3,"session":{"id":"s","state":"open"},"pending_approvals":[]}}"""
            "ui/submit" -> """{"turn_id":"turn-1","queue_pos":0}"""
            "approval/decide" -> decisionResponse
            "ui/tool.call" -> when {
                "call_id" in params -> """{"call_id":"pc-1","status":"ok","result":{"ready":true}}"""
                direct -> """{"call_id":${params["client_call_id"]},"status":"ok","result":{"ready":true}}"""
                denied -> """{"call_id":${params["client_call_id"]},"status":"denied"}"""
                else -> {
                    val args = params.getValue("args")
                    val hash = Sha256.hex(Sha256.digest(canonicalModuleJson(args).encodeToByteArray()))
                    val end = System.currentTimeMillis() + 60_000L
                    """{"call_id":"pc-1","status":"approval_required","approval":{"request_id":"r1",
                        "tool":"com.example.handoff/ping","risk":"high","args":$args,
                        "args_digest":"sha256:$hash","expires_at":$end}}"""
                }
            }.let(transform)
            else -> error("Unexpected method $method")
        }
        replies.send("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
    }
}

class WorkspacePageActionsTest {
    private val env = PageEnv(null, true, "1", mapOf("note" to "你好 🌿", "number" to "13"), true)
    private val ping = PageAction.ToolCall("ping", Json.parseToJsonElement(
        """{"note":{"input":"note"},"n":{"input":"number","as":"int"}}""",
    ).jsonObject, "本地预览")
    private val send = PageAction.UiSubmit(listOf(SubmitPart(SubmitText.InputRef("note"))))

    private fun test(native: Boolean = true, block: suspend PageWire.(WorkspacePageActions) -> Unit) = runBlocking {
        val wire = PageWire(native)
        try {
            withTimeout(12_000L) {
                wire.start()
                wire.block(WorkspacePageActions(wire.client, wire.route, "s") { true })
            }
        } finally { wire.client.close() }
    }

    private suspend fun WorkspacePageActions.propose(): WorkspacePrompt.Decision {
        prepare(ping, env)
        val request = assertIs<WorkspacePrompt.Tool>(prompt)
        assertEquals("本地预览", request.hint)
        assertEquals("""{"note":"你好 🌿","n":13}""", request.params.args.toString())
        confirm(request, true)
        confirm(request, true)
        return assertIs<WorkspacePrompt.Decision>(prompt)
    }

    @Test fun successfulApprovalIsScopedAndRedeemedExactlyOnce() = test { actions ->
        assertTrue(actions.canTool)
        val offer = actions.propose()
        assertEquals(listOf("ui/attach", "ui/tool.call"), methods)
        val details = assertNotNull(offer.review.details())
        assertTrue("com.example.handoff/ping" in details && "你好 🌿" in details && "high" in details)
        actions.confirm(offer, true)
        actions.confirm(offer, true)
        assertEquals(listOf("ui/attach", "ui/tool.call", "approval/decide", "ui/tool.call"), methods)
        val (_, first, decision, last) = records.map { it.second }
        assertEquals(JsonPrimitive("home"), first["page_id"])
        assertEquals(JsonPrimitive("handoff-1"), first["instance_id"])
        assertEquals(JsonPrimitive("s"), first["session_id"])
        assertEquals(JsonPrimitive("once"), decision["scope"])
        assertEquals(JsonPrimitive("r1"), decision["request_id"])
        assertEquals(JsonPrimitive("approve"), decision["decision"])
        assertEquals(JsonPrimitive("pc-1"), last["call_id"])
        assertEquals(JsonPrimitive("r1"), last["approval_id"])
        assertEquals(first, JsonObject(last - "call_id" - "approval_id"))
        assertEquals(1, actions.completed)
        assertNull(actions.prompt)
        assertNull(offer.review.details())
    }

    @Test fun denyAndDismissNeverRedeem() = test { actions ->
        val offer = actions.propose()
        actions.confirm(offer, false)
        actions.confirm(offer, true)
        assertEquals(JsonPrimitive("deny"), records.last().second["decision"])
        val cancelled = actions.propose()
        actions.dismiss(cancelled)
        actions.confirm(cancelled, true)
        assertEquals(listOf("ui/attach", "ui/tool.call", "approval/decide", "ui/tool.call"), methods)
        assertEquals(0, actions.completed)
    }

    @Test fun malformedOfferNeverOpensAnApprovalDialog() = test { actions ->
        val broken = listOf<(String) -> String>(
            { it.replace("handoff/ping", "other/ping") },
            { it.replace("你好", "再见") },
            { it.replace("sha256:", "incorrect:") },
            { it.replace(Regex("expires_at\":\\d+"), "expires_at\":1") },
            { it.replace("pc-1", "") },
        )
        for (malform in broken) {
            transform = malform
            actions.prepare(ping, env)
            actions.confirm(assertNotNull(actions.prompt), true)
            assertNull(actions.prompt)
            assertNotNull(actions.feedback)
        }
        assertEquals(0, methods.count { it == "approval/decide" })
        assertEquals(0, actions.completed)
    }

    @Test fun negativeAckCannotRedeemAndBadTerminalIdCannotSucceed() = test { actions ->
        decisionResponse = """{"ok":false}"""
        actions.confirm(actions.propose(), true)
        assertEquals("approval/decide", methods.last())
        assertEquals(0, actions.completed)
        decisionResponse = """{"ok":true}"""
        val offer = actions.propose()
        transform = { it.replace("pc-1", "other") }
        actions.confirm(offer, true)
        assertEquals("ui/tool.call", methods.last())
        assertEquals(0, actions.completed)
        assertNull(actions.prompt)
    }

    @Test fun expiredOfferCannotBeRevivedByRollingBackTheClock() = test { actions ->
        val offer = actions.propose()
        assertFalse(offer.review.current(Long.MAX_VALUE))
        assertFalse(actions.valid(offer))
        actions.confirm(offer, true)
        assertEquals(listOf("ui/attach", "ui/tool.call"), methods)
    }

    @Test fun reattachEvenToSameSessionInvalidatesBothStages() = test { actions ->
        actions.prepare(ping, env)
        val first = assertNotNull(actions.prompt)
        client.uiAttach(attach)
        actions.confirm(first, true)
        val next = WorkspacePageActions(client, route, "s") { true }
        val offer = next.propose()
        client.uiAttach(attach)
        assertFalse(next.valid(offer))
        next.confirm(offer, true)
        assertEquals(listOf("ui/attach", "ui/attach", "ui/tool.call", "ui/attach"), methods)
    }

    @Test fun routeChangeAndDisposalCancelPendingGestures() = test {
        var current = true
        val page = WorkspacePageActions(client, route, "s") { current }
        val offer = page.propose()
        current = false
        page.confirm(offer, true)
        current = true
        page.prepare(send, env)
        val message = assertNotNull(page.prompt)
        page.dispose()
        page.confirm(message, true)
        assertNull(page.prompt)
        assertEquals(listOf("ui/attach", "ui/tool.call"), methods)
    }

    @Test fun lowRiskTerminalResultNeedsNoAdditionalDecision() = test { actions ->
        denied = true
        actions.prepare(ping, env)
        actions.confirm(assertNotNull(actions.prompt), true)
        assertEquals(0, actions.completed)
        direct = true
        actions.prepare(ping, env)
        actions.confirm(assertNotNull(actions.prompt), true)
        assertEquals(1, actions.completed)
        assertEquals(listOf("ui/attach", "ui/tool.call", "ui/tool.call"), methods)
    }

    @Test fun browserCannotCallToolsOrSendForAnUndeclaredSession() = test(native = false) { actions ->
        assertFalse(actions.canTool)
        actions.prepare(ping, env)
        assertNull(actions.prompt)
        val undeclared = WorkspacePageActions(client, route.copy(page = route.page.copy(requires = emptyList())), "s") { true }
        undeclared.prepare(send, env)
        assertNull(undeclared.prompt)
        assertEquals(listOf("ui/attach"), methods)
        actions.prepare(send, env)
        val saved = assertIs<WorkspacePrompt.Message>(actions.prompt)
        actions.dismiss(saved)
        actions.prepare(send, env)
        val current = assertIs<WorkspacePrompt.Message>(actions.prompt)
        actions.confirm(saved, true)
        assertEquals(listOf("ui/attach"), methods)
        actions.confirm(current, true)
        actions.confirm(current, true)
        assertEquals(listOf("ui/attach", "ui/submit"), methods)
        assertEquals(JsonPrimitive("你好 🌿"), records.last().second.getValue("content").jsonArray[0].jsonObject["text"])
    }

    @Test fun readOnlySessionDoesNotKeepOfferingWrites() = test { actions ->
        readOnly = true
        actions.prepare(send, env)
        actions.confirm(assertNotNull(actions.prompt), true)
        assertFalse(actions.canSend)
        assertFalse(actions.canTool)
        actions.prepare(ping, env)
        assertNull(actions.prompt)
    }

    @Test fun invalidLocalInputsStayOffTheWire() = test { actions ->
        assertEquals("🌱", boundedModuleInput("🌱🌴", 1))
        assertEquals("🌱中", boundedModuleInput("🌱中", 0))
        assertEquals("🌱", boundedModuleInput("🌱\uD812", 0))
        actions.prepare(ping, env.copy(inputs = mapOf("number" to "NaN")))
        assertNull(actions.prompt)
        actions.prepare(send, env.copy(inputs = emptyMap()))
        assertNull(actions.prompt)
        actions.prepare(ping, env.copy(moduleOnline = false))
        assertNull(actions.prompt)
        assertEquals(listOf("ui/attach"), methods)
    }
}
