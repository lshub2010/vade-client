# B18 · 两条 stage 标错：设备密钥生成失败 / BeforeBind 文案

基线 `2cae3ed`，worktree `/root/HermesWorkspace/vade-client-wt/b18-st`（`tmp/b18-stage`）。
两个缺陷各自一个 commit，未 push、未切分支、未跑 Gradle。

---

## 1. P2-4 · 设备密钥生成失败被标成「已发出」

**commit** `264b160 fix: 设备密钥生成失败标 BeforeBind，不再说成「请求已发出」`

### 改了什么

`AdminBindPage.kt` 里 `bindWithFreshFlow` 的 `flow.bind(...)` 实参表里写着
`deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair()`。它在**任何请求之前**求值；抛错时
异常从 `bindWithFreshFlow` 穿出，落到页面的泛用 `catch (Throwable)`（`submit()`），被标成
`BindError.Network.Stage.AfterBindSent` —— 用户看到「结果未知 / 请求已发出 / 别直接重试，先去
管理面确认」，还拿到一条中断回执，实际一个请求都没发。

修法：把密钥生成从实参表里拿出来，单独一段 `try`，失败时自己返回
`BindError.Network(message, Stage.BeforeBind)`；`CancellationException` 照结构化并发重抛。

```kotlin
val keyPair = try {
    generateDeviceKeyPair()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (t: Throwable) {
    return BindResult.Failure(
        BindError.Network(deviceKeyFailureMessage(t), BindError.Network.Stage.BeforeBind),
    )
}
```

文案（`deviceKeyFailureMessage`）：`生成密钥失败` 的前缀点明「这是本机的事」，后面接底层原因
—— `generateDeviceKeyPair` 里的 `require(...)` 抛的是英文 `IllegalArgumentException`
（`P-256 public key must be a 65-byte uncompressed point, got 42B`），直接甩给用户看不懂，
丢掉又没法排障，所以两句都留，用全角冒号隔开，并截到 300 字符（与 `BindError.Network.message`
的约定一致）：

- 有原因 → `无法生成本机密钥：P-256 public key must be a 65-byte uncompressed point, got 42B`
- 没原因 / 空白 → `无法生成本机密钥`

### 一处置放变更（说明）

`bindWithFreshFlow` 从 `destinations/AdminBindPage.kt`（Compose 组合）**原样挪到**
`admin/AdminBindFlow.kt`，页面只留 `bind = { plan -> bindWithFreshFlow(plan) }` + 一个 import。

理由：缺陷必须**能被真跑**。JVM 测试台编不了 Compose 文件，函数留在页面里就只能靠人工走查。
挪过去之后「密钥生成失败 ⇒ 一个请求都没发」是可断言的（这个函数本来也不依赖 Compose）。
函数体、语义、`AfterBindSent` 的兜底逻辑都没变；新增两个带默认值的注入缝
（`generateDeviceKeyPair` / `openFlow`），默认值就是生产路径。

### 新测试 `desktopTest/.../admin/AdminBindAttemptTest.kt`

- `aKeyGenerationFailureIsBeforeBindAndSendsNoRequest` —— 注入一个抛
  `IllegalArgumentException("P-256 public key ... got 42B")` 的生成器 + 一个「被敲门就计数」的
  mock core，断言：`stage == BeforeBind`、`core.requests == 0`、消息以「无法生成本机密钥」开头且
  保留 `65-byte uncompressed point`、小标题仍是「绑定没有成功」、下一步含「重试」。
- `aKeyGenerationFailureWithoutAReasonStillReadsLikeASentence` —— 无 message / 纯空白 → 只有
  前缀，不把 `null` 拼进去；有 message 会 trim。
- `aSuccessfulKeyGenerationStillReachesTheFirstHop` —— 密钥生成成功时照常发
  `/admin/bind/info`（防止前两条靠「什么都不做」通过）。

---

## 2. P2-2 · `BeforeBind` 说「没连上 core」，但超时时 core 明明在

**commit** `7e17ea6 fix: BeforeBind 文案不再断言「没连上 core」，改说这一跳不消费 ticket`

### 改了什么

`BeforeBind` 覆盖四种失败：连不上、`bind/info` 超时（连上了但没回）、首跳状态行收到了而
`bodyAsText()` 读到一半断了、设备密钥生成失败（本批新增）。后三种里 core 都在、甚至应答过，
说「没连上」是替 core 编结论，还把用户送去查「core 是否在运行」。

`AdminBindForm.kt`：

| | 旧 | 新 |
|---|---|---|
| `adminBindErrorHeadline` | `网络不通：没连上 core` | `没能和 core 完成这次请求` |
| `adminBindErrorNextStep` | `下一步：检查地址 / 端口、core 是否在运行、防火墙是否放行，然后重试。` | `下一步：先核对地址 / 端口与防火墙是否放行；地址没错的话，稍等一会儿再点一次「开始绑定」（超时、或者应答读到一半断掉，也属于这一类）。这一步不消费邀请码，重试是安全的。` |

