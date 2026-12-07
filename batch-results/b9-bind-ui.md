# B9 · 把 `/admin/bind` 接成可用的 UI（绑定子页 + token 落盘 + adminApi 真接线）

- 分支：`tmp/b9-bind-ui`，基线 `406a0f7`（含 B8 全部成果）
- 代码提交：`117537f`（纯逻辑 + 19 条测试）→ `d783892`（子页 + ProfileScreen 接线）→ `2c5acec`（成功后清空一次性 ticket 与密码）
- 报告：本文件
- 本机**没有跑 Gradle**（无 Android SDK / 无 Compose 依赖缓存）。纯逻辑用 `kotlinc 2.4.20` 真编译、JUnit4 真跑：**OK (19 tests)**。Compose 部分只做了语法级编译检查（见“未验证项”）。

## 改了哪些文件

| 文件 | 新增/改动 | 行数 | 内容 |
| --- | --- | --- | --- |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt` | 新增 | 348 | **不依赖 Compose** 的纯逻辑：`AdminBindForm` / `planAdminBind` / `AdminBindPlan` / 错误与成功文案 / `persistAdminBinding` / `adminTokenProvider` / `isAdminBound` |
| `composeApp/src/commonMain/kotlin/vade/ui/destinations/AdminBindPage.kt` | 新增 | 481 | 「绑定管理面」全屏子页（Compose 薄壳）：三个输入框 + 开始绑定 + 结果块 |
| `composeApp/src/commonMain/kotlin/vade/ui/destinations/ProfileScreen.kt` | 改 | 710 → 770（+76 / −8） | 入口一行、子页挂载、`effectiveAdminApi` 真接线 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFormTest.kt` | 新增 | 497 | 19 条测试（含一条真跑两跳 HTTP 的端到端） |

`git diff --stat` 合计 4 个文件、+1391 / −8。**被删除的 8 行全部是就地替换的目标行**（旧注释、旧 `tokenProvider = { null }`、旧副标题、旧页脚一句话），没有删除任何功能或既有内容。

`AdminBindFlow.kt` / `AdminBindCrypto.kt` / `AdminTokenStore.kt` / `AdminEndpointPrefs.kt` / `AdminClient.kt` **一个字节都没改**（也不需要改签名 —— 见下文“为什么没动 B8 的签名”）。

## T1 · 绑定表单子页

形态与 `AboutPage` / `CoreSwitchPanel` 一致：**全屏子页 + `BackLayer`**（不是弹层、不是第五个 tab）。

- 顶部：返回热区 44dp + 标题「绑定管理面」；提交中**完全不挂 `clickable`**（不是 `enabled=false`：那仍是一个吃掉命中的节点）。
- 三个输入框：邀请链接 / 26 位码、管理面地址、管理员密码。
  - 前两个走 `skin.TextField`（C-09 冻结组件，带 `label` 可访问名）；
  - **密码走 `BasicTextField` + `PasswordVisualTransformation`**：`Skin.TextField` 没有 `visualTransformation` 形参，为一次加参数要动 Skin 接口 + 三套皮肤实现（material / miuix / glass），远超本棒改动面。密码框的颜色 / 圆角 / 描边全部取自公开 token（`surfaceVariant` / `hairline` / `onSurface` / `primary`），三皮肤下不会出现第三种视觉语言。`singleLine = true`（密码里不该有换行）。
- 「开始绑定」：本地校验 → `AdminBindFlow.bind(...)`。
  - 本地校验在 `planAdminBind`（纯逻辑，可测）：`parseBindInput` 分流 → `parseAdminEndpoint` 校验地址 → 空密码。失败时**一个请求都不发**，页面显示「还差一步」+ 原因；
  - 地址非法时的提示直接用 `explainAdminEndpoint(raw)` 的原话——提示与解析器是**同一份规则**，不可能漂移。
- 失败文案按 `BindError` 分成三句：`adminBindErrorHeadline`（发生了什么）+ `adminBindErrorNextStep`（下一步做什么）+ `adminBindErrorDetail`（只有 `Network` / `Protocol` 才给原始 message / code）。**13 种错误标题两两不同**，测试逐条断言，并单独钉住 `InvalidArgument` / `Protocol` / `Network` 三者互不相同。
- 成功文案：`adminBindSuccessTitle(setupRequired)` —— `true` = 「已设置管理员密码，并绑定这台设备」，`false` = 「已验证管理员密码，并绑定这台设备」；副标题 `adminBindSuccessDetail` 给 deviceId + 有效期（`900 秒 → 15 分钟`，非整分整点原样报秒，不做四舍五入）。

