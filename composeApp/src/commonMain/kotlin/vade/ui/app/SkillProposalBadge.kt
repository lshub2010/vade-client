package vade.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.skills.SkillStatus
import vade.ui.pages.skills.SkillsSource
import vade.ui.pages.skills.SkillsState

/**
 * FR-8.74 · 壳顶栏的「技能提案」徽标。
 *
 * [SkillsSource] 只统计待审行；到达的新提案在用户主动刷新管理面前单独提示。
 * 已启用 / 已停用 / 不可用都不是提案 —— 把它们算进来，徽标就会常年挂着一个甩不掉的数字。
 *
 * 三条显示规则：
 *  - 数量为 0（或还没读到 / 未授权 / 读失败）**不画**：没有待办就什么都不出现，
 *    不用一个灰着的「0」占位置；
 *  - 99 以上封顶成 `99+`（徽标不做「1234」这种数字墙）；
 *  - 颜色用 warning（待办、不危险），点击 = 去「我的 → 技能」——徽标不是装饰，是可点的入口。
 *
 * 数据在**本组件内**订阅：技能流变化只重组这一枚徽标，不带着整棵树（顶栏 + 页面）一起重组。
 *
 * @param onClick 点击动作（组合根接到「切到我的 tab 并打开技能子页」）。
 */
@Composable
fun SkillProposalBadge(
    source: SkillsSource,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by source.skills.collectAsState()
    val unread = LocalWorkspaceNotices.current?.skillCount ?: 0
    val count = if (unread > 0) unread else proposalCount(state)
    if (count <= 0) return
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(colors.warning.copy(alpha = 0.14f))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .pressScale(interaction)
            .semantics { contentDescription = if (unread > 0) "收到 $count 条技能提案，前往我的·技能核对"
                else "有 $count 条技能提案待审核，前往我的·技能" }
            .padding(horizontal = VadeDesign.spacing.space12, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(
            vector = VadeIcons.Star,
            contentDescription = null,
            size = 14.dp,
            tint = colors.warning,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space4))
        BasicText(
            text = proposalBadgeLabel(count),
            style = VadeDesign.typography.micro.copy(color = colors.warning),
        )
    }
}

/** 待审核提案数（纯函数，可单测）：只有 `Loaded` 且状态是 `Pending` 的条目才计数。 */
fun proposalCount(state: SkillsState): Int = when (state) {
    is SkillsState.Loaded -> state.skills.count { it.awaitingReview }
    else -> 0
}

/** 徽标文案：99 封顶（`99+`）。负数按 0 处理，绝不画出一个越界的数字。 */
fun proposalBadgeLabel(count: Int): String = when {
    count <= 0 -> "0"
    count > 99 -> "99+"
    else -> count.toString()
}
