# B8 · `/admin/bind` HTTP 流程（不含相机扫码）

- 分支：`tmp/b8-bind-flow`，基线 `main@b1e5d72`
- 代码提交：`be79804`（主实现）→ `e8520b4`、`df55717`、`df9b9bb`、`393a8f1`（编译/测试修正；`df55717` 是并行 CI 修复对 `epochNowSeconds` 可见性的改动）
- 报告提交：`65934dc` + 本文件的后续更新
- 本机**没有跑 Gradle**（无 compileSdk 37 / 无 Gradle 依赖缓存）。但用 `kotlinc 2.4.20` + 真实依赖 jar 做了一次 JVM 编译，并用 JUnit4 跑了测试：**45/45 通过**（细节见“本地编译与运行”）。Gradle 三端编译（Android / Desktop / Wasm）仍由 CI 首次执行。

## 交付内容

| 文件 | 内容 |
| --- | --- |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindFlow.kt` | `BindUri` / `parseBindUri` / `parseBindInput` / `normalizeTicket` / `BindInput` / `BindError` / `BindResult` / `BindSession` / `AdminBindFlow.bind()` |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminTokenStore.kt` | `AdminTokens` + `AdminTokenStore`（`Preferences` 四键存储） |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFlowTest.kt` | 45 个行为测试（MockEngine，不起 socket） |
| `batch-results/b8-bind-flow.md` | 本报告 |

没有修改任何既有文件；`git status --short` 在报告提交前只剩本报告。

## 流程（对着 core 逐行实现）

1. **输入分流** `parseBindInput(text)`
   - 先按 `vade://bind?h=…&fp=…&t=…&v=1`（`core/vade/admin/setup.py:301`）解析成 `BindUri`；
   - 失败再按 26 字符 ticket 归一化，返回 `BindInput.TicketOnly`；
   - 两者都不是 → `null`。
2. **`POST /admin/bind/info`**
   - header `x-bind-ticket: <26 字符>`，body `{}`，`Content-Type: application/json`；
   - 不加 `Origin`；`Host` 由 Ktor 从 URL 自动填（等于 URI 的 `h`）；
   - 解析并校验 7 个必需字段：`core_pub`(32B b64) / `fp8`(16 hex) / `kex_pub`(32B) / `challenge`(32B) / `setup_required`(bool) / `expires_at`(number) / `hello_sig`(64B b64)。
3. **指纹钉**：URI 路径下 `fp` 必须等于响应里的 `fp8`，否则 `BindError.FingerprintMismatch`，**不再发第二个请求**。手输 ticket 没有 `fp`，跳过比对（见“已知缺口”）。
4. **封包**：`AdminBindCrypto.buildBindPayload(fp8 = info.fp8, ticket, password, deviceKeyPair, challenge = info.challenge, kexPub = info.kex_pub, ts = nowSeconds(), label, hardwareBacked)`。AAD 的 fp8 / challenge / kex_pub 全部来自 info 响应，不是 URI —— core 用的是 `ctx.identity.fp8` 与本次 hello 的 `kex_public`（`bind.py:315-334`）。
5. **`POST /admin/bind`**：body 为 `{ticket, eph_pub, nonce, ct}`（外层明文，标准 base64；由 `BindPayload.toJsonObject()` 生成），不重复带 `x-bind-ticket`。
6. **解析响应**：`device_id` / `label` / `access_token` / `refresh_token` / `expires_in` / `csrf_token` → `BindSession`；`refresh_jti` / `mode` 忽略。

`HttpClient` / `Json` / 时钟全部构造注入；默认 `platformHttpClient()`。`AdminBindFlow.close()` 关闭注入的 client。

## 错误映射

`BindError` 每个成员对应一个明确的下一步：

| core 码 | HTTP（schema/errors.json） | `BindError` |
| --- | --- | --- |
| `BIND_UNAUTHORIZED` | 401 | `Unauthorized` |
| `BIND_CLOCK_SKEW` | 400 | `ClockSkew` |
| `BIND_DEVICE_LIMIT` | 409 | `DeviceLimit` |
| `BIND_SETUP_LOCKED` | 423 | `SetupLocked` |
| `BIND_KEY_UNSUPPORTED` | 400 | `KeyUnsupported` |
| `OVERLOADED` | 429 | `Overloaded` |
| `AUTH_FAILED` | 401 | `AuthFailed` |
| `ORIGIN_MISMATCH` | 403 | `OriginMismatch` |
| `BIND_FINGERPRINT_MISMATCH` | 409（客户端侧判定） | `FingerprintMismatch` |
| 传输异常 | — | `Network(message)` |
| 契约不符 / 本地前置条件 | — | `Protocol(code, message)` |