## T2 · 落盘 + 真接线

`persistAdminBinding(session, plan)` 的顺序是**先端点、后 token**：

| 中断点 | 结果 |
| --- | --- |
| 端点都没写 | 两个偏好都是空的 → 未绑定（零请求） |
| 端点写了、token 写了一半 | `AdminTokenStore.load()` 缺键返回 `null` → 未授权（零请求） |
| 都写了 | `accessTokenFor(endpoint.baseUrl)` 拿得到 |

写盘失败返回 `AdminBindPersist.NotSaved`，UI 说「core 侧已绑定，但本机没能保存凭据」——**不是**「绑定失败」（core 那边设备已经建好，重试只会再建/再被拒）。测试用 `expires_in = 0` 触发 `AdminTokenStore.store` 的 `require`，断言这一格真的拿不到 token。

ProfileScreen 的接线：

```kotlin
var adminBindingVersion by remember { mutableStateOf(0) }          // 绑定成功 → 自增
val adminEndpoint = remember(adminBindingVersion) { AdminEndpointPrefs.endpoint() }
val effectiveAdminApi = remember(adminApi, adminEndpoint) {
    adminApi ?: HttpAdminApi(
        AdminClient(
            baseUrl = adminEndpoint?.baseUrl ?: ADMIN_BASE_URL_PLACEHOLDER,
            tokenProvider = adminTokenProvider(adminEndpoint),
        ),
    )
}
```

- `adminTokenProvider(endpoint)` = `{ endpoint?.let { AdminTokenStore.accessTokenFor(it.baseUrl) } }`：每次调用重读偏好、**不缓存**，`clear()` / 换地址立刻失效；地址不符返回 `null`（P1-6：旧凭据绝不会发给另一台 core）。
- **诚实未授权态没被破坏**：没有已存 endpoint、或地址与 token 对不上时，`tokenProvider()` 恒 `null`，`AdminClient` 一个请求都不发，baseUrl 仍是 `ADMIN_BASE_URL_PLACEHOLDER` —— 与接线前逐字节同行为。这一点由测试 `theProviderIsHonestWhenNothingIsBoundAndScopedWhenSomethingIs` 钉住（null 端点 / 有地址无凭据 / 绑定后 / 换地址 / `clear()` 五个状态）。
- `AppShell` 对 `ProfileScreen` 不传 `adminApi`（仍是 null），所以生产路径**就是**这条接线，不需要改组合根。

## T3 · 未绑定时的引导

- 「其它」卡新增一行 **「绑定管理面」**，点开就是 T1 的子页（同一个返回栈）。三种状态各一句话，不把「地址存了但没凭据」说成「已绑定」：
  - 已绑定 → `已连接 https://… · 设备 dev_… · 点按重新绑定`
  - 只有地址 → `地址已保存（…），还没有凭据 · 点按绑定`
  - 都没有 → `未绑定 · 技能页 / 记忆页会显示未授权`
- 技能 / 记忆两行的未授权副标题从「点按查看状态」改成 **「需要管理面凭据 · 先去下面「绑定管理面」」** —— 那两行就在新增入口的正上方，指引可执行。
- 绑定成功后 `onBound()` → 版本号自增 → endpoint / AdminApi 重建 → 这一行翻成「已连接 …」、技能页 / 记忆页拿到 Bearer token（`writable` 变 true，副标题跟着变）。

**T3 的边界（诚实说明）**：`SkillsScreen` / `MemoryScreen` **页内**的未授权卡本身没有加按钮 —— 那需要改 `SkillsScreen.kt` / `MemoryScreen.kt`（或给它们加 `onBind` 形参），是第 5、第 6 个文件，超出“最多 4 个文件”的边界。入口放在这两行所在的同一个卡里、同一个返回栈，方向是可达的。

## 为什么没动 B8 的签名

