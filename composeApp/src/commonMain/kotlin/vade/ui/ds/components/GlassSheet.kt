package vade.ui.ds.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import vade.ui.app.LocalWorkspaceMode
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import kotlin.math.roundToInt

/** 关闭抽屉的速度阈值，单位 dp/ms。0.11 dp/ms = 110 dp/s。 */
private const val DismissVelocityDpPerMs = 0.11f

/**
 * 玻璃底部抽屉：拖拽关闭 + 速度判定 + 上滑进场。
 *
 * 关闭条件（任一）：
 *  - 向下拖过自身高度的 35%；
 *  - 松手时速度 > **0.11 dp/ms**（任务书给的阈值）。
 *
 * 进场 400ms `Drawer` 曲线（`0.32, 0.72, 0, 1`），退出 400ms `Enter` 曲线
 * （ease-out，永不用 ease-in）。减少动效时只保留透明度、去掉位移。
 *
 * 本组件是一个**页面级覆盖层**：放在页面根 `Box` 的最上层（`Modifier.fillMaxSize`），
 * 不要塞进滚动容器里。
 *
 * @param visible 是否可见。
 * @param onDismissRequest 请求关闭（点遮罩、拖拽过关都会调它）。
 * @param modifier 外部尺寸/位置。
 * @param title 可选标题。
 * @param content 抽屉内容（纵向排列）。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        BoxWithConstraints(modifier.fillMaxSize()) {
            val body: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight * .78f), content = content)
            }
            if (maxWidth >= 640.dp) {
                top.yukonga.miuix.kmp.overlay.OverlayDialog(
                    show = visible, title = title, maxWidth = 640.dp, onDismissRequest = onDismissRequest,
                    renderInRootScaffold = false, content = body,
                )
            } else {
                top.yukonga.miuix.kmp.overlay.OverlayBottomSheet(
                    show = visible, title = title, onDismissRequest = onDismissRequest,
                    renderInRootScaffold = false, content = body,
                )
            }
        }
        return
    }
    val reduced = rememberReducedMotion()
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduced) 0 else VadeMotion.DrawerMs,
            easing = if (visible) VadeMotion.Drawer else VadeMotion.Enter,
        ),
        label = "sheetProgress",
    )
    if (!visible && progress <= 0.001f) return

    var sheetHeight by remember { mutableFloatStateOf(0f) }
    val dragOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // pointerInput(Unit) 会跨重组保留，回调必须读最新值，不能用捕获的旧 lambda。
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)

    LaunchedEffect(visible) {
        if (!visible) dragOffset.snapTo(0f)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val floating = LocalWorkspaceMode.current != null && maxWidth >= 640.dp
        // 遮罩：点击关闭；透明度跟着 progress 走（减少动效时这是唯一保留的动效）。
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.36f * progress))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )

        Column(
            modifier = Modifier
                .then(if (floating) Modifier.widthIn(max = 620.dp).padding(vertical = 20.dp) else Modifier)
                .fillMaxWidth()
                .align(if (floating) Alignment.Center else Alignment.BottomCenter)
                .offset {
                    IntOffset(
                        x = 0,
                        y = (dragOffset.value + (1f - progress) * (if (floating) 16.dp.toPx() else sheetHeight)).roundToInt(),
                    )
                }
                .onSizeChanged { sheetHeight = it.height.toFloat() }
                .pointerInput(floating) {
                    if (floating) return@pointerInput
                    val tracker = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = { tracker.resetTracking() },
                        onVerticalDrag = { change, dragAmount ->
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (dragAmount > 0f) {
                                scope.launch { dragOffset.snapTo(dragOffset.value + dragAmount) }
                            }
                        },
                        onDragEnd = {
                            val velocityDpPerMs = tracker.calculateVelocity().y / 1000f / density
                            val shouldDismiss = dragOffset.value > sheetHeight * 0.35f ||
                                velocityDpPerMs > DismissVelocityDpPerMs
                            if (shouldDismiss) {
                                currentOnDismiss()
                                scope.launch { dragOffset.snapTo(0f) }
                            } else {
                                scope.launch {
                                    dragOffset.animateTo(
                                        targetValue = 0f,
                                        animationSpec = tween(
                                            durationMillis = if (reduced) 0 else VadeMotion.StandardMs,
                                            easing = VadeMotion.Enter,
                                        ),
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                dragOffset.animateTo(
                                    targetValue = 0f,
                                    animationSpec = tween(
                                        durationMillis = if (reduced) 0 else VadeMotion.StandardMs,
                                        easing = VadeMotion.Enter,
                                    ),
                                )
                            }
                        },
                    )
                },
        ) {
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = if (floating) RoundedCornerShape(VadeDesign.radii.xl) else RoundedCornerShape(
                    topStart = VadeDesign.radii.xl,
                    topEnd = VadeDesign.radii.xl,
                ),
                contentPadding = PaddingValues(horizontal = VadeDesign.spacing.space20, vertical = VadeDesign.spacing.space16),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                ) {
                    // 拖拽把手
                    if (!floating) Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(40.dp)
                            .height(4.dp)
                            .clip(Capsule())
                            .background(VadeDesign.colors.textDisabled.copy(alpha = 0.45f)),
                    )
                    if (title != null) {
                        Spacer(Modifier.height(VadeDesign.spacing.space12))
                        Text(
                            text = title,
                            color = VadeDesign.colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space8))
                    }
                    content()
                }
            }
        }
    }
}
