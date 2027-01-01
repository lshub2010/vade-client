package vade.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import vade.ui.ds.tokens.VadeDesign

/*
 * 会话视图的**视图状态**与时长无关的那一小块：滚动位置、跟随基线、composer 让位。
 *
 * 从 `chat/ChatThread.kt` 抽出来的：那个文件是旧皮肤时间线的渲染器（已删除），但
 * `pages/chat` 仍然复用这里的三个东西 —— [ChatViewport]（一份会话一份滚动状态）、
 * [rememberChatViewport]（按会话 id + 近底阈值重建）、[composerListSpacer]（列表底部让位
 * 公式，`ComposerInsetsTest` 钉住）、以及 [MockImage]（附件预览的确定性占位图）。
 * 它们只依赖 Compose 基础 API 与设计系统令牌，与任何皮肤实现无关。
 */
/**
 * v2 §1 content-side formula, extracted so `ComposerInsetsTest` can pin it: the
 * list pads by the composer's MEASURED height (its own padding included) + 24 dp,
 * so the newest message scrolls clear of the composer — and, since g-inset2, of
 * the navigation-bar zone the composer now clears.
 */
internal fun composerListSpacer(composerHeight: Dp): Dp = composerHeight + 24.dp

/**
 * P2-2 · 一个会话的滚动视图状态 —— **位置 + 跟随基线**（两路实测高度在 [ChatViewport]；
 * items 数 / 末条正文长度在 [follower] 的私有账本里）。
 *
 * 为什么必须「一份会话一份」：`rememberScrollState()` 和 `remember { FollowScrollGate() }`
 * 只认组合位置、不认数据。`ChatThread` 切会话时留在**同一个组合槽位**，于是新会话继承了
 * 上一个会话的 `scroll.value`（打开在历史中段）、继承 `unseenBelow`（凭空举着「新内容」
 * 胶囊），跟随基线里还躺着上一个会话的 items / 高度（切过去的第一帧会被当成「内容增长」
 * 补偿一次，或者把「上滚」的旧位置继续当作阅读位置）。
 *
 * 身份 = 会话 id + 近底阈值（阈值随 density 变）。两者任一变了就整份重建
 * （[rememberChatViewport]），同一会话的重组拿回同一实例、位置原地保留 —— 修
 * 「切会话不重置」不能顺手把「每次重组都重置」引进来，那是另一个更糟的缺陷。
 */
internal class ChatViewport(
    /** 这一份视图状态属于哪个会话。 */
    val sessionId: String,
    /** 近底阈值（px）—— 与 density 绑定，所以它也是实例身份的一部分。 */
    val nearBottomPx: Int,
    /**
     * `reverseScrolling` 下的滚动位置：0 = 贴底（最新一行），单位 px。
     *
     * 由 [rememberChatViewport] 用 `rememberSaveable(sessionId, saver = ScrollState.Saver)`
     * 建出来（切会话重置为 0，同会话旋转不丢）；纯测试可直接用默认值。
     */
    val scroll: ScrollState = ScrollState(0),
) {
    /** 跟随决策状态机。基线（items / 末条长度）私有在它里面，随实例一起清零。 */
    val follower: FollowScrollGate = FollowScrollGate(nearBottomPx)

    /**
     * 消息列（时间线本体）实测高度；0 = 这个会话还没量过第一帧。
     *
     * H8 · `mutableIntStateOf` 而不是 `mutableStateOf(0)`：IME 动画期间 composer 高度
     * **每帧写一次**、三处每帧各读一次（[ComposerTailSpacer] / `NewContentCapsuleHost` /
     * `ComposerBottomBlurBand`），装箱的读写是无意义的开销。
     */
    var messagesHeightPx by mutableIntStateOf(0)

    /** composer 浮层实测高度（只影响列表底部内边距）；0 = 还没量过。同上，H8。 */
    var composerHeightPx by mutableIntStateOf(0)
}

