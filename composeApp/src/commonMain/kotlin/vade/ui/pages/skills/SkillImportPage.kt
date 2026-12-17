package vade.ui.pages.skills

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.TextField
import vade.ui.admin.*
import vade.ui.app.LocalWorkspacePicker
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.*

/** Selection is local and independent of chat attachments, their uploader and their picker grants. */
internal fun interface SkillDocumentPicker {
    suspend fun chooseSkill(): SkillImport?
}

@Composable
internal fun SkillImportPage(
    access: SkillInstallAccess,
    modifier: Modifier,
    padding: PaddingValues,
    current: () -> Boolean,
    back: () -> Unit,
    review: (SkillSummary) -> Unit,
) {
    val owner by rememberUpdatedState(current)
    val form = remember(access) { SkillInstallForm(access) { owner() } }
    DisposableEffect(form) { onDispose { form.dispose() } }
    LaunchedEffect(form, form.remaining > 0) {
        while (form.remaining > 0) { delay(250); form.tick() }
    }
    val picker = LocalWorkspacePicker.current as? SkillDocumentPicker
    val scope = rememberCoroutineScope()
    val colors = VadeDesign.colors
    var url by remember(form) { mutableStateOf(false) }
    var input by remember(form) { mutableStateOf("") }
    var selected by remember(form) { mutableStateOf<SkillImport?>(null) }
    var rejected by remember(form) { mutableStateOf<String?>(null) }
    var picking by remember(form) { mutableStateOf(false) }

    fun reset() {
        form.clear()
        selected = null
        input = ""
        rejected = null
    }
    fun edit(text: String) {
        form.clear()
        selected = null
        val candidate = if (url) SkillImport.https(text) else SkillImport.document(text)
        if (text.length <= if (url) SkillImport.MAX_URL else SkillImport.MAX_TEXT) input = text
        rejected = when {
            text.isEmpty() || candidate != null -> null
            url -> "请使用完整的 HTTPS 地址，不含凭据、查询参数或片段。"
            else -> "正文须为非空 UTF-8 文本，且不超过 64 KiB。未接受本次输入。"
        }
    }

    val pending = form.pending
    val editable = pending == null && !form.busy && !form.denied && !picking
    val document = remember(selected, url, input, rejected) {
        if (rejected != null) null else selected ?: if (url) SkillImport.https(input) else SkillImport.document(input)
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(
        start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
        bottom = padding.calculateBottomPadding() + 24.dp,
    ), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            PageSubpageHeader("导入技能", back)
            PageText("接收方 · ${form.target}", style = VadeDesign.typography.caption)
        }
        if (pending == null) item {
            PageListCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PageTextButton("SKILL.md", { reset(); url = false }, enabled = editable && url)
                    PageTextButton("HTTPS 地址", { reset(); url = true }, enabled = editable && !url)
                }
                if (selected == null) TextField(
                    value = input, onValueChange = ::edit,
                    label = if (url) "包含技能的 HTTPS 地址" else "粘贴 SKILL.md 原文",
                    enabled = editable, singleLine = url, minLines = if (url) 1 else 4,
                    maxLines = if (url) 1 else 10, modifier = Modifier.fillMaxWidth(),
                ) else PageText("已选择本地文档 · ${selected?.size} 字节。")
                if (!url && picker != null && input.isEmpty() && selected == null) {
                    PageTextButton("从本机选择文件", {
                        picking = true
                        reset()
                        scope.launch {
                            try {
                                val result = picker.chooseSkill()
                                if (owner()) selected = result
                            } catch (exc: CancellationException) { throw exc }
                            catch (_: Exception) { rejected = "文件不可读，或不是有效的 SKILL.md 文档。" }
                            finally { picking = false }
                        }
                    }, enabled = editable)
                }
                rejected?.let { PageText(it, color = colors.warning) }
                PageText(if (url) "预检会把地址发给管理面，由它下载并校验。仅提交你信任的公开来源。"
                    else "点击预检才会把全文发送到上方管理面。不要包含密钥。",
                    style = VadeDesign.typography.caption, color = colors.textSecondary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PageTextButton("发送预检", {
                        document?.let { scope.launch { form.inspect(it) } }
                    }, enabled = editable && document != null && form.confirmation == null)
                    PageTextButton("清空", ::reset, enabled = editable)
                }
            }
        }
        val preview = form.preview
        if (preview != null && pending == null) item {
            PageListCard {
                PageText(preview.name.ifBlank { "预检结果" })
                PageText(if (preview.valid == true) "格式通过，不代表内容可信。" else "格式未通过，不能提交。")
                if (preview.conflict) PageText(if (preview.conflictWith == "active") "已有同名技能，将按更新提案处理。"
                    else "已有同名待审提案或其他冲突。", color = colors.warning)
                if (preview.description.isNotBlank()) PageText(preview.description)
                if (preview.missingSections.isNotEmpty()) PageText("缺少章节：${preview.missingSections.joinToString()}")
                if (preview.requiredTools.isNotEmpty()) PageText("所需工具：${preview.requiredTools.joinToString()}")
                if (preview.missingTools.isNotEmpty()) PageText("当前缺少工具：${preview.missingTools.joinToString()}",
                    color = colors.warning)
                if (preview.excerpt.isNotBlank()) {
                    PageSectionLabel("正文摘录")
                    SelectionContainer { PageText(preview.excerpt, style = VadeDesign.typography.caption) }
                }
                if (form.remaining > 0) {
                    PageText("仅创建待审版本 · 预检剩余 ${form.remaining} 秒", style = VadeDesign.typography.caption)
                    val confirmation = form.confirmation
                    if (confirmation == null) {
                        PageTextButton("提交待审…", form::propose, enabled = form.canPropose)
                    } else {
                        PageText(confirmation)
                        Row {
                            PageTextButton("取消", form::cancelProposal, enabled = !form.busy)
                            PageTextButton("确认提交", { scope.launch { form.confirm() } }, enabled = !form.busy)
                        }
                    }
                }
            }
        }
        if (form.busy || form.notice != null || pending != null) item {
            PageListCard {
                PageText(if (form.busy) "正在核对管理面…" else form.notice.orEmpty(),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (pending == null && !form.busy) colors.warning else colors.onSurface)
                if (pending != null) PageTextButton("查看待审版本", { review(pending) })
            }
        }
    }
}
