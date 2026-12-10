package vade.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import vade.ui.chat.ChatState
import vade.ui.chat.ChatViewport
import vade.ui.chat.FollowHeightKind
import vade.ui.chat.FollowScrollDirective
import vade.ui.chat.FollowScrollGate
import vade.ui.chat.composerListSpacer
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.pressScale
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import androidx.compose.foundation.ScrollState

/**
 * 跟随滚动 —— 「补偿，而不是跳底」。
 *
 * 决策全在复用的 [FollowScrollGate]（纯状态机：近底阈值 / 内容键 / 两路实测高度），本文件
 * 只做两件事：
 *  1. 把 [FollowScrollDirective] 落到 [ScrollState] 上（`dispatchRawDelta`，不抢滚动互斥量）；
 *  2. 收 `snapshotFlow`：高度两路各记各账（位置补偿），内容键（items 数 + 末条正文长度）
 *     是**唯一**允许举「新内容」胶囊的入口。
 *
 * 三条观测不能合并 —— 合并会让「输入框变高」被误报成「新内容」，也会让切会话保留旧基线。
 * 这里与旧 `ChatThread` 的三条 `LaunchedEffect` 一一对应，键同样带 `viewport` / `state`。
 */
@Composable
internal fun ChatFollowScrollEffects(
    viewport: ChatViewport,
    state: ChatState,
    animate: Boolean,
) {
    val scroll = viewport.scroll
    val follower = viewport.follower
    val nearBottomPx = viewport.nearBottomPx

    LaunchedEffect(animate, viewport) {
        if (!animate) return@LaunchedEffect
        snapshotFlow { viewport.messagesHeightPx to viewport.composerHeightPx }
            .collect { (messages, composer) ->
                scroll.applyFollow(
                    follower.onHeightChanged(FollowHeightKind.Messages, messages, scroll.value),
                )
                scroll.applyFollow(
                    follower.onHeightChanged(FollowHeightKind.Composer, composer, scroll.value),
                )
            }
    }

    LaunchedEffect(animate, viewport, state) {
        if (!animate) return@LaunchedEffect
        snapshotFlow { state.items.size to state.lastMessageBodyLength }
            .collect { (items, lastBodyLength) ->
                follower.onContentChanged(items, lastBodyLength, scroll.value)
            }
    }

    LaunchedEffect(animate, viewport) {
        if (!animate) return@LaunchedEffect
        snapshotFlow { follower.isAtBottom(scroll.value) }
            .distinctUntilChanged()
            .collect { atBottom ->
                follower.onScroll(if (atBottom) 0 else nearBottomPx + 1)
            }
    }
}

/**
 * 把 [FollowScrollDirective] 落到滚动位置。
 *
 * `dispatchRawDelta` 是同步、可截断的纯位移：补偿按帧发生，不会去抢用户正在拖拽的滚动
 * 互斥量（`scrollTo` 会，且取消异常会带走收集协程）。贴底时也不和正在拖拽的手指拔河。
 */
private fun ScrollState.applyFollow(directive: FollowScrollDirective) {
    when (directive) {
        FollowScrollDirective.None -> Unit
        FollowScrollDirective.PinToBottom -> if (value != 0 && !isScrollInProgress) {
            dispatchRawDelta(-value.toFloat())
        }
        is FollowScrollDirective.ShiftBy -> if (directive.deltaPx != 0) {
            dispatchRawDelta(directive.deltaPx.toFloat())
        }
    }
}

/**
 * 消息列尾部让位块：高度 = composer 实测高度 + 24dp（旧 `composerListSpacer` 公式）。
 *
 * 单独成为一个组合作用域：键盘动画期间 composer 高度每帧变化，读点若留在消息列的
 * lambda 里，整棵列表会跟着每帧重组。
 */
@Composable
internal fun ChatComposerTailSpacer(viewport: ChatViewport) {
    val height = with(LocalDensity.current) { composerListSpacer(viewport.composerHeightPx.toDp()) }
    Spacer(Modifier.height(height))
}

/**
 * 行形态 14 · 「新内容」胶囊：上滚期间有新内容落地时出现，点它回到最新一行。
 *
 * 进场 = 淡入 + 0.92 → 1 缩放（**绝不从 0 缩放**），200ms ease-out；reduced-motion 下
 * 只保留透明度、时长归零；点击后 reduced-motion 直接 `scrollTo(0)`，否则 `animateScrollTo`。
 */
@Composable
internal fun BoxScope.ChatNewContentCapsule(
    viewport: ChatViewport,
    follower: FollowScrollGate,
) {
    val colors = VadeDesign.colors
    val reduced = rememberReducedMotion()
    val scroll = viewport.scroll
    val scope = rememberCoroutineScope()
    val bottomPad = with(LocalDensity.current) { viewport.composerHeightPx.toDp() } + 8.dp
    val duration = if (reduced) 0 else VadeMotion.StandardMs

    AnimatedVisibility(
        visible = follower.unseenBelow,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = bottomPad),
        enter = fadeIn(tween(durationMillis = duration, easing = VadeMotion.Enter)) +
            scaleIn(
                initialScale = 0.92f,
                animationSpec = tween(durationMillis = duration, easing = VadeMotion.Enter),
            ),
        exit = fadeOut(tween(durationMillis = duration, easing = VadeMotion.Enter)),
    ) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val shape = RoundedCornerShape(VadeDesign.radii.full)
        Row(
            modifier = Modifier
                .graphicsLayer {
                    val scale = if (pressed && !reduced) 0.96f else 1f
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(colors.surface)
                .border(1.dp, colors.divider, shape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = {
                        follower.onJumpToBottom()
                        scope.launch {
                            if (reduced) scroll.scrollTo(0) else scroll.animateScrollTo(0)
                        }
                    },
                )
                .pressScale(interaction, enabled = !reduced)
                .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8)
                .semantics { contentDescription = "跳到最新内容" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VadeIcon(
                vector = VadeIcons.ChevronDown,
                contentDescription = null,
                size = 14.dp,
                tint = colors.primary,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space4))
            DsText(
                text = "新内容",
                style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.SemiBold),
                color = colors.primary,
            )
        }
    }
}
