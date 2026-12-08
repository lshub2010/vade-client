# b22 · VadeClient 真竞态：状态先 `Connected`、transport 后赋值

- worktree：`/root/HermesWorkspace/vade-client-wt/b22-rc`
- 分支：`tmp/b22-race`，基线 `2343142`
- 不跑 Gradle；验证用本地 kotlinc harness（见 §6）

## 1. 结论

CI 那条随机的

```
VadeException(code=UNAVAILABLE, message=not connected (state=Connected))
    at VadeClient.rpc(VadeClient.kt:702) → sessionDelete
```

不是 flaky：`runLoop` 把 `_state.value = Connected` 写在 `transport = newTransport` **前面**，
两行之间被抢占时读者看到「已连接」而 `transport` 仍是 `null`。已改为先发布 transport、再发布状态；
`rpc` 的文案也改成不暗示因果，另加一条能抓住该顺序回归的测试。

## 2. 改动（`composeApp/src/commonMain/kotlin/vade/ui/protocol/VadeClient.kt`）

### 改前（原 468-471）

```kotlin
            attempt = 0
            lastConnectFailure = null
            _state.value = VadeConnectionState.Connected   // ← 先放状态
            transport = newTransport                        // ← 后放 transport
```

### 改后（现 476-495，节选）

```kotlin
            attempt = 0
            lastConnectFailure = null
            // 发布顺序不能反：先 transport、后 Connected。……（见源码注释）
            transport = newTransport
            _state.value = VadeConnectionState.Connected
```

注释里写清了三件事：失效机理（谁会读到矛盾）、release 顺序的可见性论证、以及
「这不等于 `Connected ⇒ transport` 恒非 null」（拆线方向另有一个窗口，见 §4）。

### `rpc`（现 717-731）

```kotlin
    private suspend fun rpc(method: String, paramsJson: JsonElement, timeoutMs: Long): JsonElement {
        // 读不到 transport 是一件事，`state` 是另一件事 —— 不要把两者拼成一句因果话。
        val t = transport
            ?: throw VadeException(
                VadeException.TRANSPORT_CLOSED_CODE,
                "transport is gone (state=${_state.value})",
            )
```

只陈述「没有 transport」+ 状态快照，不再说「没连上」。

## 3. `transport` 的声明与内存可见性

`VadeClient.kt:291-292`：

```kotlin
    @Volatile
    private var transport: VadeTransport? = null
```

**已经是 `@Volatile`，无需新增。** 评估：

- 写侧同一协程内顺序是 `transport`（volatile 写）→ `MutableStateFlow.value = Connected`
  （内部 volatile/原子写）。两个 volatile 写的 program order 保证：读侧先观察到 `Connected`，
  再读 `transport` 时一定能看到非 null —— 这正是 reorder 前缺的那半段。
- 唯一残留风险是读侧两次读取本身的时序（先读 state 再读 transport），那属于读者语义；
  我们保证的是「看到 Connected 时 transport 已发布」，不是「之后永远不消失」（拆线会清空）。
- 反方向（先写状态、后写 transport）**不能**靠 `@Volatile` 救：volatile 只保证单变量可见性，
  不保证「A 可见 ⇒ B 已写」。所以顺序是唯一修法。

## 4. T2 核实：拆线方向的顺序（只核实，未改）

清 transport 的位置只有 3 处：`close():423`、`runLoop:510`（`=== newTransport` 守卫）。状态改到
非 `Connected` 的位置：`443`（factory 不可用 → `Closed`）、`457`（`Connecting`）、`460`
（`Reconnecting`）、`430`（`close()` → `Closed`）。

核实结果：

- **`close()`**：423 `transport = null` → 430 `Closed`。清 transport 在前，状态在后。✔
- **`runLoop` 每轮失败路径**：510 清 transport → 511 `failPending` → 下一轮 443/457/460 才改状态。
  任务是这么描述的、代码也是这样——「先断后通知」的方向没被破坏。✔
- 但由此得到的事实是：**拆线方向存在一个合法窗口**（510 清 transport → 下一轮 457/460 才改状态），
  期间 `state` 仍是 `Connected` 而 `transport` 为 `null`。此时 rpc 仍会抛 UNAVAILABLE，消息是
  `transport is gone (state=Connected)` —— **这句话是真的**（transport 确实没了，state 是陈旧快照），
  与本 bug（状态撒谎说「已连上」、transport 却不存在于任何时刻）性质不同，因此**不改**。

若后续要消灭这个窗口，正确的方向是把「状态 + transport」合成一个不可变快照（`AtomicReference<Session>`
或在同一把锁下更新两者），而不是再调换两行顺序 —— 那既超本任务范围，也会改动
`Reconnecting(attempt, delayMs)` 的时序（会让退避 delay 被重复计算）。

## 5. T4 测试：方案 A（可行，已落地）

- 生产侧新增 `VadeClient.kt:295-301`：

