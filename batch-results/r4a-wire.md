# 第 4A 棒 · 把新页面接进 VadeApp（会话 / 详情 / 聊天）+ 数据源接线 + 修接缝

分支 `tmp/r4a-wire`，基线 `3a09eb9`，本棒 commit `dd3f67d`。

## 1. 接线前后

### 接线前（第 2/3A/3B 棒并存）

```
VadeApp
 └ ListPane      → 一个标题 + 10 张 GlassCard 占位（"占位会话 N"）
 └ DetailPane    → 6 张占位"消息"卡 + 输入框占位
 └ EmptyDetailPane（双栏无选中）
```

`ui/pages/sessions/`、`ui/pages/chat/` 写好了，但**没有任何一行被组合根引用**；第 3B 棒报告里
的两处接缝（ChatPage 未进详情页、预览/问答层未进返回栈）原样留着。

### 接线后

```
VadeApp(sessionsSource = …)
 数据缝：sessionsSource ?: remember { FakeSessionsSource() }
 状态派生：selectedSession = sessionsState.groups[*].sessions 里查 selectedItemId
          detailChat     = rememberSessionChat(selectedSession)
 会话 tab  → SessionsPage(source, selectedId, twoPane, showHeader=false, contentPadding=insets,
                           onOpen = { state.openDetail(it.id) })
 详情区    → SessionDetailPage(state = NoSelection | Ready(session), chat = detailChat,
                               showHeader=false, contentPadding=insets)
              └ Ready 且 chat != null → ChatPage(state = chat)  ← 消息流 + 输入框整体转交
 其它 tab  → PlaceholderPage(title, description=各 tab 一句实情, icon=tab.icon)
 顶栏      → 壳的 TopBarHost 统一提供：标题（跟随会话）/ 返回 / 搜索 / 新建 / 面板开关
```

## 2. 数据流图

```
FakeSessionsSource.sessions : StateFlow<SessionsState>
        │  collectAsState()
        ▼
   sessionsState ──(selectedItemId)──► selectedSession : SessionItem?
        │                                      │
        │                                      ├─ isDraft  → emptyConversation(id)   ┐
        │                                      └─ else     → ChatState(id)  (夹具对话) │ remember(id,draft)
        ▼                                      ▼                                    │
   SessionsPage(source)                 detailChat : ChatState? ◄────────────────────┘
        │ onOpen(it.id)                        │  DisposableEffect → dispose()（草稿落盘）
        ▼                                      ▼
   AppNavState.openDetail(id)          SessionDetailPage(chat=…) → ChatPage(state)
        │                                      │
        └── BackPage(enabled=detailOpen) ──────┘  Esc / 系统返回 → AppBackStack.pages
                                                  ChatPage 内部再压两层：预览 / 问答
```

新建流程（壳顶栏「新建」）：`source.newSession()` → `newestDraft(source.sessions.value)`
（`isDraft` + `updatedAt` 最大）→ `state.openDetail(draft.id)` → 详情页拿到
`emptyConversation` → ChatPage 画自己的空态（「还没有消息 / 在下面输入第一条消息」）。
源处于 `Unpaired` 时新建是 no-op（壳上按钮同时置灰），找不到草稿就停在原样。

## 3. 改了什么

| 文件 | 改动 |
|---|---|
| `ui/app/VadeApp.kt` | 重写组合根内容层：数据缝、选中会话派生、ChatState 生命周期、统一顶栏动作、新建流程、`AppContent/ListPane/DetailPane` 接真页面；删除旧的占位 `ListPane/DetailPane/EmptyDetailPane` 实现 |
| `ui/pages/PlaceholderPage.kt` | **新文件**：统一的占位页（大标题 + 说明 + "还没有内容"玻璃卡，图标走 `VadeIcon`） |
| `ui/pages/sessions/SessionsPage.kt` | 加 `showHeader: Boolean = true`（`false` 时由壳顶栏统一）；`SearchEntrySheet` 由 `private` 改 `internal`（壳顶栏打开它） |
| `ui/pages/sessions/SessionDetailPage.kt` | 加 `chat: ChatState?` 与 `showHeader`；Ready 且有 chat 时内容区 + 输入框整体交给 `ChatPage`，占位 composer 只在 `chat == null` 时出现 |
| `ui/pages/chat/ChatPage.kt` | 接缝修复：新增 `PreviewBackLayer` / `AskUserBackLayer`，经 `vade.ui.app.BackLayer` 登记到组合根的 `AppBackStack`（预览关预览、问答取消在屏那张卡，均不退出会话） |
| `ui/pages/chat/ChatInterop.kt` | 新增 `emptyConversation(sessionId)`：用**空历史读通道**（`ChatTranscriptSource.of(history={emptyList()}, events=emptyFlow())`）构造 ChatState —— 真源模式不播种夹具，新会话是真的一条消息都没有；仍然只在窄缝文件里以全限定名碰 `vade.ui.skin` |

