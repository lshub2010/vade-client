package vade.ui.pages.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatState
import vade.ui.chat.ToolCall
import vade.ui.chat.ToolRunState
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.pressScale
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/**
 * FR-8.52 · 工具卡聚合。
 *
 * 时间线上**连续**的多个工具卡（中间没有消息、没有审批卡）折成一组：组头一行
 * 「使用了 N 个工具（M 失败）」，展开还原成单个 [ToolCallRow]。
 *
 * 聚合只发生在**渲染层**：`ChatState.items` 一行不动（hover / 展开状态、`call_id` 的
 * upsert、结果就地更新都还按单卡走）。所以这里做的是一个纯函数 [buildChatRowNodes] ——
 * 输入 items，输出「消息行 / 单卡 / 组」的渲染序列，可以脱离组合单测。
 *
 * 三条判据（与任务书的四条要求一一对应）：
 *  - 组的最小规模是 [ToolGroupMinSize]（1 张卡不成组：「使用了 1 个工具」比卡片本身更吵）；
 *  - 审批卡（`isApproval` 为真）**绝不被吞进组**——它要就地演练状态，且卡上有按钮；
 *  - 一张失败（`is_error` / Failed / `result.ok == false`）即整组标 danger，组头写明失败数；
 *    全部成功时组头**不带**「失败」二字。
 */
internal sealed interface ChatRowNode {

    /** 稳定 key（组合里 `key(...)` 用；流式追加不重排已有节点的状态）。 */
    val key: String

    /** 一行消息（含审批卡：审批卡不走聚合）。 */
    data class Item(val item: ChatItem) : ChatRowNode {
        override val key: String get() = item.key
    }

    /** 一组连续工具卡。 */
    data class ToolGroup(
        val groupKey: String,
        val calls: List<ToolCall>,
        val failed: Int,
    ) : ChatRowNode {
        override val key: String get() = groupKey
    }
}

/** 成组的最小连续卡片数。 */
internal const val ToolGroupMinSize: Int = 2

/** 一张工具卡是否算「失败」（结果失败 / 状态失败 / 错误旗标三者任一）。 */
internal fun toolCallFailed(call: ToolCall): Boolean =
    call.isError || call.state == ToolRunState.Failed || call.result?.ok == false

/**
 * items → 渲染序列。纯函数：同样的 items 与同样的审批判据必得同样的节点列表。
 *
 * @param isApproval 审批卡判据（调用方传 `isApprovalCard(call, state.approvalOutcome(call.id))`）。
 */
internal fun buildChatRowNodes(
    items: List<ChatItem>,
    isApproval: (ToolCall) -> Boolean,
): List<ChatRowNode> {
    val out = ArrayList<ChatRowNode>(items.size)
    var run = ArrayList<ToolCall>()

    fun flush() {
        if (run.isEmpty()) return
        if (run.size >= ToolGroupMinSize) {
            out += ChatRowNode.ToolGroup(
                // 组的 key 绑在**第一张卡**上：流式追加新卡时组只长大、不换身份，
                // 用户已经展开的那一组不会被"新来一张卡"重新折回去。
                groupKey = "toolgroup:" + run.first().id,
                calls = run.toList(),
                failed = run.count(::toolCallFailed),
            )
        } else {
            run.forEach { out += ChatRowNode.Item(ChatItem.Tool(it)) }
        }
        run = ArrayList()
    }

    items.forEach { item ->
        if (item is ChatItem.Tool && !isApproval(item.call)) {
            run += item.call
        } else {
            flush()
            out += ChatRowNode.Item(item)
        }
    }
    flush()
    return out
}

/** 组头文案。全部成功时**不出现**「失败」二字（不制造不存在的故障）。 */
internal fun toolGroupTitle(count: Int, failed: Int): String =
    if (failed <= 0) "使用了 $count 个工具" else "使用了 $count 个工具（$failed 失败）"

/**
 * 组头 + （展开后的）单卡。
 *
 * 展开 / 收起的箭头是 120ms ease-out 的 180° 旋转（reduced-motion 下直接到位）；
 * 组本身不做高度动画 —— 卡片高度不等，插值只会让下面的行抖动。
 */
@Composable
internal fun ToolGroupRow(state: ChatState, group: ChatRowNode.ToolGroup) {
    val colors = VadeDesign.colors
    val reduced = rememberReducedMotion()
    var expanded by remember(group.groupKey) { mutableStateOf(false) }
    val failed = group.failed > 0
    val tint = if (failed) colors.danger else colors.textSecondary
    val interaction = remember { MutableInteractionSource() }
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = VadeMotion.tween(durationMs = if (reduced) 0 else VadeMotion.FastMs),
        label = "toolGroupChevron",
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = { expanded = !expanded },
                )
                .pressScale(interaction),
            shape = RoundedCornerShape(VadeDesign.radii.lg),
            tint = colors.surfaceElevated.copy(alpha = 0.45f),
            borderColor = if (failed) colors.danger.copy(alpha = 0.35f) else colors.divider,
            contentPadding = PaddingValues(
                horizontal = VadeDesign.spacing.space12,
                vertical = VadeDesign.spacing.space8,
            ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VadeIcon(
                    vector = if (failed) VadeIcons.Failed else VadeIcons.PageTool,
                    contentDescription = null,
                    size = 18.dp,
                    tint = tint,
                )
                Spacer(Modifier.width(VadeDesign.spacing.space8))
                DsText(
                    text = toolGroupTitle(group.calls.size, group.failed),
                    style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = if (failed) colors.danger else colors.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ChatIconAction(
                    vector = VadeIcons.ChevronDown,
                    contentDescription = if (expanded) "收起这一组工具" else "展开这一组工具",
                    onClick = { expanded = !expanded },
                    modifier = Modifier.graphicsLayer { rotationZ = chevron },
                    size = 32.dp,
                    iconSize = 16.dp,
                    tint = tint,
                )
            }
        }
        if (expanded) {
            // 展开 = 原来的单卡，一张不少、顺序不变（组只是折叠，不是替换）。
            group.calls.forEach { call ->
                key(call.id) { ToolCallRow(state, call) }
            }
        }
    }
}
