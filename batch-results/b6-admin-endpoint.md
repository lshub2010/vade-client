# b6 · 管理面地址输入 + 持久化 + 校验（AdminEndpointPrefs）

分支 `tmp/b6-admin-endpoint`，基线 `main@5faafe2`。本棒只做**地址**，不接线（未改
`AdminClient.kt` / `AdminApi.kt` / `ProfileScreen.kt` / `Preferences.kt`，未删任何既有内容）。

## 交付物

| 文件 | 内容 |
| --- | --- |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminEndpointPrefs.kt`（新增，313 行） | `AdminEndpoint` / `AdminEndpointError` / `AdminEndpointParse` / `parseAdminEndpoint` / `evaluateAdminEndpoint` / `explainAdminEndpoint` / `AdminEndpointPrefs` |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminEndpointPrefsTest.kt`（新增，350 行） | 34 个 `@Test`：解析形态、拒绝清单、持久化往返、不猜、`clear`、`baseUrl` 形状、构造校验 |

提交：`59f7258`（实现）、`638b81e`（测试）。

## 形状

```kotlin
data class AdminEndpoint(val scheme: String, val host: String, val port: Int) {
    val baseUrl: String   // "scheme://host:port"，无尾斜杠
    val isSecure: Boolean // scheme == "https"
    companion object { SCHEME_HTTP, SCHEME_HTTPS, DEFAULT_SCHEME = "http", DEFAULT_PORT = 8444, MIN_PORT, MAX_PORT }
}

fun parseAdminEndpoint(raw: String): AdminEndpoint?          // 无效 = null，不抛
fun evaluateAdminEndpoint(raw: String): AdminEndpointParse    // Valid / Invalid(reason: AdminEndpointError)
fun explainAdminEndpoint(raw: String): String?                // 一行可直接显示的提示

object AdminEndpointPrefs {
    const val KEY_ADMIN_ENDPOINT = "vade.admin.endpoint"
    fun endpoint(): AdminEndpoint?      // 读 + 解析，不合法当没存过
    fun storeEndpoint(e: AdminEndpoint) // 只写 e.baseUrl
    fun clear()                         // 删键
}
```

- 规则**只有一处**：`parseAdminEndpoint` 是 `evaluateAdminEndpoint` 的薄壳，`explainAdminEndpoint`
  也读同一个结果。失败原因是 `AdminEndpointError` 枚举（8 条，`message` 即 UI 文案），不是拼出来的
  字符串 —— 与 `SourceConfig` 的「错误用类型表达」同一条纪律。
- 构造即校验：`init { require(...) }` 拦 `ftp://` / 空 host / 端口 0，`copy()` 也造不出非法对象。
  输入侧不走异常（返回 `null`），两者分工在 KDoc 里写明。
- 存储复用既有 `Preferences`（`PreferenceStore` 窄口），写法照 `AppearancePrefs`：键常量 + 解码 +
  编码。**没有新建存储层，没有碰三端 actual。**

## 解析规则（`parseAdminEndpoint`）

接受（先 `trim`；内部空白一律拒绝）：

| 输入 | 结果 |
| --- | --- |
| `192.168.1.10:8444` | `http://192.168.1.10:8444` |
| `http://192.168.1.10:8444` | 同上 |
| `https://core.example:8444/` | `https://core.example:8444`（单个尾斜杠容忍） |
| `core.local:8444` | `http://core.local:8444` |
| `core.local` | `http://core.local:8444`（缺端口 → 8444） |
| `HTTPS://core.local:8444` | scheme 大小写不敏感 |
| `[::1]:8444` | `http://[::1]:8444`（IPv6 必须带方括号，方括号保留） |

拒绝（全部返回 `null`，附 `AdminEndpointError` 原因）：空串/纯空白、内部空白、`host:abc`、
`host:8444x`、`host:+8444`、`host:`（**不**补 8444）、`host:0`、`host:70000`、超长数字、
`http://:8444`、`:8444`、`8444`（纯数字 host = 端口写忘了地址）、`/admin`、`?x=1`、`#frag`、
`ftp/ws/wss/file://`、`http:/h:8444`（半个分隔符）、`user:pass@host:8444`（无凭据字段，不静默丢弃）、
`::1:8444`（未加括号的 IPv6 与 `host:port:port` 无法区分）。