```kotlin
    /**
     * **只给测试用**（`internal` → 同模块的 `desktopTest` 可见，客户端外部拿不到）。
     * ……验证 runLoop 的发布不变式「`state == Connected` ⇒ `transport != null`」。
     * 不改任何行为，也不暴露 transport 本身。
     */
    internal fun transportIsPublished(): Boolean = transport != null
```

  算不算测试后门：`internal` 在 Kotlin 里是**模块**可见性，客户端（外部 module）拿不到；
  Gradle 里 `desktopTest` 是 `desktopMain` 的 associated compilation（friend paths），
  和生产 API 面完全隔离；KDoc 已写明「只给测试」。不加它就只能靠概率撞窗口（方案 B），
  而那个窗口只有一个 volatile 写那么宽，B 基本撞不到。故接受 A。

- 测试：`VadeProto2ContractTest.kt:277-334`
  `connectedIsNeverVisibleBeforeTransportIsPublished`，50 轮。关键是**不能挂起**：
  用 `FakeTransportFactory.gateAttempt(1)` 把 `connect()` 卡在门口 → 起一个
  `Dispatchers.Default` 上的**热轮询**线程盯着 `state` → 放行 → 它成为「第一次看到 Connected 的读者」，
  那一刻读 `transportIsPublished()`。之后再走一帧 `sessionDelete`（与 CI 那条红的调用形状一致）。
  `awaitConnected` 的挂起/恢复太慢，会稳定错过该窗口；热轮询才抓得住。

## 6. 验证（真实执行，非 Gradle）

`run14.sh` 只编 `ui/admin` + 4 个 admin 测试，**覆盖不到 `ui/protocol`**。所以另写了本地 kotlinc harness：

- `/root/.hermes/cache/scratch/b8/compile_b22.sh` — 编 `commonMain/.../protocol/*.kt`（11 个文件，
  排除 `VadeHttpClient.kt` 的 expect/actual，用 `stub/vade/ui/protocol/VadeHttpClientStub.kt`
  以 CIO 引擎替代；desktop 的 OkHttp 引擎 jar 不在 `cp.txt`）→ 再以
  `-Xfriend-paths=<main out>` 编 `FakeTransport.kt` + `VadeProto2ContractTest.kt`（复刻 Gradle 的
  associated test compilation，正是它让 `internal` 在建制里可见）→ JUnitCore 跑。

结果：

| 场景 | 结果 |
|---|---|
| 修复后，`VadeProto2ContractTest` | **OK (47 tests)**，连跑 5 次全绿，约 1.7-2.4s |
| 变异（顺序改回「状态先、transport 后」，只改 `/tmp/b22mut` 的副本） | **FAILED**，`Tests run: 47, Failures: 1`，连跑 4 次全红，命中在第 1-4 轮 |
| 变异失败消息 | `java.lang.AssertionError: round 4: 第一次看到 Connected 时 transport 还没发布 — rpc 会抛 UNAVAILABLE，消息还会写成 state 与 transport 自相矛盾的样子` |

harness 脚本：`/root/.hermes/cache/scratch/b8/compile_b22.sh`、`/root/.hermes/cache/scratch/b8/mutate_b22.sh`。

### 同步改的两处（避免 CI 因文案变化红）

- `RealCoreE2ETest.kt:561`：`"not connected" in err.message` → `"transport is gone" in err.message`
  （该 E2E 断言旧文案；文案变了必须跟着改，否则是我引入的红）。
- `ProfileThreeStateTest.kt:280`：注释里的旧文案同步更名。

## 7. 只能靠 CI 的部分

- 真实 `KtorTransportFactory`/真实 core 下的行为：本地 harness 用的是 `FakeTransport`。
- `RealCoreE2ETest.wrongPortFailsFastWithClearErrorAndNoPythonAtAll`（改过的断言）需要真 core，
  本地没跑；`VadeProto2ContractTest` 全量已在本地跑过。
- 那条原本随机红的 `sessionDeleteRoundTripDecodesOk`：竞态消除后应稳定绿，但「CI 若干轮不再出现」
  只能由 CI 观测。
- KMP 多平台编译（wasmJs/android）没在本地验证；改动只涉及常见语法 + `internal`，风险低。

## 8. 交付清单

| 文件 | 改动 |
|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/protocol/VadeClient.kt` | T1 顺序反转 + 注释；T2 结论写进注释；T3 文案；T4 `internal transportIsPublished()` |
| `composeApp/src/desktopTest/kotlin/vade/ui/protocol/VadeProto2ContractTest.kt` | 新增 `connectedIsNeverVisibleBeforeTransportIsPublished` + 3 个 import |
| `composeApp/src/desktopTest/kotlin/vade/ui/e2e/RealCoreE2ETest.kt` | 失败消息断言跟随新文案 |
| `composeApp/src/desktopTest/kotlin/vade/ui/destinations/ProfileThreeStateTest.kt` | 注释跟随新文案 |
