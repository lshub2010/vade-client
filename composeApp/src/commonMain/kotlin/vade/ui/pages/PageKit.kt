package vade.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Switch
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.pressScale
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import vade.ui.icon.VadeIcon
import vade.ui.app.LocalMiuixWorkspace
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import vade.ui.app.WorkspaceButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.icon.VadeIcons

/**
 * 新页面共用的原语（第 4B 棒）。
 *
 * 五个页面（活动 / 能力 / 我的 / 技能 / 记忆）用的是同一套东西：一段文字、一个小节标签、
 * 一张「说明某种状态」的卡、一枚筛选药丸、一行设置、一个搜索框。把它们放在这里而不是
 * 每页各写一遍 —— 六份「空态卡」会立刻长出六种间距和六种文案语气。
 *
 * 纪律（与 `ds/` 相同）：
 *  - 颜色 / 间距 / 字号只经 [VadeDesign] 令牌，不写字面量；
 *  - 图标只走 [VadeIcon] + [VadeIcons]，本文件没有一个字符字形；
 *  - 动效只用来表达「这个元素换了状态」（展开箭头 120ms ease-out），减少动效时归零；
 *    进场不做位移、不做 `scale(0)`。
 *
 * 这些原语是 `internal`（模块内可见），页面在 `vade.ui.pages.*` 子包里直接引用。
 */

/** 页面正文原语。`BasicText` 而不是材质组件：新页面不允许 import material3。 */
@Composable
internal fun PageText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = VadeDesign.typography.body,
    color: Color = VadeDesign.colors.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    if (LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.Text(text, modifier = modifier, style = style, color = color,
            maxLines = maxLines, overflow = overflow)
        return
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = color),
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** 小节标签（11sp / SemiBold / 次要色）—— 卡片之间唯一的「分隔语言」。 */
@Composable
internal fun PageSectionLabel(text: String, modifier: Modifier = Modifier) {
    if (LocalMiuixWorkspace.current) {
        SmallTitle(text, modifier = modifier, insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp))
        return
    }
    PageText(
        text = text,
        modifier = modifier,
        style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.SemiBold),
        color = VadeDesign.colors.textSecondary,
    )
}

/** 语义色调：状态卡 / 药丸共用一套映射，避免每页自己挑颜色。 */
internal enum class PageTone {
    Neutral,
    Info,
    Success,
    Warning,
    Danger,
}

/** 色调 → 前景色（文字 / 图标）。 */
@Composable
internal fun PageTone.color(): Color = when (this) {
    PageTone.Neutral -> VadeDesign.colors.textSecondary
    PageTone.Info -> VadeDesign.colors.primary
    PageTone.Success -> VadeDesign.colors.success
    PageTone.Warning -> VadeDesign.colors.warning
    PageTone.Danger -> VadeDesign.colors.danger
}

/**
 * 情态标签（「运行中」「已完成」「不可用」…）：语义色 14% 底 + 同色字。
 *
 * 状态靠**文字 + 颜色**两重编码，不只靠颜色 —— 色盲用户和灰度截图都要能读出来。
 */
@Composable
internal fun PagePill(
    text: String,
    tone: PageTone,
    modifier: Modifier = Modifier,
) {
    val tint = tone.color()
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = VadeDesign.spacing.space8, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        PageText(
            text = text,
            style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
        )
    }
}

/**
 * 整页说明卡：加载 / 空 / 失败 / 未授权**共用一种形状**，但图标、标题、正文各说各话。
 *
 * 三个状态绝不允许共用文案：把「还没有读到」画成「没有数据」、把「方法不支持」画成
 * 「加载失败」是本仓反复点名的回退（见 `pages/sessions/ListStatusBanner` 的同类约定）。
 *
 * @param actionLabel 非空且有 [onAction] 时画一个主按钮（唯一出口，不画第二个）。
 */
@Composable
internal fun PageStatusCard(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    tone: PageTone = PageTone.Neutral,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val tint = tone.color()
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(VadeDesign.spacing.space24),
    ) {
        VadeIcon(vector = icon, contentDescription = null, size = 28.dp, tint = tint)
        PageText(
            text = title,
            modifier = Modifier.padding(top = VadeDesign.spacing.space12),
            style = VadeDesign.typography.subtitle,
            color = if (tone == PageTone.Danger || tone == PageTone.Warning) tint else VadeDesign.colors.onSurface,
            maxLines = 3,
        )
        PageText(
            text = body,
            modifier = Modifier.padding(top = VadeDesign.spacing.space8),
            style = VadeDesign.typography.caption,
            color = VadeDesign.colors.textSecondary,
        )
        if (actionLabel != null && onAction != null) {
            Box(Modifier.padding(top = VadeDesign.spacing.space16)) {
                PagePrimaryButton(label = actionLabel, onClick = onAction)
            }
        }
    }
}

