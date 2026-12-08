# b21 · NotSaved 卡自相矛盾（P2-1）+ 主修目标补 UI 断言（P2-4）

基线 `f83f51b`（分支 `tmp/b21-notsaved`，worktree `b21-ns`）。只改本 worktree，未跑 Gradle、
未 push、未切分支。

**Compose 部分本机未编译，靠 CI**（`client` job 的 desktopTest）—— 本机没有
`androidx.compose.foundation` / material3 的 desktop jar，只有 `ui-*` 与 runtime，编不了
`AdminBindPage.kt`，也编不了 `AdminBindPageTest.kt`。纯函数部分本机真跑了（见 §4）。

---

## 1. P2-1 · 同一张卡自相矛盾

### 改前（`AdminBindPage.kt:411-412`，基线）

```kotlin
UiText(adminBindSuccessDetail(session), size = 12, weight = FontWeight.Medium)
notSaved?.let { outcome ->
    // 正文只有中文一句话（`adminBindNotSavedText` 按原因选）……
    UiText(
        text = adminBindNotSavedText(outcome.reason),
        size = 11,
        color = skin.colors.error,
    )
```

`adminBindSuccessDetail` 是

```kotlin
"设备 ${session.deviceId}（${session.label}）· 凭据 ${adminBindExpiryText(session.expiresIn)} 后过期"
```

真机上 `AdminTokenStore.load()` 恒 `null`、`persistAdminBinding` 永远回 `NotSaved`，所以**两块
都会画出去**。用户同一屏读到：

1. 「凭据 15 分钟后过期」
2. 「凭据没能写进本机存储」

后者是真的，前者是假的 —— 没落盘的凭据不存在「过期」。两句互相否证。

### 改后（`AdminBindPage.kt:404-458`）

`boundSession?.let` 里按 `notSaved` 二选一，不再让两块并存：

```kotlin
// 两种结局的第二行不是同一句话，**不能共用** `adminBindSuccessDetail`：
// 它写「凭据 15 分钟后过期」，而 NotSaved 的整个意思就是本机没有凭据 ——
// 没落下来的东西没有「过期」这回事。同一个 `boundSession` 下（`load()` 恒
// null，persist 永远 NotSaved）两块都画出去，用户同一屏读到两句互相否证的话
// （P2-1）。所以这里按 `notSaved` 二选一：存住了才谈过期，没存住只说事实。
val outcome = notSaved
if (outcome == null) {
    UiText(adminBindSuccessDetail(session), size = 12, weight = FontWeight.Medium)
    UiText(text = "凭据已保存在本机偏好里（未加密，见页面底部说明）；技能页 / 记忆页现在可以用了。", …)
    skin.Button(text = "完成", onClick = onBack, style = vade.ui.skin.BtnStyle.Secondary)
} else {
    // 设备确实在 core 上登记了（这次绑定真的成功），只是本机没有它的凭据。
    UiText(adminBindNotSavedDetail(session), size = 12, weight = FontWeight.Medium)
    UiText(text = adminBindNotSavedText(outcome.reason), size = 11, color = skin.colors.error)
    if (outcome.detail.isNotBlank()) {
        var showDetail by remember(outcome) { mutableStateOf(false) }
        UiText(
            text = if (showDetail) ADMIN_BIND_DETAIL_EXPANDED_PREFIX + outcome.detail
                   else ADMIN_BIND_DETAIL_COLLAPSED,
            modifier = Modifier.clickable { showDetail = !showDetail },
            size = 10, color = skin.colors.onSurfaceVariant,
        )
    }
}
```

替身文案放在纯函数里（`AdminBindForm.kt`，不依赖 Compose，能在 JVM 上真跑测试）：

```kotlin
fun adminBindNotSavedDetail(session: BindSession): String =
    "设备 ${session.deviceId}（${session.label}）已在 core 登记，本机没有凭据。"
```

字段名已核对：`BindSession(deviceId, label, accessToken, refreshToken, expiresIn, csrfToken,
setupRequired)`（`AdminBindFlow.kt:428-450`）。这一行只说两件确定的事 —— 设备在 core 上登记了
（绑定真的成功了）、本机没有凭据；**一个「过期」都不提**。

新增两个常量（原来「查看详情」/「详情（排障用）：」是 `AdminBindPage.kt` 里的字面量，测试没法
按名字定位）：

