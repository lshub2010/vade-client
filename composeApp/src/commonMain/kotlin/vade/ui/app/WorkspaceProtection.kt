package vade.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import vade.ui.data.PairingRuntimeState
import vade.ui.data.RealSessionState
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.PageText
import vade.ui.pages.PageTone
import vade.ui.pages.color
import vade.ui.protocol.KtorTransportFactory
import vade.ui.protocol.VadeClientConfig

/** FR-8.69 / FR-8.25. Transport only: D100 permissions and admin enrollment are separate. */
internal enum class WorkspaceProtection(val label: String, val detail: String, val tone: PageTone) {
    Offline("未连接", "当前没有可确认的连接。保存过配对不代表正在传输。", PageTone.Neutral),
    Unknown("保护方式未确认", "无法确认此连接的保护方式，请核对配对信息。", PageTone.Warning),
    Noise("设备密钥 · 端到端加密", "Noise 保护本机与 Core 之间的会话消息，不含静态存储、附件上传或 Core 与模型之间的通信。", PageTone.Success),
    Browser("浏览器会话 · 仅 TLS", "TLS 只加密到服务器的传输，不是端到端加密，不含静态存储。", PageTone.Info),
    Unverified("浏览器会话 · 仅 TLS，证书未验证", "无法确认服务器身份。不是端到端加密，不含静态存储。", PageTone.Warning),
    Local("浏览器会话 · 本机 HTTP，无 TLS", "本机回环连接以明文传输消息和配对信息，不是端到端加密，不含静态存储。", PageTone.Danger),
}

internal val LocalWorkspaceProtection = compositionLocalOf<WorkspaceProtection?> { null }

internal val EntryEndpoint.isLoopback: Boolean
    get() = host.lowercase() in setOf("localhost", "127.0.0.1", "[::1]")

internal fun dataProtection(
    authMode: String?, endpoint: EntryEndpoint, verifiedTls: Boolean, verifiedNoise: Boolean = false,
): WorkspaceProtection = when {
    authMode == "device_key" && verifiedNoise -> WorkspaceProtection.Noise
    authMode != "browser_session" || verifiedNoise -> WorkspaceProtection.Unknown
    endpoint.tls -> if (verifiedTls) WorkspaceProtection.Browser else WorkspaceProtection.Unverified
    endpoint.isLoopback -> WorkspaceProtection.Local
    else -> WorkspaceProtection.Unknown
}

/**
 * Desktop additionally supports explicit pre-authorized IK. A restored browser
 * config may have no bootstrap code; this is NOT evidence of a device-key handshake.
 * Do not inspect cookies, codes, or unrelated admin device registrations.
 */
internal fun currentWorkspaceProtection(
    paired: PairingRuntimeState.Paired, config: VadeClientConfig, link: RealSessionState,
): WorkspaceProtection {
    if (link != RealSessionState.Connected || !paired.factory.isUsable) return WorkspaceProtection.Offline
    if (paired.host != config.host || paired.port != config.port ||
        paired.tls != config.tls || paired.trustMode != config.trustMode) return WorkspaceProtection.Unknown
    val target = EntryEndpoint(config.host, config.port, config.tls)
    return when (val owner = paired.factory) {
        is WorkspaceNoiseFactory -> dataProtection("device_key", target, !config.allowInsecureTls, owner.verifiedNoise)
        is KtorTransportFactory -> dataProtection("browser_session", target, !config.allowInsecureTls)
        else -> WorkspaceProtection.Unknown
    }
}

/** The editable destination is a preview, never evidence about the current socket. */
internal fun EntryEndpoint.pairingHint(): String = when {
    tls -> "配对方式：浏览器会话 · 仅 TLS。传输加密不是端到端加密，不含静态存储。"
    isLoopback -> "配对方式：浏览器会话 · 本机 HTTP，无 TLS。配对信息和消息以明文传输，请只在可信本机上使用。"
    else -> "远程配对必须使用 HTTPS。"
}

@Composable
internal fun WorkspaceProtectionDetail(mark: WorkspaceProtection) {
    var expanded by remember(mark) { mutableStateOf(false) }
    val tint = mark.tone.color()
    val action = if (expanded) "收起说明" else "保护范围"
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .clip(RoundedCornerShape(VadeDesign.radii.md)).background(tint.copy(alpha = 0.10f))
                .clickable(role = Role.Button, onClickLabel = action) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PageText("此设备 · " + mark.label, Modifier.weight(1f), VadeDesign.typography.caption, tint)
            PageText(action, style = VadeDesign.typography.caption, color = VadeDesign.colors.textSecondary)
        }
        if (expanded) PageText(mark.detail, Modifier.padding(top = 8.dp), VadeDesign.typography.caption, VadeDesign.colors.onSurface)
    }
}
