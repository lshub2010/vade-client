package vade.ui.admin

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import vade.ui.platform.DesktopSecretFile

class DesktopAdminOwnerTest {
    @Test
    fun softwareKeyIsBoundToTheVerifiedPeerAndSurvivesRestart() {
        val root = Files.createTempDirectory("admin-key-test")
        val path = root.resolve("device")
        try {
            val file = DesktopSecretFile(path, "test")
            val peer = AdminPeer("https://127.0.0.1:8444", "ab".repeat(32), "cd".repeat(32))
            val password = "fixture key passphrase".toCharArray()
            val key = DesktopAdminKey.create(file, peer, password)
            val loaded = DesktopAdminKey.read(file, password)
            assertEquals(key.peer, loaded.peer)
            assertContentEquals(key.pair.public.encoded, loaded.pair.public.encoded)
            assertEquals(44, loaded.pair.public.encoded.size)
        } finally {
            Files.deleteIfExists(path)
            Files.deleteIfExists(root)
        }
    }

    @org.junit.Test(timeout = 135_000)
    fun pinnedLoginRotatesAndResumesOnIsolatedRealCore() = exerciseRealCore()

    internal fun exerciseRealCore(probe: ModulePageProbe? = null) =
        SignedAdminFixture.start(DesktopAdminLoop::class.java, probe?.name)
}

