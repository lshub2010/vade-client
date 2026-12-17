package vade.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import vade.skills.zipBlocks
import vade.ui.admin.*
import vade.ui.app.*
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.real.RealSkillsSource
import vade.ui.pages.skills.NativeArchivePage
import vade.ui.pages.skills.SkillsPage
import vade.ui.pages.skills.SkillsState
import vade.ui.platform.DesktopSecretFile

class SignedZipRenderTest {
    @Test fun pickerAndReviewTextAreBoundedPlainText() {
        val folder = Files.createTempDirectory("zip-picker")
        val path = folder.resolve("test.ZIP")
        val other = folder.resolve("test.md")
        try {
            val bytes = zipFixture()
            Files.write(path, bytes)
            Files.write(other, bytes)
            assertEquals(bytes.size, readSkillZip(path).size)
            assertFails { readSkillZip(other) }
            Files.write(path, bytes.copyOf(1_048_577))
            assertFails { readSkillZip(path) }
        } finally {
            Files.deleteIfExists(path); Files.deleteIfExists(other); Files.deleteIfExists(folder)
        }
        val text = "x".repeat(255) + "🧭\n<a>raw</a>"
        assertEquals(text, zipBlocks(text).joinToString(""))
        assertEquals("a\\u202e\\\\", zipBlocks("a\u202e\\").single())
        assertEquals("\\U000e0001🧭", zipBlocks("\uDB40\uDC01🧭").single())
    }

    @org.junit.Test(timeout = 135_000)
    fun realPinnedZipPendingAndSeparatePasswordVerdict() {
        SignedAdminFixture.start(SignedZipRender::class.java, withSdk = false)
    }
}

private fun zipFixture(name: String = "zip-native"): ByteArray {
    val doc = """
        ---
        name: $name
        description: Synthetic review only
        when_to_use: Only during local verification
        triggers: ["zip-native"]
        ---

        ## When to Use
        - Test only.
        ## Procedure
        - Read the local fixture.
        ## Pitfalls
        - Do not run anything.
        ## Verification
        - Check the marker.
    """.trimIndent()
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((path, value) in listOf("SKILL.md" to doc, "references/one.txt" to "<p>plain 🧭</p>")) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(value.encodeToByteArray())
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

/** Inject only the local file-dialog result. Network, login, ledger and UI actions are real. */
@OptIn(ExperimentalTestApi::class)
object SignedZipRender {
    @JvmStatic
    fun main(args: Array<String>) {
        val invitation = checkNotNull(parseBindUri(readln()))
        check(invitation.host.startsWith("127.0.0.1:"))
        val owner = DesktopAdminOwner { DesktopSecretFile(Path.of(args.single(), "identity"), "fixture") }
        val password = "correct-horse-battery" // disposable fixture only
        try {
            val bound = runBlocking {
                val peer = owner.inspectIdentity(owner.inspectCertificate(invitation))
                owner.enroll(peer, password, "fixture local password".toCharArray())
                checkNotNull(owner.state.value)
            }
            val admin = object : WorkspaceAdmin {
                override val state = owner.state
                @Composable override fun Controls() = Unit
                override fun close() = Unit
            }
            val picker = object : WorkspacePicker, NativeArchivePage by DesktopZipPage({
                SkillZipSelection.read(zipFixture().inputStream())
            }) {
                override suspend fun pick(): WorkspaceSelection? = error("not a chat attachment")
            }
            val source = RealSkillsSource(bound.api)
            fun ledger() = runBlocking { (bound.api.listSkills() as AdminResult.Ok).value.items }
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalWorkspaceAdmin provides admin, LocalWorkspacePicker provides picker) {
                        VadeTheme(darkTheme = false) { SkillsPage(source) }
                    }
                }
                fun show(label: String) {
                    waitUntil(timeoutMillis = 20_000L) {
                        onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                fun click(label: String) {
                    show(label)
                    onNodeWithText(label).performScrollTo().assertIsEnabled().performClick()
                }
                fun readBoth(action: String) {
                    show("下一个文件")
                    onNodeWithText(action).assertIsNotEnabled()
                    click("下一个文件")
                    show("<p>plain 🧭</p>")
                    click("已预览全部文件并核对摘要")
                    click(action)
                }
                waitUntil(timeoutMillis = 20_000L) { source.skills.value is SkillsState.Empty }
                click("导入本地 ZIP")
                click("选择本地 ZIP")
                check(ledger().isEmpty())
                click("发送 ZIP 预检")
                readBoth("提交 ZIP 待审…")
                check(ledger().isEmpty())
                click("确认操作")
                show("已提交「zip-native」")
                check(ledger().single().let { it.status == "pending" && it.description.isEmpty() })
                check(runBlocking { bound.api.getSkill("zip-native") } == AdminResult.Forbidden)
                click("返回列表并刷新")
                click("若为本地 ZIP，单独复核")
                onNodeWithText("验证并查看 ZIP 原文").assertIsNotEnabled()
                onNode(hasSetTextAction()).performTextInput(password)
                click("验证并查看 ZIP 原文")
                readBoth("批准 ZIP…")
                check(ledger().single().status == "pending")
                click("确认操作")
                show("已批准「zip-native」")
                check(ledger().single().let { it.status == "active" && it.revision == 1 })
            }
            // A distinct archive: decline through the same pinned transport, then verify logout.
            runBlocking {
                val access = checkNotNull(bound.api.skillInstall)
                fun current() = owner.state.value === bound
                val install = checkNotNull(access.openZip(current = ::current))
                val input = SkillZipSelection.read(zipFixture("zip-decline").inputStream())
                check(install.startPicking())
                install.selected(input)
                install.preview(input)
                val first = checkNotNull(install.view)
                first.files.forEach { install.fileShown(first, it) }
                install.acknowledge(first, true)
                install.propose(first, ZipChoice.Install)
                install.confirm(checkNotNull(install.decision))
                check(install.success)
                val review = checkNotNull(access.openZip("zip-decline", 0, ::current))
                review.review(password)
                val second = checkNotNull(review.view)
                second.files.forEach { review.fileShown(second, it) }
                review.acknowledge(second, true)
                review.propose(second, ZipChoice.Reject, "test only")
                review.confirm(checkNotNull(review.decision))
                check(review.success)
                check((bound.api.listSkills() as AdminResult.Ok).value.items.single().name == "zip-native")
                check(owner.logout())
            }
        } finally { owner.close() }
    }
}
