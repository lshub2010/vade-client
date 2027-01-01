package vade.ui.pages.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vade.ui.app.DIAGNOSTIC_NAME
import vade.ui.app.DiagnosticArchive
import vade.ui.app.SaveOutcome
import vade.ui.app.WorkspaceDiagnostics
import vade.ui.app.WorkspaceMode
import vade.ui.ds.components.GlassCard
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.PagePrimaryButton
import vade.ui.pages.PageText
import vade.ui.pages.PageTextButton

/** Only used by the paired Desktop/Web workspace, never by a demo or an Android screen. */
@Composable
internal fun WorkspaceDiagnosticsCard(diagnostics: WorkspaceDiagnostics) = key(diagnostics) {
    val colors = VadeDesign.colors
    val typography = VadeDesign.typography
    val spacing = VadeDesign.spacing
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<DiagnosticArchive?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun prepare() {
        if (busy) return
        val snapshot = diagnostics.snapshot()
        message = null
        busy = true
        scope.launch {
            try {
                preview = withContext(Dispatchers.Default) { DiagnosticArchive.prepare(snapshot) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                preview = null
                message = "无法准备诊断包，请重试。"
            } finally {
                busy = false
            }
        }
    }

    fun save(archive: DiagnosticArchive) {
        if (busy || preview !== archive) return
        busy = true
        message = null
        // A Web download must remain part of the original user gesture.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                message = when (diagnostics.destination.save(archive)) {
                    SaveOutcome.Saved -> "诊断包已保存。"
                    SaveOutcome.Requested -> "已请求下载，请在浏览器中确认。"
                    SaveOutcome.Cancelled -> "已取消保存。"
                    SaveOutcome.Exists -> "该文件已存在，请更换文件名。"
                    SaveOutcome.InvalidName -> "文件名需要以 .zip 结尾。"
                    SaveOutcome.Failed -> "未能导出，请检查下载或保存权限。"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "未能导出，请检查下载或保存权限。"
            } finally {
                busy = false
            }
        }
    }

    // Keep the focused control mounted during asynchronous preparation. The
    // action guards above and disabled semantics prevent reentry without
    // detaching the workspace keyboard shortcut target.
    val action = Modifier.semantics { if (busy) disabled() }
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing.space8)) {
            PageText("本机诊断包", style = typography.subtitle)
            PageText(
                "仅保留当前连接在本次运行中观察到的状态，最多 100 条。不含地址、凭据、消息、附件或原始日志，不会上传。",
                style = typography.caption, color = colors.textSecondary,
            )
            PageTextButton(
                label = if (busy) "处理中" else if (preview == null) "预览诊断包" else "重新预览",
                onClick = ::prepare, modifier = action,
            )
            preview?.let { archive ->
                var expanded by remember(archive) { mutableStateOf(false) }
                PageText("$DIAGNOSTIC_NAME · ${archive.size} 字节", style = typography.subtitle)
                PageText(
                    "预览时${archive.state.title}，实际记录 ${archive.count} 条。只保存这份快照。",
                    style = typography.caption, color = colors.textSecondary,
                )
                for (file in archive.files) {
                    val description = when (file.name) {
                        "app.txt" -> "版本、UTC 构建标识、平台与连接状态"
                        "connections.csv" -> "连接状态与时间"
                        else -> "连接状态计数"
                    }
                    PageText("${file.name} · ${file.size} 字节 · $description", style = typography.caption)
                }
                PageTextButton(
                    if (expanded) "收起内容" else "查看全部内容",
                    onClick = { expanded = !expanded },
                )
                if (expanded) {
                    key(archive) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                            for (file in archive.files) {
                                PageText(file.name, style = typography.caption, color = colors.textSecondary)
                                PageText(file.content, style = typography.caption)
                            }
                        }
                    }
                }
                PagePrimaryButton(
                    label = if (diagnostics.mode == WorkspaceMode.Browser) "下载诊断包" else "选择保存位置",
                    onClick = { save(archive) }, modifier = action,
                )
            }
            message?.let { PageText(it, style = typography.caption) }
        }
    }
}
