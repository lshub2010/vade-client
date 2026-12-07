# b13 · 「2xx 但响应解析失败」不再报成「绑定没有成功」

worktree `vade-client-wt/b13-pb` · 分支 `tmp/b13-postbind` · 基线 `e142ebd`
未跑 Gradle（纯 kotlinc + JUnit4 在本机真跑；页面薄壳不在该 harness 的编译范围，见 §6）。

## 1 · 选了 A：新增 `BindError.BoundButUnreadable`

```kotlin
data class BoundButUnreadable(val detail: String) : BindError
```

`AdminBindFlow` 第二跳的 2xx 解析失败从 `BindError.Protocol(null, failure.detail)` 改成它；
`detail` 在构造点截到 300 字符（与 `errorOf` / `HttpOutcome.Transport` 同一口径，不含凭据）。

**为什么是 A 而不是给 `Protocol` 加 `boundAtCore: Boolean`：**

- 这两种错误的「谁成功了」相反：`Protocol` 是「响应不符契约且**没有**发生绑定」（`bind/info`
  那一跳、服务端错误码、本地前置条件），`BoundButUnreadable` 是「core **已经**绑成功，只缺本机
  凭据」。它们的小标题、标题、下一步、detail 来源没有一处相同。
- 改动面实际很小：`BindError` 的穷举 `when` 只有 `adminBindErrorHeadline` 与
  `adminBindErrorNextStep` 两处（`adminBindErrorDetail` 有 `else`，`sectionLabel` 是条件式
  `when`），加上页面的两处 `is` 判断。代价一次性付完，编译器会点名每个分支。
- 标志位方案在每个 `when` 里都有一个「忘记检查」的默认值，而漏掉一处的后果正好是把「已绑定」说成
  「没有成功」——就是本棒要修的缺陷。类型不同则漏不掉：KDoc 里也写明了这个取舍。

`Protocol` 的语义同时收紧为「没有发生绑定的契约不符 / 本地前置条件」，原 `bind/info` 路径不变。

## 2 · 文案（失败卡 + 回执卡）

新增第三种 `AdminBindUnknownReason.UnreadableReply`，与 `Interrupted` / `LostAfterSent` 共用
回执骨架，但**下一步是它自己的**（前两种是「可能没成，先去确认」，这一种是「已经成了，去删设备」）。

| 位置 | 文案 |
|---|---|
| 小标题 `adminBindErrorSectionLabel` | 「core 侧已绑定，本机没有凭据」 |
| 标题 `adminBindUnknownHeadline(UnreadableReply)`（失败卡也走这一句） | 「设备已在 core 上登记，但本机没拿到凭据」 |
| 回执细节 `adminBindUnknownDetail(UnreadableReply)` | 「core 返回了成功状态（2xx）：这次邀请码已经被消费、这台设备也已经登记进 core 的设备列表（占了 5 个设备名额之一），token 在 core 侧已经签发；但本机读不懂这份回复（字段缺失、类型不对或版本不一致），所以没有存下凭据 —— 这台设备现在在本机用不了。」 |
| 下一步（失败卡与回执卡共用） | 「下一步：到 core 管理面的设备列表，找到刚登记的那台设备并删掉它（它已经占了 5 个名额之一，留着也不能用）；然后回 core 取一个新的邀请码重新绑定 —— 这次这个码已经确定用掉了。如果反复出现，把客户端升到最新版本。」 |
| 技术细节 `adminBindErrorDetail` | 解析失败原话，例如「响应缺字段 'device_id'」 |

三件事逐条对上：① core 已绑成功、设备已登记且占名额；② 本机没有凭据 / token；③ 去**设备列表**
**删掉**刚登记的设备，再用**新的邀请码**重绑（并给出「反复出现就升级客户端」的兜底）。

不许出现的两句都钉住了：全文没有「绑定没有成功」，也没有「确认这个地址上跑的是 Vade core /
不是别的服务」。旧的 `Protocol` 文案原样保留，只给真正的「没绑成」用。

小标题为什么不用笼统的「结果未知」：`AfterBindSent` 是真的不知道 core 成没成；这里 core 已经
用 2xx 说了成，缺的只是本机凭据。说「结果未知」会弱化「去删设备」这个确定动作。

## 3 · 该 mark 回执：**该**（新增 `markUnreadableReply()`）

