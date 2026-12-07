# b15 · NotSaved 英文消息上屏 + 「清空也失败」测试

基线 `cb24336`（分支 `tmp/b15-notsaved`，worktree `b15-ns`）。只改本 worktree，未跑 Gradle。

## 1. `NotSaved` 怎么拆的（P2-6）

`AdminBindPersist.NotSaved` 从 `data class NotSaved(val message: String)` 拆成：

```kotlin
data class NotSaved(
    val reason: NotSavedReason,   // 给 UI 选一句中文
    val detail: String,           // 英文内部原话，只给日志/「详情」，不进正文
) : AdminBindPersist

enum class NotSavedReason {
    StorageRejected,     // store 的 require / 回读校验拒了写入（半写/旧记录已清）
    AddressInvalid,      // 地址无法规范化成 scheme://host:port（一个字节都没写）
    StorageUnavailable,  // 存储实现自己抛了（偏好不可用、IO 失败……）
}
```

`persistAdminBinding` 的映射：

- `plan.endpoint == null` → `AddressInvalid`，detail 记下 `host`；
- `IllegalStateException`（`store` 回读校验 / 写前 clear 失败）与 `IllegalArgumentException`
  （`store` 的 `require`，例如 `expiresIn` 为 0）→ `StorageRejected`；
- 其它 `Throwable` → `StorageUnavailable`，detail 用 `t.message ?: t.toString()`；
- detail 截断从 `take(200)` 放宽到 `take(300)`（P2-5），且结论已前置，截不到结论。

全仓 `NotSaved` 引用点已同步（grep 过，无遗漏）：`AdminBindForm.kt`、`AdminBindPage.kt`、
`AdminBindFormTest.kt`、`AdminTokenStoreTest.kt`，没有其它构造点。

### UI（`AdminBindPage.kt`）

- 状态从 `String?` 改成 `AdminBindPersist.NotSaved?`；
- 正文只画 `adminBindNotSavedText(outcome.reason)` 一句中文；
- 英文原话**不拼正文**，折叠在正文下一行的「查看详情」里（点开显示「详情（排障用）：…」，
  10sp / onSurfaceVariant）；
- 顺带删掉了原来的第二句「重启后需要重新绑定。现在可以先在「技能」「记忆」里试一下，关掉应用
  就要重来。」：前半句与新正文重复，后半句是**假的**——凭据没落盘时 `adminTokenProvider`
  恒 `null`，技能页/记忆页根本用不了。

## 2. 中文文案全文

`StorageRejected` / `StorageUnavailable`：

> 凭据没能写进本机存储，重启后需要重新绑定。core 那边已经绑好了，如果重试请先用新邀请码。

`AddressInvalid`（这次连「写」都没发生，不能说「写不进去」）：

> 管理面地址没能识别，凭据没有保存。core 那边已经绑好了，重启后需要重新绑定；如果重试请先用新邀请码。

## 3. P2-5 · 清空结论前置

`AdminTokenStore.store` 回读不一致时，异常消息从

```
admin binding was not persisted: storage did not keep accessToken (endpoint=https://b.example:8444); the half-written record was cleared
```

改成结论在前：

```
admin binding was not persisted: the half-written record was cleared; storage did not keep accessToken (endpoint=https://b.example:8444)
admin binding was not persisted: the half-written record could not be cleared (accessToken still present); storage did not keep accessToken (endpoint=https://b.example:8444)
```

同一场景（`https://b.example:8444` + 残留 `accessToken`）新消息实测 173 字符；即使更长，
`take(300)` 也只会切掉末尾的字段明细，不会切掉「could not be cleared」。写前 clear 失败那
条消息本来就以 `the previous record could not be cleared` 开头，未动。

## 4. P2-7 · 注释键数

`AdminTokenStore.kt:98`（原 `:88`）：`//: 四个键是一个整体` → `//: 五个键是一个整体`。

## 5. 新测试（P2-3 · 清空也失败）

`AdminTokenStoreTest.kt` 新增 `DropDeletesAfter`：前 N 次删除放行（`store` 写前
`clearAndVerify()` 正好 5 次），之后的删除对指定键**静默丢弃**（不抛，模拟
`Preferences.write(key, null)` 被 `runCatching` 吞掉）；另可指定「写入丢弃」制造回读不一致。

新测试 `aFailedClearAfterAHalfWriteIsReportedAndNeverClaimsTheRecordWasCleared`：