既有文件一个未删（旧 `destinations/` 原样保留）；`build.gradle.kts` 未改。

## 4. 两条设计裁决（写清楚，便于后续棒复核）

1. **顶栏只有一条**。3A/3B 的页面各自带 `GlassTopBar`，壳也有一块 `TopBarHost`；直接叠会在
   内容区出现第二条标题栏（"会话"出现两次）。本棒让壳顶栏做唯一标题栏（标题跟选中会话走），
   页面用 `showHeader = false` 关掉自己的；页面顶栏仍保留给独立展厅 / 截图（默认参数不变）。
   搜索 / 新建两个页面动作用壳顶栏上的等价按钮承接（搜索打开 3A 留下的 `SearchEntrySheet`）。
2. **不在详情区读 `chat.items`**。流式每 45ms 写一次 `items`，在组合根读它的 size 会让整页随
   每条 delta 重组（第 3B 棒整轮都在消这个放大器）。所以本棒顶栏不显示"N 条消息"，
   条数留给页面自己的顶栏（下一棒接页面滚动时再决定读数点）。

## 5. 验证

```
$ /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinDesktop --no-daemon --console=plain
BUILD SUCCESSFUL in 6m 49s
4 actionable tasks: 4 executed
```

第二次（增量）复跑同样 `BUILD SUCCESSFUL in 59s`，本棒改动的文件零警告输出。

检查项：

- `grep -rn "^import vade.ui.skin" ui/pages/chat/` → **空**（exit 1）
- `grep -rn "import androidx.compose.material3" ui/pages ui/app` → 只有 `ChatText.kt` 里一行**注释**，无 import
- 新代码里的图标全部是 `VadeIcons.*` + `VadeIcon`（PlaceholderPage / 壳顶栏搜索·新建 / 返回），
  没有字符或汉字图标
- 动效：沿用 3B/2 棒既有常量（单栏 Crossfade 200ms `VadeMotion.Enter`、`reduced` 时 0ms），
  本棒未新增动画、未引入 scale(0)

## 6. 哪些没有验证（明确清单）

- **只编译了 desktop**。`androidMain` / `wasmJsMain` 未跑（Mac/CI 上的三端编译尚未执行）。
- **没有跑 desktopTest**，也没有真的启动桌面窗口点一遍。因此以下行为是"代码路径正确、未目视"：
  列表 → 详情 → 返回；双栏选中高亮；新建会话打开空态；ChatPage 渲染夹具对话；
  Esc 关预览 / 取消问答卡；搜索占位 sheet。
- **顶栏收起动画不跟随新页面滚动**：SessionsPage 用内部 `LazyColumn`、ChatPage 用内部
  `verticalScroll`，壳读的 `listScroll/detailScroll` 对这两页恒为 0，所以顶栏一直是
  大标题形态。占位 tab 正常。下一棒需要把 `LazyListState` / 滚动回调上抛才能接上。
- **新会话发送未接真 core**：`emptyConversation` 是"真源模式 + 空历史"，发送走内存假网关，
  会出一条用户消息但不会有回合回包/回复（假链路预期行为，第 5 棒换真通道）。
- 双栏下右栏未选中时显示 `SessionDetailPage.NoSelection`（"在左侧选择一个会话"），
  `EmptyDetailPane` 那句"本页只是外壳占位"随之不再出现在新壳里。
- 未做无障碍朗读、深浅色截图验收、大字号档位检查。
