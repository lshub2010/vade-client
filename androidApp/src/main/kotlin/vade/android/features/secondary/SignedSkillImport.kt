package vade.android.features.secondary

import vade.android.design.components.phoneEditorColors
import android.content.ContentResolver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.components.VadeChoice
import vade.android.design.tokens.VadeDesign
import vade.ui.admin.SkillImport
import vade.ui.admin.SkillInstallAccess
import vade.ui.admin.SkillInstallForm
import vade.ui.admin.SkillSummary

@Composable
internal fun SignedSkillImport(
    access: SkillInstallAccess,
    current: () -> Boolean,
    onDenied: () -> Unit,
    back: () -> Unit,
    review: (SkillSummary) -> Unit,
) {
    val owner by rememberUpdatedState(current)
    val form = remember(access) { SkillInstallForm(access) { owner() } }
    DisposableEffect(form) { onDispose { form.dispose() } }
    LaunchedEffect(form, form.remaining > 0) {
        while (form.remaining > 0) { delay(250); form.tick() }
    }
    LaunchedEffect(form.denied) { if (form.denied) onDenied() }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    var url by remember(form) { mutableStateOf(false) }
    var input by remember(form) { mutableStateOf("") }
    var file by remember(form) { mutableStateOf<SkillImport?>(null) }
    var reading by remember(form) { mutableStateOf(false) }
    var error by remember(form) { mutableStateOf<String?>(null) }

    fun reset() {
        file = null
        input = ""
        form.clear()
        error = null
    }

    fun edit(text: String) {
        form.clear()
        file = null
        val limit = if (url) SkillImport.MAX_URL else SkillImport.MAX_TEXT
        if (text.length <= limit) input = text
        error = when {
            text.isEmpty() -> null
            url && SkillImport.https(text) == null -> "请输入 HTTPS 地址，不含凭据、查询参数或片段。"
            !url && SkillImport.document(text) == null -> "仅支持不超过 64 KiB 的有效 UTF-8 文本。"
            else -> null
        }
    }

    val editable = !form.denied && !reading && !form.busy && form.pending == null
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && editable && owner()) {
            reset()
            reading = true
            scope.launch {
                try {
                    val chosen = withContext(Dispatchers.IO) {
                        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                        val text = checkNotNull(resolver.openInputStream(uri)?.use { it.readSkillText() })
                        checkNotNull(SkillImport.document(text))
                    }
                    if (owner()) file = chosen
                } catch (exc: CancellationException) { throw exc }
                catch (_: Exception) { error = "请检查文件授权和 UTF-8 编码，正文不得超过 64 KiB。" }
                finally { reading = false }
            }
        }
    }
    val source = remember(input, url, file, error) {
        if (error != null) null else file ?: if (url) SkillImport.https(input) else SkillImport.document(input)
    }
    VadeLiquidButton(onClick = back) { Text("返回技能列表") }
    if (form.pending == null && !form.denied) Panel {
        Section("导入技能")
        Hint("接收方 · ${form.target}")
        if (editable) FilterStrip {
            VadeChoice("SKILL.md", !url) { if (url) { reset(); url = false } }
            VadeChoice("HTTPS 地址", url) { if (!url) { reset(); url = true } }
        }
        if (file != null) {
            Text("已选择文档 · ${file?.size} 字节")
        } else TextField(
            input, ::edit, label = if (url) "包含技能的 HTTPS 地址" else "粘贴 SKILL.md",
            singleLine = url, minLines = if (url) 1 else 3, maxLines = if (url) 1 else 8,
            enabled = editable, modifier = Modifier.fillMaxWidth(), colors = phoneEditorColors(),
            cursorBrush = SolidColor(VadeDesign.colors.accent),
        )
        Hint(if (url) "预检会将地址发送到管理面，由它下载并校验。仅提交你信任的公开来源。"
            else "预检会将全文发到上方管理面。请勿包含密钥。")
        error?.let { Text(it, color = VadeDesign.colors.danger) }
        Actions {
            if (!url && file == null && input.isEmpty()) {
                VadeLiquidButton(enabled = editable, onClick = {
                    try { picker.launch(arrayOf("text/*", "application/octet-stream")) }
                    catch (_: android.content.ActivityNotFoundException) { error = "没有可用的文件选择器，请粘贴正文。" }
                }) { Text("选择文件") }
            }
            if (file != null || input.isNotEmpty()) VadeLiquidButton(enabled = editable, onClick = ::reset) { Text("清空") }
            VadeLiquidButton(enabled = editable && source != null && form.confirmation == null, primary = true,
                onClick = { source?.let { scope.launch { form.inspect(it) } } }) {
                Text("发送预检", color = VadeDesign.colors.onAccent)
            }
        }
    }
    if (reading || form.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (form.pending == null) form.preview?.let { document ->
        Panel {
            Section(document.name.ifBlank { "预检结果" })
            Text(if (document.valid == true) "格式通过，不代表内容可信。" else "格式未通过，不能提交。")
            if (document.conflict) Text(if (document.conflictWith == "active") "同名更新，批准前保留旧版。"
                else "同名技能仍待审核或状态不明。", color = VadeDesign.colors.danger)
            if (document.description.isNotBlank()) Hint(document.description)
            if (document.missingSections.isNotEmpty()) Hint("缺少章节：${document.missingSections.joinToString()}")
            if (document.requiredTools.isNotEmpty()) Hint("所需工具：${document.requiredTools.joinToString()}")
            if (document.missingTools.isNotEmpty()) Hint("当前缺少工具：${document.missingTools.joinToString()}")
            if (document.excerpt.isNotBlank()) {
                Section("正文摘录")
                SelectionContainer { Text(document.excerpt) }
            }
            if (form.remaining > 0) {
                Hint("仅创建待审版本 · 预检剩余 ${form.remaining} 秒")
                val confirmation = form.confirmation
                if (confirmation == null) VadeLiquidButton(enabled = form.canPropose, onClick = form::propose) {
                    Text("提交待审…")
                } else {
                    Text(confirmation)
                    Actions {
                        VadeLiquidButton(onClick = form::cancelProposal) { Text("取消") }
                        VadeLiquidButton(enabled = !form.busy, primary = true,
                            onClick = { scope.launch { form.confirm() } }) {
                            Text("确认提交", color = VadeDesign.colors.onAccent)
                        }
                    }
                }
            }
        }
    }
    form.notice?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    form.pending?.let { receipt ->
        VadeLiquidButton(onClick = { review(receipt) }) { Text("查看待审版本") }
    }
}
