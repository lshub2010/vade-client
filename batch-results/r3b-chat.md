# 第 3B 棒 · 聊天渲染 + 输入框 + 滚动锚点

- 分支：`tmp/r3b-chat`，基线 `59d3057`
- 提交：`76184bd` feat: 聊天渲染（14 种行形态）+ 输入框 + 滚动锚点（重构第 3B 棒）
- 目录：`composeApp/src/commonMain/kotlin/vade/ui/pages/chat/`（9 个文件，2525 行）
- 旧代码 `vade/ui/chat/` **零改动**；只新建新目录，无删除。

## 一、文件清单

| 文件 | 行数 | 职责 |
|---|---:|---|
| `ChatPage.kt` | 214 | 页面容器：反向滚动消息列、浮层 composer、预览 / 问答层、ticker 与上传跑批 |
| `ChatRows.kt` | 923 | 行形态 1–6、10–13 + 系统行 + 三态行 + 内联编辑 |
| `ChatComposer.kt` | 312 | 输入框：多行自适应、发送/停止、附件、高级参数、草稿、键盘、禁用态 |
| `AskUserCard.kt` | 353 | 行形态 12：ask-user 问答卡（单选/多选/自由文本/确认） |
| `AttachmentCards.kt` | 342 | 行形态 7/8/9：图片缩略图、文件卡、上传进度、图片查看层 |
| `ScrollAnchor.kt` | 206 | 跟随滚动三条观测 + 尾部让位 + 行形态 14「新内容」胶囊 |
| `ChatText.kt` | 114 | `DsText` / `ChatPill` / `ChatIconAction` 基础件（VadeIcons） |
| `ChatInterop.kt` | 31 | 复用 `ChatState` 的两个窄适配（审批 Decision / 上传状态） |
| `MarkdownBlock.kt` | 30 | 包装旧 `MarkdownText`，不重写解析 |

## 二、行形态对照表（旧代码 → 新代码）

| # | 形态 | 旧实现（`ui/chat/`） | 新实现（本棒） |
|---|---|---|---|
| 1 | 用户消息（右对齐气泡） | `ChatThread.MessageRow`（`skin.MessageBubble`） | `ChatRows.UserMessageRow` (:132) |
| 2 | 助手消息（左对齐 Markdown） | 同上，`body = { MarkdownText }` | `ChatRows.AssistantMessageRow` (:196) |
| 3 | 流式增量（逐字 + 光标） | `rememberCoalescedStreamText` + 「正在生成 N 字」 | `ChatRows.StreamingMessageRow` (:236)，16ms 合帧 + 透明脉冲光标 |
| 4 | 工具调用卡（折叠/展开 + 参数摘要） | `ToolRow`（`skin.ToolCallCard`） | `ChatRows.ToolCallRow` (:488)，失败自动展开、chevron 旋转 |
| 5 | 工具结果卡（按 call_id 就地更新） | `ToolCallCard.result` 槽（`state` 按 call_id upsert） | `ChatRows.ToolResultSection` (:577)，同一 `ChatItem.Tool` 行内就地重画 |
| 6 | 审批卡（待批 → 已批/拒/超时） | `approvalCard`（`ApprovalCardRow`） | `ChatRows.ApprovalCardRow` (:660)，颜色 200ms 过渡、位置不动 |
| 7 | 附件图片（缩略图 + 查看） | `AttachmentRow` + `MockImage` + `ImagePreviewSheet` | `AttachmentCards.ImageAttachmentCard` (:54) + `ChatImagePreview` (:261) |
| 8 | 附件文件（图标 + 名 + 大小） | `AttachmentRow` + `AttachmentChip.detail` | `AttachmentCards.FileAttachmentCard` (:103) |
| 9 | 上传进度 | `StagedAttachments` 芯片（progress） | `AttachmentCards.UploadProgressRow` (:152)，进度条 + 取消/重试；接入 composer |
| 10 | 错误气泡（失败 + 重试） | `MessageState.Failed` 气泡 + `VadeIcons.Refresh` | `ChatRows.ErrorMessageRow` (:287) + `canRegenerate` 重试 |
| 11 | 排队回合（排队中 + 取消） | 气泡上 `StatusPill` + 队列条 | `ChatRows.QueuedBadgeRow` (:369)（气泡徽标）/ `QueuedTurnRow` (:390)（composer 队列条） |
| 12 | 问答卡（AskUser 选项） | `ChatInputDialog.kt`（模态卡 + 倒计时 + 键盘） | `AskUserCard.AskUserCardHost` (:77) / `AskUserCard` (:83) |
| 13 | 思考中（脉冲） | 旧页面只有「正在生成」状态行，**没有独立思考脉冲** | `ChatRows.ThinkingRow` (:262)：`Running && 正文为空` 时三点透明度脉冲（旧代码无对应组件，此形态由回合状态派生） |
| 14 | 新内容胶囊 | `NewContentCapsule` + `NewContentCapsuleHost` | `ScrollAnchor.ChatNewContentCapsule` (:141) |
| + | 内联编辑重发（旧有、不在 14 条） | `InlineEditCard` | `ChatRows.EditMessageRow` (:798)（保留，不丢行为） |
| + | 三态行（加载/空/失败可重试） | `ThreadPhaseRow` / `PhaseRow` | `ChatRows.ChatPhaseRow` (:429) |

说明：老代码的「工具结果」不是独立行，而是同一张工具卡里的 slot（状态按 `call_id` upsert）。新实现保持这一事实，`ToolResultSection` 就是该 slot 的独立 Composable。

## 三、输入框功能清单（`ChatComposer`）