- `AdminBindFlow.bind(host, ticket, password, deviceKeyPair, expectedFp8, scheme, label, hardwareBacked)` 已经够用：`planAdminBind` 把表单拆成 `host` + `scheme` 正好对上。
- URI 路径的 `scheme` 固定 `https`：B8 的默认就是它（core 对非回环管理面强制 TLS）。要连本机的明文管理面，走「只输 26 位码 + 地址框写 `http://127.0.0.1:8444`」，页面上有一句说明。这样**不用复制** B8 里 `isLoopbackHost` 那条安全规则（复制 = 迟早漂移），也不用把 `private` 改 `internal`。

## 真跑的测试

编译（生产，5 个 admin 文件 + 3 个 stub）：

```
0            # error: 计数
```

编译（测试）+ 运行：

```
$ java ... org.junit.runner.JUnitCore vade.ui.admin.AdminBindFormTest
JUnit version 4.13.2
...................
Time: 2.487

OK (19 tests)
```

19 条覆盖：

| # | 测的是 |
| --- | --- |
| 1 | 邀请链接 → `Ready`，host / ticket / fp 逐字来自链接、scheme=https |
| 2 | 裸码 + 地址框 `http://127.0.0.1:8444` → scheme 跟着地址走、`expectedFp8 == null` |
| 3 | 地址缺端口 → 补 8444 |
| 4 | 空输入 / 乱输入 / 25 位码被拒，且「没填」与「填错」文案不同 |
| 5 | 裸码不给地址 → 提示点名地址框 |
| 6 | 非法地址 → 提示 = `AdminEndpointError.message` 原话（两种原因各一） |
| 7 | 空密码两条路都拒，且文案不同（链接里的码不是密码） |
| 8 | 提交按钮可用性只看链接与密码 |
| 9 | `AdminBindForm` / `AdminBindPlan.Ready` 的 `toString` 不含 ticket / 密码 |
| 10 | 13 种 `BindError` 标题两两不同 + 三者分开 |
| 11 | 13 种 `BindError` 下一步两两不同 |
| 12 | 只有 `Network` / `Protocol` 带原始细节；无 code 时不出现「 · 」开头 |
| 13 | `setupRequired` 真/假是两句不同的话（「设置」vs「验证」） |
| 14 | 有效期文案：900→15 分钟、7200→2 小时、45→45 秒、0→未知 |
| 15 | 成功副标题含 deviceId 与有效期，**不含** access/refresh/csrf token |
| 16 | 落盘：token 的 endpoint、绝对过期时间、同址可取 / 异址取不到、三个键真的进 storage |
| 17 | `expires_in = 0` → `NotSaved`，端点写了但 `load() == null`（不是半份凭据） |
| 18 | `adminTokenProvider` 五态：null / 有地址无凭据 / 绑定后 / 换地址 / `clear()` |
| 19 | **端到端**：表单 → `AdminBindFlow` 真走两跳 HTTP（MockEngine 扮演 core，含真 Ed25519 `hello_sig`）→ `persistAdminBinding` → `accessTokenFor(plan.endpoint.baseUrl)` 取回 token；并断言两跳的 URL 与计划里的 baseUrl 逐字一致（`POST https://192.168.1.10:8444/admin/bind/info`、`…/admin/bind`） |

第 19 条是 T2 的关键证据：它证明「表单计划里的 baseUrl」「B8 实际用的 baseUrl」「token 落盘的 endpoint」三者是同一个字符串 —— 差一个字符，`accessTokenFor` 就返回 null，技能页 / 记忆页永远未授权。

## 未验证项（不要当成已验证）

