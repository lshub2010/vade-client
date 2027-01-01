package vade.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import vade.ui.admin.*
import vade.ui.app.DesktopManagementDevices
import vade.ui.ds.theme.VadeTheme
import vade.ui.platform.DesktopSecretFile

/** Two disposable management identities, not chat sessions or real user devices. */
class SignedDeviceRenderTest {
    @org.junit.Test(timeout = 135_000)
    fun revokeOnlyTheReviewedPeerAndVerifyTheDirectoryAndAudit() {
        SignedAdminFixture.start(SignedDeviceRender::class.java, withSdk = false, peers = true)
    }
}

@OptIn(ExperimentalTestApi::class)
object SignedDeviceRender {
    @JvmStatic
    fun main(args: Array<String>) {
        val first = DesktopAdminOwner { DesktopSecretFile(Path.of(args.single(), "identity"), "fixture") }
        val second = DesktopAdminOwner { DesktopSecretFile(Path.of(args.single(), "identity-peer"), "fixture-peer") }
        fun bind(owner: DesktopAdminOwner): WorkspaceAdminAccess {
            val invitation = checkNotNull(parseBindUri(readln()))
            check(invitation.host.startsWith("127.0.0.1:"))
            return runBlocking {
                val peer = owner.inspectIdentity(owner.inspectCertificate(invitation))
                owner.enroll(peer, "correct-horse-battery", "fixture local password".toCharArray())
                checkNotNull(owner.state.value)
            }
        }

        try {
            val a = bind(first)
            val b = bind(second)
            check(a.deviceId != b.deviceId && a.address == b.address)
            val access = checkNotNull(a.api.managementDevices)
            val self = checkNotNull(a.deviceId)
            val peer = checkNotNull(b.deviceId)
            val monitor = ManagementDevices(checkNotNull(b.api.managementDevices), peer) { second.state.value === b }
            runComposeUiTest {
                setContent {
                    VadeTheme(darkTheme = false) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            DesktopManagementDevices(access, self, true) { first.state.value === a }
                        }
                    }
                }
                fun click(label: String) {
                    onNodeWithText(label).performScrollTo().assertIsEnabled().performClick()
                }
                fun show(label: String) {
                    waitUntil(timeoutMillis = 12_000L) {
                        onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                click("管理设备授权")
                show("已绑定 2 / 5")
                show("软件密钥，无硬件保护")
                onAllNodesWithText("撤销设备授权…").assertCountEquals(1)
                click("撤销设备授权…")
                show("设备 ID：$peer")
                click("取消撤销")
                show("已绑定 2 / 5")
                click("撤销设备授权…")
                show("确认撤销管理授权")
                runBlocking { monitor.refresh() }
                check(monitor.rows.size == 2 && monitor.rows.first().id == peer)
                check(monitor.rows.last().id == self && monitor.rows.last().algorithm == "ed25519")
                click("确认撤销管理授权")
                show("已撤销该设备的管理授权")
                show("已绑定 1 / 5")
                onAllNodesWithText("撤销设备授权…").assertCountEquals(0)
            }

            // One ordinary signed read on the previously open companion; no retries, new sign-in or key reuse.
            runBlocking { monitor.refresh() }
            check(monitor.rows.isEmpty() && second.state.value == null)
            monitor.dispose()
            check(first.state.value === a && runBlocking { first.logout() })
            println("Signed devices: paired two administrative peers, cancelled, confirmed and verified revocation")
        } finally {
            first.close()
            second.close()
        }
    }
}
