package vade.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import vade.ui.admin.*
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.memory.MemoryPage
import vade.ui.pages.memory.MemoryState
import vade.ui.pages.memory.MemoryStatus
import vade.ui.pages.real.RealMemorySource
import vade.ui.platform.DesktopSecretFile

/** Real enrollment, private SDK RPC, signed HTTPS and Compose input. Only disposable fixture rows. */
class SignedMemoryRenderTest {
    @org.junit.Test(timeout = 135_000)
    fun separateConfirmationIsRequiredAtEachMemoryLifecycleTransition() {
        SignedAdminFixture.start(SignedMemoryRender::class.java, memory = true)
    }
}

@OptIn(ExperimentalTestApi::class)
object SignedMemoryRender {
    @JvmStatic
    fun main(args: Array<String>) {
        val invitation = checkNotNull(parseBindUri(readln()))
        check(invitation.host.startsWith("127.0.0.1:"))
        val owner = DesktopAdminOwner { DesktopSecretFile(Path.of(args.single(), "identity"), "fixture") }
        try {
            val bound = runBlocking {
                val peer = owner.inspectIdentity(owner.inspectCertificate(invitation))
                owner.enroll(peer, "correct-horse-battery", "fixture local password".toCharArray())
                checkNotNull(owner.state.value)
            }
            val form = ModuleInviteForm(checkNotNull(bound.api.moduleInvites)) { owner.state.value === bound }
            form.update("com.example.memory")
            form.updateInstance("main")
            form.proposeIssue()
            runBlocking { form.confirm() }
            val python = checkNotNull(System.getenv("VADE_TEST_PYTHON"))
            val markers = Path.of(checkNotNull(System.getenv("VADE_TEST_LOCAL_MODULE"))).parent
            val sdk = ProcessBuilder(python, "-B", "../tools/live-module-sdk.py")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try {
                sdk.outputStream.bufferedWriter(Charsets.UTF_8).use {
                    it.write(checkNotNull(form.code)); it.newLine()
                }
                form.dispose()
                runBlocking {
                    withTimeout(18_000L) {
                        while (!Files.exists(markers.resolve("registered"))) {
                            check(sdk.isAlive) { "C-16 fixture failed to register" }
                            delay(50)
                        }
                    }
                }
                exercise(bound.api)
                Files.createFile(markers.resolve("finish"))
                check(sdk.waitFor(12, TimeUnit.SECONDS) && sdk.exitValue() == 0)
            } finally {
                form.dispose()
                if (sdk.isAlive) sdk.destroy()
            }
            check(runBlocking { owner.logout() })
            val provider = if (System.getenv("VADE_TEST_MEMORY_ROOT").isNullOrBlank()) "contract fixture"
                else "memory module and SQLite, deterministic local embeddings"
            println("Signed memory UI: $provider, paging, review, promotion, archive and restore via C-16")
        } finally { owner.close() }
    }

    private fun exercise(api: AdminApi) {
        val source = RealMemorySource(api)
        fun rows(status: String) = runBlocking {
            val query = MemoryQuery(q = "待整理记录", status = status)
            val list = api.listMemory(query) as? AdminResult.Ok ?: error("memory provider unavailable")
            list.value.items
        }
        val staged = rows("staging").single().id
        runComposeUiTest {
            setContent { VadeTheme(darkTheme = false) { MemoryPage(source) } }
            fun show(label: String) {
                waitUntil(timeoutMillis = 12_000L) {
                    onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
                }
            }
            fun click(label: String) {
                val target = hasText(label) and hasClickAction()
                onNode(hasScrollToIndexAction()).performScrollToNode(target)
                onNode(target).assertIsEnabled().performClick()
            }
            fun listed(where: (MemoryState.Loaded) -> Boolean) {
                waitUntil(timeoutMillis = 12_000L) {
                    (source.memories.value as? MemoryState.Loaded)?.let(where) == true
                }
                waitForIdle()
            }

            listed { it.items.size == 25 && it.next != null }
            click("查看记忆容量")
            show("全局 26 / 100 · 暂存 1 · 归档 0")
            click("下一页")
            listed { it.items.size == 1 && it.query?.cursor != null && it.next == null }
            // StateFlow may advance before Compose collects it and finishes scrollToItem(0).
            // Validate the newly rendered page and its actual button, not the network result alone.
            show("第 2 页")
            waitUntil(timeoutMillis = 12_000L) {
                onAllNodes(hasText("上一页") and hasClickAction() and isEnabled())
                    .fetchSemanticsNodes().size == 1
            }
            click("上一页")
            listed { it.items.size == 25 && it.query?.cursor == null }
            click("更多筛选")
            click("自定义日期")
            fun type(label: String, text: String) {
                val input = hasSetTextAction() and hasAnyAncestor(hasContentDescription(label))
                onNode(hasScrollToIndexAction()).performScrollToNode(input)
                onNode(input).performTextInput(text)
            }
            type("记忆命名空间", "user:default")
            type("记忆开始日 UTC", "1970-01-01")
            type("记忆截止日 UTC", "2099-12-31")
            listed { it.items.size == 25 && it.query?.sinceSeconds == 0L &&
                it.query?.untilSeconds == 4_102_444_799L && it.query?.namespace == "user:default" }
            click("重置")
            listed { it.items.size == 25 && it.query?.namespace == "" && it.query?.untilSeconds == null }
            click("收起筛选")
            click("暂存")
            listed { it.items.singleOrNull()?.id == staged }
            click("查看详情")
            show("记忆原文 · 只读")
            click("提升为全局")
            show("确认提升")
            check(rows("staging").single().id == staged && rows("active").isEmpty())
            onNodeWithText("确认提升").assertIsEnabled().performClick()
            listed { it.query?.status == MemoryStatus.Staging && it.items.isEmpty() }
            val active = rows("active").single().id
            check(active != staged && rows("staging").isEmpty())

            onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            onNode(hasSetTextAction()).performTextInput("待整理记录")
            listed { it.query?.text == "待整理记录" }
            click("生效")
            listed { it.items.singleOrNull()?.id == active }
            click("归档")
            show("确认归档")
            onNodeWithText("确认归档").assertIsNotEnabled()
            onNodeWithContentDescription("归档理由").performTextInput("本地联调")
            check(rows("active").single().id == active)
            onNodeWithText("确认归档").assertIsEnabled().performClick()
            listed { it.query?.status == MemoryStatus.Active && it.items.isEmpty() }
            check(rows("archived").single().id == active)
            click("已归档")
            listed { it.items.singleOrNull()?.id == active }
            click("恢复")
            show("确认恢复")
            check(rows("archived").single().id == active)
            onNodeWithText("确认恢复").assertIsEnabled().performClick()
            listed { it.query?.status == MemoryStatus.Archived && it.items.isEmpty() }
            check(rows("active").single().id == active && rows("archived").isEmpty())
        }
    }
}