1. **Compose 部分没有编译过**。本机 `~/.m2` 里没有 `compose.foundation` 桌面构件，`AdminBindPage.kt` / `ProfileScreen.kt` 只能做**语法级**检查：用 kotlinc 单独编，过滤掉 `unresolved reference` / 类型推断连锁后**零 error**（即没有大括号 / 记号级别的语法错误），但所有 Compose 符号的解析、`BasicTextField` 重载选择、`skin.TextField(label=…)` 形参都存在性都**未编译验证**，由 CI 的 desktop / Android / Wasm 编译负责。
2. **Android / Desktop / Wasm 运行时未验**。密码框的输入法行为（尤其是 Android 上 `PasswordVisualTransformation` 与 `singleLine`）、Wasm 的 `localStorage` 写入、真实 TLS 握手下的绑定都没跑过。
3. **没有 Compose 层 UI 测试**（例如「点入口打开子页」「密码框不显示明文」）。这类测试要新增 `AdminBindPageUiTest.kt` 或改 `ProfileAdminSubpagesTest.kt`，是第 5 个文件，超出本棒文件上限。
4. `hello_sig` 对 `admin_host` 逐字一致的约束仍在（B8 已知缺口）：URI 里的 `h` 会被 `parseAdminEndpoint` 小写化，若 core 的 `core.admin_host` 含大写字母，验签会失败并报 `Protocol`。属 B8 遗留，本棒未改（也没被授权改）。
5. token 刷新 / 撤销 / 换设备未做（本棒明确不做）；凭据过期后的动作是重新绑定。

## 已知缺口

- **token 落盘未加密**（B8 已知）：桌面 = 用户级 `java.util.prefs`、Android = 应用私有 SharedPreferences、Web = `localStorage`。同机同用户的其它程序能读到。页面底部有一句**对用户明说**的说明，不粉饰。
- **凭据过期没有主动提示**：`AdminTokens.isExpired(now)` 存在，但本棒没有在 UI 上读它（那需要一个时钟来源 + 一次重绑引导，属于刷新那一棒）。现在的表现是 core 回 401 → 技能页 / 记忆页显示未授权 —— 诚实但用户在进页之前不知道。
- **`AdminTokenStore.clear()` 没有 UI 入口**（解除绑定）。PROFILE 页只有「重新绑定」，绑定成功会覆盖旧记录；如果想「彻底断开管理面」，目前只能清偏好文件。下一棒可以给「绑定管理面」那一行加一个两步确认的「解除绑定」。
- **技能 / 记忆页内**没有 `去绑定` 按钮（见 T3 边界）。
- **Scheme 不能从 URI 里选**：邀请链接固定 https。自签证书的 loopback core（`https://127.0.0.1:8444`）在客户端没有 trust-all 通道（B8 也没做），会以 `Network` 失败并给出「检查地址 / 端口」的提示 —— 提示里没有专门点名「自签证书」，这是本棒与 B8 共同的一个文案盲点。


## 审查修订（两处 P1）

依据：上一轮独立审查对 PR #18 的结论（P0 无、两处 P1）。这一节只记这两处怎么修的、为什么这么修、
以及哪一半没有验证。

### P1-1 · 提交中断的回执空洞 → 选 B（保留取消 + 明确回执），并补一条进程级回执

**为什么不是 A（把请求挂到不随组合取消的作用域）。** 这条路上有两处说不通：

1. 它和本文件既有的「一次尝试一个新 flow」相冲。`bindWithFreshFlow` 每次新建 `AdminBindFlow`、在
   `finally` 里 `close()`；把作用域拉长到跨组合，要么让 client 活得比页面长（那是另一个生命周期
   问题），要么取消照旧发生 —— 后者等于 A 的实现里必然又要有 B 的「组合之外存结果」那一半。
2. 更根本的是**它要说一句不真的话**。搭一个页面级 scope 并不会让取消不发生：composable 被回收时
   `DisposableEffect` 里还是要 `cancel()`，`flow.close()` 一样会掐断在途连接。此时客户端对 core
   收没收到一无所知 —— 把这种状态呈现成「还在跑、可能会成功」是假装掌握了自己并不掌握的信息。

所以选 B：取消照旧（结构化并发），缺的那一半（回执）补上。但审查原话的「写进 `notSaved` 类状态」
如果只落在 `remember` 里，**缺陷会原样复现** —— 中断恰恰发生在页面离开组合的那一刻，组合状态跟着
一起被回收。于是实现分两层：

