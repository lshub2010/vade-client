package vade.android.features.secondary

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.android.features.chat.attempt
import vade.android.integration.TransportMark
import vade.android.integration.VadeConnection
import vade.android.integration.diagnosticZip
import vade.ui.chat.formatBytes

@Composable
internal fun TransportLabel(mark: TransportMark) {
    val colors = VadeDesign.colors
    Text(mark.label, color = when (mark) {
        TransportMark.Noise -> colors.success
        TransportMark.Tls -> colors.accent
        TransportMark.Plain, TransportMark.Unverified -> colors.danger
        TransportMark.Offline -> colors.textSecondary
    }, style = VadeDesign.typography.subtitle)
    Hint(mark.detail)
}

@Composable
internal fun DiagnosticsExport(connection: VadeConnection, version: String, build: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember(connection.workspace) { mutableStateOf<ByteArray?>(null) }
    var selected by remember(connection.workspace) { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val data = selected
        selected = null
        if (data != null && uri?.scheme == "content") {
            busy = true
            scope.launch {
                try {
                    val saved = attempt {
                        withContext(Dispatchers.IO) {
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(data) }
                        }
                        true
                    }
                    Toast.makeText(context, if (saved == true) "已保存诊断包" else "诊断包保存失败", Toast.LENGTH_LONG).show()
                } finally { busy = false }
            }
        }
    }
    Panel {
        Section("本机诊断包")
        Hint("仅包含版本、平台、连接状态和本次运行最近 100 条连接事件。不包含地址、凭据、消息、附件或原始日志。")
        VadeLiquidButton(enabled = !busy && selected == null, onClick = {
            val mark = connection.transport
            val events = connection.history.snapshot()
            busy = true
            scope.launch {
                try {
                    preview = attempt {
                        withContext(Dispatchers.Default) {
                            diagnosticZip(build, version, android.os.Build.VERSION.SDK_INT, mark, events)
                        }
                    }
                    if (preview == null) Toast.makeText(context, "无法准备诊断包", Toast.LENGTH_SHORT).show()
                } finally { busy = false }
            }
        }) { Text("预览诊断包") }
    }
    preview?.let { bytes ->
        Confirm("保存诊断包？", "Vade-Diagnostics.zip · ${formatBytes(bytes.size.toLong())}\napp.txt：版本、平台与连接状态\nconnections.csv：最近的连接事件和时间",
            "选择位置", { preview = null }) {
            selected = bytes
            runCatching { save.launch("Vade-Diagnostics.zip") }.onFailure {
                selected = null
                preview = null
                Toast.makeText(context, "文件选择器不可用", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
