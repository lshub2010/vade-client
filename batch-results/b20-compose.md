# B20 · AdminBindPage 的组合层测试：钉住「结果未知」渲染 + 回执接线

**改了一个文件**：`composeApp/src/desktopTest/kotlin/vade/ui/destinations/AdminBindPageTest.kt`（新增，447 行）
**本机未编译**（无 Compose 依赖、无 kotlinc）—— 编译与真跑都靠 CI：`.github/workflows/ci.yml:61`
(`xvfb-run -a gradle :composeApp:desktopTest --rerun …`)。

## 审查指出的空档

> `AdminBindPage.kt:156 / 226-230 / 421-423`｜核心接线零测试，删掉也不会红。

确实如此：B9~B19 的文案与决策函数全被 `AdminBindFormTest` 钉着，但**页面那一层**的每一处都只是
一行调用 —— `adminBindErrorSectionLabel(error)` 接到 `SectionLabel`、`markAfterSendLost()`、
`markUnreadableReply(...)`、`unknown = remember { pendingReason() }`、`unknown?.let { … }`。
删掉任何一处，原来的 86 条测试一条都不会红。

新文件注入 `bind` / `persist` 两个缝（`AdminBindPage.kt:126-134`），一个请求都不发、一个字节都
不落盘，因此不需要 `IsolatedPreferencesTest`。

## 用例与断言

| # | 用例 | 注入 | 断言 | 删掉什么会红 |
|---|---|---|---|---|
| T1 | `afterBindSentFailureShowsUnknownNotFailure` | `Network(msg, AfterBindSent)` | 屏上**有**「结果未知」；**没有**「绑定没有成功」；有 `adminBindUnknownHeadline(LostAfterSent)`＝「绑定请求已发出，但没收到回复」；没有 `Interrupted` 那句 | `SectionLabel(adminBindErrorSectionLabel(error))` 的接线（改成写死「绑定没有成功」） |
| T2 | `beforeBindFailureSaysRetryable` | `Network(msg, BeforeBind)` | 有「绑定没有成功」＋「没能和 core 完成这次请求」＋子串「重试是安全的」；**没有**「结果未知」；`pendingReason() == null` | 把第一跳也说成未知（`when` 的 `else -> Unit` 被改成乱 mark） |
| T3 | `afterBindSentFailureLeavesAReceiptForTheNextVisit` | `Network(msg, AfterBindSent)` | `AdminBindInterruptReceipt.pendingReason() == LostAfterSent`、`isPending()`、`pendingSetupRequired() == false` | `AdminBindInterruptReceipt.markAfterSendLost()`（正是审查点名的 `:246-255`） |
| T4 | `unreadableReplyLeavesAReceiptOfItsOwnKind` | `BoundButUnreadable(detail, setupRequired = false)` | 屏上「已绑定，缺凭据」、没有「绑定没有成功」、有 `UnreadableReply` 的标题；回执 `pendingReason() == UnreadableReply`、`pendingSetupRequired() == false` | `markUnreadableReply(error.setupRequired)`，以及 `adminBindErrorSectionLabel` 的第二个分支 |
| T5（加） | `aReceiptFromAPreviousVisitIsDrawnFromTheInitialValue` | 组合**前** `markUnreadableReply(setupRequired = true)`，一次都不提交 | 屏上有 `UnreadableReply` 的标题、子串「你刚才在这一步设置的密码已经生效」、「我已确认」按钮在；`wire.binds` 为 0 | `unknown` 初值写成 `null`；`unknownSetupRequired` 初值不读 `pendingSetupRequired()`；`unknown?.let` 整块 |
| T6（加） | `theReceiptCardCanBeDismissedWithoutResubmitting` | 组合前 `mark()` | 点「我已确认，清除这条提示」后 `isPending()` 为 false、回执卡离开屏 | 那个按钮 / 它的 `clear() + unknown = null`（两处必须一起动） |

每条提交路径还顺带断言：注入的 `bind` **恰好**被调用 1 次（点「开始绑定」没被本地校验吃掉）、
送进去的 `ticket` 就是输入框里那一串、`persist` 被调用 0 次（失败路径不许落盘）。

文案断言全部取自**决策函数**（`adminBindUnknownHeadline(LostAfterSent)` 等），不是另抄一份字面量
—— 函数改文案时测试跟着走，只有「接错线」才会红。

## 静态自查（本机能做的全部）