/** 主按钮（ds `GlassButton` 的薄封装：内容就是一行文字，颜色取令牌）。 */
@Composable
internal fun PagePrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dangerous: Boolean = false,
) {
    if (LocalMiuixWorkspace.current) {
        val palette = MiuixTheme.colorScheme
        WorkspaceButton(label, onClick, modifier, enabled,
            colors = if (dangerous) ButtonDefaults.textButtonColors(
                color = palette.errorContainer, textColor = palette.onErrorContainer,
            ) else ButtonDefaults.textButtonColorsPrimary())
        return
    }
    val colors = VadeDesign.colors
    GlassButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        dangerous = dangerous,
    ) {
        PageText(
            text = label,
            style = VadeDesign.typography.subtitle,
            color = if (dangerous) colors.onDanger else colors.onPrimary,
            maxLines = 1,
        )
    }
}

/** 次要按钮（行内动作：编辑 / 删除 / 取消）—— 抬升表面底 + 中性文字，不做成全宽主按钮。 */
@Composable
internal fun PageTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dangerous: Boolean = false,
) {
    if (LocalMiuixWorkspace.current) {
        val colors = MiuixTheme.colorScheme
        WorkspaceButton(text = label, modifier = modifier, onClick = onClick, enabled = enabled,
            colors = ButtonDefaults.textButtonColors(color = colors.secondaryVariant,
                textColor = if (dangerous) VadeDesign.colors.danger else colors.onSecondaryVariant))

        return
    }
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val tint = when {
        !enabled -> colors.textDisabled
        dangerous -> colors.danger
        else -> colors.onSurface
    }
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(
                if (dangerous) colors.danger.copy(alpha = 0.12f) else colors.surfaceElevated.copy(alpha = 0.7f),
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .pressScale(interaction, enabled = enabled)
            .padding(horizontal = VadeDesign.spacing.space16, vertical = VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        PageText(
            text = label,
            style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
        )
    }
}

/**
 * 筛选药丸：选中 = 强调色 18% 底 + 强调文字 + 一枚对勾；未选中 = 抬升表面 + 次要文字。
 *
 * 选中态**不只靠颜色**（对勾 + 字重一起变），减少动效时只有颜色与对勾，不缩放。
 */
@Composable
internal fun PageChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalMiuixWorkspace.current) {
        val colors = MiuixTheme.colorScheme
        WorkspaceButton(text = label, onClick = onClick, enabled = enabled,
            modifier = modifier.semantics { this.selected = selected },
            colors = ButtonDefaults.textButtonColors(
                color = if (selected) colors.secondaryVariant else colors.surface,
                textColor = if (selected) colors.onSecondaryVariant else colors.onSurfaceSecondary,
            ))
        return
    }
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val tint = if (selected) colors.primary else colors.textSecondary
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(
                if (selected) {
                    colors.primary.copy(alpha = 0.18f)
                } else {
                    colors.surfaceElevated.copy(alpha = 0.6f)
                },
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .pressScale(interaction, enabled = enabled)
            .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4),
    ) {
        if (selected) {
            VadeIcon(
                vector = VadeIcons.Check,
                contentDescription = null,
                size = 14.dp,
                tint = tint,
            )
        }
        PageText(
            text = label,
            style = VadeDesign.typography.caption.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (enabled) tint else colors.textDisabled,
            maxLines = 1,
        )
    }
}

/**
 * 一行设置 / 入口：图标 + 标题（+ 副标题）+ 尾部槽（+ 展开箭头）。
 *
 * `onClick == null` 时整行不可点、也不画箭头 —— 一个点了没反应的箭头比没有箭头更糟。
 */
@Composable
internal fun PageRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    if (LocalMiuixWorkspace.current) {
        BasicComponent(
            title = title, summary = subtitle, onClick = onClick, enabled = enabled,
            modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 2.dp, vertical = 12.dp),
            startAction = if (icon == null) null else ({
                VadeIcon(icon, null, size = 21.dp, tint = MiuixTheme.colorScheme.onSurfaceSecondary)
            }),
            endActions = {
                trailing?.invoke(this)
                if (onClick != null && showChevron) {
                    VadeIcon(VadeIcons.ChevronRight, null, size = 16.dp, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            },
        )
        return
    }
    val colors = VadeDesign.colors
    val canClick = onClick != null && enabled
    val click = if (enabled) onClick else null
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (canClick && click != null) {
                    Modifier
                        .clip(RoundedCornerShape(VadeDesign.radii.md))
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = click,
                        )
                } else {
                    Modifier
                },
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = VadeDesign.spacing.space4, vertical = VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            VadeIcon(
                vector = icon,
                contentDescription = null,
                size = 20.dp,
                tint = if (enabled) colors.textSecondary else colors.textDisabled,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space12))
        }
        Column(Modifier.weight(1f)) {
            PageText(
                text = title,
                style = VadeDesign.typography.body.copy(fontWeight = FontWeight.SemiBold),
                color = if (enabled) colors.onSurface else colors.textDisabled,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                PageText(
                    text = subtitle,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VadeDesign.typography.caption,
                    color = if (enabled) colors.textSecondary else colors.textDisabled,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            trailing()
        }
        if (onClick != null && showChevron) {
            Spacer(Modifier.width(VadeDesign.spacing.space4))
            VadeIcon(
                vector = VadeIcons.ChevronRight,
                contentDescription = null,
                size = 16.dp,
                tint = if (enabled) colors.textDisabled else colors.textDisabled.copy(alpha = 0.5f),
            )
        }
    }
}