- 这一种比 `AfterBindSent` 更确定：设备已登记、邀请码已消费，痕迹都在 core 上；本机什么都没有。
- 用户要做的动作（去管理面删设备、取新码重绑）通常**过一会儿才做**。当次那张失败卡住在组合内存里，
  关页再进来就没了，页面又像「什么都没发生」——用户拿同一个码再点，得到「码已用过」。
- 回执与 `mark()` / `markAfterSendLost()` 共用同一个位（同一时刻只有一次未处理尝试，出口相同），
  只多一种 `pendingReason()`，页面据此选标题 / 细节 / 下一步。
- 页面接线：`submit()` 的 `Failure` 分支用 `when (val error = result.error)` 分别 mark
  `AfterBindSent` 与 `BoundButUnreadable`；失败卡颜色把这两种都算「非确定失败」（warning 而非 error）。
  当次**不**重复画第二张「结果未知」卡（失败卡已经说清），回执只负责跨组合的那一份。

## 4 · 真跑（含回归）

命令（`/root/.hermes/cache/scratch/b8/run13.sh`，由 run12.sh 改 `REPO` 得到；kotlinc 2.4.20 +
JUnit 4.13.2，MockEngine，无 Gradle）：

```bash
cd /root/.hermes/cache/scratch/b8
bash run13.sh /tmp/v13final /tmp/t13final
```

改动前基线：`OK (86 tests)`（`AdminBindFlowTest` 61 + `AdminBindFormTest` 25）。
**任务书写的 63 + 23 = 86 总数对得上，但两个类的条数实际是 61 / 25。**

改动后：

```
JUnit version 4.13.2
........................................................................................
Time: 4.384

OK (88 tests)
```

分项：

```
org.junit.runner.JUnitCore vade.ui.admin.AdminBindFlowTest  → OK (62 tests)
org.junit.runner.JUnitCore vade.ui.admin.AdminBindFormTest  → OK (26 tests)
```

新增 2 条：`aSuccessStatusWithAnUnreadableBodyIsNotReportedAsAFailure`（FlowTest）、
`anUnreadableReplyTellsTheUserToDeleteTheDeviceAtTheCore`（FormTest）。
既有 86 条全部通过，无回归；`aMalformedBindSuccessBodyIsProtocol` **改成了**
`aMalformedBindSuccessBodyIsBoundButUnreadableNotProtocol`（断言从 `Protocol` 翻成
`BoundButUnreadable` + detail），没有删除；`onlyNetworkAndProtocolCarryRawDetail` 因新增第三种
带 detail 的错误改名为 `rawDetailOnlyForErrorsThatHaveOne` 并补断言；`allErrors` 补了新类型，
`theTwoKindsOfUnknown…` 改名 `theThreeKindsOfUnknown…` 并补第三种断言。

## 5 · 变异

把 `AdminBindFlow` 的构造点改回 `BindError.Protocol(null, failure.detail)`，重跑同一套：

```
Tests run: 88,  Failures: 2
1) aSuccessStatusWithAnUnreadableBodyIsNotReportedAsAFailure
   java.lang.AssertionError: core 已经绑成功（2xx），不许报成 Protocol：
   Protocol(code=null, message=响应缺字段 'device_id')
2) aMalformedBindSuccessBodyIsBoundButUnreadableNotProtocol
   java.lang.AssertionError: 2xx 解析失败不是 Protocol（core 已经绑成功了），
   实际 Protocol(code=null, message=响应缺字段 'label')
```

两条 Flow 测试都红；已还原，最终绿跑即 §4 的 88 条。

## 6 · 改动文件与未覆盖项

- `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindFlow.kt`：新错误类型、第二跳映射、
  KDoc（`BindError` 总表 / `bind()` 步骤 / `ProtocolFailure`）。
- `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt`：headline / sectionLabel /
  nextStep / detail 四个分支，第三枚举成员与三句文案，`markUnreadableReply()`。
- `composeApp/src/commonMain/kotlin/vade/ui/destinations/AdminBindPage.kt`：mark 接线、warning
  配色、回执卡按 reason 选下一步；KDoc 同步。
- `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFlowTest.kt`、`AdminBindFormTest.kt`。
- `batch-results/b13-postbind.md`（本文件）。

**未覆盖**：`AdminBindPage.kt` 依赖 Compose，不在纯 kotlinc harness 里编译（与 B12 同一限制）；
本棒不跑 Gradle，所以它的改动只做了人工走查，没有编译器背书。回执的 `mark` 调用点也因此只由
状态机测试（`markUnreadableReply` + `pendingReason`）间接覆盖，页面分支本身没有自动化测试。
