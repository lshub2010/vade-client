# B1+B2 客户端接入 admin API（0.2.0）

状态：**代码完成，未编译验证**（本机 aarch64 容器无 Android SDK / 不能跑 Gradle）。

分支 `tmp/b1-client-admin`，基线 `vade-client main@38dab0d`。

## 交付

全部为**新增文件**，未修改任何既有文件（集成留给后续棒次）。

| 文件 | 行数 | 内容 |
|---|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminClient.kt` | 227 | Ktor 3.6.1 客户端：`baseUrl` + 可注入 `tokenProvider` + 可注入 `HttpClient`；统一 `Authorization: Bearer`；错误映射 `AdminResult`（Ok/Unauthorized/Forbidden/NotImplemented/Failure）；`toString()` 只输出 `hasToken`，异常文案中 token 替换为 `***` |
| `.../ui/admin/AdminApi.kt` | 141 | `AdminApi` 接口 + `HttpAdminApi`：skills list/get/patch/approve/reject/rollback；memory list/promote/archive/restore；路径参数编码 |
| `.../ui/admin/AdminModels.kt` | 407 | `@Serializable` DTO + 手写 `KSerializer` |
| `.../ui/destinations/SkillsScreen.kt` | — | 技能页：列表 + pending 审核队列 + approve/reject/rollback/启停；Loading/Empty/Failure 三态；401/403/501 独立分支；只读时写操作整块不组合 |
| `.../desktopTest/.../admin/AdminClientTest.kt` | 158 | `ktor-client-mock` 行为测试 |
| `.../desktopTest/.../admin/SkillsScreenStateTest.kt` | 235 | 状态机测试 |

## DTO 对账（逐条对 core 返回，非自编）

| DTO | core 证据 |
|---|---|
| `SkillSummary` | `core/vade/admin/skills.py:89-103`（`_summary()`） |
| 技能列表外壳 `{"items": [...]}` | `skills.py:208` |
| `SkillDetail` | `skills.py:259-268` |
| 历史行 `{"revision","bytes"}` | `skills.py:139` |
| 写操作成功体（PATCH/approve/rollback 返回 summary，reject 返回 `{"ok":true}`） | `skills.py:281,304,328,317` |
| `MemoryItem` | `core/vade/admin/memory.py:143-156`（`_view()`） |
| 记忆列表外壳 `{"items":[...],"next_cursor":...}` | `memory.py:226-229` |
| promote/archive/restore 返回 `{"ok":bool}` | `memory.py:248,260,270` |

服务端多出的键（`created_by`、`sha256` 等）由 `ignoreUnknownKeys` 吸收；DTO 只声明客户端真正会读的字段，未返回字段带默认值——避免一个可选键缺失就把整页打成解析失败。

## 关键发现（推翻 0.2.0 计划 B1 的前提）

计划里写「token 来源走既有配对产物」。**这在当前 core 上不成立**：

| 面 | cookie / 凭据 | 证据 |
|---|---|---|
| 数据面（会话） | `__Host-ac_ui` | `core/vade/transport/server.py:676` |
| 管理面 | `Bearer <access token>` 或 `__Host-ac_admin` | `core/vade/admin/app.py:66,970-977` |

两套**独立 SessionStore**。把 UI cookie 当 Bearer 发出去必然 401（已由本棒代码的 `Unauthorized` 分支覆盖该场景）。

因此 `AdminClient` **没有伪造 token 来源**：`tokenProvider` 由组合根在设备绑定（`/admin/bind` 或 `/admin/api/login`）后注入；`null` → `Unauthorized`，正好落在 B1 出口要求的「无 token 明确态」。

**新增 admin token 的持久化属于「设备绑定」棒次，不在本棒范围。**

## 另一条契约事实

本仓**没有应用 `kotlin("plugin.serialization")`**（`composeApp/build.gradle.kts` 只有 ktor 的 serialization 依赖，无插件）。为不修改构建文件，DTO 保留 `@Serializable` 注解但使用显式手写 `KSerializer`（`wireSerializer`），不依赖代码生成。

## 静态验证（已做）

- `tree_sitter_kotlin` 解析 6 个新文件 → **0 ERROR**（期间真实修掉一个 bug：KDoc 里 `` `/admin/api/*` `` 提前闭合块注释，已改为 `/admin/api/…`）
- import 存在性脚本 → 无缺失符号；另 grep 确认 `platformHttpClient`、`BtnStyle`、`VadeIcons.Waiting/Empty/Failed`、`skin.shapes.xs`、`skin.colors.surfaceVariant/onSurfaceVariant/error`、`EmptyStateCard/GroupCard/SectionLabel/UiText`
- `javap` 核对 Ktor 3.6.1：`HttpMethod.Patch`、`request(HttpClient,String,...)`、`setBody`、`method` setter、`encodeURLPathPart`、`encodeURLParameter` 均存在
- 括号/花括号平衡：6 个文件全为 0

## 未验证（必须靠 CI）

- **未编译**：本机无 Gradle/Android SDK。
- **测试未运行**：`AdminClientTest` / `SkillsScreenStateTest` 均未执行。
- 不确定点：
  - `AdminClientTest` 假设 MockEngine handler 抛出的异常原样冒泡；若 Ktor 包装并改写 message，`***` 断言需调整。
  - `@Serializable` 在无插件下只是惰性注解，真正解析走手写 serializer。
  - `AdminClient` 默认 `platformHttpClient()` 会创建带 WebSockets 的平台 client，调用方负责 `close()`。

## 已知未覆盖

`AdminApi` 未加 `health()`，虽然计划 B1 出口提到 `/admin/api/health`。留给集成棒次。

## 下一步（集成棒次）

1. 组合根注入真实 token（设备绑定后持久化，不得明文落盘/落日志）
2. `SkillsScreen` 接入导航（当前是独立 Screen，未挂到 shell）
3. `AdminClient` 生命周期（谁创建、谁 `close()`）
4. 推 CI 真编译