- 先看 body 的 `code`，再用 HTTP 状态兜底（401/423/429）；未知码保留在原 `Protocol.code` 里。
- 本地校验（ticket / scheme / fp8 / password / 设备密钥形状 / host）全部在**第一个请求之前**完成，失败是 `Protocol`，零请求。

## token 存储

`AdminTokenStore`（`object`，走 `vade.ui.skin.Preferences`，与 `AdminEndpointPrefs` 同一注入方式）：

- 键：`vade.admin.bind.deviceId` / `.accessToken` / `.refreshToken` / `.expiresAt`（四个是一份记录）。
- `store(session, nowSeconds = …)` 写**绝对**过期时间 `now + expires_in`（避免冷启动“续命”）。
- `load()` 四个键缺一/空白/非数字 → `null`（写了一半的记录不当有效会话）。
- `accessToken()` 走 `load()`，可直接作为 `AdminClient(baseUrl, tokenProvider = AdminTokenStore::accessToken)`。
- `clear()` 删四个键。
- `BindSession` / `AdminTokens` 都显式覆盖 `toString()`，token/CSRF 输出 `<redacted>`。
- 已知限制：`Preferences` 三端都是**明文**（java.util.prefs / SharedPreferences / localStorage），加密落盘属于后续批次。

## 测试覆盖（45 条）

- **URI 解析（11）**：合法 URI、首尾空白、可选 `tls` 参数、缺 `h/fp/t/v`、`v=2/0/01/空/one`、fp8 15/17 位/非 hex、大写 hex 规范化、ticket 25/27 位/`0`/`O`/标点、无端口补 8444、IPv6 方括号、非法 host、重复参数、非 bind URI。
- **`normalizeTicket`（6）**：小写转大写、空格/连字符、`0/O/1/I` 拒、标点拒、长度拒、幂等。
- **手输 ticket（2）**：`parseBindInput` 接受裸 ticket；`parseBindUri` 不把裸 ticket 当 URI。
- **bind 成功（4）**：两请求的顺序/URL/方法/`x-bind-ticket`/`Content-Type`/无 `Origin`/body 形状；用**服务端 X25519 私钥 + `AdminBindCrypto.openEnvelope` 反向解包**，断言 `alg=p256`、`password`、`ts`（注入时钟）、`label`、`hardware_backed=false`、`device_pub` 是 65B `0x04` 点且等于本次生成的公钥、`sig` 是 64B 且 low-S；另测 ticket-only（`expectedFp8=null`）、非法 scheme / 非法 ticket 零请求。
- **错误映射（10）**：五个必需码各一条 + `OVERLOADED` / `AUTH_FAILED` / `ORIGIN_MISMATCH` / 未知码保 code / 指纹不符不发第二请求。
- **Network / Protocol（3）**：engine 抛异常 → `Network` 且消息保留、200 但 info 缺字段 → `Protocol`、200 但 bind 响应缺 token → `Protocol`。
- **不外泄（2）**：`BindSession.toString()` / `AdminTokens.toString()` 不含 token 原文。
- **TokenStore（7）**：四键写入 + 绝对过期、读回相等、过期边界、缺键读 null、坏 expiry 读 null、clear 删键、空 store clear。

## 静态自检（本机实际跑过的）

1. **`{}` / `()` / `[]` 平衡**：三文件全部 `balance=0, min=0`（去字符串/字符/注释后统计）。
2. **仓内 import 符号 grep**：`platformHttpClient`、`Preferences`、`InMemoryPreferenceStore`、`IsolatedPreferencesTest` 全部命中；`AdminBindCrypto` 的 12 个被引用符号、`AdminEndpoint.SCHEME_*`、`parseAdminEndpoint` 全部存在。第三方 API 均在本仓已有用法：`MockEngine`/`TextContent`、`Base64.Default.decode`、`JsonPrimitive.boolean/long`、带 message 的 `assertIs`。
3. **每个 `@Test` 后紧跟 `fun`**：45 个 `@Test`，0 个违反。
4. **新测试在类内**：文件只有一个 `class AdminBindFlowTest`，最后一个非空字符是类的 `}`；45 个测试全在该类里。
5. **`= runBlocking { … }` 的末句**：逐个人工 + 脚本核对，全部以 `assertEquals` / `assertTrue` / `assertFalse` / `assertNull` / `Unit` 收尾；`assertIs` 作为末句的用例都显式补了 `Unit`。

