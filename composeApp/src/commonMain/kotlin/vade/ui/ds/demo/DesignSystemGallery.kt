package vade.ui.ds.demo

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import vade.ui.ds.components.GlassBackdropHost
import vade.ui.ds.components.GlassBottomBar
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassDialog
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.components.GlassSheet
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.components.GlassTopBar
import vade.ui.ds.components.VadeTab
import vade.ui.ds.theme.VadeTheme
import vade.ui.ds.tokens.VadeDesign

/**
 * 设计系统展厅：一页展示全部 8 个玻璃组件 + 亮/暗切换 + 动态取色开关。
 *
 * 这是给人看的验收页。把它接到 App 根节点（或某个临时路由）即可：
 * ```
 * @Composable fun App() { DesignSystemGallery() }
 * ```
 *
 * 页面刻意给了一块高饱和渐变背景：玻璃只有在**背后有东西**时才能看出模糊与折射，
 * 纯色画布上的玻璃和一块半透明色块没有区别。切换暗色后背景会换成深色渐变，
 * 用来检查 glass tint 在两种主题下的可读性。
 *
 * 本模块没有 `uiToolingPreview` 依赖，因此不提供 `@Preview`；上面那段接线就是预览方式。
 */
@Composable
fun DesignSystemGallery(modifier: Modifier = Modifier) {
    var darkTheme by remember { mutableStateOf(false) }
    var dynamicColor by remember { mutableStateOf(false) }

    VadeTheme(darkTheme = darkTheme, dynamicColor = dynamicColor) {
        val backdrop = rememberLayerBackdrop()
        val colors = VadeDesign.colors
        var selectedTab by remember { mutableIntStateOf(0) }
        var pressCount by remember { mutableIntStateOf(0) }
        var showSheet by remember { mutableStateOf(false) }
        var showDialog by remember { mutableStateOf(false) }

        GlassBackdropHost(
            backdrop = backdrop,
            modifier = modifier.fillMaxSize(),
            background = { GalleryBackground(darkTheme) },
        ) {
            Column(Modifier.fillMaxSize()) {
                GlassTopBar(
                    title = "Vade",
                    subtitle = "Liquid Glass 设计系统 · 第 1 棒",
                    largeTitle = true,
                    navigationIcon = {
                        GlassIconButton(
                            onClick = { pressCount++ },
                            size = 40.dp,
                            tint = colors.surface.copy(alpha = 0.35f),
                        ) {
                            VadeIcon(
                                vector = VadeIcons.Back,
                                contentDescription = "返回",
                                size = 20.dp,
                                tint = colors.onSurface,
                            )
                        }
                    },
                    actions = {
                        Text(
                            text = "v1",
                            color = colors.textSecondary,
                            style = VadeDesign.typography.caption,
                        )
                    },
                    modifier = Modifier.padding(
                        start = VadeDesign.spacing.space16,
                        end = VadeDesign.spacing.space16,
                        top = VadeDesign.spacing.space8,
                    ),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = VadeDesign.spacing.space16,
                            vertical = VadeDesign.spacing.space12,
                        ),
                    verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12),
                ) {
                    // 1. GlassSurface 原始容器
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(VadeDesign.radii.lg),
                        contentPadding = PaddingValues(VadeDesign.spacing.space16),
                    ) {
                        Column {
                            Text(
                                text = "GlassSurface",
                                color = colors.onSurface,
                                style = VadeDesign.typography.subtitle,
                            )
                            Spacer(Modifier.height(VadeDesign.spacing.space4))
                            Text(
                                text = "所有玻璃组件的底座：模糊 + 折射 + 边缘高光。",
                                color = colors.textSecondary,
                                style = VadeDesign.typography.caption,
                            )
                        }
                    }

                    // 2. GlassCard（可点，按压缩放 0.97）
                    GlassCard(onClick = { pressCount++ }) {
                        Text(
                            text = "GlassCard",
                            color = colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space4))
                        Text(
                            text = "可点卡片。按下会缩到 0.97，120ms 回弹。已按 $pressCount 次。",
                            color = colors.textSecondary,
                            style = VadeDesign.typography.body,
                        )
                    }

                    // 3/4. GlassButton + GlassIconButton
                    GlassCard {
                        Text(
                            text = "GlassButton / GlassIconButton",
                            color = colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space12))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            GlassButton(onClick = { pressCount++ }) {
                                Text(
                                    text = "主要操作",
                                    color = colors.onPrimary,
                                    style = VadeDesign.typography.subtitle,
                                )
                            }
                            GlassButton(onClick = { pressCount++ }, dangerous = true) {
                                Text(
                                    text = "危险",
                                    color = colors.onDanger,
                                    style = VadeDesign.typography.subtitle,
                                )
                            }
                            GlassIconButton(onClick = { pressCount++ }) {
                                VadeIcon(
                                    vector = VadeIcons.Close,
                                    contentDescription = "关闭",
                                    size = 20.dp,
                                    tint = colors.onSurface,
                                )
                            }
                        }
                    }

                    // 5/6. GlassSheet / GlassDialog 触发器
                    GlassCard {
                        Text(
                            text = "GlassSheet / GlassDialog",
                            color = colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space12))
                        Row(horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
                            GlassButton(onClick = { showSheet = true }) {
                                Text(
                                    text = "打开抽屉",
                                    color = colors.onPrimary,
                                    style = VadeDesign.typography.body,
                                )
                            }
                            GlassButton(onClick = { showDialog = true }) {
                                Text(
                                    text = "打开对话框",
                                    color = colors.onPrimary,
                                    style = VadeDesign.typography.body,
                                )
                            }
                        }
                    }

                    // 主题控制
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "暗色模式",
                                    color = colors.onSurface,
                                    style = VadeDesign.typography.subtitle,
                                )
                                Text(
                                    text = "亮/暗两套令牌，跟随系统或强制。",
                                    color = colors.textSecondary,
                                    style = VadeDesign.typography.caption,
                                )
                            }
                            Switch(checked = darkTheme, onCheckedChange = { darkTheme = it })
                        }
                        Spacer(Modifier.height(VadeDesign.spacing.space12))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "动态取色 (Monet)",
                                    color = colors.onSurface,
                                    style = VadeDesign.typography.subtitle,
                                )
                                Text(
                                    text = "Android 12+；其它平台自动回落。",
                                    color = colors.textSecondary,
                                    style = VadeDesign.typography.caption,
                                )
                            }
                            Switch(checked = dynamicColor, onCheckedChange = { dynamicColor = it })
                        }
                    }

                    // 令牌色板
                    GlassCard {
                        Text(
                            text = "语义色板",
                            color = colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space12))
                        Row(horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
                            Swatch(colors.primary)
                            Swatch(colors.secondary)
                            Swatch(colors.danger)
                            Swatch(colors.success)
                            Swatch(colors.warning)
                        }
                    }

                    Spacer(Modifier.height(VadeDesign.spacing.space8))
                }

                GlassBottomBar(
                    tabs = demoTabs(),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    modifier = Modifier.padding(
                        start = VadeDesign.spacing.space16,
                        end = VadeDesign.spacing.space16,
                        bottom = VadeDesign.spacing.space12,
                    ),
                )
            }

            // 7. GlassSheet
            GlassSheet(
                visible = showSheet,
                onDismissRequest = { showSheet = false },
                title = "GlassSheet",
            ) {
                Text(
                    text = "向下拖拽或点遮罩关闭；松手速度 > 0.11 dp/ms 也会关。",
                    color = VadeDesign.colors.onSurface,
                    style = VadeDesign.typography.body,
                )
                Spacer(Modifier.height(VadeDesign.spacing.space16))
                GlassButton(onClick = { showSheet = false }) {
                    Text(
                        text = "知道了",
                        color = VadeDesign.colors.onPrimary,
                        style = VadeDesign.typography.subtitle,
                    )
                }
            }

            // 8. GlassDialog
            GlassDialog(
                visible = showDialog,
                onDismissRequest = { showDialog = false },
                title = "GlassDialog",
                confirmText = "确定",
                dismissText = "取消",
                onConfirm = { showDialog = false },
            ) {
                Text(
                    text = "scale 0.95 → 1 + 淡入，200ms ease-out；减少动效时只保留透明度。",
                    color = VadeDesign.colors.onSurface,
                    style = VadeDesign.typography.body,
                )
            }
        }
    }
}

