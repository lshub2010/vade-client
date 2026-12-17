package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import vade.ui.chat.DraftStore
import vade.ui.data.PairingRuntime
import vade.ui.data.PairingStores
import vade.ui.data.SessionRevocation
import vade.ui.ds.components.GlassButton
import vade.ui.ds.tokens.VadeDesign
import vade.ui.protocol.VadeTransportFactory

/** JVM only. Browser and Android's separate onboarding never receive this service. */
internal class NoiseLibraryUnavailable : Exception()

internal interface WorkspaceDeviceVault {
    val exists: Boolean
    suspend fun open(password: CharArray, create: Boolean): WorkspaceDeviceIdentity
}

internal interface WorkspaceDeviceIdentity {
    val publicKey: String
    val fingerprint: String
    fun factory(target: EntryEndpoint, coreKey: String): WorkspaceNoiseFactory
    fun close()
}

internal interface WorkspaceSealedDrafts {
    val store: DraftStore
    suspend fun prepare(sessionId: String): Boolean
    fun finish()
}

internal interface WorkspaceNoiseFactory : VadeTransportFactory {
    fun sealedDrafts(): WorkspaceSealedDrafts? = null
    val verifiedNoise: Boolean
}

/** Check possession of the pinned key *before* retiring a previous browser login. */
internal suspend fun pairWorkspaceDevice(
    target: EntryEndpoint, identity: WorkspaceDeviceIdentity, coreKey: String,
): SessionRevocation {
    require(parseEntryEndpoint(target.address) == target)
    val pin = coreKey.trim().lowercase()
    require(Regex("[a-f0-9]{64}").matches(pin) && pin.any { it != '0' } && pin != identity.publicKey)
    val old = PairingRuntime.pairedFactory
    check(old?.requiresDisconnectBeforePairing != true)
    val factory = identity.factory(target, pin)
    try {
        check(withTimeoutOrNull(15_000L) {
            factory.connect().close()
            factory.verifiedNoise
        } == true)
        check(PairingRuntime.pairedFactory === old)
        val result = PairingRuntime.unpair()
        PairingStores.clear()
        PairingRuntime.install(factory, target.host, target.port, target.tls)
        return result
    } finally {
        if (PairingRuntime.pairedFactory !== factory) withContext(NonCancellable) { factory.dispose() }
    }
}

@Composable
internal fun WorkspaceDeviceForm(
    vault: WorkspaceDeviceVault,
    target: EntryEndpoint?,
    busy: Boolean,
    launch: (suspend () -> Unit) -> Unit,
    onResult: (SessionRevocation) -> Unit,
) {
    val colors = VadeDesign.colors
    var identity by remember(vault) { mutableStateOf<WorkspaceDeviceIdentity?>(null) }
    var creating by remember(vault) { mutableStateOf(!vault.exists) }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var pin by remember(target) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val current = identity
    DisposableEffect(current) { onDispose { current?.close() } }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("设备密钥 · Noise IK", style = VadeDesign.typography.body, color = colors.onSurface)
        if (current == null) {
            Text(if (creating) "为本机软件密钥设置独立口令（12–256 个字符）。密钥加密保存在本机，口令无法找回。"
                 else "使用本机密钥口令解锁。口令不会发给 Core，也不是管理员密码。",
                style = VadeDesign.typography.caption, color = colors.textSecondary)
            TextField(password, { password = it; error = null }, enabled = !busy,
                visualTransformation = PasswordVisualTransformation(), label = "本机密钥口令", singleLine = true,
                modifier = Modifier.fillMaxWidth())
            if (creating) TextField(confirmation, { confirmation = it; error = null }, enabled = !busy,
                visualTransformation = PasswordVisualTransformation(), label = "再次输入口令", singleLine = true,
                modifier = Modifier.fillMaxWidth())
            GlassButton(
                enabled = !busy && password.length in 12..256 &&
                    (!creating || (password == confirmation && password.toSet().size >= 4)),
                modifier = Modifier.fillMaxWidth(),
                onClick = { launch {
                    val chars = password.toCharArray()
                    password = ""
                    confirmation = ""
                    error = null
                    try { identity = vault.open(chars, creating) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: NoiseLibraryUnavailable) { error = "无法加载此平台的原生协议库。请检查安装包。" }
                    catch (_: Exception) {
                        creating = !vault.exists
                        error = "密钥未解锁，请检查口令和本机存储。已有密钥不会被替换。"
                    } finally { chars.fill('\u0000') }
                } },
            ) { Text(if (creating) "创建本机设备密钥" else "解锁本机设备密钥") }
        } else {
            Text("请管理员登记以下本机公钥，核对指纹 ${current.fingerprint}。这不会授予审批权限。",
                style = VadeDesign.typography.caption, color = colors.textSecondary)
            SelectionContainer { Text(current.publicKey, style = VadeDesign.typography.body, color = colors.onSurface) }
            TextField(pin, { pin = it; error = null }, enabled = !busy, label = "Core X25519 公钥（64 位十六进制）",
                singleLine = true, modifier = Modifier.fillMaxWidth())
            GlassButton(
                enabled = !busy && target != null && pin.trim().length == 64, modifier = Modifier.fillMaxWidth(),
                onClick = { if (target != null) launch {
                    error = null
                    try { onResult(pairWorkspaceDevice(target, current, pin)) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { error = "未能验证设备连接。请核对 Core 地址、公钥与本机登记状态。" }
                } },
            ) { Text("验证并连接设备") }
        }
        error?.let { Text(it, style = VadeDesign.typography.caption, color = colors.danger) }
    }
}
