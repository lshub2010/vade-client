package vade.android.features.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.vadeLiquidField
import vade.android.design.tokens.VadeDesign
import vade.ui.chat.*
import vade.ui.icon.VadeIcons
import vade.ui.protocol.InputKind

@Composable
private fun secondsLeft(chat: ChatState, deadline: Long?): Int? {
    if (deadline == null) return null
    val seconds by produceState(initialValue = remaining(deadline, chat.nowMs()), deadline) {
        while (value > 0) {
            delay(1000)
            value = remaining(deadline, chat.nowMs())
        }
    }
    return seconds
}

internal fun remaining(deadline: Long, now: Long): Int =
    ((deadline - now).coerceIn(0L, Int.MAX_VALUE * 1000L) + 999L).div(1000L).toInt()

@Composable
internal fun InputRequest(chat: ChatState, input: PendingInput, ready: Boolean, visible: Boolean, defer: () -> Unit) {
    val t = VadeDesign.tokens
    val id = input.inputId
    val seconds = secondsLeft(chat, input.expiresAtMs)
    LaunchedEffect(id, seconds) { if (seconds == 0) chat.timeoutInput(id) }
    val enabled = visible && ready && seconds != 0
    ChatDialog(
        show = visible,
        dismiss = defer,
        title = "需要你的回答" + (seconds?.let { " · $it 秒" } ?: ""),
        body = {
            Text(input.request.prompt, style = t.typography.subtitle)
            input.request.detail?.let { Text(it, style = t.typography.body, color = t.colors.textSecondary) }
            when (input.kind) {
                InputKind.FREE_TEXT -> {
                    var focused by remember(id) { mutableStateOf(false) }
                    ChatField(
                        input.draft, "输入回答", { chat.updateInputDraft(id, it) },
                        modifier = Modifier.onFocusChanged { focused = it.isFocused }.vadeLiquidField(focused),
                        enabled = visible && seconds != 0,
                    ) {
                        if (enabled && chat.canSubmitInput(id)) chat.submitInput(id)
                    }
                }
                InputKind.SINGLE_CHOICE, InputKind.MULTI_CHOICE -> input.options.forEach { option ->
                    val multi = input.kind == InputKind.MULTI_CHOICE
                    val selected = input.isSelected(option.id)
                    val select: () -> Unit = { chat.toggleInputOption(id, option.id) }
                    val control = if (multi) {
                        Modifier.toggleable(selected, enabled, Role.Checkbox) { select() }
                    } else {
                        Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = select)
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = t.metrics.choiceMinHeight).then(control)
                            .padding(vertical = t.spacing.space8),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(t.spacing.space12),
                    ) {
                        if (multi) {
                            Checkbox(if (selected) ToggleableState.On else ToggleableState.Off, null, enabled = enabled)
                        } else {
                            RadioButton(selected, null, enabled = enabled)
                        }
                        Column {
                            Text(option.label)
                            option.description?.let { Text(it, style = t.typography.caption, color = t.colors.textSecondary) }
                        }
                    }
                }
                InputKind.CONFIRM -> Unit
                InputKind.UNKNOWN -> Text("暂不支持这种问题，请取消请求。")
            }
            if (!ready) Text("正在等待连接", color = t.colors.warning)
            ChatButton("稍后回答", onClick = defer)
        },
        actions = {
            ChatButton("取消请求", enabled = enabled) { chat.cancelInput(id) }
            if (input.kind == InputKind.CONFIRM) {
                ChatButton("否", enabled = enabled) { chat.submitConfirm(id, false) }
                ChatButton("是", enabled = enabled, primary = true) { chat.submitConfirm(id, true) }
            } else if (input.kind != InputKind.UNKNOWN) {
                ChatButton("提交回答", enabled = enabled && chat.canSubmitInput(id), primary = true) { chat.submitInput(id) }
            }
        },
    )
}

@Composable
internal fun ToolGroup(chat: ChatState, calls: List<ToolCall>, collapse: Boolean, canApprove: Boolean) {
    val t = VadeDesign.tokens
    val failed = calls.any { it.isError }
    val pinned = calls.any { it.isHighRisk }
    var open by remember { mutableStateOf(!collapse) }
    Card(cornerRadius = t.radii.lg, colors = CardDefaults.defaultColors(color = t.colors.surface)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = t.spacing.space12)) {
            if (calls.size > 1 && !failed && !pinned) {
                Row(Modifier.fillMaxWidth().heightIn(min = t.metrics.touchTargetMin).clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(VadeIcons.PageTool, null, Modifier.size(t.metrics.iconSm))
                    Text("${calls.size} 次工具调用", Modifier.weight(1f).padding(start = t.spacing.space8), style = t.typography.caption)
                    if (calls.any { it.state == ToolRunState.Running }) Text("运行中", style = t.typography.caption)
                    Icon(if (open) VadeIcons.ChevronDown else VadeIcons.ChevronRight, null)
                }
            }
            if (open || calls.size == 1 || failed || pinned) calls.forEach { call ->
                key(call.id) { ToolRow(chat, call, collapse, canApprove) }
            }
        }
    }
}