```kotlin
internal const val ADMIN_BIND_DETAIL_COLLAPSED = "查看详情"
internal const val ADMIN_BIND_DETAIL_EXPANDED_PREFIX = "详情（排障用）："
```

## 2. P2-4 · 主修目标补 UI 断言

`AdminBindPageTest.kt` 新增 `T7 · aNotSavedCardShowsChineseBodyNotTheRawDetail`（同一文件、
同一套夹具与定位手法：`fillForm()` + `hasText(…) and hasClickAction()` + `performScrollTo()`）。

注入：`bind` 回 `BindResult.Success(boundSession)`，
`persist` 回 `AdminBindPersist.NotSaved(StorageRejected, detail = "storage did not keep accessToken")`。

它断言的是**屏幕节点**，五条：

| # | 断言 | 变异后谁会红 |
|---|---|---|
| 1 | 正文 == `adminBindNotSavedText(StorageRejected)`（整句相等） | 正文改成别的句子 |
| 2 | 第二行 == `adminBindNotSavedDetail(boundSession)`，且屏上**没有任何**节点含「后过期」（`assertDoesNotShowPart`） | 把 `adminBindNotSavedDetail` 换回 `adminBindSuccessDetail`（即 P2-1 原状） |
| 3 | 折叠态下 `onAllNodesWithText("accessToken", substring = true)` 数量 == 0 | **把 `text = adminBindNotSavedText(outcome.reason)` 换回 `text = outcome.detail`（B15 的 bug 原状）** |
| 4 | 点「查看详情」后同一查询数量 > 0（detail 只是折叠，不是被删） | 顺手删掉 `outcome.detail` 的渲染 |
| 5 | `wire.bound == 0`（NotSaved 不通知宿主重读凭据） | 把 `onBound()` 提到 `when` 外面 |

配套新增（都是同一个文件的私有工具，不改既有 6 条的行为）：

- `setSuccessfulBindPage(wire, session, persisted)` —— 成功路径的夹具。**没有**给 `setBindPage`
  加参数：失败路径那 6 条都断言「persist 一次都没被调」，共享一个可注入落盘结局的夹具会把那条
  断言的意义稀释掉。
- `submitExpectingAPersist(wire)` —— 与 `submitExpectingOneRequest` 只差最后一条：那条钉
  「失败 → persist 0 次」，这条钉「成功 → persist 恰好 1 次」（少了它，T7 会在「页面根本没保存」
  的情况下也绿）。
- `assertDoesNotShowPart(part)` —— 按子串断言「屏上没有」；`assertDoesNotShow` 只比整句，而
  「凭据 15 分钟 后过期」带设备 id/label，每个用例都不一样。
- `Wire` 加 `var bound: Int`（`onBound` 调用次数）；`boundSession` 夹具（`dev_01` / `device` /
  `expiresIn = 900`）。

## 3. 顺带修（审查提的三处注释 + 假语言判定）

`detail` 的口径从「不上屏 / 只给日志与排障」改成事实——它**确实在屏上**，只是折叠在
「查看详情」里，而本仓没有日志设施：

- `AdminBindForm.kt:634`（`adminBindNotSavedText` KDoc）：「属于排障信息，**不在正文**，折叠在
  「查看详情」下面（本仓没有日志设施，那是唯一的出口）」；
- `AdminBindForm.kt:681`（`AdminBindPersist.NotSaved` KDoc）：同上口径；
- `AdminBindForm.kt:779`（`persistAdminBinding` 的行内注释）：「detail 只进「查看详情」（排障）」。
- `AdminBindPage.kt:433-436` 的同一句注释也一起对齐。

`AdminBindFormTest.notSavedCopyIsChineseOnlyAndKeepsTheStoresEnglishOutOfTheBody` 里的 6 词黑名单
换成真判定（黑名单只挡它列举过的那几个词，detail 换一条别的英文原话照样溜过去）：

```kotlin
val latin = Regex("[A-Za-z]{2,}").findAll(text)
    .map { it.value }
    .filter { it != "core" }
    .toList()
assertEquals(emptyList<String>(), latin, "$reason 的正文里不该有英文（命中 $latin）：$text")
```