| 旧行为 | 新实现 |
|---|---|
| 多行自适应高度 | `BasicTextField(maxLines = 6)` + `heightIn(min 24 / max 132)`，面板整体最小 48dp |
| 发送 / 停止（状态切换） | 同一 48dp 圆钮：`state.isStreaming` → ■ + danger 底；`canSend` → ↑ + primary；其余灰 |
| 附件按钮 | `VadeIcons.Attach` → `state.stageUpload(ChatFixtures.nextPending(...))`（沿用可注入上传通道，仍无文件选择器） |
| 高级参数入口 | `VadeIcons.PageSettings` 展开面板；宿主可注入 `advancedContent`（等价旧 `InputBar(secondRow)`），未注入时显示 `sendHint` + 单轮上限提示 |
| 草稿持久化 | `state.updateDraft` → `DraftStore`（按 sessionId、500ms 防抖），构造时 `load` |
| Enter 发送 / Shift+Enter 换行 | `handleComposerKey`（纯函数，:297）；另兼容 ⌘/Ctrl+Enter；流式中 Enter 不误发 |
| 禁用态（未连接） | `enabled=false`：输入域 / 附件 / 高级 / 发送全部置灰，占位文案「未连接，暂时不能发送」 |
| 队列条（旧 composer 上的取消） | 每条 `QueuedTurnRow`，逐条 `cancelQueued(clientMsgId)` |
| 已暂存附件（旧 attachments 槽） | `UploadProgressRow` ×2 + 「还有 N 个附件」提示 |

## 四、滚动锚点（`ScrollAnchor.kt`）

- 复用旧 `FollowScrollGate` / `FollowScrollDirective` / `composerListSpacer` / `FollowThreshold` / `ChatViewport`（`rememberChatViewport`），**未重写决策层**。
- 三条 `snapshotFlow` 与旧 `ChatThread` 一一对应且不合并：消息列高度、composer 高度（位置补偿）；items 数 + 末条正文长度（唯一允许举胶囊的内容键）；贴底布尔边沿（收胶囊）。
- `dispatchRawDelta` 落地位移（不抢滚动互斥量）；贴底补偿不在拖拽中钉底。
- 胶囊：fade + 0.92→1（200ms ease-out），reduced-motion 只留透明度且 `scrollTo(0)`；文字「新内容」+ `VadeIcons.ChevronDown`，无字符字形。

## 五、约束自查

- **图标**：页面内 30 处图形全部 `VadeIcons.*` + `VadeIcon`；字符串里不含 ✓ ✕ ⏷ ■ ↑ 等字符图标（仅注释提到）。按钮均 ≥ 32/40/44dp 热区。
- **import 禁令**：`grep -rn "material3\|vade.ui.skin\|Tabler\." pages/chat` 只命中注释与 `ChatInterop` 的全限定枚举 `vade.ui.skin.Decision`（`ChatState.decideApproval` 的冻结形参，无 import 语句）。另有 `attachment.state.name` 字符串比较避开 `AttachmentState` 类型。
- **动效**：120/200/300ms，`VadeMotion.Enter` ease-out；无 scale(0)（胶囊 0.92、按压 0.97、对话框组件的 0.95 与第 1 棒一致）；`rememberReducedMotion()` 下位移/缩放归零、脉冲静止。
- **未改** `build.gradle.kts`、`ui/chat/*`、其它 worktree；未 push、未切分支。

## 六、验证到了什么程度（诚实边界）

**已验证**
1. `:composeApp:compileKotlinDesktop --no-daemon --offline` **BUILD SUCCESSFUL**（连续两次，第二次为最终代码）。desktop 目标编译的是 `commonMain`（三端共享源码）+ desktop actuals，因此本棒新增代码的类型/引用/Compose API 均已过编译器。
2. 无违规 import、无字符图标：按上面的 grep / 脚本逐文件检查。
3. 未改旧 `ui/chat/`（`git status` 只有新增目录）。

**未验证 / 做不了**
1. **Android / wasmJs 目标未编译**（本机内存/时长限制）。commonMain 全量通过降低了风险，但三端 actual（`rememberReducedMotion` 等）未在 android/wasm 上跑过 compile。
2. **没有运行时 / 截图验证**：没有启动应用、没有真实组合测量；布局（尤其手机 360dp 下两枚上传芯片 + 附件缩略图）只按代码推演。
3. **图片仍是占位**：复用旧 `MockImage`（渐变假截图），无解码、无 blob 拉取 —— 与旧代码同一诚实边界。
4. **上传进度**：假源 ticker + 可注入 uploader 通道都接上了，但本轮没有真实 `POST /ui/blob`、没有文件选择器（继承旧限制）。
5. **ask-user / 图片预览的返回键**：页面级只做了 `Esc`（预览在页根、问答卡在卡内）；**没有**接 `vade.ui.shell.BackLayer` / 返回栈，宿主接入时需补一层（旧代码用 `BackLayer`，新页面未 import shell）。
6. **ChatPage 尚未接进 `SessionDetailPage` / AppShell**：本棒交付的是页面与组件，接线留给下一棒（3A 的详情骨架仍是占位）。
7. **高级参数**：旧代码没有独立参数面板（高级参数 = 页面注入的第二行模型 chip）；新 composer 保留为 `advancedContent` 插槽 + 内置提示，不是完整参数表单。
8. 旧 `ChatState.cardState()` 未用（返回皮肤枚举）；工具卡展开态改为行内 `remember(call.id)`，**不与旧 `opened` 集合共享**（跨组合位置无差别，因为消息列非 Lazy）。
