package vade.android.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import vade.android.design.glass.VadeSwitchRow
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.glass.vadeLiquidField

/**
 * Native data-plane identity setup. Public keys may be copied; the device private key
 * is never passed into this composable. No approval claim is inferred from a live socket.
 */
@Composable
internal fun NativePairingPanel(
    publicKey: String?,
    fingerprint: String?,
    busy: Boolean,
    connectedWithDeviceKey: Boolean,
    notice: String?,
    prepareKey: () -> Unit,
    connect: (host: String, port: String, corePublicKey: String, tls: Boolean) -> Unit,
) {
    val tokens = VadeDesign.tokens
    val spacing = tokens.spacing
    val context = LocalContext.current
    val host = rememberTextFieldState()
    val port = rememberTextFieldState("8443")
    val coreKey = rememberTextFieldState()
    var tls by rememberSaveable { mutableStateOf(true) }
    var copied by rememberSaveable(publicKey) { mutableStateOf(false) }

    fun copy(key: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Vade 设备公钥", key))
            copied = true
        }
    }

    Text("设备公钥配对", style = tokens.typography.title,
        modifier = Modifier.semantics { heading() })
    Text("先让 Core 管理员登记此设备的 X25519 公钥，再填写同一个 Core 的地址和公钥。浏览器配对码和管理面公钥不能用于此处。",
        color = tokens.colors.textSecondary)
    notice?.takeIf { it.isNotBlank() }?.let { Text(it, color = tokens.colors.textSecondary) }
    if (connectedWithDeviceKey) {
        Text("正在使用设备密钥连接。附件和审批权限仍由 Core 分别决定。",
            color = tokens.colors.accent)
    }
    if (publicKey == null) {
        VadeLiquidButton(primary = true, enabled = !busy, onClick = prepareKey) {
            Text(if (busy) "正在准备设备公钥…" else "生成或读取本机公钥",
                color = tokens.colors.onAccent)
        }
        return
    }
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(spacing.space16)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.space8)) {
            Text("第一步：登记设备公钥", style = tokens.typography.subtitle)
            SelectionContainer {
                Text(publicKey.chunked(16).joinToString(" "), fontFamily = FontFamily.Monospace)
            }
            fingerprint?.let { Text("设备指纹：$it", style = tokens.typography.caption) }
            VadeLiquidButton(onClick = { copy(publicKey) }) {
                Text(if (copied) "已复制公钥" else "复制设备公钥", color = tokens.colors.textPrimary)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(spacing.space8)) {
        Text("第二步：连接已授权的 Core", style = tokens.typography.subtitle)
        PairingField(host, "Core 主机名或 IP", enabled = !busy)
        PairingField(port, "端口", enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        PairingField(coreKey, "Core X25519 公钥", enabled = !busy,
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3))
        Text("64 位十六进制，从你信任的 Core 管理员处取得。",
            style = tokens.typography.caption, color = tokens.colors.textSecondary)
        VadeSwitchRow(checked = tls, enabled = !busy, leading = true, onCheckedChange = { tls = it }) {
            Text(if (tls) "使用 HTTPS" else "本机明文连接（不允许远端）")
        }
        val hostname = host.text.toString().trim()
        val portText = port.text.toString()
        val pin = coreKey.text.filterNot(Char::isWhitespace).toString()
        val portNumber = portText.toIntOrNull()
        val valid = hostname.isNotBlank() && hostname.length <= 255 &&
            portNumber != null && portNumber in 1..65535 && pin.length == 64 &&
            pin.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
        VadeLiquidButton(primary = true, enabled = !busy && valid, onClick = { connect(hostname, portText, pin, tls) }) {
            Text(if (busy) "正在验证…" else "验证公钥并连接", color = tokens.colors.onAccent)
        }
    }
}

@Composable
private fun PairingField(
    state: TextFieldState,
    label: String,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
) {
    val tokens = VadeDesign.tokens
    var focused by remember { mutableStateOf(false) }
    TextField(
        state = state,
        modifier = Modifier.fillMaxWidth()
            .vadeLiquidField(focused = focused)
            .onFocusChanged { focused = it.hasFocus },
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = Color.Transparent,
            labelColor = tokens.colors.textSecondary,
            borderColor = Color.Transparent,
        ),
        cornerRadius = tokens.radii.lg,
        cursorBrush = SolidColor(tokens.colors.accent),
        label = label,
        enabled = enabled,
        keyboardOptions = keyboardOptions,
        lineLimits = lineLimits,
    )
}