- **纯逻辑（`admin/AdminBindForm.kt`，本机真跑测试）**
  - `adminBindInterruptHeadline()` = 「绑定被中断，结果未知」
  - `adminBindInterruptDetail()` —— 说清「core 可能已经用掉邀请码、登记了设备，而本机没有 token」；
  - `adminBindInterruptNextStep()` —— 「不要直接重试（码可能已用掉，再点只会得到『码已用过』这种
    误导人的报错）。先到 core 管理面确认设备列表：已登记就删掉那台设备、回 core 取新链接；确认
    没登记才可以用同一个码重试」；并说明这条提示何时消失；
  - `AdminBindInterruptReceipt`（`mark` / `isPending` / `clear`）—— **进程级**标记，与页面同进程，
    页面重新进组合时读它当 `interrupted` 的初值。用 `object` 的形式与仓内 `ThemeController` /
    `AdminTokenStore` 一致，KDoc 写明只主线程读写、不落盘。
- **薄壳（`destinations/AdminBindPage.kt`）**
  - `scope.launch` 里一个 `settled` 标志：拿到 `BindResult`（成功或一次真失败）才置 true；
  - `finally` 不再只把 `submitting = false`：`if (!settled)` → `AdminBindInterruptReceipt.mark()` +
    `interrupted = true`。页面还在组合里就立刻画出三段话；页面已经随取消没了（中断的常态）就靠
    进程级回执在下次进页时读回；
  - `CancellationException` 仍然 `throw` 重抛，不吞掉；
  - 重新提交 / 绑定成功时 `clear()`（文案里对用户明说了这一点）。

**诚实边界（也写进 KDoc）**：回执**不落盘**，进程被杀 / app 重启后丢失。要跨重启记得，得在偏好里
记一条「上次绑定中断」并在启动时回收 —— 独立的一件事，本棒没做，报告不替它圆场。

### P1-2 · 密码框 IME 类型 → 已补 `keyboardOptions`

- 先按任务书查仓内既有写法：`grep -rn "KeyboardOptions(" composeApp/src/commonMain` **零命中**
  （全仓 `.kt` 也没有），没有可跟的本地约定；于是按版本选形参 —— `build.gradle.kts` 钉
  `org.jetbrains.compose` **1.12.0**（Jetpack Compose 1.9 系），`autoCorrectEnabled` 是 1.7+ 的
  形参、旧的 `autoCorrect` 已废弃，所以用新名。包路径与形参名已对官方 API 参考
  （`androidx.compose.foundation.text.KeyboardOptions`、`ui.text.input.KeyboardType/ImeAction`）核对。
- 取值：`KeyboardType.Password` + `autoCorrectEnabled = false` + `ImeAction.Done`。`Done` 的理由：
  密码框是本页最后一个输入框，单行框里回车只该意味着「输完了」，默认的 `Next` 会把焦点丢到无处。
- `SecretField` 的 KDoc 补了一段：`PasswordVisualTransformation` 只改**显示**、管不到**键盘**，
  所以必须单独钉输入类型，否则 Android 弹普通文本键盘（联想栏照猜、输入法照改）。

提交：
- `3f10920 fix: 密码框补 keyboardOptions（Password 键盘 + 关自动纠正 + Done），不再只靠圆点遮挡`
- `b96a153 fix: 绑定被中断时留下「结果未知」回执，不再只把提交态改回可点`（含 3 条新测试）

### 真跑测试（原文）

纯逻辑线（`admin/AdminBindForm.kt` + 既有 B8 四文件 + 三个 stub）：

```
$ java -cp ...K2JVMCompiler... -cp "$CP" -d /tmp/v \
    AdminBindForm.kt AdminBindFlow.kt AdminBindCrypto.kt AdminEndpointPrefs.kt AdminTokenStore.kt \
    stub/vade/ui/skin/Preferences.kt stub/vade/ui/admin/AdminJson.kt stub/vade/ui/protocol/Http.kt -nowarn
（error 计数：0）

$ java -cp ...K2JVMCompiler... -cp "$CP:/tmp/v:junit:kotlin-test:kotlin-test-junit" -d /tmp/t \
    AdminBindFormTest.kt IsolatedPreferencesTest.kt stub/vade/ui/skin/Preferences.kt -nowarn
（error 计数：0）

$ java -cp "/tmp/v:/tmp/t:$CP:junit:hamcrest:kotlin-test:kotlin-test-junit" \
    org.junit.runner.JUnitCore vade.ui.admin.AdminBindFormTest
JUnit version 4.13.2
......................
Time: 3.488

OK (22 tests)
```

19 → 22 条，新增的三条都只碰纯逻辑：

