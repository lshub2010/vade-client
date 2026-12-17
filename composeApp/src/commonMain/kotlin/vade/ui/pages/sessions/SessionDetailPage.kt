package vade.ui.pages.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.chat.ChatState
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.components.GlassTopBar
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.chat.ChatPage

/**
 * 详情页的四种状态。本棒只有**骨架**：消息渲染在 3B 棒，这里只把状态与布局占位立起来。
 *
 * - [NoSelection] 双栏右侧没选会话 / 单栏还没进会话；
 * - [Loading] 正在打开（消息还没到）；
 * - [Failed] 打开失败（[retryable] 决定有没有重试入口）；**不是**空会话；
 * - [Ready] 已打开；[Ready.messageCount] `0` = 新会话还没有消息（空态），`>0` = 有消息但
 *   渲染还没接（占位气泡）。
 */
sealed interface SessionDetailState {

    data object NoSelection : SessionDetailState

    data object Loading : SessionDetailState

    data class Failed(val message: String, val retryable: Boolean = true) : SessionDetailState

    data class Ready(val session: SessionItem, val messageCount: Int = 0) : SessionDetailState
}

/**
 * 会话 · 详情页（第 3A 棒骨架 + 第 4A 棒接入聊天页）。
 *
 * 顶栏（返回 + 标题 + 更多）、内容区、底部输入框，外加四种状态。数据仍由宿主注入 ——
 * 本页自己不读协议。**第 4A 棒**起，[Ready] 状态可以把 [chat] 交给 [ChatPage] 渲染真实的
 * 消息流与输入框；`chat == null` 时退回 3A 的占位气泡 + 输入框占位（独立展厅 / 截图路径）。
 *
 * @param compact 单栏（手机抽屉 / 侧栏单栏）。空态文案因此不同：屏幕上没有「左侧」可指。
 * @param chat 已打开的对话状态；非空时内容区与输入框都交给 [ChatPage]，本页不再画占位。
 * @param showHeader `false` = 宿主外壳已有统一顶栏（`VadeApp` 用它），本页不叠第二条栏。
 * @param onBack 返回入口；`null` = 不画返回键（宿主顶栏已经有返回）。
 * @param onMore 更多入口；`null` = 不画。
 * @param onCompose 空态的唯一出口（写第一条）；`null` = 不画按钮。
 * @param onRetry 打开失败时的重试；`null` = 不画（失败说明仍在）。
 * @param onOpenList 单栏空态里「打开会话列表」的出口；`null` = 不画。
 */
