package vade.ui.pages.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/**
 * 列表顶部那条「现在是什么状态」的横幅。
 *
 * 四种状态各画各的，**互不借用文案**（[SessionsState.Loaded] 只在假数据下画一条
 * 「假数据」提示，其余情况一个节点都不组合）：
 *
 * | 状态 | 图标 | 一句话 |
 * |------|------|--------|
 * | [SessionsState.Loading] | Hourglass | 还在读，**不等于**没有会话 |
 * | [SessionsState.Empty] | Inbox | 读到了，答案就是空（不是失败） |
 * | [SessionsState.Failed] `kind = Read` | Ban | 读失败；`retryable` 决定有没有重试按钮 |
 * | [SessionsState.Failed] `kind = Unsupported` | Shield | core 没有这个方法，重试永远不会变好 |
 * | [SessionsState.Unpaired] `lostRealData = false` | User | 从未配对，列表为空是**因为没有源** |
 * | [SessionsState.Unpaired] `lostRealData = true` | Refresh | 凭据被拒，原来的列表看不到（不是被删了） |
 *
 * 最后两行是同一个状态的两个分支：`lostRealData` 为 `true` 时用 warning 色调 + 「不是会话被删了」，
 * 因为它比首次运行严重得多 —— 用户曾经有过真数据。
 */
@Composable
fun ListStatusBanner(
    state: SessionsState,
    modifier: Modifier = Modifier,
    /** 数据源是不是假数据（`SessionsSource.isFake`）。只有它为真才画「假数据」那条。 */
    fixture: Boolean = false,
    /** 失败横幅上的重试入口；`null` = 不画按钮（例如宿主已经在别处给了重试）。 */
    onRetry: (() -> Unit)? = null,
    /** 未配对横幅上的配对入口；`null` = 不画按钮（还没有配对流程的宿主）。 */
    onPair: (() -> Unit)? = null,
) {
    when (state) {
        is SessionsState.Loaded -> if (fixture) FixtureNote(modifier)

        SessionsState.Loading -> StatusRow(
            modifier = modifier,
            icon = VadeIcons.Waiting,
            title = LOADING_TITLE,
            body = LOADING_BODY,
            tint = VadeDesign.colors.textSecondary,
            background = VadeDesign.colors.surfaceElevated.copy(alpha = 0.5f),
        )

        SessionsState.Empty -> StatusRow(
            modifier = modifier,
            icon = VadeIcons.Empty,
            title = EMPTY_TITLE,
            body = EMPTY_BODY,
            tint = VadeDesign.colors.textSecondary,
            background = VadeDesign.colors.surfaceElevated.copy(alpha = 0.5f),
        )

        is SessionsState.Failed -> FailedRow(state = state, modifier = modifier, onRetry = onRetry)

        is SessionsState.Unpaired -> UnpairedRow(state = state, modifier = modifier, onPair = onPair)
    }
}

/** 「假数据」提示：只在 `SessionsSource.isFake` 时出现，措辞必须说清「这不是 core」。 */
@Composable
private fun FixtureNote(modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = VadeDesign.spacing.space16, vertical = VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(
            vector = VadeIcons.Pending,
            contentDescription = null,
            size = 13.dp,
            tint = VadeDesign.colors.warning,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        Text(
            text = FIXTURE_BANNER,
            color = VadeDesign.colors.textSecondary,
            style = VadeDesign.typography.micro,
            maxLines = 2,
        )
    }
}

/** 读失败 / 不支持 —— 两种 kind 的图标、标题、有没有重试都不同。 */
@Composable
private fun FailedRow(
    state: SessionsState.Failed,
    modifier: Modifier,
    onRetry: (() -> Unit)?,
) {
    val unsupported = state.kind == FailureKind.Unsupported
    StatusRow(
        modifier = modifier,
        icon = if (unsupported) VadeIcons.Pending else VadeIcons.Failed,
        title = if (unsupported) UNSUPPORTED_TITLE else FAILED_TITLE,
        body = if (unsupported) {
            "$UNSUPPORTED_BODY（core 原话：${state.message}）"
        } else {
            "${if (state.retryable) FAILED_RETRY_BODY else FAILED_FATAL_BODY}（core 原话：${state.message}）"
        },
        tint = VadeDesign.colors.danger,
        background = VadeDesign.colors.danger.copy(alpha = if (VadeDesign.isDark) 0.16f else 0.08f),
        titleColor = VadeDesign.colors.danger,
        action = if (!unsupported && state.retryable && onRetry != null) onRetry else null,
        actionLabel = RETRY,
    )
}