| # | 测试 | 钉的是什么 |
|---|---|---|
| 20 | `anInterruptedAttemptNeverReadsLikeAPlainFailure` | 三段不空且互不相同；标题含「中断」+「未知」；全文不出现「绑定失败」；标题不与 13 条 `BindError` 标题撞句；正文点名「邀请码」可能已被用掉；下一步含「不要直接重试」+「管理面」+「确认」 |
| 21 | `theInterruptCopyCarriesNoCredentials` | 三段回执不含 ticket / 密码 / 管理面地址 |
| 22 | `theInterruptReceiptOutlivesThePageThatRecordedIt` | `clear`（默认 false）→ `mark`（true）→ 重复 `mark`（仍 true）→ `clear`（false）：回执能活过组合、也能被清掉 |

### 只能靠 CI 验的

`AdminBindPage.kt` 的 Compose 部分本机仍然编不了（无 Compose 构件）。做法与上一轮一致：把
`AdminBindPage.kt` 放回 `admin/` 的已编译产物里一起编，只剩 Compose 符号的 `unresolved reference`
和由它派生的类型推断连锁。这一轮做了**改前 / 改后的错误分量化对比**，避免「错误数变了是不是我
改坏了」这种只能靠猜的判断：

| | 错误条数 | 错误类别 |
|---|---|---|
| 改前 `aa43b3e` | 204 | 6 类：unresolved / cannot infer(type) / opt-in / no parameter with name / receiver mismatch / cannot infer(value) |
| 改后 `b96a153` | 222 | **同样 6 类，无新增类别** |

新增的 18 条 unresolved 逐个核对过，只有 `KeyboardOptions` / `KeyboardType` / `ImeAction` 三个
新 Compose 符号及其连锁；`vade.ui.admin.*` 一个都没有（说明新 import 与 `AdminBindInterruptReceipt`
这一侧真的能解析）。

因此下面三件**仍然没有验证**，交给 CI 与真机：

1. `KeyboardOptions(autoCorrectEnabled = …)` 在 desktop / Android / Wasm 三端都编得过（形参在
   Compose 1.9 存在，已对官方 API 参考核对，但本机无法编译证明）；
2. `BasicTextField` 加了 `keyboardOptions` 之后的重载选择与形参顺序；
3. 真机行为：Android 上弹密码键盘 / 联想栏不再出现 / 自动纠正关闭；`ImeAction.Done` 时回车收起
   键盘；以及「中断回执」卡片（`SectionLabel` + `GroupCard` + `skin.colors.warning`）的实际观感。

## P2 修订

依据：第二轮审查（P0 无，两处 P1 已确认关闭，其余 P2）。这一节只修其中**用户可见**的那一条，
外加它带出的一处文案 / 注释不准确。

### P2-1 · 中断回执没有关闭方式（提交按钮置灰时用户清不掉）

**缺陷。** 上一轮（P1-1）给「绑定被中断，结果未知」加了进程级回执
`AdminBindInterruptReceipt`，但清除点只有两个：`AdminBindPage.kt` 里**重新提交**时 `clear()`，
以及（隐式）任意一次绑定成功。而回执存在的场景恰恰是「页面被重新打开」：这时是一个新组合，
表单是空的（`AdminBindForm(host = initialHost)`，invite / password 均为空）→
`adminBindReadyToSubmit` 为 false → 「开始绑定」**置灰**。于是用户：

- 点不了重新提交 → 那条 `clear()` 走不到；
- 而回执卡上的文案还写着「这条提示会在下次点『开始绑定』…消失」—— 一句做不到的承诺；
- 结果：卡片一直挂在页面上，直到进程重启。

**修法。** 回执卡里加一个轻量动作「我已确认，清除这条提示」（`skin.Button` +
`BtnStyle.Text`，与 `MemoryScreen` / `SkillsScreen` 的「返回」同一个文字按钮形态；Touch target
仍由 skin 保证 44dp）。点击做两件事，缺一不可：

| 动作 | 为什么 |
|---|---|
| `AdminBindInterruptReceipt.clear()` | 下一次进组合的初值（`remember { mutableStateOf(isPending()) }`）读的就是它 |
| `interrupted = false` | 这一次组合的显示条件（`if (interrupted)`），不置 false 卡片不会立刻消失 |

