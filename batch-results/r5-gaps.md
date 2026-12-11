# 第 5 棒 · 补齐 8 个高价值缺口

- 分支：`tmp/r5-gaps`（基线 `da93a12`）· worktree `/root/HermesWorkspace/vade-client-wt/r5-gaps`
- 代码提交：`dff7e10` feat(chat): 补齐 8 个高价值缺口（…）
- 测试提交：本文件所在提交（`R5GapsTest` 与报告）
- 未 push、未切分支、未删任何既有文件、未改 `build.gradle.kts`

---

## 逐条对照

### 1. 长消息折叠（FR-8.45）— 完整

**做了什么**
- 判据 `isLongMessage()`：`length > 4000` 或 `\n 数 + 1 > 24` 即长消息。
- 折叠态 `heightIn(max = 24 行 × 15sp × 1.55)` + `clipToBounds()` + 底部 56dp 渐隐遮罩
  （`Brush.verticalGradient(Transparent → colors.background)`）。
- 底部「展开全文 / 收起」开关（`VadeIcons.ChevronDown` 120ms 旋转），展开后同一条路径收起。
- 展开 / 收起用 `animateContentSize(tween(VadeMotion.StandardMs=200, easing = VadeMotion.Enter))`；
  `rememberReducedMotion()` 为真时 0ms。

**代码位置**：`pages/chat/ChatRows.kt:242`（`AssistantMessageRow`）、`:340`（`isLongMessage`）、
`:357`（`CollapseToggle`）。

**折扣**：折叠按**高度**夹（Markdown 是一列 `BasicText`，没有可设的 `maxLines`），所以
「24 行」是按令牌行高折算的像素高度，不保证恰好切在第 24 行的字形边界上（长段落可能露出
第 25 行的一点点）；渐隐遮罩把这一点视觉上抹掉。未做「流式生成中不折叠」（生成中走
`StreamingMessageRow`，本就不折叠）。

### 2. 工具卡聚合（FR-8.52）— 完整

**做了什么**
- 纯函数 `buildChatRowNodes(items, isApproval)` 把**连续**的非审批工具卡折成 `ToolGroup`；
  1 张不成组（`ToolGroupMinSize = 2`）；审批卡打断成组且永不吞进组（它卡上有按钮、要就地演进）。
- 组头文案 `toolGroupTitle`：全部成功 = 「使用了 N 个工具」（**不带**「失败」二字）；
  有失败 = 「使用了 N 个工具（M 失败）」，整组描边 / 图标 / 文字转 `danger`。
- 点组头（或右侧 chevron）展开成原来的单卡 `ToolCallRow`，顺序与 `call_id` 不变；再点收起。
- 组 key 绑在**第一张卡**上：流式追加新卡时组只是长大，不换身份，已展开的组不会被折回去。

**代码位置**：`pages/chat/ToolGroup.kt`（全部）、`pages/chat/ChatPage.kt:140`（接进时间线）。

**折扣**：`ChatState.items` 一行未动（聚合纯在渲染层），所以 `ChatState` 里任何按 items 下标
做投影的既有逻辑（排队 / 编辑 / upsert）都保持原语义 —— 这是刻意的，不是遗漏。
失败判据 = `isError || state == Failed || result.ok == false` 三者任一。

### 3. 审批卡倒计时（FR-8.53）— 完整（含一处「显示级」决策）

**做了什么**
- **先读了源码**：`ChatState` 里**已经有**截止时刻 —— `approvalExpiresAt`（来自
  `turn.approval_required.expires_at`，unix ms，公告在 `ChatState.kt:1554`）。本棒只加了一个
  只读出口 `approvalDeadlineMs(callId)`（`ChatState.kt:1594`），没有新增时间源。
- 真源卡片按 `expires_at` 倒计时；夹具 / 历史回放卡片没有该字段 → 页面起一个**本地 60s**
  窗口（`remember(call.id)`，只影响显示，不写状态、不发帧）。
- 进度条：3dp 底槽 + 按时长线性收缩（`LinearEasing`，250ms 追上 250ms 的读数；倒计时必须匀速）。
  剩余 ≤ 10s 转 `warning`（200ms 颜色过渡）。读数「剩余 Ns」向上取整，≤10s 同时转 warning 字色。
- 到点：整卡 `alpha 0.55`（灰化）、按钮不再出现、右上角写「已自动拒绝」。
  真源卡片的到点判定本来就由 `approvalOutcome()` 读时投影成 `TimedOut`（fail-closed）。

**代码位置**：`pages/chat/ChatRows.kt:907`（`ApprovalCardRow`）、`:1088`（`ApprovalCountdownBar`）、
`:1062` 起三个常量；`chat/ChatState.kt:1594`。