白名单只有 `core`（产品名，它的「中文名」就是 core）。现有三条文案里没有 `vade://` 这类 URI
前缀（那两句只讲「重启要重绑、重试要新码」），所以不需要第二条白名单。

另加一条纯函数钉子 `theNotSavedCardSaysTheDeviceIsRegisteredAndNeverMentionsAnExpiry`：断言替身句
含 `deviceId` / `label` / `已在 core 登记` / `本机没有凭据`，**不含**「过期」、不含 `accessToken`，
且与 `adminBindSuccessDetail(session)` 不相等。（`deviceId` 是 core 给的机器串，不参与「正文不许
有英文」那条判定。）

## 4. 本机真跑了什么

脚本 `/root/.hermes/cache/scratch/b8/run14-b21-ns.sh`（`run14.sh` 的副本，只把 `REPO` 指向本
worktree，避免动别的 batch 在用的原件）：kotlinc 编 `admin/AdminBindForm.kt` + `AdminBindFlow.kt`
+ `AdminBindCrypto.kt` + `AdminEndpointPrefs.kt` + `AdminTokenStore.kt` + `AdminUnauthorized.kt`
与四个测试类，跑 JUnit。

```
OK (109 tests)          # 改动前 108 + 新增 1 条
```

两次变异验证（改完即还原，`AdminBindForm.kt` 已与提交内容逐字节一致）：

1. `adminBindNotSavedDetail` 改成直接 `return adminBindSuccessDetail(session)` →
   **恰好 1 条红**，就是 `theNotSavedCardSaysTheDeviceIsRegisteredAndNeverMentionsAnExpiry`：
   ```
   AssertionError: core 侧确实绑上了，这句不能省：设备 dev_01（device）· 凭据 15 分钟 后过期
   ```
2. `StorageRejected` 正文里插一句 `storage did not keep it` → **恰好 1 条红**，
   `notSavedCopyIsChineseOnlyAndKeepsTheStoresEnglishOutOfTheBody`：
   ```
   正文里不该有英文（命中 [storage, did, not, keep, it]）
   ```

静态自查：

- `import androidx.compose.ui.test.onNode$` —— 全仓为空（`onNode` 是 `ComposeUiTest` 成员，
  不该 import）；
- `AdminBindPageTest.kt` 里新增用到的符号全部已在既有 import 里（`assertEquals` / `assertTrue` /
  `hasText` / `hasClickAction` / `onAllNodesWithText` / `performScrollTo` / `performClick` /
  `waitForIdle`），新加的三个 import 只有 `BindSession`、`adminBindNotSavedDetail`、
  `adminBindNotSavedText`；
- `ADMIN_BIND_DETAIL_COLLAPSED` / `ADMIN_BIND_DETAIL_EXPANDED_PREFIX` 是 `internal const`，
  测试与页面同模块，可见；`hasText(…) and hasClickAction()` 与 T6 找「我已确认」的写法完全一致
  （`UiText` 的 `modifier` 直接落在 `BasicText` 上，text 与 click 语义在同一节点）。

## 5. 靠 CI 的部分

- `AdminBindPageTest` 的 7 条（含新 T7）—— **本机未编译**（缺 compose foundation/material3
  desktop jar），只有 CI 的 desktopTest 能真跑。若 T7 有编译/落点问题（例如「查看详情」的
  `clickable` 节点 `performScrollTo` 找不到），红的是 `client` job，不是本机。
- `AdminBindPage.kt` 的整页编译（`if/else` 分支里的 `var showDetail by remember(outcome)` 仍在
  条件分支内，与改动前同一个写法，Compose 允许；但只有 CI 能证明）。

## 6. 改动文件

- `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt`
  （`+adminBindNotSavedDetail`；三处 `detail` 注释口径）
- `composeApp/src/commonMain/kotlin/vade/ui/destinations/AdminBindPage.kt`
  （成功卡按 `notSaved` 二选一；两个折叠文案常量）
- `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFormTest.kt`
  （真语言判定；`+theNotSavedCardSaysTheDeviceIsRegisteredAndNeverMentionsAnExpiry`）
- `composeApp/src/desktopTest/kotlin/vade/ui/destinations/AdminBindPageTest.kt`
  （`+T7`、`+setSuccessfulBindPage`、`+submitExpectingAPersist`、`+assertDoesNotShowPart`、
  `Wire.bound`、`boundSession`）
