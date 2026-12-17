package vade.ui.ds.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.NavigationStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import kotlin.math.roundToInt

/**
 * 底部导航的一个 tab。
 *
 * @param title 标签文字。
 * @param icon 图标槽。设计系统不绑定图标库，传任意 20–24dp 的 composable 即可；
 *   颜色通过 `LocalContentColor` 下发（选中 = primary，未选中 = textSecondary）。
 */
@Immutable
data class VadeTab(
    val title: String,
    val icon: @Composable () -> Unit,
)

/** Shared with AppShell: reserve the real text height at large font scales. */
@Composable
internal fun bottomRowHeight() = with(LocalDensity.current) {
    maxOf(56.dp, 32.dp + VadeDesign.typography.micro.lineHeight.toDp())
}

/**
 * 玻璃底栏：4 个 tab + 滑动选中指示器。
 *
 * 指示器是一个胶囊，用 `Move` 曲线（`0.77, 0, 0.175, 1`）在 tab 之间滑动，200ms；
 * 减少动效时直接跳到目标位置（不保留位移）。
 *
 * @param tabs tab 列表。为 4 个设计，但任意非空数量都能排布。
 * @param selectedIndex 当前选中项。
 * @param onSelect 选中回调。
 * @param modifier 外部尺寸/位置。默认不铺满，调用方可 `fillMaxWidth()`。
 * @param shape 外框形状，默认 `Capsule()`（玻璃折射可用）。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassBottomBar(
    tabs: List<VadeTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = Capsule(),
    style: NavigationStyle = LocalAppearance.current?.bar ?: NavigationStyle.FloatingBlur,
) {
    val colors = VadeDesign.colors
    val reduced = rememberReducedMotion()
    val safeIndex = selectedIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))

    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        shape = if (style == NavigationStyle.Fixed) RectangleShape else shape,
        frosted = style == NavigationStyle.FloatingBlur,
        tint = colors.surface.copy(alpha = if (style == NavigationStyle.FloatingBlur) .90f else 1f),
        contentPadding = PaddingValues(6.dp),
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(bottomRowHeight()),
        ) {
            if (tabs.isEmpty()) return@BoxWithConstraints
            val tabWidth = maxWidth / tabs.size
            val fraction by animateFloatAsState(
                targetValue = safeIndex.toFloat(),
                animationSpec = tween(
                    durationMillis = if (reduced) 0 else VadeDesign.motion.standardMs,
                    easing = VadeDesign.motion.move,
                ),
                label = "tabIndicator",
            )

            // 选中指示器：宽 = 一个 tab，水平偏移 = 当前 tab 起点。
            if (selectedIndex in tabs.indices) Box(
                Modifier
                    .width(tabWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .offset { IntOffset((tabWidth * fraction).toPx().roundToInt(), 0) }
                    .clip(Capsule())
                    .background(colors.primary.copy(alpha = 0.14f)),
            )

            Row(Modifier.fillMaxSize().selectableGroup()) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == selectedIndex
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .selectable(selected, role = Role.Tab) { onSelect(index) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CompositionLocalProvider(
                            LocalContentColor provides if (selected) colors.primary else colors.textSecondary,
                        ) {
                            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                                tab.icon()
                            }
                            Spacer(Modifier.size(VadeDesign.spacing.space4))
                            Text(
                                text = tab.title,
                                color = if (selected) colors.primary else colors.textSecondary,
                                style = VadeDesign.typography.micro,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
