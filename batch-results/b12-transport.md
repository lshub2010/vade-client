# b12 · 绑定两跳的传输失败分开（第二跳 = 结果未知）

worktree `vade-client-wt/b12-tp` · 分支 `tmp/b12-transport` · 基线 `799343f`
未跑 Gradle（纯 kotlinc + JUnit4 在本机真跑）。

## 1 · `BindError.Network` 带上阶段

```kotlin
data class Network(val message: String, val stage: Stage) : BindError {
    enum class Stage { BeforeBind, AfterBindSent }
}
```

- `message` 保持 **非空 `String`**（任务书草稿写的是 `String?`）：`HttpOutcome.Transport` 两个
  产生点都给的非空兜底（`t.message ?: t.toString()` / `"could not read response body"`），改成可空
  只会让 `adminBindErrorDetail` 多一次判空，不换来任何信息。
- **`stage` 没有默认值**。默认成 `BeforeBind` 会让以后新加的构造点静默地说「重试安全」，而错的
  那一侧（重试一个已被消费的 ticket）恰好是最贵的一侧。编译期强制每个点自己回答。
- 枚举嵌在 `Network` 里（`BindError.Network.Stage.AfterBindSent`），和任务书建议一致：`when`
  分支上是 `BindError.Network.Stage.BeforeBind`，读起来就是「哪一跳」而不是一个无主的 `Stage`。

### 受影响的点（`grep -rn "BindError.Network"`，共 7 个文件、16 处，逐条处置）

| 文件 | 位置 | 处置 |
|---|---|---|
| `admin/AdminBindFlow.kt` | `:313` 声明 | 改签名 + 写两跳含义的 KDoc |
| `admin/AdminBindFlow.kt` | `:276` `BindError` 总 KDoc「[Network] …可以重试」 | 改成按 `stage` 分述（原句就是被审查坐实的那条误导） |
| `admin/AdminBindFlow.kt` | `:463`/`:468` `bind()` 的「步骤与失败点」 | 标注第 2 步 = `BeforeBind`、第 5 步 = `AfterBindSent` |
| `admin/AdminBindFlow.kt` | `:529` 第一跳 `is HttpOutcome.Transport` | → `Stage.BeforeBind`（+ 注释：ticket 只在 header，这一跳不消费） |
| `admin/AdminBindFlow.kt` | `:576` 第二跳 `is HttpOutcome.Transport` | → `Stage.AfterBindSent`（+ 注释：请求已发出，设备可能已登记） |
| `admin/AdminBindForm.kt` | `:190`/`:242` `adminBindErrorHeadline` / `NextStep` 的 `is Network` 分支 | 按 `stage` 各分两句，复用「结果未知」文案骨架 |
| `admin/AdminBindForm.kt` | `:234` `adminBindErrorDetail` | 不变（两跳都该显示传输层原话） |
| `destinations/AdminBindPage.kt` | `:181` 泛用 `catch (Throwable)` | → `AfterBindSent`（见 §2.3） |
| `desktopTest/…/AdminBindFormTest.kt` | `:205` 等 5 处构造 | 补 `stage`；`allErrors` 里 `Network` 放**两条**（两跳标题/下一步不同，只放一条会漏测） |
| `desktopTest/…/AdminBindFlowTest.kt` | `:1033` 既有断言 | 加 `assertEquals(BeforeBind, network.stage)`（那个 engine 对每个请求都抛 = 第一跳） |

## 2 · UI 文案：两跳分开

### 2.1 两套话（新增的通用入口，`AdminBindForm.kt`）

新增 `enum class AdminBindUnknownReason { Interrupted, LostAfterSent }` 与三个通用函数
`adminBindUnknownHeadline/Detail/NextStep(reason)`；B9 的 `adminBindInterrupt*()` 三个旧入口
变成薄包装（`Interrupted`），**旧文案逐字不变**——不另起一份几乎同名的文案，免得两份各自漂移。

