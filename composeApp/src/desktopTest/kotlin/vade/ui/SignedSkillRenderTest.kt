package vade.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import vade.ui.admin.*
import vade.ui.app.LocalWorkspaceAdmin
import vade.ui.app.WorkspaceAdmin
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.real.RealSkillsSource
import vade.ui.pages.skills.SkillsPage
import vade.ui.pages.skills.SkillsState
import vade.ui.platform.DesktopSecretFile

/** Render real controls with a disposable signed admin; no production file, shell action or public URL. */
class SignedSkillRenderTest {
    @org.junit.Test(timeout = 135_000)
    fun approveOnlyAfterSeparatePreviewAndReviewClicks() {
        SignedAdminFixture.start(SignedSkillRender::class.java, withSdk = false)
    }
}

@OptIn(ExperimentalTestApi::class)
object SignedSkillRender {
    @JvmStatic
    fun main(args: Array<String>) {
        val invitation = checkNotNull(parseBindUri(readln()))
        check(invitation.host.startsWith("127.0.0.1:"))
        val file = DesktopSecretFile(Path.of(args.single(), "identity"), "fixture")
        val owner = DesktopAdminOwner { file }
        try {
            val bound = runBlocking {
                val peer = owner.inspectIdentity(owner.inspectCertificate(invitation))
                owner.enroll(peer, "correct-horse-battery", "fixture local password".toCharArray())
                checkNotNull(owner.state.value)
            }
            val admin = object : WorkspaceAdmin {
                override val state = owner.state
                @Composable override fun Controls() = Unit
                override fun close() = Unit
            }
            val source = RealSkillsSource(bound.api)
            fun statuses(): List<String> = runBlocking {
                val list = bound.api.listSkills() as? AdminResult.Ok ?: error("fixture catalogue unavailable")
                list.value.items.map { it.status }
            }
            fun read(): SkillDetail = runBlocking {
                (bound.api.getSkill("local-render") as? AdminResult.Ok)?.value ?: error("fixture record unavailable")
            }
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalWorkspaceAdmin provides admin) {
                        VadeTheme(darkTheme = false) { SkillsPage(source) }
                    }
                }
                fun show(label: String) {
                    try {
                        waitUntil(timeoutMillis = 25_000L) {
                            onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
                        }
                    } catch (e: ComposeTimeoutException) {
                        // A fixed UI label + state type, never an invitation, server message or body.
                        throw AssertionError("Waiting for $label; state=${source.skills.value::class.simpleName}", e)
                    }
                }
                fun click(label: String) {
                    onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
                    onNodeWithText(label).assertIsEnabled().performClick()
                }

                // The signed read is asynchronous; the loading card may occupy
                // the first lazy slot before the management header is measured.
                waitUntil(timeoutMillis = 20_000L) { source.skills.value is SkillsState.Empty }
                waitForIdle()
                check(admin.state.value === bound && source.isOwnedBy(bound.api) && bound.api.skillInstall != null)
                onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                click("导入技能")
                onNode(hasSetTextAction()).performTextInput(DOCUMENT)
                check(statuses().isEmpty())
                click("发送预检")
                show("格式通过")
                check(statuses().isEmpty())
                click("提交待审…")
                show("确认提交")
                check(statuses().isEmpty())
                click("确认提交")
                show("查看待审版本")
                check(statuses() == listOf("pending"))
                click("查看待审版本")
                show("审核技能")
                click("批准此版本…")
                show("确认操作")
                check(statuses() == listOf("pending"))
                click("确认操作")
                show("已批准")
                check(statuses() == listOf("active"))
                click("返回列表并刷新")
                show("查看详情")
                click("导入技能")
                onNode(hasSetTextAction()).performTextInput(DOCUMENT.replace("Read the marker", "Read another marker"))
                click("发送预检")
                show("格式通过")
                click("提交待审…")
                click("确认提交")
                show("查看待审版本")
                click("查看待审版本")
                show("审核技能")
                click("批准此版本…")
                click("确认操作")
                show("已批准")
                check(read().body.contains("another marker"))
                click("返回列表并刷新")
                show("查看详情")
                click("查看详情")
                show("技能详情")
                show("local-render")
                click("回滚到 r1…")
                show("确认回滚")
                check(read().body.contains("another marker"))
                click("确认回滚")
                show("已回滚")
                check(read().body.contains("Read the marker"))
                click("返回列表并刷新")
                show("查看详情")
                click("查看详情")
                show("技能详情")
                show("local-render")
                click("卸载技能…")
                onNodeWithText("核对卸载范围").assertIsNotEnabled()
                onNode(hasSetTextAction()).performTextInput("local-render")
                click("核对卸载范围")
                show("确认卸载")
                check(statuses() == listOf("active"))
                click("确认卸载")
                show("已卸载")
                check(statuses().isEmpty())
            }
            check(runBlocking { owner.logout() })
            println("Signed skill UI: preview, pending, approval, update, rollback and typed removal reached the HTTPS ledger")
        } finally { owner.close() }
    }

    private val DOCUMENT = """
        ---
        name: local-render
        description: Offline UI verification
        when_to_use: Only during local verification
        triggers: ["local-render"]
        ---

        ## When to Use
        - Local verification.

        ## Procedure
        1. Read the marker.

        ## Pitfalls
        - Do not run anything.

        ## Verification
        - Confirm the marker.
    """.trimIndent()
}
