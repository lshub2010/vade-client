package vade.ui.pages.real

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import vade.ui.chat.ChatHistory
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatTranscriptSource
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeEvent

/**
 * 第 9 棒 · 聊天页的**真读通道**：历史走一次 `ui/attach`（`RealSessionSource.chatSnapshot`），
 * 实时事件走**原始协议流** `VadeClient.events`。
 *
 * 为什么事件不能走 `RealSessionSource.observeEvents()`：那是给「六个核心事件」用的有损
 * 投影（`mapEvent` 把 `message.edited` / `turn.tool_call` / `turn.superseded` /
 * `turn.input_*` 等全部丢在门外），而 `ChatState` 的 [vade.ui.chat.LiveTranscript] 恰好
 * 靠这些事件上屏。接一条「编译通过、测试也绿、但永远收不到 delta」的流，正是假接线。
 *
 * ## 快照
 * [snapshot] 先经 [RealCoreLink.client] 确认这条连接可用（与五个页面源同一条等待纪律：
 * 有上限、永久失败立刻抛原码），再让 `chatSnapshot` 发 `ui/attach`（`force_snapshot =
 * true` + `resume = false`）——一次 attach 同时拿回消息与 `snapshot.pending_inputs`
 * （拆成两次读 = 同一连接双 sink = 事件双投递，见 [ChatHistory] 的注释）。
 *
 * ## 事件
 * [events] 是冷流，**不缓存 client**：它盯着源的 `state`，每当源换出一个新的
 * [VadeClient]（断开后重连会换对象；协议客户端 close 后不可复活）就订阅**那一个**
 * client 的 `events`。同一个 client 内的断线重连由它自己的 runner 处理，`events` 实例
 * 不变，所以这里不会重复订阅。
 *
 * 订阅时机：`ChatPage` 先 `launch { collectLiveEvents() }` 再 `loadHistory()`，因此正常
 * 情况下收集器在 `ui/attach` 之前就已挂上。若连接是由这次 attach 才建立的，理论上
 * 极早期的一两帧 replay 可能落在订阅之前 —— 它们已经包含在本次 attach 的 snapshot 里，
 * 由 `loadHistory` 用快照重建（不丢内容）。
 *
 * 流的生命周期 = 收集方（页面的 `LaunchedEffect`）：页面离开即取消，不会留下后台收集器。
 */
internal class RealChatTranscriptSource(
    private val link: RealCoreLink,
    private val textOutbox: Boolean = false,
    private val workspaceId: String? = null,
    private val workspaceOrigin: Boolean = false,
) : ChatTranscriptSource {

    override suspend fun snapshot(sessionId: String): ChatHistory {
        // 先把连接等到可用：连不上时这里抛的是「真原因」（码错 / 过期 / 超时 + 原话），
        // ChatState 落 Failed + 重试；绝不回退 fixtures。
        link.client()
        return link.real.chatSnapshot(sessionId, textOutbox, workspaceId, workspaceOrigin)
    }

    override suspend fun history(sessionId: String): List<ChatMessage> =
        snapshot(sessionId).messages

    override fun events(): Flow<VadeEvent> = channelFlow {
        var current: VadeClient? = null
        var pump: Job? = null
        link.real.state.collect { _ ->
            val client = link.real.client ?: return@collect
            if (client === current) return@collect
            // 换 client（= 源被断开后又重连）才重订阅；旧泵先停，避免两代 client 同时投递。
            pump?.cancel()
            current = client
            pump = launch { client.events.collect { send(it) } }
        }
    }
}