**折扣**：夹具卡片到点后的「已自动拒绝」是**显示结论**，不往 `state` 写 `Denied`
（没有服务端请求就没有可回的帧；写本地 Denied 会污染真源语义）。真源卡片到点由
`approvalOutcome()` 的读时投影负责，两者得出同一个 UI 结论。到点后不发任何 `approval/decide`。

### 4. 消息复制（FR-8.29）— 完整

**做了什么**
- 助手 / 用户消息**长按**（`combinedClickable(onLongClick = …)`，无 ripple）→ 消息下方展开
  两枚动作：复制 / 引用。
- 复制走 `LocalClipboardManager.setText(AnnotatedString(...))`（Compose 自带，三端有实现）；
  成功后同一枚按钮换成 `VadeIcons.Check` + 「已复制」，1.5s 后回到「复制」。
- 代码块右上角新增复制按钮（`MarkdownView` 的 `onCopyCode` 可选参数）：图标 + 「复制」→
  「已复制」1.5s。旧皮肤时间线不传该参数，仍画原来的静态「代码」标签（零行为变化）。

**代码位置**：`pages/chat/ChatRows.kt:412`（`MessageActionsRow`）、`:449`（`MessageMenuAction`）、
`pages/chat/MarkdownBlock.kt:62`（转交）、`chat/MarkdownView.kt:178`（`CodeCopyAction`）、
`:147`（代码块头部接入）。

**折扣**：无「复制整段 Markdown 源码 vs 复制渲染后纯文本」的选项 —— 复制的是 `bodyText`
（渲染用的同一份 Markdown 源）。代码块复制的是 `block.code` 原文。

### 5. 引用回复（FR-8.30）— UI 完整，**协议层打折（如实说明）**

**做了什么**
- 长按 → 「引用」：把被引用消息压成一行摘要（前 2 行非空、≤60 字、超出用三个 ASCII 句点）以
  Markdown 引用块 `> 摘要` **写进草稿开头**，并把这段前缀记在页面状态里。
- 输入框上方出现引用条（`VadeIcons.Quote` + 「引用这条消息」+ 摘要 + 关闭按钮）。
- 关闭 = 从草稿里删掉那段前缀；用户手动删掉引用文字时，条子也跟着消失（`draft.startsWith(prefix)`）。

**代码位置**：`pages/chat/ChatPage.kt:77`（页内状态）、`:289`（`quotePrefix`）、
`pages/chat/ChatComposer.kt:274`（`QuoteBar`）、`ChatRows.kt:412`（菜单入口）。

**折扣（关键）**：`ChatState.submit()` 的签名是 `submit(): String?` —— **不带任何引用参数**，
出网载荷 `turns.submit(sessionId, parts, clientMsgId)` 也没有 quote 字段。所以引用没有变成
协议字段，而是成为**草稿正文的一部分**：用户在输入框里看得见、能编辑、能删；发出去的文本
里就是一段 Markdown 引用块。
好处是发送路径一行未改、屏幕上有什么就发什么；代价是 core 侧收到的是普通文本，不会收到
结构化的 `reply_to`。要做真引用回复需要先改协议（`ui/submit` 增引用字段），留给后续棒次。

### 6. 通知四开关（FR-8.70）— 完整（持久化），投递通道未接（如实说明）

**做了什么**
- 「我的 → 通知」新增一组四个开关：审批提醒 / 任务完成提醒 / 技能提案提醒 / 失败提醒。
- **先找了现有偏好存储**：`vade.ui.skin.Preferences`（桌面 `java.util.prefs` / Android
  SharedPreferences / Web localStorage，三端 actual 都已存在）。但新页面不许 import
  `vade.ui.skin`，所以页面层只声明自己的窄口 `PreferenceBackend`，由 `ui/app` 的实现
  （`SkinPreferenceBackend`）接上三端存储 —— 依赖方向仍是单向的。
- 键：`vade.notifications.v1.<kind>`，值只存 `on` / `off`；读不到 / 读到不认识的值一律回落到
  规格默认（四个默认都开）。

**代码位置**：`pages/profile/NotificationPrefs.kt`（枚举 / 规格 / 窄口 / 读写器）、
`pages/profile/ProfilePage.kt:202`（开关组）、`app/NotificationPrefsHost.kt`（接三端存储）。

**折扣**：只落了「开关状态」。**没有推送通道** —— 客户端目前没有任何通知投递实现，所以这四个
开关现在只决定「要不要提醒」，不会真的弹通知。页面上的说明文字写的就是这句实话，没有假装
已经会弹。另外用户名下的原「偏好」四项（自动跟随等）仍然只在内存里，页面文案已改成不与之
前的「已持久化」说法冲突。

### 7. 桌面快捷键（FR-8.74）— 完整（\ 有档位限制）