1. `store` 抛 `IllegalStateException`；
2. 消息含 `could not be cleared`，且**不含** `was cleared`（不谎报已清空）；
3. 结论（第一个 `;` 之前）点名残留键 `accessToken`，且消息以
   `admin binding was not persisted: the half-written record could not be cleared` 开头；
4. 盘面证据：`KEY_ACCESS_TOKEN == "acc_B"` 确实残留、`KEY_DEVICE_ID` 被丢弃未落盘、
   `load()` / `accessTokenFor(B)` 均为 `null`（零请求态）；
5. 异常消息不含 token 值。

`AdminBindFormTest.kt` 新增 `notSavedCopyIsChineseOnlyAndKeepsTheStoresEnglishOutOfTheBody`：
三个 `NotSavedReason` 各取文案，断言非空、不含
`accessToken/refreshToken/deviceId/endpoint/storage/cleared`（忽略大小写）、含
「重启后需要重新绑定」与「新邀请码」，且 `AddressInvalid` 与 `StorageRejected` 不是同一句。

## 6. 真跑输出（纯 JVM 编译 + JUnit，无 Gradle）

脚本：`/root/.hermes/cache/scratch/b8/run14.sh`（由 `run13.sh` 改：`REPO=b15-ns`，测试类加上
`AdminTokenStoreTest`）。

```
JUnit version 4.13.2
..................................................................................................
Time: 4.451

OK (98 tests)
```

分项（三个类各自单独跑）：

```
AdminBindFlowTest      OK (62 tests)
AdminBindFormTest      OK (27 tests)
AdminTokenStoreTest    OK (9 tests)
```

98 = 62 + 27 + 9，三个类全部无回归（b15 改动前 `AdminTokenStoreTest` 为 8 条，新增 1 条）。

### 变异验证

把 `adminBindNotSavedText` 两句中文都改成空串后重跑（同一脚本）：

```
1) aBrokenContractIsReportedAsNotSavedAndLeavesNoUsableToken(vade.ui.admin.AdminBindFormTest)
2) notSavedCopyIsChineseOnlyAndKeepsTheStoresEnglishOutOfTheBody(vade.ui.admin.AdminBindFormTest)
FAILURES!!!
Tests run: 98,  Failures: 2
```

还原后重跑 `OK (98 tests)`（上面就是还原后的结果）。

### 变异验证 2（P2-5 · 顺序）

把 `store` 的消息回改成「先字段明细、后清空结论」，只跑：

```
1) aFailedClearAfterAHalfWriteIsReportedAndNeverClaimsTheRecordWasCleared(vade.ui.admin.AdminTokenStoreTest)
Tests run: 98,  Failures: 1
```

只有新测试红 —— 它钉的正是「结论必须在开头」；还原后重新全绿。

## 7. 哪些只能靠 CI

- **`AdminBindPage.kt` 的编译**：本机没有 Compose 依赖，`run14.sh` 只编译
  `commonMain/kotlin/vade/ui/admin/*` 与三个测试类，页面（`destinations/`）没有参与编译。
  改动只有 `mutableStateOf<AdminBindPersist.NotSaved?>`、`adminBindNotSavedText(reason)` 与一个
  `Modifier.clickable` 的详情折叠，需 CI 的 `:composeApp:compileKotlinDesktop` 等确认。
- **Android / Wasm 编译**：`NotSaved` 是 commonMain 的 sealed 类型，三端 common 编译与
  平台 actual 需 CI 覆盖（本机只跑了 JVM common 路径）。
- **真机上的「查看详情」点击**：折叠是纯 Compose 状态，没有 UI 自动化覆盖。
- 桌面 `Preferences` 真实现的删除失败行为：测试用自定义 `PreferenceStore` 复现，真实
  `java.util.prefs` 的吞异常形状只能靠 CI/人工验证。

## 8. 改动文件

| 文件 | 改动 |
|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt` | `NotSaved(reason, detail)` + `NotSavedReason` + `adminBindNotSavedText`；persist 映射与 detail 300 上限 |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminTokenStore.kt` | 清空结论前置（P2-5）；注释 四个键→五个键（P2-7） |
| `composeApp/src/commonMain/kotlin/vade/ui/destinations/AdminBindPage.kt` | 正文只画中文；detail 折叠进「详情」；删掉那句「技能/记忆可以用了」 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFormTest.kt` | 同步 `NotSaved` 新签名；新增文案测试 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminTokenStoreTest.kt` | 同步新签名；新增 `DropDeletesAfter` + 「清空也失败」测试 |