@Composable
fun SessionDetailPage(
    state: SessionDetailState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    compact: Boolean = false,
    chat: ChatState? = null,
    /**
     * 会话连接是否可用（真源：`RealSessionState.Connected`）。`false` 时 composer 整体禁用，
     * 文案是「未连接，暂时不能发送」。
     *
     * 默认 `true`：假源 / 展厅 / 旧调用点没有连接概念，保持它们原本的行为不变。
     */
    connected: Boolean = true,
    showHeader: Boolean = true,
    onBack: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    onCompose: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onOpenList: (() -> Unit)? = null,
    externalChatRuntime: Boolean = false,
    showDesktopActions: Boolean = false,
) {
    val ready = state as? SessionDetailState.Ready
    Box(modifier.fillMaxSize().background(VadeDesign.colors.background)) {
        Column(Modifier.fillMaxSize().padding(contentPadding)) {
            if (showDesktopActions && ready != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(ready.session.title, Modifier.weight(1f), style = VadeDesign.typography.subtitle,
                        color = VadeDesign.colors.onSurface, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    SessionMore(ready.session, detail = true)
                }
            }
            if (showHeader) {
                GlassTopBar(
                    title = ready?.session?.title ?: DETAIL_TITLE,
                    subtitle = ready?.let { if (it.messageCount > 0) "${it.messageCount} 条消息" else null },
                    modifier = Modifier.padding(
                        horizontal = VadeDesign.spacing.space12,
                        vertical = VadeDesign.spacing.space8,
                    ),
                    navigationIcon = if (onBack != null) {
                        {
                            GlassIconButton(onClick = onBack, size = 40.dp) {
                                VadeIcon(
                                    vector = VadeIcons.Back,
                                    contentDescription = BACK_LABEL,
                                    size = 20.dp,
                                    tint = VadeDesign.colors.onSurface,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    actions = {
                        if (onMore != null) {
                            GlassIconButton(onClick = onMore, size = 40.dp) {
                                VadeIcon(
                                    vector = VadeIcons.More,
                                    contentDescription = MORE_LABEL,
                                    size = 20.dp,
                                    tint = VadeDesign.colors.onSurface,
                                )
                            }
                        }
                    },
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                // 已打开 + 有对话状态：整块内容区（含输入框）交给 ChatPage —— 它自己就是
                // 一个「消息列 + 贴底 composer」的完整页面，本页只负责状态与顶栏。
                if (chat != null && state is SessionDetailState.Ready) {
                    ChatPage(
                        state = chat,
                        modifier = Modifier.fillMaxSize(),
                        connected = connected,
                        externalRuntime = externalChatRuntime,
                    )
                } else {
                    when (state) {
                        SessionDetailState.NoSelection -> NoSelectionBody(
                            compact = compact,
                            onOpenList = onOpenList,
                        )

                        SessionDetailState.Loading -> LoadingBubbles()

                        is SessionDetailState.Failed -> DetailMessageCard(
                            icon = VadeIcons.Failed,
                            title = DETAIL_FAILED_TITLE,
                            body = "${state.message}${if (state.retryable) "" else "（这个错误重试不会变好）"}",
                            actionLabel = if (state.retryable && onRetry != null) RETRY else null,
                            onAction = onRetry,
                        )

                        is SessionDetailState.Ready -> if (state.messageCount == 0) {
                            DetailMessageCard(
                                icon = VadeIcons.Chat,
                                title = DETAIL_EMPTY_TITLE,
                                body = DETAIL_EMPTY_BODY,
                                actionLabel = if (onCompose != null) COMPOSE_FIRST else null,
                                onAction = onCompose,
                            )
                        } else {
                            TranscriptPlaceholder(count = state.messageCount)
                        }
                    }
                }
            }

            // 占位 composer 只在没有真实对话状态时出现；有 chat 时由 ChatPage 自带输入框。
            if (chat == null && state is SessionDetailState.Ready) {
                ComposerPlaceholder(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = VadeDesign.spacing.space16,
                            end = VadeDesign.spacing.space16,
                            top = VadeDesign.spacing.space8,
                            bottom = VadeDesign.spacing.space16,
                        ),
                )
            }
        }
    }
}

/** 双栏没选会话 / 单栏还没进会话。两种形状说两种事实（屏幕有没有「左侧」）。 */
@Composable
private fun NoSelectionBody(compact: Boolean, onOpenList: (() -> Unit)?) {
    Box(Modifier.fillMaxSize().padding(VadeDesign.spacing.space24), contentAlignment = Alignment.Center) {
        if (!compact) {
            Text(
                text = NO_SELECTION_TWO_PANE,
                color = VadeDesign.colors.textSecondary,
                style = VadeDesign.typography.body,
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = NO_SELECTION_COMPACT_TITLE,
                    color = VadeDesign.colors.onSurface,
                    style = VadeDesign.typography.subtitle,
                )
                Spacer(Modifier.height(VadeDesign.spacing.space8))
                Text(
                    text = NO_SELECTION_COMPACT_BODY,
                    color = VadeDesign.colors.textSecondary,
                    style = VadeDesign.typography.caption,
                )
                if (onOpenList != null) {
                    Spacer(Modifier.height(VadeDesign.spacing.space16))
                    GlassButton(onClick = onOpenList) {
                        Text(
                            text = OPEN_LIST,
                            color = VadeDesign.colors.onPrimary,
                            style = VadeDesign.typography.subtitle,
                        )
                    }
                }
            }
        }
    }
}

/** 正在打开会话：三条占位气泡（无脉冲，见 `SkeletonList` 的同一条理由）。 */
@Composable
private fun LoadingBubbles() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(VadeDesign.spacing.space16),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12),
    ) {
        Bubble(widthFraction = 0.62f, alignEnd = false)
        Bubble(widthFraction = 0.44f, alignEnd = true)
        Bubble(widthFraction = 0.72f, alignEnd = false)
    }
}