新文案保留三件必须留的东西：**地址 / 端口是四种原因共同的先查项**、「重试」这个词（这一跳真的
可以重试）、以及「不消费邀请码」这个唯一站得住的断言；去掉「core 是否在运行」，并显式把超时 /
应答中断收进这一类。

`AdminBindFlow.kt` 的 KDoc 同步去绝对化（三处）：

- `BindError` 总览里 `BeforeBind` 的括注：`/admin/bind/info 之前就失败了，core 什么都没看到`
  → `/admin/bind` 从未发出 …… ticket 一定没被消费；但**不等于**「core 没看到」，所以文案不许
  说「没连上」。
- `BindError.Network` 的 KDoc：列出四种失败，说明文案只说「这次请求没能完成」。
- `enum Stage.BeforeBind`：`core 什么都没看到，重试安全` → 「不消费 ticket ⇒ 重试安全」，
  并注明**不表示**「没连上」。

`AdminBindForm.kt` 的 `adminBindErrorHeadline` KDoc 里「第一跳『确实没连上』」也一并改成
「第一跳只说『这次请求没能完成』」。

### 测试（更新钉子，不删）

- `AdminBindFlowTest.aTransportFailureBeforeBindIsSafelyRetryable` 的断言**全部保留**
  （`BeforeBind` 阶段、下一步含「重试」「地址」、小标题「绑定没有成功」），新文案依然满足；
  只把两处不准确的注释/断言消息（「core 什么都没看到」）改成「ticket 没被消费」，并在 KDoc
  里指向新的文案钉子。
- 新增 `AdminBindFormTest.theBeforeBindCopyNeverClaimsTheCoreIsUnreachable`（用超时这一种形态，
  因为它是「core 明明在」最典型的一种）：标题不含「没连上」「网络不通」、下一步不含
  「core 是否在运行」、但必须含「地址」「重试」「邀请码」。

---

## 真跑输出

测试台：`/root/.hermes/cache/scratch/b8/run14.sh`（`REPO` 已指向本 worktree，编译 + 运行列表
加入 `AdminBindAttemptTest.kt`）：

```
bash run14.sh /tmp/v18 /tmp/t18
```

```
JUnit version 4.13.2
..........................................................................................................
Time: 4.322

OK (106 tests)
```

基线 102 → 106（本批 +4：P2-4 三条、P2-2 一条）。中间每一步都真跑过：

| 状态 | 结果 |
|---|---|
| commit 1 后 | `OK (105 tests)` |
| commit 1 + P2-2 文案/测试 | `OK (106 tests)` |

## 变异

**变异 1**（把 `generateDeviceKeyPair()` 挪回 `flow.bind(...)` 实参，并删掉包住它的那段 `try`）：

```
1) aKeyGenerationFailureIsBeforeBindAndSendsNoRequest(vade.ui.admin.AdminBindAttemptTest)
java.lang.AssertionError: 一个请求都不该发出去 expected:<0> but was:<1>
FAILURES!!!  Tests run: 106,  Failures: 1
```

红在预期的那一条：注入的「生成必然失败」不再生效，真实生成器成功，第一跳真的发出去了 ——
这正是修复要防的那种「以为没发、其实发了」/「说已发出、其实没发」的错位。

（注：只把实参改成 `generateDeviceKeyPair()` 而**保留**那段前置 `try` 是等价代码，仍然绿 ——
变异要删掉前置 `try` 才构成「回到缺陷状态」，上面的结果就是按这个形态跑的。）

**变异 2**（`BeforeBind` 标题改回 `网络不通：没连上 core`）：

```
1) theBeforeBindCopyNeverClaimsTheCoreIsUnreachable(vade.ui.admin.AdminBindFormTest)
java.lang.AssertionError: 超时时 core 是连得上的：网络不通：没连上 core
FAILURES!!!  Tests run: 106,  Failures: 1
```

两次变异后都已还原，最终 `git status` 干净、`OK (106 tests)`。

## 未覆盖 / 做不到的

- **没跑 Gradle**（按纪律）。`AdminBindPage.kt` 这次只动了一个 import（删 `AdminBindCrypto`、
  加 `bindWithFreshFlow`）和删掉搬走的函数体，但**它没有被 JVM 测试台编译过**（Compose 依赖不在
  cp 里）。默认参数 `{ plan -> bindWithFreshFlow(plan) }` 处的可解析性依赖同模块 `internal`
  可见性，风险低但未用编译器验证。
- 页面层（`AdminBindPage.submit` 的 `catch (Throwable)` → `AfterBindSent`）没有单独的测试：
  它现在只兜「两跳之间的意外」，而密钥生成与客户端构造都已被 `bindWithFreshFlow` 自己归类。