几个刻意的决定：
- **`host:` ≠ `host`**：前者是漏填（`MissingPort`），后者才是「用默认 8444」。把两者混起来就是
  「静默补默认值」那类谎。
- **纯数字 host 拒绝**：`8444` 拼成 `http://8444:8444` 是凭空捏出来的地址；`127.0.0.1` 含点，不受影响。
- **host 字符集为白名单**（字母/数字/`.`/`-`/`_`，含 IDN 字母），不做 punycode 转换、不规范化大小写与
  尾点 —— 不做「看起来更整齐」的改写。
- 单个尾斜杠是唯一容忍的路径字符（浏览器地址栏复制形态）；`//`、`/admin` 一律拒绝。

## 持久化

- 只存 `AdminEndpoint.baseUrl`（规范形态），因此不存在「用户写 `HTTP://Host:8444/` 来回变」。
- `endpoint()` 读出来**重新解析**：手改的、旧版本写的、现在不合法的值一律当没存过（`null`），
  且**不改写**用户数据（测试钉住 snapshot 不变）。
- `clear()` 写 `null` 真删键（`InMemoryPreferenceStore.write(null)` = remove），不是写空串。

## 静态自检（按任务书三条）

1. **括号平衡**（`python3` 计数）：
   - 实现：`{` 38 / `}` 38，`(` 119 / `)` 119。
   - 测试：`{` 46 / `}` 46，`(` 236 / `)` 236。
   - 方括号 34/33 与 10/9 的差 1 **都在字符串/注释里**：实现里是 `startsWith("[")` 与字符 `']'`
     加上 KDoc 的 `` `[` / `[]` ``；测试里是 `parseAdminEndpoint("[")`。逐行核对过，无代码级未闭合。
2. **import 符号在仓内可 grep 到**：
   - 实现只有 `import vade.ui.skin.Preferences` → `Preferences.kt:48`（`object Preferences`）。
   - 测试的 `vade.ui.skin.InMemoryPreferenceStore` → `Preferences.kt:32`；`vade.ui.skin.Preferences` → 同上；
     `kotlin.test.{Test,BeforeTest,AfterTest,assertEquals,assertFailsWith,assertFalse,assertNotNull,assertNull,assertTrue}`
     → `kotlin.test` 标准库（仓内 `DraftStoreTest` / `IsolatedPreferencesTest` 已在用同一组）。
3. **不引用不存在的东西**：实现零第三方 API，只用 `kotlin.text` / `kotlin.Char` 的
   `trim/any/all/isWhitespace/isLetterOrDigit/indexOf/substring/lowercase/endsWith/dropLast/isEmpty/
   startsWith/toIntOrNull/takeIf/let/require`；没有 `kotlinx.serialization`、没有 Ktor、没有平台 API
   （所以 commonMain 三端都能编）。枚举 `AdminEndpointError` 的 8 个条目已核对：声明 ↔ 使用一一对应，
   无「用了没声明」，8 条 message 互不相同且非空（脚本核过）。

另外用等价的 Python 镜像把上表 43 个输入向量跑了一遍，结果与测试里的期望逐条一致（这不是 Kotlin 编译，
只用来核对**规则表本身**没有手滑）。

## 未编译验证

**未编译验证，等 CI。** 本机没有 Android SDK / Gradle 项目环境（按任务书要求也未尝试 `./gradlew`），
Kotlin 侧只做了上面的静态检查与规则向量核对；首次真编译在 CI。风险点集中在语法层面而非语义层面
（枚举 + sealed + `require` 都是最普通的写法）。

## 测试怎么跑

```bash
./gradlew :composeApp:desktopTest --tests 'vade.ui.admin.AdminEndpointPrefsTest'
```

用例隔离：`@BeforeTest` / `@AfterTest` 各换一份 `InMemoryPreferenceStore`（`Preferences.store` 的
`internal set` 同模块可见），断言不写开发机真实偏好；`clearRemovesTheKey` 还断言 `snapshot()` 为空。