@Composable
private fun ToolRow(chat: ChatState, call: ToolCall, collapse: Boolean, canApprove: Boolean) {
    val t = VadeDesign.tokens
    val id = call.id
    val seconds = secondsLeft(chat, chat.approvalDeadlineMs(id))
    val outcome = chat.approvalOutcome(id)
    val approval = isApprovalCard(call, outcome)
    val collapsible = toolCardCollapsible(call) && !call.isHighRisk
    val pending = approval && outcome == ApprovalOutcome.Pending && seconds != 0
    val review = if (pending && canApprove) chat.approvalReview(id) else null
    LaunchedEffect(chat, id, seconds == 0) {
        if (seconds == 0) chat.forgetExpiredReview(id)
    }
    var expanded by remember(call.isError, pending, collapsible) { mutableStateOf(!collapse || call.isError || pending || !collapsible) }
    val status = when {
        approval && (outcome == ApprovalOutcome.TimedOut || (outcome == ApprovalOutcome.Pending && seconds == 0)) ->
            if (chat.isRealSource && chat.approvalDecidedLabel(id) == null) "已过期，等待服务端确认" else "已自动拒绝"
        approval -> outcome.label
        call.isError -> "失败"
        call.state == ToolRunState.Succeeded -> "完成"
        call.state == ToolRunState.Running -> "运行中"
        else -> "状态未知"
    }
    Row(Modifier.fillMaxWidth().heightIn(min = t.metrics.touchTargetMin).semantics { stateDescription = if (expanded) "已展开" else "已折叠" }.clickable(enabled = collapsible) { expanded = !expanded },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
        Icon(if (approval) VadeIcons.Pending else VadeIcons.PageTool, null, Modifier.size(t.metrics.iconSm))
        Text(call.name, Modifier.weight(1f), style = t.typography.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(status, modifier = Modifier.semantics {
            if (pending || call.isError) liveRegion = LiveRegionMode.Assertive
        }, color = when {
            call.isError || outcome == ApprovalOutcome.Denied -> t.colors.danger
            pending -> t.colors.warning
            else -> t.colors.textSecondary
        }, style = t.typography.caption)
        if (collapsible) Icon(if (expanded) VadeIcons.ChevronDown else VadeIcons.ChevronRight, null)
    }
    if (expanded) {
        SelectionContainer {
            Column(Modifier.padding(bottom = t.spacing.space12), verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                if (approval) Text("请求执行：" + (review?.tool ?: call.name), style = t.typography.subtitle)
                if (review != null) {
                    Text("风险：" + review.risk + " · 截止（UTC）：" + review.deadlineUtc, style = t.typography.caption)
                    Text("完整参数：" + review.args, style = t.typography.body)
                }
                Text("风险：${call.risk}", color = if (call.isHighRisk) t.colors.danger else t.colors.textSecondary,
                    style = t.typography.caption)
                toolMetaRows(call, chat.batchSize(call.batchId)).forEach { row ->
                    Text("${row.label}  ${row.value}", style = t.typography.caption, color = t.colors.textSecondary)
                }
                call.argsPreview?.let { Text(it, style = t.typography.body) }
                call.toView().result?.let { Text(it, style = t.typography.body) }
                chat.approvalDecidedLabel(id)?.let { Text(it, style = t.typography.caption) }
            }
        }
    }
    if (pending) {
        seconds?.let {
            top.yukonga.miuix.kmp.basic.LinearProgressIndicator(
                progress = { (it / 60f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text("剩余 $it 秒", style = t.typography.caption)
        }
        if (chat.approvalInFlight(id)) {
            Text("已提交，等待服务端确认", style = t.typography.caption)
        } else if (!canApprove || review == null || !chat.canDecideApproval(id)) {
            Text("此连接无法审批，请在有审批权限的设备上处理。", Modifier.padding(vertical = t.spacing.space12),
                color = t.colors.textSecondary, style = t.typography.caption)
        } else {
            Row(Modifier.fillMaxWidth().padding(bottom = t.spacing.space12), horizontalArrangement = Arrangement.spacedBy(t.spacing.space8, Alignment.End)) {
                ChatButton("拒绝") { chat.decideApproval(id, Decision.Deny, review) }
                ChatButton("仅允许一次", enabled = expanded, primary = true) { chat.decideApproval(id, Decision.Approve, review) }
            }
        }
    }
}
