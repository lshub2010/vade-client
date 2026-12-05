package vade.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import vade.ui.UiText
import vade.ui.admin.SkillProposalInbox
import vade.ui.protocol.SkillProposed
import vade.ui.protocol.VadeEvent
import vade.ui.skin.LocalSkin

/** 顶栏技能提案徽标的 testTag（B4）。 */
internal const val TopBarProposalsTag = "vade.shell.topbar.proposals"

/**
 * 顶栏上的「待审核技能提案」数字徽标（B4）。
 *
 * 只在 [count] > 0 时组合任何节点（`count == 0` 直接不画）；超过 99 显示 `99+`，
 * 避免三位数把标题挤成省略号。数字本身是唯一的信息，读屏用完整中文描述补足。
 *
 * 触摸目标 44dp（v2 §3），视觉药丸 20dp 高、`skin.shapes.pill` 圆角、居中 —— 它是顶栏里
 * 与连接徽标并列的第二个「状态药丸」，不是按钮组的成员。
 */
@Composable
internal fun SkillProposalBadge(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (count <= 0) return
    val skin = LocalSkin.current
    val label = if (count > 99) "99+" else count.toString()
    Box(
        modifier = modifier
            .testTag(TopBarProposalsTag)
            .size(44.dp)
            .clip(RoundedCornerShape(skin.shapes.pill))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "技能提案待审核 $count 条"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .height(20.dp)
                .widthIn(min = 20.dp)
                .clip(RoundedCornerShape(skin.shapes.pill))
                .background(skin.colors.error)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            UiText(
                text = label,
                size = 10,
                weight = FontWeight.SemiBold,
                color = skin.colors.onError,
                maxLines = 1,
            )
        }
    }
}

/**
 * 事件 → 收件箱的纯桥（B4）。集成棒次把它插进 `handleEvent` 的 `when` 里：
 *
 * ```kotlin
 * when (event) {
 *     // ...既有分支...
 *     else -> if (ingestProposal(inbox, event)) return
 * }
 * ```
 *
 * 或直接写成显式分支：
 *
 * ```kotlin
 * is SkillProposed -> { ingestProposal(inbox, event); return }
 * ```
 *
 * 本函数不碰任何事件循环（`RealSessionSource.kt` 不在本棒改动范围），便于单测。
 *
 * @return `true` = 事件是 [SkillProposed] 且已计入 [inbox]；`false` = 与本棒无关。
 */
fun ingestProposal(inbox: SkillProposalInbox, event: VadeEvent): Boolean {
    val proposed = event as? SkillProposed ?: return false
    inbox.onProposed(proposed.payload)
    return true
}
