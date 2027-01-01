package vade.ui.pages.chat

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*
import vade.ui.app.LocalMiuixWorkspace
import vade.ui.app.LocalWorkspaceSession
import vade.ui.app.MiuixWorkspaceOverlayLayout
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatState
import vade.ui.chat.DraftStore
import vade.ui.data.*
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.real.RealChatTurnGateway
import vade.ui.protocol.*

/** Click both real composer chips: one negotiated, synthetic server on the production RPC lane. */
@OptIn(ExperimentalTestApi::class)
class MiuixChatInferenceTest {
    @Test fun namedAttachmentCanPickAnAdvertisedModelAndEffortWithoutSendingDraft() = runComposeUiTest {
        val wireFactory = FakeTransportFactory()
        val factory = object : VadeTransportFactory by wireFactory {
            override val sessionCookie = "local-fixture"
        }
        val source = RealSessionSource(dataTestConfig().copy(tls = true), factory)
        val chat = ChatState("chat", drafts = DraftStore(), wireDispatcher = Dispatchers.Unconfined,
            turns = RealChatTurnGateway(source, textOutbox = true))
        val queues = WorkspaceOutboxes { source.client === it }
        val wire = runBlocking {
            source.connect()
            vade.ui.protocol.waitUntil { source.state.value == RealSessionState.Connected }
            wireFactory.transports.single()
        }
        var id = "builtin/a"
        var picked = false
        var level: String? = null
        fun reason() = """{"session_id":"chat","model_id":"$id","options":["low","high"],"effort":${level?.let(::JsonPrimitive)},"effective_at":"next_turn"}"""
        wire.beforeSend = { frame ->
            val (method, raw) = requestOf(frame)
            val fields = VadeJson.default.parseToJsonElement(raw) as JsonObject
            val result = when (method) {
                "ui/attach" -> """{"session_id":"chat","from_seq":1,"text_outbox_v1":true,
                    "snapshot":{"session":{"id":"chat","state":"open"},"from_seq":1,"messages":[],"turns":[]}}"""
                "model/list" -> """{"revision":1,"models":[{"id":"builtin/a","available":true,"display_name":"Alpha"},
                    {"id":"builtin/b","available":true,"display_name":"Beta"}]}"""
                "session/model.get" -> """{"model_id":"$id","source":"${if (picked) "session" else "priority"}","resolved":true}"""
                "session/model.set" -> {
                    assertEquals(JsonPrimitive("chat"),fields["session_id"])
                    assertEquals(JsonPrimitive("builtin/b"),fields["model_id"])
                    id = "builtin/b"; picked = true
                    """{"model_id":"$id","source":"session","effective_at":"next_turn"}"""
                }
                "session/reasoning.set" -> {
                    assertEquals(JsonPrimitive("chat"),fields["session_id"])
                    assertEquals(JsonPrimitive(id),fields["model_id"])
                    assertEquals(JsonPrimitive("high"),fields["effort"])
                    level = "high"
                    reason()
                }
                "session/reasoning.get" -> reason()
                else -> error("unexpected fixture request: $method")
            }
            wire.push(responseFrame(idOf(frame), result))
        }
        try {
            // The initial indeterminate progress runs until the real attachment coroutine consumes
            // the mock socket response. Do not ask the test idler to finish that animation first.
            mainClock.autoAdvance = false
            fun awaitUi(assertReady: () -> Boolean) {
                waitUntil(timeoutMillis = 10_000) {
                    mainClock.advanceTimeByFrame()
                    assertReady()
                }
            }
            setContent {
                CompositionLocalProvider(LocalMiuixWorkspace provides true, LocalWorkspaceSession provides source,
                    LocalWorkspaceOutboxes provides queues) {
                    VadeTheme(darkTheme = false) {
                        MiuixWorkspaceOverlayLayout(enabled = true, modifier = Modifier.requiredSize(390.dp, 700.dp)) {
                            MiuixWorkspaceChat(chat, connected = true)
                        }
                    }
                }
            }
            fun seen(desc: String) = runCatching { onNodeWithContentDescription(desc).assertIsDisplayed() }.isSuccess
            awaitUi { chat.phase == ChatPhase.Ready && seen("模型：Alpha") }
            runOnIdle { chat.updateDraft("甲\n  乙") }
            // Wait for the multiline draft's disclosure to lay out, then activate buttons via
            // their actual accessibility actions. Do not click old pointer coordinates mid-frame.
            awaitUi { runCatching { onNodeWithText("展开输入框").assertIsDisplayed() }.isSuccess }
            onNodeWithContentDescription("模型：Alpha").performSemanticsAction(SemanticsActions.OnClick)
            awaitUi {
                runCatching { onNodeWithText("Beta · builtin/b").assertIsEnabled() }.isSuccess
            }
            onNodeWithText("Beta · builtin/b").performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { seen("模型：Beta") &&
                runCatching { onNodeWithText("会话模型").assertDoesNotExist() }.isSuccess }
            onNodeWithContentDescription("思考强度：跟随模型").performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { runCatching { onNodeWithText("high").assertIsEnabled() }.isSuccess }
            onNodeWithText("high").performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { seen("思考强度：high") }
            runOnIdle {
                assertEquals("甲\n  乙", chat.draft)
                assertEquals(listOf("session/model.set","session/reasoning.set"),
                    wire.record.map { requestOf(it).first }.filter { it.endsWith(".set") })
                assertTrue(wire.record.none { requestOf(it).first == "ui/submit" })
            }
        } finally {
            queues.clear()
            chat.dispose()
            runBlocking { source.disconnect() }
        }
    }
}