## 本地编译与运行（不是 Gradle）

在 `/root/.hermes/cache/scratch/b8` 用 `kotlin-compiler-embeddable 2.4.20` 直接调用 `K2JVMCompiler`：

- **main**：编译 `AdminBindFlow.kt`、`AdminTokenStore.kt`、`AdminBindCrypto.kt`、`AdminEndpointPrefs.kt`。其中 `AdminBindCrypto` / `AdminEndpointPrefs` 是**仓库原文**；只有 `Preferences`（interface + InMemory + object，签名与 `Preferences.kt` 一致）、`AdminJson`（`Json { ignoreUnknownKeys = true }`，与 `AdminClient.kt` 一致）、`platformHttpClient`（body 换成 `NotImplementedError`）三个符号用了签名相同的 stub，因为真实文件拖进 Compose/三端 actual。
- **test**：同一编译器 + `-Xfriend-paths` 编译 `AdminBindFlowTest.kt` + `IsolatedPreferencesTest.kt`。
- **运行**：JUnit4 `JUnitCore`，结果 `OK (45 tests)`，耗时约 3s。
- 依赖来自 `/root/.m2`（Ktor 3.6.1、coroutines、serialization）与本机下载的 cryptography 0.6.0 / ktor-client-mock 3.6.1。JDK 21，P-256 / X25519 走 JDK provider。
- **没有覆盖**：Gradle 的 Android / Wasm 目标、`commonTest` 之外的源集、真实的 `platformHttpClient`。这些仍需 CI。

### 这轮真编译/真运行发现并修掉的问题

1. `AdminTokenStore.store` 的默认参数引用了一个文件级 `private` 的时钟函数 → `Cannot access 'fun epochNowSeconds(): Long': it is private in file`。已改为共享的 `internal fun epochNowSeconds()`（并行 CI 修复提交 `df55717` 先做了可见性调整，最终 `393a8f1` 收敛为单一函数）。
2. 测试最初从 `HttpRequestData.headers` 读 `Content-Type`，但 Ktor 把它放在 `OutgoingContent.contentType` 上 → `assertEquals("application/json", null)` 失败。`contentTypeOf()` 现在先读 body 的 contentType、再退回 header。
3. 45 条测试从“只有静态检查”变成**真实执行通过**，包括 X25519 反向解包与 low-S 断言。

## 本棒明确没做 / 已知缺口

- **相机扫码**：本仓零相机/二维码依赖。输入只有“粘贴 URI”与“手输 ticket”，ticket 字母表排除 `0/O/1/I` 本身就是为手输设计的。
- **`hello_sig` 验签未做**：需要 Ed25519 verify，B7 只提供 P-256 签名。当前信任锚是 URI 的 `fp` 与 info 的 `fp8` 比对；**手输 ticket 路径没有指纹可钉，只剩 TLS**。这是已知缺口，报告不掩饰。
- **UI 未接**：本棒只提供流程 API；页面、进度态、错误文案留给下一棒。`scheme` 默认 `https`（core 对非 loopback 强制 TLS）；loopback 明文 core 需要调用方传 `scheme = "http"`。
- **token 刷新 / 撤销未做**：`/admin/api/token/refresh` 需要设备签名。
- **未改** `AdminClient.kt` / `AdminApi.kt` / `AdminModels.kt` / `ProfileScreen.kt` / `AdminEndpointPrefs.kt` / `AdminBindCrypto.kt`。

## 上 CI 时值得先看的点

1. `AdminBindFlowTest` 的 `MockEngine` 断言依赖 `setBody(String)` 落成 `TextContent`（本仓 `MemoryScreenStateTest` 已有同样用法）；Content-Type 从 `OutgoingContent.contentType` 读，已按 MockEngine 的实际行为修正。
2. `AdminEndpoint` 的 host 规范化会把 `h=core.local` 补成 `core.local:8444`；若 core 的 `core.admin_host` 不带端口且监听 443，Host 头会变成 `core.local:8444` 而被 `ORIGIN_MISMATCH` 拒 —— 这属于“URI 的 h 必须与 core 配置一致”，不是本层能猜的。
3. `parseInfo` 严格校验 `core_pub` 32B / `hello_sig` 64B；若 schema 骨架与实现漂移，会得到 `Protocol` 而不是静默继续。
4. 本地编译用的是 JVM 目标；Wasm 上 `kotlin.time.Clock` / `Base64` 的可编译性有仓内先例（`SessionRowMapping` / `AdminBindCrypto`），但三端真编译仍以 CI 为准。