| 场景 | 小标题（`adminBindErrorSectionLabel`） | 标题 | 下一步 |
|---|---|---|---|
| `BeforeBind` | 「绑定没有成功」 | 「网络不通：没连上 core」 | 「检查地址 / 端口、core 是否在运行、防火墙是否放行，**然后重试**。」 |
| `AfterBindSent` | **「结果未知」** | 「绑定请求已发出，但没收到回复」（warning 色，不是 error 色） | 「**不要直接重试**（这个码可能已经用掉，再点只会得到「码已用过」这种误导人的报错）。先到 core 管理面确认设备列表：已登记就删掉那台设备、回 core 取一个新的邀请链接；确认没有登记，才可以用同一个码再试一次。」 |

两处新增的判断也一起补了：

- **小标题**：`AfterBindSent` 挂在「绑定没有成功」底下，就是同一句误导换个位置重犯，所以单独一个
  `adminBindErrorSectionLabel(error)` 给「结果未知」；页面颜色也从 `error` 换成 `warning`（它不是一个
  已确定的坏结局）。
- **「重试」这个词**：只在 `BeforeBind` 的下一步里出现；`AfterBindSent` 里除了「不要直接重试」那句
  否定之外不再出现（条件句写「才可以用同一个码**再试一次**」）。B9 原文的条件句写的是「才可以用同一个码
  重试」——这次一并改成「再试一次」，否则「重试」既在否定句里又在许可句里，两句话互相抵消。
  `AdminBindFlowTest` 用 `nextStep.replace("不要直接重试","").contains("重试")` 钉住这一点。

### 2.2 `AfterBindSent` 该不该 mark 回执？——**该**，而且这就是 B9 P1-1 的回执能覆盖的那种

理由（也写进了 `AdminBindInterruptReceipt` 的 KDoc）：

- 第二跳的传输失败是**一次已经结束的调用**（协程正常返回、`settled = true`），所以 B9 的
  `finally { if (!settled) }` 那条路走不到、当次**不会**自动留回执——这正是缺陷所在。
- 页面当次会画出「结果未知」卡，但那张卡住在组合内存里：用户看完就关页 / 切走，下次进来 `failure`
  仍是 `null`，页面回到「什么都没发生」，而 core 那边设备可能已经登记上（占掉 5 台上限之一）。
  于是用户拿同一个码重试 → `BIND_UNAUTHORIZED` → 页面说「密码不对，或者这个码已经用过 / 过期了」。
- 所以 `submit()` 在 `Failure` 分支里对 `Network(AfterBindSent)` 调
  `AdminBindInterruptReceipt.markAfterSendLost()`。与 B9 的 `mark()` 共用同一个位（同一时刻只可能有
  一次未处理的尝试，出口也一样：`clear()` / 「我已确认」/ 重新提交 / 成功），区别只在
  `pendingReason()` 返回什么，页面据此选标题——取消说「绑定被中断」，第二跳丢响应说
  「绑定请求已发出，但没收到回复」。**不是**一个布尔值：那样用户关页再回来会被告知「你离开这一页时
  请求还在路上」，而那次他根本没走，又是一句不准确的话。
- **当次不重复画第二张卡**：当次那张失败卡已经用 `stage` 选对了小标题 / 标题 / 下一步，同一屏摆两张
  「结果未知」会让人以为出了两次事。回执负责的是**跨组合**的那一份（下次进组合时才冒出来，并带
  「我已确认」出口）。
- 回执仍然**不记** ticket / 地址 / 时间 / 传输层原话（原话里通常带 host）。所以跨组合的那张卡没有
  「技术细节」一行——这是有意的，不是漏了。

### 2.3 `AdminBindPage` 里那两处「不知道该算哪一跳」的地方

- `bindWithFreshFlow`：`AdminBindFlow()` 构造失败现在**自己**返回 `Network(BeforeBind)`——那一刻一个
  请求都没发出去，说「结果未知、别重试」对一次根本没联网的失败同样不诚实。
- 页面的泛用 `catch (Throwable)`：它只知道「抛了一个异常」，不知道抛在两跳的哪一步（可能是发请求
  之前，也可能是解析 `POST /admin/bind` 的 200 响应时）。知道得少就不往「重试安全」那边猜，标
  `AfterBindSent`（结果未知）。**保守偏向，代价是一次误报的「去管理面确认」，换来绝不诱导用户
  双花 ticket。**