/** 展厅底部导航的 4 个 tab。 */
@Composable
private fun demoTabs(): List<VadeTab> = listOf(
    VadeTab("聊天") { GalleryTabGlyph(0) },
    VadeTab("搜索") { GalleryTabGlyph(1) },
    VadeTab("模块") { GalleryTabGlyph(2) },
    VadeTab("设置") { GalleryTabGlyph(3) },
)

/** 不绑定图标库的演示图标：圆 / 方 / 三角 / 环，颜色跟随 [LocalContentColor]。 */
@Composable
private fun GalleryTabGlyph(kind: Int) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val r = size.minDimension * 0.42f
        when (kind) {
            0 -> drawCircle(color = color, radius = r, center = center)
            1 -> drawRect(
                color = color,
                topLeft = Offset(center.x - r, center.y - r),
                size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f),
            )
            2 -> {
                val path = Path().apply {
                    moveTo(center.x, center.y - r)
                    lineTo(center.x + r, center.y + r)
                    lineTo(center.x - r, center.y + r)
                    close()
                }
                drawPath(path, color)
            }
            else -> drawCircle(
                color = color,
                radius = r * 0.8f,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    }
}

/** 高饱和渐变 + 光斑：玻璃只有背后有东西时才看得出模糊/折射。 */
@Composable
private fun GalleryBackground(dark: Boolean) {
    val palette = if (dark) {
        listOf(
            Color(0xFF0B0B10),
            Color(0xFF151033),
            Color(0xFF2A1140),
        )
    } else {
        listOf(
            Color(0xFFE8F0FF),
            Color(0xFFFFE9F0),
            Color(0xFFEDE7FF),
        )
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(palette)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                color = Color(0x66FF5F6DL),
                radius = size.minDimension * 0.42f,
                center = Offset(size.width * 0.12f, size.height * 0.18f),
            )
            drawCircle(
                color = Color(0x665B8DEFL),
                radius = size.minDimension * 0.36f,
                center = Offset(size.width * 0.92f, size.height * 0.3f),
            )
            drawCircle(
                color = Color(0x664FD1A0L),
                radius = size.minDimension * 0.3f,
                center = Offset(size.width * 0.7f, size.height * 0.85f),
            )
        }
    }
}

/** 一个小色块，检验令牌颜色和圆角。 */
@Composable
private fun Swatch(color: Color) {
    Box(
        Modifier
            .size(36.dp)
            .background(color, RoundedCornerShape(VadeDesign.radii.sm)),
    )
}