1. `grep -n "^import androidx.compose.ui.test.onNode$"` → **空**（`onNode` 是 `ComposeUiTest` 的成员，
   与 `PairingTlsUiTest` / `GlassPartsTest` 同一条写法）。
2. 引用到的常量全部在 `AdminBindPage.kt:623-643` 真实存在：`ADMIN_BIND_INVITE_FIELD_TAG`、
   `ADMIN_BIND_HOST_FIELD_TAG`、`ADMIN_BIND_PASSWORD_FIELD_TAG`、`ADMIN_BIND_SUBMIT`、
   `ADMIN_BIND_INTERRUPT_DISMISS`、`ADMIN_BIND_INTERRUPT_DISMISS_TAG`（`ADMIN_BIND_RESULT_TAG` 未用，
   故意不用：同一 tag 被成功/失败/回执三张卡共用，`onNodeWithTag` 在「同时出现两张」时会抛得莫名其妙）。
3. `AdminBindPlan.Ready` 的字段核对：`host` / `ticket` / `password` / `expectedFp8` / `scheme`；
   测试只用 `ticket`（表单 → 计划这条线的证据）。26 位码 `ABCDEFGHJKLMNPQRSTUVWXYZ23` 长度 = 26、
   全在 core 字母表内（已用脚本核对），`host = 192.168.1.10:8444` 走 `TicketOnly` 路径。
4. 测试里所有**断言用的中文串**已脚本化比对 `commonMain` 源码：「结果未知」「绑定没有成功」
   「没能和 core 完成这次请求」「已绑定，缺凭据」「重试是安全的」「你刚才在这一步设置的密码已经生效」
   全部命中（剩下的未命中项都是我自己的断言消息）。
5. import 全部被使用、括号配平（脚本检查）；用到的测试 API 在本仓已有先例：
   `onNode(hasText(x) and hasClickAction()).performClick()`（`GlassPartsTest:310`、
   `ModulePageBackLayersTest:125`）、`onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))`
   （`BottomBarSemanticsTest:73`）、`performScrollTo().assertIsDisplayed()`（`ProfileAdminSubpagesTest`）。

## 靠 CI 验证的（本机做不到）

- **能不能编过**：`androidx.compose.ui.test.*` 的全部符号（`hasText`、`onFirst`、`SemanticsMatcher.keyIsDefined`、
  `assertExists` 成员等）只有 CI 有依赖。
- **输入框能不能打字**：tag 挂在**外层 Box** 上（`skin.TextField` 没有 modifier 形参），真正的可输入节点是
  里面的 `BasicTextField`，所以用 `hasSetTextAction() and hasAnyAncestor(hasTestTag(...))` 定位 ——
  与 `PairingTlsUiTest` 逐字同形。**唯一的未知**是密码框带 `PasswordVisualTransformation`：本仓没有
  对密码框打字的先例。若 CI 报「Failed to perform text input」，症状会出现在 `fillForm()` 的第三行，
  换 `performTextReplacement` 即可（同一个 semantics 家族，只换 action）。
- **点击落点**：桌面 `performClick` 是鼠标点击（`PairingTlsUiTest` 的 KDoc 记过这个坑），所以按钮一律
  `performScrollTo()` 之后再点，且要求节点自身带 click action（`skin.Button` 的 `clickable` 会 merge
  子节点文案，文案与动作在同一个节点上）。
- **协程时序**：`bind` 注入的是不挂起的 lambda，页面在 `rememberCoroutineScope()` 里调它。断言前先
  `waitForIdle()`；若回执/调用次数还没到位，再 `runCatching { waitUntil(5s) { … } }` —— 刻意不用
  `waitUntil` 当唯一判据，否则失败时只剩一个 timeout，带不上屏上文字。

## 失败时的可读性

桌面测试不转发 stdout，所以每个断言消息都自带现场：`texts()` 把语义树上所有文本拼进消息
（`屏上应有「…」。当前屏上的文字：[…]`），`submitExpectingOneRequest` 的 0 次调用消息里还会点名
「屏上会有『还差一步』」—— 一眼能分清「接线断了」和「表单没填进去」。

## 守住的东西（一句话）

这 6 条覆盖的正是审查说的那三处：`:156`（初值）→ T5/T6；`:226-230`（`markAfterSendLost`）→ T3；
`:421-423`（回执卡渲染 + 出口）→ T5/T6；外加 `adminBindErrorSectionLabel` 的两条分支 → T1/T4。
现在把 `AdminBindPage` 里任何一处接线删掉，都至少有一条会红。
