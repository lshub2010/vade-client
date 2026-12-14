package vade.ui.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import vade.ui.ds.components.GlassTopBar
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.rememberReducedMotion

/** 顶栏收起的滚动阈值（px）：滚过这么多之后切到小标题。 */
const val TopBarCollapseThresholdPx: Float = 48f

/**
 * 滚动位置 → 收起进度，`0f`（大标题）到 `1f`（小标题）。纯函数，展厅/测试可直接断言。
 *
 * [thresholdPx] 小于等于 0 时按 1 处理，避免除零把顶栏钉死在收起态。
 */
fun topBarCollapseProgress(
    scrollOffsetPx: Float,
    thresholdPx: Float = TopBarCollapseThresholdPx,
): Float {
    if (scrollOffsetPx.isNaN()) return 0f
    val safeThreshold = if (thresholdPx > 0f) thresholdPx else 1f
    return (scrollOffsetPx / safeThreshold).coerceIn(0f, 1f)
}

/**
 * 滚动驱动的顶栏：大标题 ↔ 小标题随 [scrollOffsetPx] 切换。
 *
 * 状态由**调用方**持有并传入滚动位置 —— 顶栏自己不持有滚动，因为「滚动的是内容，
 * 不是栏」：调用方把 `rememberScrollState().value` 传进来即可，不需要顶栏去嗅探子节点。
 * 收起判据 = 进度过半（[topBarCollapseProgress] ≥ 0.5），阈值默认 48 px。
 *
 * 视觉底座是 [GlassTopBar]：`largeTitle = true` 是大标题排版（`display` 34sp），
 * `false` 是小标题排版（`title` 24sp）。两档之间是**纯淡入淡出**（`fadeIn 200ms` /
 * `fadeOut 120ms`，强 ease-out，无位移、无缩放、无裁剪），尺寸变换用 `snap` ——
 * 高度跳变不做插值，避免「动画期间内容被慢慢挤下去」这种布局动画（emil：UI 动效
 * 不推动布局）。
 *
 * 减少动态效果时直接切换（[rememberReducedMotion]），不做任何淡入。
 *
 * @param title 标题。
 * @param modifier 外部尺寸/位置。
 * @param subtitle 副标题（可空）。
 * @param scrollOffsetPx 调用方传入的滚动位置（px）。负值按 0 处理。
 * @param collapseThresholdPx 收起阈值（px）。
 * @param navigationIcon 左侧导航槽（返回键等）。
 * @param actions 右侧动作区。
 * @param animate `false` = 瞬时切换（测试/无动画场景）。
 */
@Composable
fun TopBarHost(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scrollOffsetPx: Float = 0f,
    collapseThresholdPx: Float = TopBarCollapseThresholdPx,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    animate: Boolean = true,
) {
    if (LocalWorkspaceMode.current != null) {
        WorkspaceTopBar(title, subtitle, navigationIcon, actions, modifier)
        return
    }
    val collapsed = topBarCollapseProgress(scrollOffsetPx, collapseThresholdPx) >= 0.5f
    val reduced = rememberReducedMotion()

    val bar: @Composable (Boolean) -> Unit = { isCollapsed ->
        GlassTopBar(
            title = title,
            modifier = modifier.fillMaxWidth(),
            subtitle = subtitle,
            largeTitle = !isCollapsed,
            navigationIcon = navigationIcon,
            actions = actions,
        )
    }

    if (!animate || reduced) {
        bar(collapsed)
        return
    }

    AnimatedContent(
        targetState = collapsed,
        transitionSpec = {
            (
                fadeIn(tween(durationMillis = VadeMotion.StandardMs, easing = VadeMotion.Enter)) togetherWith
                    fadeOut(tween(durationMillis = VadeMotion.FastMs, easing = VadeMotion.Enter))
                ).using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        contentAlignment = Alignment.TopStart,
        label = "TopBarHostTitle",
    ) { isCollapsed ->
        bar(isCollapsed)
    }
}