/**
 * P2-2 / f18 复审 P1-2 · `ChatThread` 取视图状态的唯一入口。
 *
 * key 是**会话 id + 近底阈值 + `ChatState` 实例**：
 *  - 切会话 → 整份重建（滚动回 0、基线清空、胶囊不举），同一会话重组时复用同一实例
 *    （阅读位置不被打断）；
 *  - `ChatState` 换代（同一 `sessionId` 下 `adapters` 翻转导致重建）→ 也必须重建：旧基线
 *    属于旧列表，`snapshotFlow` 重启后的第一次发射会拿新列表比旧基线，把整段历史误判成
 *    「内容增长」，在上滚时举起一枚假的「新内容」胶囊。`ChatState` 是普通 class（没有覆写
 *    equals），这个 key 按实例身份比较 —— 普通重组不会误重启。
 *
 * `ChatSessionScrollResetTest` 在真实组合里驱动这个函数，而不是另抄一份判据。
 *
 * 滚动位置仍走 `rememberSaveable` 的 [ScrollState.Saver]（与 `rememberScrollState()`
 * 同一个 saver，旋转 / 进程重建不丢位置），只是把 `sessionId` 加进 inputs：**同一个
 * saver，换了会话就按初始值 0 重建** —— 这正是 P2-2 的修复点，恢复语义没有丢。
 * `state` **不**进 saveable 的 inputs：换代时基线归零，但读者的像素位置保留（不因为
 * 适配器翻转被弹走）。
 *
 * `state = null` 只留给「没有 ChatState 的纯视图状态用例」——那些调用点本来就不存在换代。
 */
@Composable
internal fun rememberChatViewport(
    sessionId: String,
    nearBottomPx: Int,
    state: ChatState? = null,
): ChatViewport {
    val scroll = rememberSaveable(sessionId, saver = ScrollState.Saver) { ScrollState(0) }
    val viewport = remember(sessionId, nearBottomPx, state) { ChatViewport(sessionId, nearBottomPx, scroll) }
    if (state != null) ObserveRunReading(viewport, state)
    return viewport
}

/**
 * A deterministic stand-in for a compressed screenshot: gradient + fake log lines, drawn from
 * the image's own dimensions so the aspect ratio on screen is the real one.
 *
 * **It is a placeholder, not a decoded image.** U1-b reads no file bytes (no picker, no
 * compression, no `POST /ui/blob`); claiming otherwise would be the "假上传显示假成功" the task
 * book forbids. The dimensions and byte count shown next to it come from the `image` part.
 */
@Composable
fun MockImage(modifier: Modifier = Modifier) {
    val colors = VadeDesign.colors
    Canvas(modifier) {
        drawMockScreenshot(colors.primary, colors.surfaceElevated, colors.textSecondary)
    }
}

private fun DrawScope.drawMockScreenshot(accent: Color, paper: Color, ink: Color) {
    val w = size.width
    val h = size.height
    drawRect(
        brush = Brush.linearGradient(
            listOf(paper, accent.copy(alpha = 0.22f)),
            start = Offset(0f, 0f),
            end = Offset(w, h),
        ),
    )
    // Title bar + a few text lines: enough to read as "a screenshot", no more.
    drawRect(accent.copy(alpha = 0.55f), size = Size(w, h * 0.12f))
    val line = h * 0.045f
    var y = h * 0.22f
    val widths = listOf(0.72f, 0.55f, 0.84f, 0.40f, 0.66f, 0.30f)
    var i = 0
    while (y < h * 0.92f) {
        val frac = widths[i % widths.size]
        drawRect(
            color = ink.copy(alpha = if (i % 3 == 0) 0.42f else 0.20f),
            topLeft = Offset(w * 0.08f, y),
            size = Size(w * frac * 0.86f, line * 0.55f),
        )
        y += line * 1.6f
        i++
    }
}
