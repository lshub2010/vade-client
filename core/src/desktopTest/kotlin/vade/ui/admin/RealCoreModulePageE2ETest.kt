package vade.ui.admin

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assume.assumeTrue
import vade.ui.data.*
import vade.ui.module.*
import vade.ui.protocol.*

internal enum class ModulePageProbe { INLINE, REFERENCE, STATIC }

/** Distinct signed admin, module and paired UI credentials. Only the local ping tool is exercised. */
class RealCoreModulePageE2ETest {
    @org.junit.Test(timeout = 130_000)
    fun pairedModulePageResolvesAndCallsOneDeclaredToolOverWss() = exercise(ModulePageProbe.INLINE)

    @org.junit.Test(timeout = 130_000)
    fun pinnedReferenceResolvesUsingBothDeclaredReaders() = exercise(ModulePageProbe.REFERENCE)

    @org.junit.Test(timeout = 130_000)
    fun staticPageNeedsNoStateReaderAndReturnsRevisionZero() = exercise(ModulePageProbe.STATIC)

    private fun exercise(probe: ModulePageProbe) {
        assumeTrue("Supply the locally built SDK wheel", !System.getenv("VADE_TEST_SDK_WHEEL").isNullOrBlank())
        DesktopAdminOwnerTest().exerciseRealCore(probe)
    }
}

/** Called only inside the child VM that trusts the fixture's two temporary loopback certificates. */
internal suspend fun verifyLiveModulePage(
    admin: WorkspaceAdminAccess, owner: DesktopAdminOwner, ws: String, browserCode: String,
) {
    val probe = ModulePageProbe.valueOf(checkNotNull(System.getenv("VADE_TEST_PAGE_KIND")))
    val endpoint = URI(ws)
    check(endpoint.scheme == "wss" && endpoint.host == "127.0.0.1" && endpoint.port in 1..65535 &&
        endpoint.path == "/ws" && endpoint.userInfo == null && endpoint.query == null && endpoint.fragment == null)
    val ticket = ModuleInviteForm(checkNotNull(admin.api.moduleInvites)) { owner.state.value === admin }
    val module = "com.example.handoff"
    val instance = "handoff-1"
    val page = "overview"
    val temp = Path.of(checkNotNull(System.getenv("VADE_TEST_LOCAL_MODULE"))).parent
    val python = checkNotNull(System.getenv("VADE_TEST_PYTHON"))
    ticket.update(module)
    ticket.updateInstance(instance)
    ticket.proposeIssue()
    ticket.confirm()
    val sdk = ProcessBuilder(python, "-B", "../tools/live-module-sdk.py")
        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        sdk.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(checkNotNull(ticket.code)); it.newLine() }
        ticket.dispose()
        withTimeout(15_000) {
            while (!Files.exists(temp.resolve("registered"))) {
                check(sdk.isAlive) { "isolated module failed to register" }
                delay(50)
            }
        }
        val raw = RawSourceStrings(SourceConfig.REAL, endpoint.host, endpoint.port.toString(), tls = true)
        val paired = firstRunPairingAttempt(raw, browserCode)
        check(paired is PairingAttempt.Connected) { "isolated browser pairing failed" }
        val session = RealSessionSource(VadeClientConfig(endpoint.host, endpoint.port, tls = true), paired.factory)
        try {
            session.connect()
            withTimeout(7_000) { session.state.first { it is RealSessionState.Connected } }
            val client = checkNotNull(session.client)
            val listed = client.uiModules().modules.single { it.moduleId == module && it.instanceId == instance }
            check(listed.online && listed.pages.single().id == page)
            val source = RealModulePageSource(client)
            check(source.loadPage(module, instance, page) == null)
            val result = source.fetchPage(module, instance, page, setOf(page))
            check(result.nodeCount == 3 && result.actionCount == 1)
            checkNotNull(source.loadPage(module, instance, page))
            check(source.loadState(module, instance, page) == null)
            val state = source.fetchState(module, instance, page)
            if (probe == ModulePageProbe.STATIC) {
                check(state.isEmpty() && source.loadState(module, instance, page) == state)
                val direct = client.uiStateGet(StateGetParams(module, instance, page))
                check(direct.rev == 0L && direct.state.isEmpty())
            } else {
                check(state["label"] == JsonPrimitive("Local module"))
            }
            val report = PageResolveReport()
            val env = PageEnv(state, listed.online, listed.version)
            val tree = ModulePageResolver.resolve(result.root, env, report) as ResolvedNode.Column
            check((tree.children.first() as ResolvedNode.TextLeaf).text == "Local module")
            val component = tree.children.last() as ResolvedNode.Component
            val button = component.payload as ResolvedComponent.Button
            val intent = button.action as PageAction.ToolCall
            check(button.enabled && button.text == "Ping" && intent.tool == "ping" && intent.args.isEmpty())
            check(report.notices.isEmpty())
            check(!Files.exists(temp.resolve("pinged"))) { "rendering a page must not execute its tool" }
            val action = client.uiToolCall(ToolCallParams(module, instance, page, intent.tool, intent.args, "local-ping"))
            check(action.status == "ok" && action.approval == null && action.callId == "local-ping")
            check(action.result?.jsonObject?.get("ready") == JsonPrimitive(true))
            check(Files.exists(temp.resolve("pinged")))
            println("Module page ($probe): verified independent pairing, WSS directory, typed page, state binding and one local Ping")
        } finally {
            session.disconnect()
            try { paired.factory.revokeSession() } finally { paired.factory.dispose() }
        }
    } finally {
        ticket.dispose()
        Files.createFile(temp.resolve("finish"))
        if (!sdk.waitFor(10, TimeUnit.SECONDS)) sdk.destroy()
    }
    check(sdk.waitFor(5, TimeUnit.SECONDS) && sdk.exitValue() == 0) { "SDK fixture did not exit cleanly" }
}
