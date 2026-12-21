package vade.ui.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.data.sessionRow
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.LocalAppearance
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.real.RealSources
import vade.ui.protocol.FakeTransportFactory
import vade.ui.protocol.VadeClientConfig
import vade.ui.protocol.VadeTransportFactory

/** Exercise the mounted shell's production chat factory, not a separately constructed gateway. */
@OptIn(ExperimentalTestApi::class)
class MiuixChatScopeWiringTest {
    @Test fun scopedAndSharedPagesCarryTheirOwnAttachmentScope() = runComposeUiTest {
        val transport = FakeTransportFactory()
        val factory = object : VadeTransportFactory by transport {
            override val sessionCookie = "local-fixture"
        }
        val session = RealSessionSource(
            VadeClientConfig(host = "127.0.0.1", port = 1, tls = true, keepaliveIntervalMs = null),
            factory,
        )
        val sources = assertNotNull(RealSources.of(session, admin = null))
        val state = AppNavState()
        val appearance = AppearanceState(InMemoryPreferenceBackend())
        try {
            runBlocking {
                session.connect()
                vade.ui.protocol.waitUntil(10_000) { session.state.value == RealSessionState.Connected }
            }
            val wire = transport.transports.single()
            wire.beforeSend = { raw ->
                val request = Json.parseToJsonElement(raw).jsonObject
                val result = when (request["method"]) {
                    JsonPrimitive("workspace/list") -> """{"active_workspace_id":"work-a","workspaces":[{"workspace_id":"work-a","title":"测试工作区"}]}"""
                    JsonPrimitive("workspace/sessions.list") -> """{"workspace_id":"work-a","sessions":[{"session_id":"shared-chat","title":"归集会话"}],"has_more":false}"""
                    JsonPrimitive("session/group.list") -> """{"groups":[]}"""
                    JsonPrimitive("session/list") -> """{"sessions":[${sessionRow("shared-chat", 1_700_000_000_000L, title = "共享会话样例")}],"next_cursor":null}"""
                    JsonPrimitive("ui/attach") -> {
                        val scope = request["params"]?.jsonObject?.get("workspace_id")
                        val scopeEcho = if (scope == null) "" else ",\"workspace_id\":$scope"
                        """{"session_id":"shared-chat","from_seq":0,
                            "snapshot":{"session":{"id":"shared-chat","state":"open"},"messages":[],"turns":[],"from_seq":0}$scopeEcho}"""
                    }
                    else -> null
                }
                if (result != null) wire.push("""{"jsonrpc":"2.0","id":${request["id"]},"result":$result}""")
            }

            fun frames() = wire.record.mapNotNull { raw ->
                val req = Json.parseToJsonElement(raw).jsonObject
                req["params"]?.jsonObject.takeIf { req["method"] == JsonPrimitive("ui/attach") }
            }
            // The actual chat can display an indeterminate progress bar while the fake
            // Core's snapshot is in flight. Advance frames rather than demanding idle.
            mainClock.autoAdvance = false
            fun awaitUi(predicate: () -> Boolean) {
                waitUntil(timeoutMillis = 15_000) {
                    mainClock.advanceTimeByFrame()
                    predicate()
                }
            }
            setContent {
                CompositionLocalProvider(
                    LocalAppearance provides appearance,
                    LocalMiuixWorkspace provides true,
                    LocalWorkspaceMode provides WorkspaceMode.Browser,
                ) { VadeApp(navState = state, realSources = sources) }
            }

            val scopedRow = onNode(hasText("归集会话") and hasClickAction())
            awaitUi { runCatching { scopedRow.fetchSemanticsNode() }.isSuccess }
            scopedRow.performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { frames().isNotEmpty() }
            assertEquals(JsonPrimitive("shared-chat"), frames()[0]["session_id"])
            assertEquals(JsonPrimitive("work-a"), frames()[0]["workspace_id"])
            assertEquals(null, frames()[0]["workspace_shared_origin_v1"])

            onNodeWithContentDescription("工作区：测试工作区").performSemanticsAction(SemanticsActions.OnClick)
            val shared = onNodeWithText("查看共享会话")
            awaitUi { runCatching { shared.fetchSemanticsNode() }.isSuccess }
            shared.performSemanticsAction(SemanticsActions.OnClick)
            val sharedRow = onNode(hasText("共享会话样例", substring = true) and hasClickAction())
            awaitUi { runCatching { sharedRow.fetchSemanticsNode() }.isSuccess && !state.detailOpen }
            sharedRow.performSemanticsAction(SemanticsActions.OnClick)
            awaitUi { frames().size >= 2 }
            assertEquals(JsonPrimitive("shared-chat"), frames().last()["session_id"])
            assertEquals(null, frames().last()["workspace_id"])
            assertEquals(JsonPrimitive(true), frames().last()["workspace_shared_origin_v1"])
        } finally {
            sources.close()
            runBlocking { session.disconnect() }
        }
    }
}
