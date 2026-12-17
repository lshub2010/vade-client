package vade.ui.pages.modules

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import vade.ui.data.Sha256
import vade.ui.module.*
import vade.ui.protocol.PageGetResult

@OptIn(ExperimentalTestApi::class)
class WorkspacePageGestureTest {
    @Test fun localInputAndSeparateMessageCallAndApprovalGestures() {
        val wire = PageWire()
        val reader = object : ModuleReader {
            override suspend fun catalog() = error("unexpected catalog request")
            override suspend fun state(key: ModulePageKey) = error("unexpected state request")
            override suspend fun body(key: ModulePageKey): PageGetResult {
                check(key == wire.route.key)
                val schema = Json.parseToJsonElement("""{"type":"column","children":[
                  {"type":"component","component":"TextField","props":{"label":"内容","value":{"input":"note"}}},
                  {"type":"component","component":"Button","props":{"text":"作为消息发送"},
                   "on":{"click":{"kind":"ui/submit","content":[{"type":"text","text":{"input":"note"}}]}}},
                  {"type":"component","component":"Button","props":{"text":"测试回声"},
                   "on":{"click":{"kind":"tools/call","tool":"ping","args":{"note":{"input":"note"}}}}}
                ]}""")
                return PageGetResult(schema, Sha256.hex(Sha256.digest(canonicalModuleJson(schema).encodeToByteArray())))
            }
        }
        try {
            runBlocking { withTimeout(8_000) { wire.start() } }
            val nav = ModuleNav().apply { stack = listOf(wire.route.key) }
            val host = ModuleHost(nav, reader, listOf(wire.route), null, 2, true, "s", wire.client, { true }, {}, {}, {})
            runComposeUiTest {
                setContent { Column { ModuleDetail(host) } }
                fun click(label: String) {
                    val button = hasText(label) and hasClickAction() and isEnabled()
                    waitUntil(timeoutMillis = 8_000) { onAllNodes(button).fetchSemanticsNodes().size == 1 }
                    onNode(button).performClick()
                }
                waitUntil(timeoutMillis = 8_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
                onNode(hasSetTextAction()).performTextInput("bonjour")
                click("作为消息发送")
                click("取消")
                assertEquals(listOf("ui/attach"), wire.methods)
                click("作为消息发送")
                click("确认发送")
                click("测试回声")
                assertEquals(listOf("ui/attach", "ui/submit"), wire.methods)
                click("确认调用")
                waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("风险：high", substring = true).fetchSemanticsNodes().size == 1 }
                onNodeWithText("完整参数：{\"note\":\"bonjour\"}", substring = true).assertExists()
                assertEquals(listOf("ui/attach", "ui/submit", "ui/tool.call"), wire.methods)
                click("仅批准这一次")
                waitUntil(timeoutMillis = 8_000) { wire.records.size == 5 && nav.note == "工具已执行。" }
                assertEquals(listOf("ui/attach", "ui/submit", "ui/tool.call", "approval/decide", "ui/tool.call"), wire.methods)
                assertEquals(JsonPrimitive("bonjour"), wire.records.last().second.getValue("args").jsonObject["note"])
            }
        } finally { runBlocking { wire.client.close() } }
    }
}