/** 没有数据源：两个分支说两种事实。 */
@Composable
private fun UnpairedRow(
    state: SessionsState.Unpaired,
    modifier: Modifier,
    onPair: (() -> Unit)?,
) {
    val lost = state.lostRealData
    StatusRow(
        modifier = modifier,
        icon = if (lost) VadeIcons.Refresh else VadeIcons.Person,
        title = if (lost) UNPAIRED_LOST_TITLE else UNPAIRED_FIRST_TITLE,
        body = if (lost) UNPAIRED_LOST_BODY else UNPAIRED_FIRST_BODY,
        tint = if (lost) VadeDesign.colors.warning else VadeDesign.colors.textSecondary,
        background = if (lost) {
            VadeDesign.colors.warning.copy(alpha = if (VadeDesign.isDark) 0.16f else 0.08f)
        } else {
            VadeDesign.colors.surfaceElevated.copy(alpha = 0.5f)
        },
        titleColor = if (lost) VadeDesign.colors.warning else VadeDesign.colors.onSurface,
        action = onPair,
        actionLabel = if (lost) REPAIR else PAIR,
    )
}

/**
 * 横幅的唯一样式：玻璃底 + 一枚矢量图标 + 标题 + 正文 +（可选）一个动作按钮。
 *
 * 所有颜色都从 [VadeDesign] 取，没有任何字面量色值 —— 深浅两套主题都只是换令牌。
 */
@Composable
private fun StatusRow(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    body: String,
    tint: Color,
    background: Color,
    titleColor: Color = VadeDesign.colors.onSurface,
    action: (() -> Unit)? = null,
    actionLabel: String = "",
) {
    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
        shape = RoundedCornerShape(VadeDesign.radii.md),
        tint = background,
        contentPadding = PaddingValues(VadeDesign.spacing.space12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VadeIcon(vector = icon, contentDescription = null, size = 18.dp, tint = tint)
            Spacer(Modifier.width(VadeDesign.spacing.space12))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4),
            ) {
                Text(
                    text = title,
                    color = titleColor,
                    style = VadeDesign.typography.subtitle,
                    maxLines = 1,
                )
                Text(
                    text = body,
                    color = VadeDesign.colors.textSecondary,
                    style = VadeDesign.typography.caption,
                    maxLines = 3,
                )
            }
            if (action != null) {
                Spacer(Modifier.width(VadeDesign.spacing.space12))
                GlassButton(onClick = action) {
                    Text(
                        text = actionLabel,
                        color = VadeDesign.colors.onPrimary,
                        style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

// --- 文案 ---------------------------------------------------------------------------
// 每条都是独立常量：测试与画面共用一份，改一句话不会悄悄改到另一个分支。

internal const val FIXTURE_BANNER: String =
    "假数据 · 未连接 core（第 3A 棒是页面骨架，真数据在第 5 棒接入）"

internal const val LOADING_TITLE: String = "正在读取会话列表"
internal const val LOADING_BODY: String = "还没读到 —— 这不等于「没有会话」，读完才知道。"

internal const val EMPTY_TITLE: String = "没有会话"
internal const val EMPTY_BODY: String = "core 确实返回了 0 条会话；这是空列表，不是读取失败。"

internal const val FAILED_TITLE: String = "会话列表读取失败"
internal const val FAILED_RETRY_BODY: String = "这次读取失败了，可以重试。"
internal const val FAILED_FATAL_BODY: String = "这个错误重试不会变好，需要先修配置或权限。"

internal const val UNSUPPORTED_TITLE: String = "这个 core 不支持会话列表"
internal const val UNSUPPORTED_BODY: String =
    "会话列表方法不存在（-32601 / unknown method）。重试永远不会变好，要升级 core 或换一个端口。"

internal const val UNPAIRED_FIRST_TITLE: String = "还没有配对"
internal const val UNPAIRED_FIRST_BODY: String =
    "这台设备还没有连上任何 core：列表是空的，因为现在没有数据源。"

internal const val UNPAIRED_LOST_TITLE: String = "凭据被拒绝，原来的列表不可见"
internal const val UNPAIRED_LOST_BODY: String =
    "会话没有被删除：磁盘上还在，只是这条凭据被 core 拒了，所以读不到。重新配对就能看到。"

internal const val RETRY: String = "重试"
internal const val PAIR: String = "去配对"
internal const val REPAIR: String = "重新配对"
