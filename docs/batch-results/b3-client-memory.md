# B3 客户端记忆页（0.2.0）

状态：**代码完成，未编译验证**（本机不能跑 Gradle，无 Android SDK / JVM 编译链）。

分支 `tmp/b3-client-memory`，基线 `main@cfb97ec`（已含 B1+B2 的 admin 客户端与技能页）。

## 交付

全部为**新增文件**；`AdminApi.kt` **未改动**（B1 已把 4 个 memory 方法写全且签名够用）。

| 文件 | 行数 | 内容 |
|---|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/destinations/MemoryScreen.kt` | 638 | 记忆页 + 纯状态机 `MemoryController` + 操作可用性矩阵 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/MemoryScreenStateTest.kt` | 369 | 12 个行为测试（状态机 + MockEngine 线缆） |

## 契约对账（照 core，不自编）

| 面 | 证据 |
|---|---|
| 6 条路由（list / stats / get / promote / archive / restore） | `core/vade/admin/memory.py` `build_routes()` 返回表；`PATCH` 不注册（C-08 声明 405） |
| 列表 query：`q, layer, namespace, status, from, to, limit, cursor` | `memory.py` `list_memory()` 的 `query` dict |
| 列表返回 `{"items", "next_cursor"}` | `list_memory()` 的 `JSONResponse` |
| `MemoryItem` 12 字段 | `memory.py` `_view()` |
| promote / archive / restore → `{"ok": bool}` | 三个 handler 的返回 |
| archive 的 `reason` **必填**、≤300 字符 | `_text()`：非 str / 空白 → `INVALID_ARGUMENT`；>300 → `INVALID_ARGUMENT` |
| **无 edit 端点**（AC-46） | 路由表无 PATCH/edit；本页没有任何改正文的控件 |

> 注：本仓工作树里没有 `core/`（客户端仓），契约按 `Vade-wt/b10-prerelease/core/vade/admin/memory.py` 核对，与任务书给的行号一致。

## 操作可用性矩阵（代码内实现，可测）

纯函数 `canPromoteMemory` / `canArchiveMemory` / `canRestoreMemory`：

| status | promote | archive | restore |
|---|---|---|---|
| staging | ✅（layer=session） | ✅ | ❌ |
| active | ✅（layer=session） | ✅ | ❌ |
| archived | ❌ | ❌ | ✅ |
| superseded | ❌ | ❌ | ❌ |

`layer=global` 一律不可 promote（已全局，没有「晋升」语义）。状态机在调用 API 前还会再查一次矩阵与 `readOnly`，不满足即直接 return，零请求。

## 行为覆盖（12 个测试）

1. 空列表 → `MemoryPhase.Empty`（不是 `Content(emptyList())`）
2. 有数据 → `Content`，条目原样保留
3. `archive` 的 reason trim 后进 `AdminApi.archiveMemory`
4. 空白 reason → **零请求** + `MEMORY_ARCHIVE_REASON_REQUIRED_TEXT`（含输入框确认路径）
5. 矩阵：4 status × 3 操作 = 12 条断言，另加 global 层两行
6. 矩阵禁用项 → 三个写操作调用计数全 0
7. 只读（无 token）→ 三个写操作 + 归档确认全部零请求
8. 筛选真的进 `MemoryQuery`（`null` ≠ 空串）
9. 401 / 403 / 501 三个独立失败面；403 切只读且不丢列表
10. 操作中 403 → 切只读、保留 Content
11. **线缆级**：`MockEngine` 断言 `POST /admin/api/memory/{id}/archive` 的 JSON body 含 `reason`（不是 `{}`）
12. 时间戳：0 → 「时间未知」，秒/毫秒都格式化

## 静态检查清单（已做，全部通过）

- `tree_sitter_kotlin` 解析 2 个新文件：`has_error = false`，`ERROR/MISSING = 0`
- 括号平衡：braces 0 / parens 0 / brackets 0（两文件）
- import 存在性：14 个项目符号全部 grep 到声明
  - `UiText` / `AdminApi` / `AdminResult` / `MemoryItem` / `MemoryQuery` / `VadeIcons` / `BtnStyle` / `LocalSkin`
  - `MEMORY_*` 常量 / `MemoryController` / `MemoryFailure` / `MemoryPhase` / `can{Archive,Promote,Restore}Memory` / `memoryTimeLabel`（均为本文件定义，测试 import 到）
- 复用符号 grep：`SectionLabel`（ActivityScreen.kt:344，同包 internal）、`EmptyStateCard` / `GroupCard`（GroupCards.kt:78/52）、`Skin.TextField`（Skin.kt:100 + MaterialSkin.kt:168）、`Skin.ListItem` / `Skin.Button`
- 无 `material3` 直接 import（C-09 守卫）
- 无「编辑正文」控件：`TextField` 只在归档理由一处出现
- `git diff --name-status HEAD`：空；未跟踪文件仅 2 个新增（无 `D`）
- `AdminApi.kt` 未改：`git status` 无该文件

## 未验证 / 不确定点（必须靠 CI）

- **未编译**：本机无 Gradle / Android SDK，`MemoryScreen.kt` 与测试都未过编译器。
- **测试未运行**：12 个测试只有静态审阅。
- 线缆测试假设 Ktor 3.6.1 把 `setBody(String)` 落成 `TextContent`（`request.body as? TextContent`）；若引擎换成别的 `OutgoingContent`，该断言要改成读取字节。
- `created_at` 单位契约未写明：`_view()` 原样透出 `meta.created_at`。实现按「> 10^11 视为毫秒，否则秒」兜底；若 core 实际是别的单位，`memoryTimeLabel` 需要按契约修正（只影响展示）。
- 页面未挂到 shell 导航（与 B2 的 `SkillsScreen` 一致，集成留给后续棒次）；本棒不造路由。
- 只读态判定依赖 `api.writable`（= `AdminClient.hasToken`）+ 运行期 401/403；无 token 时列表也会 401，页面最终落在 `Failure(Unauthorized)`，这是预期。
- promote 的 `layer=session` 限制是 UI 语义约束；core 的 `admin_promote` 本身不校验层，若产品希望 global 也能 promote，只需改 `canPromoteMemory`。

## 下一步

1. 组合根把 `MemoryScreen` 挂到导航。
2. CI 真编译 + 跑这 12 个测试。
3. 若 core 的 `created_at` 单位确有契约，按契约替换 `memoryTimeLabel` 的兜底逻辑。