object DesktopAdminLoop {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        val invitation = checkNotNull(parseBindUri(readln()))
        check(invitation.host.startsWith("127.0.0.1:"))
        val password = "correct-horse-battery" // Core's isolated conftest account
        val local = "fixture local password".toCharArray()
        val file = DesktopSecretFile(Path.of(args.single(), "identity"), "fixture")
        val owner = DesktopAdminOwner { file }
        try {
            val cert = owner.inspectCertificate(invitation)
            val review = owner.inspectIdentity(cert)
            val result = owner.enroll(review, password, local)
            val first = checkNotNull(owner.state.value) { result }
            check(first.api.writable)
            if (System.getenv("VADE_TEST_PAGE_ONLY") == "1") {
                verifyLiveModulePage(first, owner, readln(), readln())
                check(owner.logout())
                return@runBlocking
            }
            check(first.api.listSkills() is AdminResult.Ok)
            val invites = ModuleInviteForm(checkNotNull(first.api.moduleInvites)) { owner.state.value === first }
            invites.update("com.example.loopback")
            check(invites.canIssue)
            invites.proposeIssue(); invites.confirm()
            check(invites.code?.length == 9 && invites.remaining in 1L..180L) { "no valid module invitation" }
            // Wait for the real short-lived grant, not an assumed fetch duration.
            withTimeout(12_000) { while (first.api.writable) delay(100) }
            invites.proposeRevoke(); invites.confirm() // same owner; resolve an expired access grant before this one-shot DELETE
            check(!invites.pending && invites.code == null && invites.notice?.contains("已撤销") == true) {
                "module invitation revocation not confirmed: ${invites.notice ?: "login changed"}"
            }
            check(first.api.listSkills() is AdminResult.Ok)
            check(owner.logout())
            invites.proposeIssue(); invites.confirm()
            check(!invites.pending && invites.code == null)
            invites.dispose()
            check(first.api.listSkills() is AdminResult.Unauthorized)
            val resumed = owner.signIn(first.address, password, local)
            val current = checkNotNull(owner.state.value) { resumed }
            check(current.deviceId == first.deviceId && current.api.listSkills() is AdminResult.Ok)
            verifySignedSkillFlow(current) { owner.state.value === current }
            if (!System.getenv("VADE_TEST_SDK_WHEEL").isNullOrBlank()) {
                if (System.getenv("VADE_TEST_POLICY") == "1") {
                    val access = checkNotNull(current.api.policyAccess)
                    val firstEditor = PolicyEditor(access) { owner.state.value === current }
                    val secondEditor = PolicyEditor(access) { owner.state.value === current }
                    firstEditor.refresh(); secondEditor.refresh()
                    fun stage(editor: PolicyEditor, key: String, value: String) {
                        val row = editor.rows.single { it.key == key }
                        check(row.writable) { "test key is not writable: $key" }
                        editor.edit(row); editor.update(value); editor.propose()
                        checkNotNull(editor.question)
                    }
                    val memory = "memory.recall_k_max"
                    stage(firstEditor, memory, "19")
                    stage(secondEditor, memory, "18")
                    firstEditor.confirm()
                    check(firstEditor.rows.single { it.key == memory }.value == "19")
                    check(firstEditor.notice.orEmpty().contains("尚未送达模块")) { "must report unsent module notification" }
                    secondEditor.confirm()
                    check(secondEditor.notice.orEmpty().contains("其他管理员"))
                    check(secondEditor.rows.single { it.key == memory }.value == "19")
                    val skill = "skills.l0_token_budget"
                    stage(secondEditor, skill, "3100"); secondEditor.confirm()
                    check(secondEditor.rows.single { it.key == skill }.value == "3100")
                    check(secondEditor.notice.orEmpty().contains("Core 已确认热更新"))
                    firstEditor.dispose(); secondEditor.dispose()
                    println("Signed policy: local hot update, unsent module notification and stale write rejection verified")
                }
                // A second invitation, passed privately to the real SDK. Never pass the
                // secret via argv, env, a file, test report, stdout or exception details.
                val form = ModuleInviteForm(checkNotNull(current.api.moduleInvites)) { owner.state.value === current }
                form.update("com.example.handoff")
                if (System.getenv("VADE_TEST_BOUND_INSTANCE") == "1") form.updateInstance("handoff-1")
                form.proposeIssue(); form.confirm()
                val code = checkNotNull(form.code)
                if (System.getenv("VADE_TEST_BOUND_INSTANCE") == "1") {
                    val pending = NodeDirectory(checkNotNull(current.api.nodeAccess)) { owner.state.value === current }
                    pending.refresh()
                    val slot = pending.rows.single { it.id == "com.example.handoff#handoff-1" }
                    check(slot.status == "待配对" && slot.toolCount == 0 && slot.enabled == null)
                    pending.propose(slot)
                    check(pending.confirmation == null)
                    pending.dispose()
                    println("Native admin: invitation constrained to one pending instance")
                }
                val python = checkNotNull(System.getenv("VADE_TEST_PYTHON"))
                val sdk = ProcessBuilder(python, "-B", "../tools/live-module-sdk.py")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                try {
                    sdk.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(code); it.newLine() }
                    val versioned = System.getenv("VADE_TEST_GOVERNANCE_V2") == "1"
                    if (versioned) {
                        val markers = Path.of(checkNotNull(System.getenv("VADE_TEST_LOCAL_MODULE"))).parent
                        val live = NodeDirectory(checkNotNull(current.api.nodeAccess)) { owner.state.value === current }
                        try {
                            withTimeout(15_000) {
                                while (!Files.exists(markers.resolve("registered"))) {
                                    check(sdk.isAlive) { "live SDK failed to register" }
                                    delay(50)
                                }
                            }
                            live.refresh()
                            check(live.requiresPreview)
                            live.review(live.rows.single { it.id == "com.example.handoff#handoff-1" })
                            val preview = checkNotNull(live.preview) { "signed preview missing: ${live.notice}" }
                            check(preview.connected && preview.tools.single().name == "ping")
                            live.choose(preview.controls.single { it.kind == NodeMutation.DISCONNECT })
                            checkNotNull(live.question)
                            live.confirm()
                            check(live.notice.orEmpty().contains("已请求断开") ||
                                live.notice.orEmpty().contains("已再次改变")) { "signed disconnect missing: ${live.notice}" }
                            println("Native admin: previewed and disconnected the signed live SDK registration")
                        } finally {
                            live.dispose()
                            Files.createFile(markers.resolve("finish"))
                        }
                    }
                    check(sdk.waitFor(35, TimeUnit.SECONDS) && sdk.exitValue() == 0) { "SDK handoff failed" }
                    println("Native admin handoff: packaged SDK registered via trusted WSS and reconnected without a code")
                    if (System.getenv("VADE_TEST_GOVERNANCE") == "1") {
                        val id = "com.example.handoff#handoff-1"
                        val nodes = NodeDirectory(checkNotNull(current.api.nodeAccess)) { owner.state.value === current }
                        nodes.refresh()
                        val registered = checkNotNull(nodes.rows.singleOrNull { it.id == id }) {
                            "registered SDK instance absent from admin directory: ${nodes.notice}"
                        }
                        check(registered.enabled == true) { "missing governance projection" }
                        val observer = NodeDirectory(checkNotNull(current.api.nodeAccess)) { owner.state.value === current }
                        val subscription = launch { observer.watch() }
                        suspend fun stageSwitch(row: AdminNode) {
                            nodes.review(row)
                            if (nodes.requiresPreview) {
                                val preview = checkNotNull(nodes.preview) { "missing preview: ${nodes.notice}" }
                                nodes.choose(preview.controls.single { it.kind == NodeMutation.SWITCH })
                            }
                            checkNotNull(nodes.question)
                        }
                        suspend fun awaitPeer(enabled: Boolean) = withTimeout(8_000) {
                            while (!observer.live || observer.rows.singleOrNull { it.id == id }?.enabled != enabled)
                                delay(30)
                        }
                        try {
                            awaitPeer(true)
                            // Keep the view open through one real eight-second access-grant renewal.
                            delay(9_000)
                            awaitPeer(true)
                            stageSwitch(registered)
                            checkNotNull(nodes.question)
                            nodes.cancel()
                            check(nodes.confirmation == null && nodes.rows.single().enabled == true)
                            stageSwitch(registered); nodes.confirm()
                            val disabled = checkNotNull(nodes.rows.singleOrNull { it.id == id && it.enabled == false }) {
                                "signed disable was not read back: ${nodes.notice}"
                            }
                            awaitPeer(false)
                            stageSwitch(disabled); nodes.confirm()
                            check(nodes.rows.singleOrNull { it.id == id && it.enabled == true }?.status == "离线") {
                                "enable must permit a reconnect, not start the module: ${nodes.notice}"
                            }
                            awaitPeer(true)
                            println("Second signed view: disable and re-enable observed via SSE invalidation")
                        } finally {
                            observer.dispose()
                            subscription.cancelAndJoin()
                        }
                        if (versioned) {
                            suspend fun inspect(): NodeReview {
                                nodes.review(nodes.rows.single { it.id == id })
                                return checkNotNull(nodes.preview) { "missing versioned preview: ${nodes.notice}" }
                            }
                            val first = inspect()
                            check(first.effectiveMode == "pooled")
                            nodes.choose(first.controls.single { it.kind == NodeMutation.CONCURRENCY })
                            nodes.confirm()
                            val limited = inspect()
                            check(limited.effectiveMode == "exclusive")
                            val tool = limited.tools.single { it.name == "ping" }
                            nodes.choose(limited.actionsFor(tool).last())
                            nodes.confirm()
                            val raised = inspect()
                            check(raised.tools.single().effective == "high")
                            check(raised.actionsFor(raised.tools.single()).isEmpty())
                            nodes.choose(raised.controls.single { it.permanent })
                            check(nodes.question.orEmpty().contains(id))
                            nodes.confirm()
                            check(nodes.notice.orEmpty().contains("已吊销")) { "missing revoke result: ${nodes.notice}" }
                            check(nodes.rows.none { it.id == id && (!it.rejected || it.enabled != null) })
                            println("Signed governance: tightened admission, raised risk and revoked the disposable binding")
                        }
                        nodes.dispose()
                        println("Native admin governance: disabled and re-enabled the paired SDK, transport remained offline")
                    }
                } finally {
                    form.dispose()
                    if (sdk.isAlive) sdk.destroy()
                }
            }
            check(owner.logout())
        } finally { owner.close(); local.fill('\u0000') }
    }
}
