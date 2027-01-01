package vade.ui.pages.skills

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.TextField
import vade.ui.admin.*
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.*

@Composable
internal fun SkillReviewPage(
    access: SkillInstallAccess,
    row: SkillEntry,
    modifier: Modifier,
    padding: PaddingValues,
    current: () -> Boolean,
    back: () -> Unit,
) {
    val owner by rememberUpdatedState(current)
    val form = remember(access, row) {
        SkillReviewForm(access, row.id, row.revision.takeIf { row.awaitingReview }) { owner() }
    }
    DisposableEffect(form) { onDispose { form.dispose() } }
    LaunchedEffect(form) { form.load() }
    val scope = rememberCoroutineScope()
    val detail = form.detail
    val colors = VadeDesign.colors
    val caption = VadeDesign.typography.caption
    var reason by remember(detail) { mutableStateOf("") }
    var showBody by remember(detail) { mutableStateOf(detail?.pending_revision == null) }
    var maintenance by remember(detail) { mutableStateOf<SkillMaintenance?>(null) }
    var working by remember(form) { mutableStateOf(false) }
    var result by remember(form) { mutableStateOf<SkillMaintenance.Receipt?>(null) }
    var removing by remember(detail) { mutableStateOf(false) }
    var typed by remember(detail) { mutableStateOf("") }
    val proposal = maintenance
    val receipt = result
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(
        start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
        bottom = padding.calculateBottomPadding() + 24.dp,
    ), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            PageSubpageHeader(if (detail?.pending_revision != null) "审核技能" else "技能详情", {
                if (!working) back()
            })
            PageText("管理面 · ${form.target}", style = caption)
        }
        if (form.busy || form.notice != null) item {
            PageFormCard {
                PageText(if (form.busy) "正在核对版本…" else form.notice.orEmpty(),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (form.success || form.busy) colors.onSurface else colors.warning)
                if (!form.busy) PageTextButton("返回列表并刷新", back)
            }
        }
        if (receipt != null) item {
            PageFormCard {
                PageText(receipt.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (receipt.verified) colors.onSurface else colors.warning)
                PageTextButton("返回列表并刷新", back)
            }
        } else if (proposal != null) item {
            PageFormCard {
                PageText(proposal.description)
                PageText("提交前会重新读取。管理面不锁定版本，请勿同时在其他设备修改。",
                    style = caption, color = colors.warning)
                vade.ui.app.WorkspaceActions {
                    PageTextButton("取消", { maintenance = null; removing = false; typed = "" }, enabled = !working)
                    PageTextButton(if (working) "正在核对…" else proposal.confirmLabel, {
                        if (!working) {
                            working = true
                            scope.launch {
                                try { result = proposal.confirm() }
                                finally { working = false; maintenance = null; typed = "" }
                            }
                        }
                    }, enabled = !working, dangerous = true)
                }
            }
        } else if (detail != null) {
            val pending = detail.pending_revision
            item {
                PageFormCard {
                    PageText(detail.name)
                    PageText("${detail.origin} · r${detail.revision} · ${detail.status} · 失败 ${detail.fail_count} 次",
                        style = caption, color = colors.textSecondary)
                    if (!detail.available) PageText(detail.unavailable_reason.ifBlank { "当前环境不可用" }, color = colors.warning)
                    if (detail.description.isNotBlank()) PageText(detail.description)
                    if (detail.when_to_use.isNotBlank()) PageText("适用场景：${detail.when_to_use}", style = caption)
                    if (detail.triggers.isNotEmpty()) PageText("触发词：${detail.triggers.joinToString()}", style = caption)
                    if (detail.requires_tools.isNotEmpty()) PageText("当前声明工具：${detail.requires_tools.joinToString()}", style = caption)
                    detail.derived_from?.let { PageText("派生自：$it", style = caption) }
                    detail.hardware?.let { PageText("硬件要求：$it", style = caption) }
                    val missing = detail.missingHeadings()
                    if (missing.isNotEmpty()) PageText("缺少章节：${missing.joinToString()}", color = colors.warning)
                    PageTextButton(if (showBody) "收起正文" else "查看正文", { showBody = !showBody })
                }
            }
            if (showBody) item {
                PageSectionLabel(if (detail.status == "pending") "待审正文 · 只读" else "当前正文 · 只读")
                SelectionContainer { PageText(detail.body.ifBlank { "未返回正文。" }, style = caption) }
            }
            if (pending != null) {
                item {
                    PageSectionLabel("待审 r$pending · 未生效")
                    PageText("请核对使用场景、步骤、工具声明和引用内容。差异行为纯文本，不会执行。",
                        style = caption, color = colors.textSecondary)
                    if (!detail.hasCompleteDiff) PageText("未收到完整差异，不能批准。请核对来源或驳回后重提。",
                        style = caption, color = colors.warning)
                }
                // The unified diff can be thousands of lines. Keep the viewport virtualized.
                items(detail.pending_diff.orEmpty().lines()) { line ->
                    val color = when (skillLineKind(line)) {
                        SkillLineKind.Added -> colors.success
                        SkillLineKind.Removed -> colors.danger
                        SkillLineKind.Heading -> colors.primary
                        SkillLineKind.Context -> colors.textSecondary
                    }
                    SelectionContainer { PageText(line, style = caption, color = color) }
                }
                item {
                    PageFormCard {
                        val decision = form.decision
                        if (decision != null) {
                            PageText(decision.label)
                            PageText("仅作用于上方管理面与指定版本。", style = caption)
                            vade.ui.app.WorkspaceActions {
                                PageTextButton("取消", form::cancel)
                                PageTextButton("确认操作", { scope.launch { form.confirm() } }, dangerous = true)
                            }
                        } else {
                            PageTextButton("批准此版本…", { form.propose(true) }, enabled = form.canApprove)
                            TextField(reason, { if (it.length <= 300) reason = it }, label = "驳回原因（最多 300 字）",
                                modifier = Modifier.fillMaxWidth(), maxLines = 4)
                            PageTextButton("驳回…", { form.propose(false, reason) },
                                enabled = form.canReject && reason.isNotBlank(), dangerous = true)
                        }
                    }
                }
            }
            item { PageSectionLabel("版本历史") }
            if (detail.history.isEmpty()) item { PageText("尚无历史版本。", style = caption) }
            items(detail.history.sortedByDescending { it.revision }) { old ->
                PageText("r${old.revision} · ${old.bytes} 字节", style = caption)
                if (SkillMaintenance.canRollback(detail, old)) PageTextButton("回滚到 r${old.revision}…", {
                    maintenance = SkillMaintenance.rollback(access, detail, old) { owner() }
                })
            }
            if (pending != null) item {
                PageText("处理待审版本后才可回滚或卸载。", style = caption, color = colors.textSecondary)
            } else if (SkillMaintenance.eligible(detail)) item {
                PageFormCard {
                    if (!removing) PageTextButton("卸载技能…", { removing = true }, dangerous = true)
                    else {
                        PageText("请输入完整技能名「${detail.name}」。不再使用时也可以先停用。", style = caption)
                        TextField(typed, { if (it.length <= 255) typed = it },
                            label = "确认技能名", singleLine = true, modifier = Modifier.fillMaxWidth())
                        vade.ui.app.WorkspaceActions {
                            PageTextButton("取消", { removing = false; typed = "" })
                            PageTextButton("核对卸载范围", {
                                maintenance = SkillMaintenance.uninstall(access, detail, typed) { owner() }
                            }, enabled = typed == detail.name, dangerous = true)
                        }
                    }
                }
            }
        }
    }
}