**做了什么**
- 组合根 `onPreviewKeyEvent`（预览阶段，先于子节点）：
  `⌘/Ctrl+N` 新建会话；`⌘/Ctrl+1..4` 切 tab；`⌘/Ctrl+B` 开合右面板；
  `⌘/Ctrl+,` 打开设置（切到「我的」）；`⌘/Ctrl+\` 开合侧栏。
- 只认 `KeyDown`；带 `Shift`/`Alt` 的组合不认；`⌘` 与 `Ctrl` 同一条代码路径。
- **输入框聚焦时全部让路**：`InputFocus` 计数器由 composer 与内联编辑框的
  `onFocusChanged` + `DisposableEffect` 配平（获得焦点 +1、失焦或离开组合 −1），根节点读
  `InputFocus.isTextInputFocused` 直接短路。`⌘/Ctrl+Enter` 不在快捷键表里，仍由
  `handleComposerKey` 处理，无冲突。
- 侧栏：`AppShell` 新增 `navRailVisible`，收起时**占位宽度真的归零**（内容与顶栏都按 0 让位）。

**代码位置**：`app/VadeApp.kt:421`（`handleAppShortcut`）、`:232` 起（根键处理）、`:195`（状态）、
`app/AppShell.kt`（`navRailVisible` / `railWidth`）、`app/InputFocus.kt`（焦点注册表）、
`pages/chat/ChatComposer.kt:91`、`pages/chat/ChatRows.kt:1140`（两个输入源登记焦点）。

**折扣**：`⌘/Ctrl+\` 只在**有侧栏的档位**（≥ 中档断点）有效；手机底栏档位没有侧栏可切，
按键被消费但几何不变（no-op）。侧栏收起后没有常驻的图形入口恢复，只能再按一次快捷键
（本棒不加常驻按钮，避免在顶栏再长一个图标）。

### 8. 提案徽标（FR-8.74）— 完整

**做了什么**
- 顶栏右侧、面板开关左侧一枚徽标：`VadeIcons.Star` + 数字。
- 数据**只从 `SkillsSource.skills` 流里数** `SkillStatus.Pending`（读接口确认过：`Loading` /
  `Empty` / `Unauthorized` / `Failed` 一律 0）。
- 数量 0（含未授权 / 读失败）**不画**，不留空位；99 封顶显示 `99+`（`≤0` 按 0 处理）。
- 点击 = 切到「我的」并打开技能子页（`ProfilePage` 新增 `openSkillsRequest` 请求号，
  >0 时 `LaunchedEffect` 直接展开技能子页）；徽标带 `contentDescription`「有 N 条技能提案待审核」。
- 数据订阅在徽标内部（`collectAsState`），技能流变化只重组这一枚，不带整棵树重组。

**代码位置**：`app/SkillProposalBadge.kt`（组件 + `proposalCount` / `proposalBadgeLabel` 纯函数）、
`app/VadeApp.kt:342`（接入）、`pages/profile/ProfilePage.kt:107`（`openSkillsRequest` 处理）。

**折扣**：未接真管理面（`FakeSkillsSource` 仍是数据源，与第 4B 棒一致）；徽标不带入场动画
（数量在首读后出现一次，为它做淡入反而让顶栏动作位横移，emil 口径下不值得）。

---

## 纪律核对

| 约束 | 结果 |
|------|------|
| 图标只用 `VadeIcons` + `VadeIcon`，无字符 / 汉字 | ✅ 新增 `VadeIcons.Copy` / `Quote`（Tabler outline `CopyKt` / `QuoteKt`，2.2.1 jar 已核）。`IconGuardTest` 曾抓到引用摘要里的单个 `…`（它在字符词表里），已改成三个 ASCII 句点，守卫转绿 |
| 动效：<300ms、ease-out、无 `scale(0)`、reduced-motion | ✅ 200ms（折叠）/120ms（chevron、菜单按压）/250ms 线性（倒计时，匀速是语义要求）/200ms 颜色；全部读 `rememberReducedMotion()` 归零 |
| 不 import `androidx.compose.material3` / `vade.ui.skin` / Tabler | ✅ `grep -rn "^import vade.ui.skin" pages/` 输出为空（`chat/ChatInterop.kt` 也刻意用全限定名引用那枚冻结枚举，没有 import 行）；Tabler 只在 `icon/VadeIcons.kt`；`MaterialImportGuardTest` 绿 |
| 三端可编译 | ✅ `compileKotlinDesktop` + `compileDebugKotlinAndroid` + `compileKotlinWasmJs` 同一次构建 BUILD SUCCESSFUL |
| 不改 `build.gradle.kts` | ✅ 未改 |
| 先读真实签名 | ✅ 读了 `ChatRows` / `ChatPage` / `ChatComposer` / `ChatState`（`submit()`、`approvalExpiresAt`、`nowMs()`）/ `SkillsSource` / `ProfilePage` / `AppShell` / `VadeMotion` / `VadeTokens` / `MarkdownView` / `Preferences` 三端 actual |

---

## 真实执行输出

### 1）主编译（任务书要求的命令，增量）

```
$ /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinDesktop --no-daemon --console=plain
> Task :composeApp:compileKotlinDesktop
BUILD SUCCESSFUL in 7m 17s
```

### 2）三端同构编译

```
$ /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinDesktop \
    :composeApp:compileDebugKotlinAndroid :composeApp:compileKotlinWasmJs --no-daemon --console=plain