## 3 · 真跑（本机，kotlinc + JUnit4，未跑 Gradle）

脚本：`/root/.hermes/cache/scratch/b8/run12.sh`（编译那 6 个 commonMain 文件 + 三个 stub + 两个测试
类，单次 kotlinc 编译，`internal set` 才能过；`-nowarn` 只压 kotlin-home 警告）。

```
JUnit version 4.13.2
......................................................................................
Time: 4.313
OK (86 tests)

== AdminBindFlowTest → OK (61 tests)
== AdminBindFormTest → OK (25 tests)
```

**不回归（基线 799343f 同一脚本、同一 classpath 重编重跑）**：

```
OK (82 tests)          # 合计
== AdminBindFlowTest → OK (59 tests)
== AdminBindFormTest → OK (23 tests)
```

86 − 82 = 4，正好是本棒新增的 4 条：`aTransportFailureBeforeBindIsSafelyRetryable`、
`aTransportFailureAfterBindWasSentIsUnknownNotFailed`（FlowTest）+
`aLostResponseAfterTheBindWasSentIsItsOwnKindOfUnknown`、`theTwoKindsOfUnknownEachSayWhyTheyDoNotKnow`
（FormTest）。既有 82 条全绿、断言一条没删（只把 `BindError.Network(…)` 补上 `stage`、`allErrors`
从 13 条加到 14 条）。

新增测试怎么造第二跳失败：`MockEngine` 对 `/admin/bind/info` 正常 `respond(infoJson())`（真签
`hello_sig`），对 `/admin/bind` `throw IOException("Connection reset by peer")`；并断言
`paths == [/admin/bind/info, /admin/bind]`——证明确实发了第二跳，否则这条测的不是 `AfterBindSent`。

## 4 · 变异

三次变异，每次都只有预期的测试变红（其余全绿），说明新测试真的钉在缺陷上：

| 变异 | 结果 |
|---|---|
| 第二跳改成 `Stage.BeforeBind` | `1) aTransportFailureAfterBindWasSentIsUnknownNotFailed` — `expected:<AfterBindSent> but was:<BeforeBind>`；`Tests run: 86, Failures: 1` |
| `AfterBindSent` 的标题改回「网络不通：没连上 core」 | `1) aTransportFailureAfterBindWasSentIsUnknownNotFailed`（「只能说没收到回复」）+ `2) everyBindErrorGetsItsOwnHeadline`（13 句里有 2 句相同）；`Failures: 2` |
| `AfterBindSent` 的下一步改回「…然后重试」 | `1) aTransportFailureAfterBindWasSentIsUnknownNotFailed` + `2) everyBindErrorGetsAnExecutableNextStep`（与 `BeforeBind` 的下一步撞句）；`Failures: 2` |

## 5 · 没做到的（别高估这份证据）

- **`destinations/AdminBindPage.kt` 没有编译过**：本机 `~/.m2` 里没有 Compose 编译器插件（也没有
  desktop runtime），而纪律要求不跑 Gradle。所以页面那一层只有「逐行读过 + 括号配平」这一级证据：
  `markAfterSendLost()` 的调用点、`unknown?.let { reason -> }` 的渲染、`adminBindErrorSectionLabel`
  的接线、`bindWithFreshFlow` 的 `BeforeBind` 兜底，都**没有**自动化测试覆盖。Composable 的这几处
  行为需要 CI 编译 + 人工走查确认（与 b9 页面的口径一致，不在这里假装测过）。
  纯逻辑那一半（stage、文案、回执种类、section label）全部真跑过。
- **客户端仍然没有 `HttpTimeout`**（任务书只说这是背景，不在本棒范围内）。所以「挂死」目前仍只能靠
  用户手动离开 → 协程取消 → 走 B9 已经覆盖的那条路。
- 进程被杀 / app 重启之后回执会丢（B9 已定的边界，本棒没动）：跨重启的「上次结果未知」需要在偏好里
  记一条并在启动时回收，那是另一件事。
