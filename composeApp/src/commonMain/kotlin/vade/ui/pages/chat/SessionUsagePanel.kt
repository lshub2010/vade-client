package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import vade.ui.app.LocalWorkspaceNotices
import vade.ui.app.LocalWorkspaceSession
import vade.ui.app.WorkspaceUsage
import vade.ui.data.RealSessionState
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.PageText
import vade.ui.pages.PageTextButton
import vade.ui.protocol.BudgetState
import vade.ui.protocol.VadeErrorCodes
import vade.ui.usage.*

@Composable
internal fun UsageHint(sessionId: String, open: () -> Unit) {
    val inbox = LocalWorkspaceNotices.current?.usage ?: return
    val alert = inbox.alert(sessionId) ?: return
    if (alert.day != null) LaunchedEffect(inbox, alert) {
        delay(inbox.untilMidnight())
        inbox.expireDay()
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        PageText(alert.scope + alert.label, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = VadeDesign.typography.caption,
            color = if (alert.payload.stateEnum == BudgetState.EXCEEDED) VadeDesign.colors.danger
            else VadeDesign.colors.warning)
        PageTextButton("查看用量", open)
        PageTextButton("知道了", { inbox.dismiss(alert) })
    }
}

/** Read only on demand. Neither the event hint nor a token estimate is a substitute for the Core ledger. */
@Composable
internal fun SessionUsagePanel(sessionId: String, dismiss: () -> Unit) {
    val session = LocalWorkspaceSession.current
    val owner = session?.client
    val connection = session?.state?.collectAsState()?.value
    val source = session?.activitySeams?.usage
    val caption = VadeDesign.typography.caption
    if (owner == null || source == null || connection !is RealSessionState.Connected) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PageTextButton("返回", dismiss)
            PageText("恢复连接后可查看本会话用量。", style = caption)
        }
        return
    }
    key(sessionId, owner) {
        val usage = LocalWorkspaceNotices.current?.usage
        val turn = usage?.turn(sessionId)
        val alert = usage?.alert(sessionId)
        val scope = rememberCoroutineScope()
        val loader = remember(source) { UsageLoader(source, scope) }
        DisposableEffect(loader) { onDispose { loader.dispose() } }
        LaunchedEffect(loader, turn, alert) { loader.load(sessionId) }
        val state = loader.state
        Column(Modifier.fillMaxWidth().heightIn(max = 258.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PageTextButton("返回", dismiss)
                PageText("用量与预算", Modifier.weight(1f), style = caption)
                PageTextButton(if (state is UsageLoadState.Failed) "重试" else "刷新", {
                    loader.load(sessionId)
                }, enabled = state !is UsageLoadState.Loading)
            }
            when (state) {
                UsageLoadState.Loading -> PageText("正在核对服务端用量…", style = caption)
                is UsageLoadState.Failed -> PageText(
                    when (state.error.code) {
                        VadeErrorCodes.PROTOCOL_MISMATCH -> "用量记录与会话或分类合计不符，已停止显示。"
                        VadeErrorCodes.UNSUPPORTED -> "当前服务不提供用量报告。"
                        else -> state.error.hint
                    },
                    Modifier.padding(10.dp), style = caption, color = VadeDesign.colors.warning,
                )
                is UsageLoadState.Ready -> SessionUsageRowsView(state, turn, alert, Modifier.weight(1f, fill = false))
            }
        }
    }
}

@Composable
private fun SessionUsageRowsView(
    loaded: UsageLoadState.Ready, turn: WorkspaceUsage.Turn?, alert: WorkspaceUsage.Alert?, modifier: Modifier,
) {
    val report = loaded.usage
    val projection = projectUsage(report, turn?.usage, alert?.payload)
    val rows = projection.session ?: return
    val colors = VadeDesign.colors
    val caption = VadeDesign.typography.caption
    val detail = VadeDesign.typography.micro
    LazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
        item {
            PageText("会话累计 · ${rows.total.display()} tokens", style = caption)
            PageText("对话 ${rows.chatTotal.display()} · 输入 ${rows.chatPrompt.display()} · 输出 ${rows.chatCompletion.display()}",
                style = detail, color = colors.textSecondary)
            PageText("共 ${rows.turns.display()} 轮 · 计量不完整 ${rows.partialTurns.display()} 轮" +
                " · 辅助调用 ${report.aux?.calls ?: "未报告"} 次，合计 ${rows.auxTotal.display()}",
                style = detail, color = colors.textSecondary)
        }
        item {
            val budget = projection.budget
            if (budget == null) PageText("未收到预算数据。", style = caption, color = colors.textSecondary)
            else {
                val ink = budgetColor(budget.level, colors)
                PageText(if (budget.enabled) "本会话预算 · ${budgetCaption(budget)}"
                    else "本会话预算未启用 · 已用 ${budget.used.display()}", style = caption, color = ink)
                budget.fraction?.takeIf { it.isFinite() }?.let { value ->
                    Box(Modifier.fillMaxWidth().height(4.dp).background(colors.divider)) {
                        Box(Modifier.fillMaxWidth(value).height(4.dp).background(ink))
                    }
                }
            }
            rows.day?.let { day ->
                val date = report.day?.day?.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }
                PageText("${date ?: "报告当日"} UTC · Core ${day.display()} · 本会话 ${report.day?.sessionTokens ?: "未报告"}",
                    style = detail, color = colors.textSecondary)
            }
            if (alert?.payload?.degraded == true) PageText(
                "收到计量不完整的提醒，超限已降为警告。当前状态以上方报告为准。", style = detail, color = colors.warning,
            )
        }
        item {
            val recent = projection.turn
            PageText("本次连接最近一轮" + (turn?.let { " · ${it.state}" } ?: ""), style = caption)
            when {
                turn == null -> PageText("尚未收到本会话的轮次用量。", style = detail, color = colors.textSecondary)
                recent == null || recent.degraded -> PageText("未收到可靠的本轮数据，不代表没有消耗。",
                    style = detail, color = colors.warning)
                else -> {
                    PageText("${recent.modelId.display()} · 提供方 ${recent.provider.display()} · 来源 ${recent.source.display()}",
                        style = detail, color = colors.textSecondary)
                    PageText("输入 ${recent.prompt.display()} · 输出 ${recent.completion.display()} · 合计 ${recent.total.display()}",
                        style = detail, color = colors.textSecondary)
                    PageText("缓存 ${recent.cached.display()} · 推理 ${recent.reasoning.display()} · 步数 ${recent.steps.display()}",
                        style = detail, color = colors.textSecondary)
                }
            }
        }
        if (rows.models.isNotEmpty()) item { PageText("按模型", style = caption) }
        items(rows.models) { model ->
            PageText("${model.name.display()} · ${model.total.display()} tokens · ${model.turns.display()} 轮",
                style = detail, color = colors.textSecondary)
        }
    }
}
