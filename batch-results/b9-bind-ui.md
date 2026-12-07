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