> Task :composeApp:compileKotlinDesktop UP-TO-DATE
> Task :composeApp:compileKotlinWasmJs
> Task :composeApp:compileDebugKotlinAndroid
BUILD SUCCESSFUL in 10m 35s
```
（只有既有的 `BasicTextField` deprecated 警告等历史告警，无 error。）

### 3）守卫 + 新测试

```
$ /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:desktopTest \
    --tests "vade.ui.IconGuardTest" --tests "vade.ui.icon.GlyphClearTest" \
    --tests "vade.ui.MaterialImportGuardTest" --tests "vade.ui.pages.chat.R5GapsTest" --no-daemon
BUILD SUCCESSFUL in 7m 37s
```

| 测试类 | 用例 | 失败 |
|--------|------|------|
| `vade.ui.IconGuardTest` | 4 | 0 |
| `vade.ui.icon.GlyphClearTest` | 11 | 0 |
| `vade.ui.MaterialImportGuardTest` | 2 | 0 |
| `vade.ui.pages.chat.R5GapsTest`（新增） | 11 | 0 |

`R5GapsTest` 覆盖纯函数半边：聚合（3 卡成组 / 1 卡不成组 / 审批卡打断且不被吞 / 失败计数与
组头文案）、折叠阈值（4000 字与 24 行的两侧）、引用摘要（2 行 60 字 / 纯空白返回空串）、
倒计时读数取整、通知开关往返回读与未知值回落、徽标只数 Pending 与 99 封顶。

---

## 没有验证的部分（诚实清单）

1. **没有真机 / 真窗口跑过 UI**：本轮验证只到「编译 + 纯函数测试」。折叠高度、渐隐遮罩、
   倒计时条的观感、长按菜单的位置都是读代码 + 令牌推算，没有截图。
2. **没有真 socket 的 `turn.approval_required` 事件**：倒计时的真源分支（读 `expires_at`）
   没有跑过端到端；夹具分支（本地 60s）同理没跑过计时。
3. **长按手势在触屏 / 鼠标上没有实测**：`combinedClickable` 在桌面是长按鼠标，在 Android 是
   长按手指；两处的实际手感（触发时长、与滚动的竞争）未验。
4. **剪贴板没有实测**：`LocalClipboardManager` 三端实现假定可用；Web 上聚焦 / 权限行为未验。
5. **快捷键只在代码层验证**：`⌘` 在 Linux 桌面不存在（走 `Ctrl`），macOS 的 `⌘` 组合与
   IME 抢占未验；`Key.Comma` / `Key.Backslash` 的键盘布局差异（如 AZERTY）未验。
6. **通知开关只验了读写器，没验真存储落盘**：`java.util.prefs` / SharedPreferences /
   localStorage 的实际写入没有跨进程重启验证（只有 `InMemoryPreferenceBackend` 的单测）。
7. **`openSkillsRequest` 的跳转没有跑过**：徽标 → 切 tab → `LaunchedEffect` 展开子页这条链
   只做了编译期检查。
8. **未跑全量 `desktopTest`**：只跑了上述 4 个类（全量跑一次十几分钟，且与本棒改动无关的
   测试可能受环境影响）。第 6 棒合入前建议在 CI 跑全量。

---

## 留给后续棒次

- **引用回复的协议字段**：`ui/submit` 增 `reply_to`（或 `quote`）字段 + core 侧投影，当前实现
  是「引用写进正文」的过渡形态。
- **通知投递**：四个开关已持久化，但没有推送实现（桌面托盘 / Android 通知渠道 / Web
  Notification API 都没有）。
- **侧栏恢复入口**：`⌘/Ctrl+\` 收起后只能靠同一个快捷键恢复，顶栏没有常驻按钮。
- **审批卡夹具倒计时的去留**：夹具卡片到点后变灰不可点（符合 FR-8.53 的显示口径），演示时
  可能需要一条「重置」路径。
- **`MarkdownView` 的复制按钮已经是通用能力**：旧皮肤时间线若要一并启用，只需在调用点传
  `onCopyCode`。
