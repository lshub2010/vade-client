# 第 9 棒 · 聊天接真连接（RealChatTurnGateway）

分支 `tmp/r9-chat-real`（基线 `620b9de`），提交 `1ae731c`。**未 push、未切分支。**

## 结论

真源路径下聊天不再是假的：`VadeApp.rememberSessionChat` 把 `ChatState(turns = RealChatTurnGateway(realSources.session))` 交给聊天页 —— 读走一次 `ui/attach` 的快照（消息 + `pending_inputs`），实时事件走 `VadeClient.events` 的**原始**协议流，写动作全部落在同一个 `RealSessionSource` 当前 client 的类型化 RPC 上。

`ChatState` / `ChatTurnGateway` / `ChatTranscriptSource` 三个文件**一字未改**（构造签名与接口都没动，接缝按第 3B/第 5 棒留的样子用）。真源下 `script` / `preset` 都用默认值，不播种任何夹具。

## 交付文件

| 文件 | 改动 |
|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/pages/real/RealChatTurnGateway.kt`（新增） | `ChatTurnGateway` 的真实现：8 个写动作 + `transcript()`。只持有 `RealSessionSource`；`synthetic` 不覆写（= 接口默认 `false`）。 |
| `composeApp/src/commonMain/kotlin/vade/ui/pages/real/RealChatTranscriptSource.kt`（新增） | `ChatTranscriptSource` 的真读通道：`snapshot` = `RealSessionSource.chatSnapshot`（一次 `ui/attach`）；`events()` = 当前 client 的原始事件流。 |
| `composeApp/src/commonMain/kotlin/vade/ui/app/VadeApp.kt` | `rememberSessionChat(session, realSources)`：真源分支注入真 gateway（**含真源下的新会话**），假源分支逐字节不变。 |
| `composeApp/src/desktopTest/kotlin/vade/ui/pages/real/RealChatTurnGatewayTest.kt`（新增） | 13 条帧级测试（见「验证」）。 |

## 方法 → 线上方法（逐条）

写动作不重写字段映射：每个动作把**当前** client 交给 `vade.ui.data.TurnGatewayReal`（仓库里唯一的真实现），审批通道再接回 `RealSessionSource.decideApproval` —— 线上形状只有一份，本层不会漂出第二套。

| `RealChatTurnGateway` | 线上 RPC | 关键参数 / 回执 |
|---|---|---|
| `submit` | `ui/submit` | `content` 按显示顺序（text/image/file）；`client_msg_id` **原样**（ChatState 的幂等键 + 本地气泡关联）；回执 `turn_id` / `queue_pos` |
| `editResubmit` | `message/edit_resubmit` | `message_id` 是**原始**用户消息 id（逐字，不重写）；回执 `message_id`（core 铸的新 id）→ `newMessageId`，`supersedes_turn_id` / `root_turn_id` / `version` / `queue_pos` |
| `regenerate` | `turn/regenerate` | `turn_id`（assistant 回合）+ `client_msg_id`；回执 `turn_id` / `root_turn_id` / `version` / `supersedes_turn_id` / `queue_pos` |
| `interrupt`（= 停止） | `ui/interrupt` | `session_id` + `turn_id`（来自 `ui/submit` 回包或 `turn.started`） |
| `cancelQueued` | `ui/queue.cancel` | `turn_id` 必须来自创建该排队条目的回包 |
| `decideApproval` | `approval/decide` | `request_id`（来自 `turn.approval_required`，**不是**本地工具卡 callId）/ `decision` / `scope`；经 `RealSessionSource.decideApproval`（全仓唯一出网点） |
| `answerInput` | `turn/input` | `input_id`（来自 `turn.input_required`，幂等键）+ `value`（string / string[] / bool 三态） |
| `cancelInput` | `turn/input.cancel` | `input_id` + `reason`（默认 `user_cancel`） |
| `transcript().snapshot` | `ui/attach` | `session_id`，**省略 `last_seq`**；`force_snapshot=true` / `resume=false` 是客户侧指令（不上线，作用是不让同会话 re-attach 补水位）；一次回包同时拿 `messages` 与 `snapshot.pending_inputs` |
| `transcript().events` | `VadeClient.events` | 原始协议流（`turn.*` / `message.edited` / `turn.tool_call` …）；**不是** `observeEvents()` 那条六事件有损投影 |

`ChatState` 的写入路径因此全部生效：`submit` / `confirmEdit` / `regenerate` / `stop` / `cancelQueued` / `decideApproval` / `answerInput` / `cancelInput` 现在都是真出网，`isRealSource = true`。

## 连接复用怎么保证

1. **gateway 只持有源**：`RealChatTurnGateway(session: RealSessionSource)`（= `RealSources.session`），自己不 `new VadeClient`、不建 transport、不持有 factory。
2. **不缓存 client**：每个写动作现取 `session.client`（`internal`，与 `RealCoreLink` 同一取法）；源换 client（断开后重连）后不会对着死 client 发帧。
3. **读侧沿用同一条等待纪律**：`RealChatTranscriptSource.snapshot` 先 `RealCoreLink.client()` → `session.connect()`。`connect()` 是互斥 + `_client == null` 才建 client 的幂等实现，重复调用不会开第二条 WebSocket。
4. **写侧不自己 connect**：`session.client == null` 时直接 `VadeException(UNAVAILABLE, "…no live client…")`，绝不在这里拉起第二条连接（也不会在 15 s 退避里干等）。连接由聊天页的 `loadHistory`（`ui/attach`）建立。

测试钉子：

- `everyCallRunsOnTheSingleConnectionTheSourceOpened`：一次快照 + submit + interrupt 之后 `factory.connectAttempts.size == 1`、`transports.size == 1`；
- `writesFailLoudlyInsteadOfOpeningASecondConnection`：从未 `connect()` 的源上 `submit` 抛 `UNAVAILABLE`，且 `connectAttempts` **为空**。

## 没接的东西（及原因）

- **附件上传（`ChatState(uploader = …)`）**：走 `/ui/blob*` 的分块字节通道 —— 另一条 HTTP 通道 + 令牌（RFC-0004 §4.1 / §4.5），且今天的 core 未注册 `ui/blob.token`。本棒不接，`ChatState` 继续用默认的 `InMemoryAttachmentUploader`：附件 chip 与进度仍按既有假实现显示，但**消息实际只带文本 part**（不会假装上传成功）。
- **`ChatPage(connected = …)`**：形参存在（false = composer 整体禁用），但 `DetailPane → SessionDetailPage` 没有把 `RealSessionSource.connectionState` 接进去，所以断线时 composer 仍可输入；发送会以 `UNAVAILABLE` 失败在气泡上（ChatState 既有失败口径：可读徽标 + 正文退回输入框）。这是 UI 状态接线，不属于本棒的数据路径。
- **显式 detach**：切会话时由 `VadeClient.attach` 的 commit 逻辑自动给上一个会话发 `ui/detach`（协议层既有行为）；聊天页离开组合只 `dispose()` 本地状态，不断开连接（连接归 `RealSources` 的销毁）。

## 验证（真跑，本机）

```bash
export VADE_PYTHON=/root/HermesWorkspace/Vade/.venv/bin/python
export VADE_CORE_PKG_DIR=/root/HermesWorkspace/Vade/core
export VADE_PROTOCOL_PY_DIR=/root/HermesWorkspace/Vade/protocol/core/python
/opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinDesktop --no-daemon
/opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinWasmJs --no-daemon
xvfb-run -a /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:desktopTest --rerun-tasks --no-daemon
```

| 检查 | 结果 |
|---|---|
| `:composeApp:compileKotlinDesktop` | BUILD SUCCESSFUL |
| `:composeApp:compileKotlinWasmJs` | BUILD SUCCESSFUL |
| `:composeApp:compileDebugKotlinAndroid`（`ANDROID_HOME=/opt/android-sdk`） | BUILD SUCCESSFUL（三端可编译） |
| `:composeApp:desktopTest --rerun-tasks` | **1357 tests / 0 failed**（基线 1344 + 新增 13；1 skipped 为基线已有） |
| 新增 `RealChatTurnGatewayTest` | **13 / 13 绿**（0 failures / 0 errors，2.2 s） |

新增的 13 条（全部走协议层 `FakeTransportFactory`，不开真 socket）：

1. `submitCarriesTheCallersIdempotencyKeyAndPartOrder` — `ui/submit`、`client_msg_id` 原样、parts 顺序、`queue_pos` 回执；
2. `editResubmitTravelsTheOriginalMessageIdVerbatim` — 原始 message id 逐字、`newMessageId` 取回包的新 id；
3. `regenerateMapsToTurnRegenerate` — `turn/regenerate` + 五个回执字段；
4. `interruptMapsToUiInterrupt`；5. `cancelQueuedMapsToUiQueueCancel`；
6. `decideApprovalGoesThroughTheSingleApprovalDecideChannel` — `approval/decide` 三参数；
7. `answerInputMapsToTurnInput`；8. `cancelInputMapsToTurnInputCancel`；
9. `transcriptSnapshotIsOneUiAttachThatCarriesMessagesAndPendingInputs` — 一次 `ui/attach`、省略 `last_seq`、消息与 `pending_inputs` 同回包；
10. `transcriptEventsCarryFramesTheLossyProjectionDrops` — 收到 `turn.tool_call`（`observeEvents` 会丢掉的那一类），信封 `session_id` 在；
11. `everyCallRunsOnTheSingleConnectionTheSourceOpened` — 连接复用；
12. `writesFailLoudlyInsteadOfOpeningASecondConnection` — 无 client 时响亮失败且不开连接；
13. `chatStateLoadsTheCoreThreadThroughTheRealGateway` — 端到端：`ChatState` + 真 gateway 的 `loadHistory` 渲染 core 的那一条，不出现 fixtures。

## 哪些没验证

- **没有起真 core**：所有断言都在协议层的 `FakeTransport` 上做帧级验证。真 core 上「`ui/attach(force_snapshot)` 确实回 snapshot」「`approval/decide` / `turn/input` / `ui/queue.cancel` 的真实回包字节」按契约夹具验的，没在本机 core 上跑过。
- **重连换 client 的分支**：`transcript().events()` 盯 `state` 换 client 重新订阅的那条路径需要「先 `disconnect()` 再 `connect()`」才会触发；生产里 `disconnect()` 只发生在 App 销毁，所以没有测试驱动它，只做了代码审查。
- **首帧竞态**：`ChatPage` 先 `launch { collectLiveEvents() }` 再 `loadHistory()`，正常顺序下订阅先于 attach；若连接恰由这次 attach 才建立，极早期 replay 帧可能落在订阅之前 —— 那些内容包含在同一次 attach 的 snapshot 里（快照重建），但这条边界没做窗口级测试。
- **UI 观感**：真源下聊天页的加载/失败/空态实际渲染、composer 断线禁用（`connected` 未接线）、工具卡/审批卡/问答卡的窗口级交互都没跑。

## 三端编译

`ANDROID_HOME=/opt/android-sdk gradle :composeApp:compileDebugKotlinAndroid` 真跑通过（BUILD SUCCESSFUL，6m28s）：新增文件全部在 `commonMain`，没有 `android.*` / `java.*` 依赖（`CommonMainPlatformGuardTest` 仍是绿），与桌面 / Wasm 同源。