/** 开关行。开关本体是 miuix `Switch`（主题已由 `VadeTheme` 对齐）。 */
@Composable
internal fun PageSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    PageRow(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        enabled = enabled,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        },
    )
}

/** 展开箭头（默认朝下；展开后转 180°）。120ms ease-out，减少动效时不动。 */
@Composable
internal fun PageChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = VadeDesign.colors.textDisabled,
) {
    val reduced = rememberReducedMotion()
    val angle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = VadeMotion.tween(durationMs = if (reduced) 0 else VadeMotion.FastMs),
        label = "pageChevron",
    )
    VadeIcon(
        vector = VadeIcons.ChevronDown,
        contentDescription = null,
        size = 16.dp,
        tint = tint,
        modifier = modifier.graphicsLayer { rotationZ = angle },
    )
}

/** 「假数据」提示：只有真源才会把 [FakeSourceNote] 关掉，界面绝不把夹具说成 core。 */
internal const val FakeSourceNote: String =
    "演示数据 · 不连接真实 Core"

@Composable
internal fun PageFixtureNote(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = VadeDesign.spacing.space4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(
            vector = VadeIcons.Pending,
            contentDescription = null,
            size = 13.dp,
            tint = VadeDesign.colors.warning,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        PageText(
            text = FakeSourceNote,
            style = VadeDesign.typography.micro,
            color = VadeDesign.colors.textSecondary,
            maxLines = 3,
        )
    }
}

/** 全屏子页自己的标题行：返回热区 44dp + 标题 + 尾部槽（ds 顶栏留给一级页面）。 */
@Composable
internal fun PageSubpageHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(onClick = onBack, size = 44.dp) {
            VadeIcon(
                vector = VadeIcons.Back,
                contentDescription = "返回",
                size = 20.dp,
                tint = VadeDesign.colors.onSurface,
            )
        }
        Spacer(Modifier.width(VadeDesign.spacing.space4))
        PageText(
            text = title,
            modifier = Modifier.weight(1f),
            style = VadeDesign.typography.title,
            color = VadeDesign.colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) {
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            trailing()
        }
    }
}

/**
 * 搜索框：搜索图标 + 输入 + 清空按钮。
 *
 * 用 `BasicTextField`（foundation）：新页面不许 import material3，而输入框本身不需要
 * 平台控件。占位文案走 `decorationBox`，所以「空」与「有内容」只差一次重组。
 */
@Composable
internal fun PageSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.TextField(value = value, onValueChange = onValueChange,
            label = placeholder, singleLine = true, modifier = modifier.fillMaxWidth(), enabled = enabled,
            cornerRadius = 14.dp, insideMargin = androidx.compose.ui.unit.DpSize(14.dp, 10.dp),
            textStyle = MiuixTheme.textStyles.body1)
        return
    }
    val colors = VadeDesign.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(colors.surfaceElevated.copy(alpha = 0.7f))
            .heightIn(min = 44.dp)
            .padding(horizontal = VadeDesign.spacing.space12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(
            vector = VadeIcons.Search,
            contentDescription = null,
            size = 16.dp,
            tint = colors.textSecondary,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                PageText(
                    text = placeholder,
                    style = VadeDesign.typography.body,
                    color = colors.textDisabled,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                singleLine = true,
                textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
            )
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(VadeDesign.spacing.space4))
            GlassIconButton(
                onClick = { onValueChange("") },
                size = 36.dp,
                enabled = enabled,
            ) {
                VadeIcon(
                    vector = VadeIcons.Close,
                    contentDescription = "清空搜索",
                    size = 14.dp,
                    tint = colors.textSecondary,
                )
            }
        }
    }
}

/** 卡片内的分隔线（1px，令牌色；不画第二条「卡片边框」）。 */
@Composable
internal fun PageDivider(modifier: Modifier = Modifier) {
    if (LocalMiuixWorkspace.current) {
        HorizontalDivider(modifier = modifier.fillMaxWidth())
        return
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(VadeDesign.colors.divider),
    )
}

/** 一张「列表容器」卡：统一的圆角 / 内边距 / 列间距。 */
@Composable
internal fun PageListCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.Card(modifier = modifier.fillMaxWidth(), cornerRadius = 18.dp,
            colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(
                color = MiuixTheme.colorScheme.surface, contentColor = MiuixTheme.colorScheme.onSurface),
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 8.dp), content = content)
        return
    }
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            horizontal = VadeDesign.spacing.space12,
            vertical = VadeDesign.spacing.space4,
        ),
    ) {
        content()
    }
}

/** Forms need space between fields and actions. List rows already supply their own insets. */
@Composable
internal fun PageFormCard(content: @Composable ColumnScope.() -> Unit) {
    PageListCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
            content = content,
        )
    }
}