/** 会话已打开、有消息，但渲染在 3B 棒：占位气泡 + 一句明说。 */
@Composable
private fun TranscriptPlaceholder(count: Int) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(VadeDesign.spacing.space16),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12),
    ) {
        Bubble(widthFraction = 0.58f, alignEnd = false)
        Bubble(widthFraction = 0.46f, alignEnd = true)
        Bubble(widthFraction = 0.68f, alignEnd = false)
        Spacer(Modifier.height(VadeDesign.spacing.space8))
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(VadeDesign.spacing.space16),
        ) {
            Text(
                text = "$count 条消息",
                color = VadeDesign.colors.onSurface,
                style = VadeDesign.typography.subtitle,
            )
            Spacer(Modifier.height(VadeDesign.spacing.space4))
            Text(
                text = TRANSCRIPT_NOTE,
                color = VadeDesign.colors.textSecondary,
                style = VadeDesign.typography.caption,
            )
        }
    }
}

@Composable
private fun Bubble(widthFraction: Float, alignEnd: Boolean) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier
                .fillMaxWidth(widthFraction)
                .height(if (alignEnd) 44.dp else 56.dp)
                .clip(RoundedCornerShape(VadeDesign.radii.lg))
                .background(VadeDesign.colors.surfaceElevated),
        )
    }
}

/** 底部的输入框**占位**：形状在位、动作不在（发送在 3B 棒）。 */
@Composable
private fun ComposerPlaceholder(modifier: Modifier) {
    GlassSurface(
        modifier = modifier,
        shape = RoundedCornerShape(VadeDesign.radii.full),
        contentPadding = PaddingValues(
            horizontal = VadeDesign.spacing.space16,
            vertical = VadeDesign.spacing.space12,
        ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = COMPOSER_HINT,
                modifier = Modifier.weight(1f),
                color = VadeDesign.colors.textDisabled,
                style = VadeDesign.typography.body,
                maxLines = 1,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            GlassIconButton(onClick = {}, enabled = false, size = 36.dp) {
                VadeIcon(
                    vector = VadeIcons.Send,
                    contentDescription = SEND_LABEL,
                    size = 18.dp,
                    tint = VadeDesign.colors.textDisabled,
                )
            }
        }
    }
}

/** 详情页的空 / 失败共用的说明卡（与列表页的 `BodyCard` 同形，但这里是页面中央）。 */
@Composable
private fun DetailMessageCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier.fillMaxSize().padding(VadeDesign.spacing.space24),
        contentAlignment = Alignment.Center,
    ) {
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(VadeDesign.spacing.space24),
        ) {
            VadeIcon(vector = icon, contentDescription = null, size = 28.dp, tint = VadeDesign.colors.textSecondary)
            Spacer(Modifier.height(VadeDesign.spacing.space12))
            Text(
                text = title,
                color = VadeDesign.colors.onSurface,
                style = VadeDesign.typography.subtitle,
                maxLines = 2,
            )
            Spacer(Modifier.height(VadeDesign.spacing.space8))
            Text(
                text = body,
                color = VadeDesign.colors.textSecondary,
                style = VadeDesign.typography.caption,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(VadeDesign.spacing.space16))
                GlassButton(onClick = onAction) {
                    Text(
                        text = actionLabel,
                        color = VadeDesign.colors.onPrimary,
                        style = VadeDesign.typography.subtitle.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

// --- 文案 ---------------------------------------------------------------------------

internal const val DETAIL_TITLE: String = "会话"
internal const val BACK_LABEL: String = "返回"
internal const val MORE_LABEL: String = "更多"
internal const val SEND_LABEL: String = "发送"

internal const val NO_SELECTION_TWO_PANE: String = "在左侧选择一个会话"
internal const val NO_SELECTION_COMPACT_TITLE: String = "选一个会话开始"
internal const val NO_SELECTION_COMPACT_BODY: String = "会话列表盖在这一层上面，挑一条就能开始。"
internal const val OPEN_LIST: String = "打开会话列表"

internal const val DETAIL_FAILED_TITLE: String = "会话打开失败"

internal const val DETAIL_EMPTY_TITLE: String = "还没有消息"
internal const val DETAIL_EMPTY_BODY: String = "这是新会话：发出第一条消息，对话记录会出现在这里。"
internal const val COMPOSE_FIRST: String = "写第一条"

internal const val TRANSCRIPT_NOTE: String =
    "消息渲染在第 3B 棒接入；这里先用占位气泡撑出布局，不假装已经能读。"

internal const val COMPOSER_HINT: String = "输入消息（发送在下一棒接入）"