**为什么没有新加 `dismiss()`。** 建议里提到可以加 `AdminBindInterruptReceipt.dismiss()`。没加：
状态只有一位布尔值，`dismiss()` 的体会与 `clear()` 逐字相同，两个名字会各自漂移出一套语义。
所以三处（我已确认 / 重新提交 / 成功后不再 mark）共用 `clear()`，KDoc 列清三个调用点与理由。
`clear()` 幂等，按钮连点、与重新提交撞在一起都不会出错。

**为什么不改成「回执自动过期」。** 过期时间是在猜用户什么时候看完管理面；而这条回执的正确
归宿是用户**处理完**（确认过设备列表），不是「过一会儿」。显式出口才是诚实的。

### P2-2 · 「下次点开始绑定会消失」是不完整的说法（文案与注释）

清除点其实是三个，原文只写了一个，且在被置灰按钮的场景下还写错了。改为：

- `adminBindInterruptNextStep()` 结尾：「这条提示在三种时机消失：点下面的『我已确认』、重新点
  『开始绑定』、或任意一次绑定成功。」
- `AdminBindInterruptReceipt` 的 KDoc 新增「三个清除点（缺一个就清不掉）」一节，写明第 1 条
  （我已确认）是**唯一不依赖重新提交**的出口，并说明「成功」不需要额外再 `clear()`（提交那一刻
  已清，成功路径不会再 `mark()`）—— 不改这句的话，注释会声称一处不存在的调用。
- `AdminBindPage` 类 KDoc 的「中途离开 ≠ 什么都没发生」补上这个出口及其必要性。

### 真跑测试（原文）

纯逻辑侧动了 `AdminBindForm.kt`（文案 + 注释），新增一条测试钉「不重新提交也能清掉」以及
「文案真的点名了这个出口」。

```
$ java -cp "/tmp/v:/tmp/t:$CP:junit:hamcrest:kotlin-test:kotlin-test-junit" \
    org.junit.runner.JUnitCore vade.ui.admin.AdminBindFormTest
JUnit version 4.13.2
.......................
Time: 2.735

OK (23 tests)
```

22 → 23 条，新增一条：

| # | 测试 | 钉的是什么 |
|---|---|---|
| 23 | `theReceiptCanBeClearedWithoutResubmitting` | `mark` → `clear`（= 按「我已确认」，全程无表单输入、无 `submit()`）→ `isPending()` 为 false；重复 `clear` 无副作用；再 `mark` 仍能记（不是一次性锁）；`adminBindInterruptNextStep()` 含「我已确认」；空表单 `adminBindReadyToSubmit` 仍为 false（回执没有顺手改动可提交性） |

### 只能靠 CI 验的

`AdminBindPage.kt` 的 Compose 部分本机仍编不了（classpath 里没有 Compose 构件）。沿用上一轮的
**错误分量化对比**，确认这次改动只多了「本来就有的那类错误」：

| | 错误条数 | 错误类别 |
|---|---|---|
| 改前 `fbe7537` | 222 | 7 类（unresolved / cannot infer(type) / cannot infer(value) / opt-in / no parameter with name / receiver mismatch / …） |
| 改后（工作区） | 225 | **同样 7 类，无新增类别** |

新增的 3 条全在新增的那段代码行上，且都是 `Box` / `Modifier` / `BtnStyle` 的 `unresolved
reference` —— 这三个符号在本文件里本来就已经 unresolved（`Modifier` 21 处、`Box` 5 处、第 368
行的 `vade.ui.skin.BtnStyle.Secondary` 同款）。`vade.ui.admin.*`（含 `AdminBindInterruptReceipt`）
一条新增错误都没有。

仍然**没有验证**、交给 CI 与真机：

1. `skin.Button(style = BtnStyle.Text)` 在三端编译通过、并按文字按钮（透明底 + accent 文字）
   渲染；
2. `Box(Modifier.testTag(...))` 包住按钮后，`ADMIN_BIND_INTERRUPT_DISMISS_TAG` 在 UI 测试里可定位；
3. 真机观感：回执卡里多出一个 44dp 高的文字按钮，与 `GroupCard` 内的三段话间距是否仍然协调。
