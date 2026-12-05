# B4 客户端 skill.proposed 提案徽标与收件箱（0.2.0）

状态：**代码完成，未编译验证**（本机不能跑 Gradle，无 JVM 编译链）。已做 tree-sitter-kotlin 解析、括号平衡与符号 grep，见下。

分支 `tmp/b4-skill-proposed`，基线 `main@2c977c1`（已含 B1/B2/B3）。

## 问题

`skill.proposed` 在客户端此前**只解码、零渲染**：

- `VadeEvents.kt:1188` 定义 `SkillProposed`，`:1275` 在 `when` 里解码；
- `composeApp/src/commonMain/kotlin/vade/ui/{destinations,shell}/` 对 `SkillProposed` **零命中**。

后果：模块自进化提出的技能提案永远不会出现在界面上，卡在 pending。本棒只做「事件 → 未读计数器 → 顶栏徽标」这一段，审核动作仍复用 B2 已有的 `SkillsScreen` pending 队列（未重写）。

## 交付

| 文件 | 类型 | 行数 | 内容 |
|---|---|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/admin/SkillProposalInbox.kt` | 新增 | 82 | 纯状态收件箱：去重、上限、未读数 |
| `composeApp/src/commonMain/kotlin/vade/ui/shell/SkillProposalBadge.kt` | 新增 | 102 | 数字徽标（44dp 触摸目标）+ `ingestProposal` 纯桥 |
| `composeApp/src/commonMain/kotlin/vade/ui/shell/TopBar.kt` | **修改（仅新增）** | +11 / -0 | 两个末尾可选参数 + 一个插入块 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/SkillProposalInboxTest.kt` | 新增 | 167 | 10 个行为测试（覆盖验收列的 8 条） |

未改动：`RealSessionSource.kt`、任何事件循环、`SkillsScreen.kt`、core、CI、构建文件。未接线到 `AppShell`/事件派发——按任务交接给集成棒次。

## 契约对账（照 core，不自编）

| 面 | 证据 |
|---|---|
| 载荷 5 字段 `name / origin / revision / base_revision / status` | `VadeEvents.kt:796-815` 的 `SkillProposedPayload`（直接复用，不复制 DTO） |
| 事件类型 | `VadeEvents.kt:1188` `SkillProposed(seq, coalesced, payload, sessionId)` |
| 发送点 | `core/vade/events/deliver.py:805 emit_skill_proposed()` |
| 订阅门禁 | `core/vade/events/subscribe.py:49` — `ADMIN_TOPICS = {"skill.proposed"}`，仅 `ui|admin` 角色 |
| 审核队列 | B2 `SkillsScreen.kt` 的 pending 队列 + approve/reject（未改动） |

## 状态机语义（代码内实现）

### 去重：同一 `name` = 同一件待办

- 首次出现 → 返回 `true`、`unreadCount + 1`、追加到 `items` 末尾；
- 同 `name` 再来 → **覆盖 payload**（保留原位置）、返回 `false`、`unreadCount` **不变**；
- 已读之后同 `name` 再来 → 仍返回 `false`、保持已读（不会一次重试把徽标刷回未读）。

### 上限：丢最旧

`capacity`（默认 50）用尽后，插入第 N+1 条时淘汰**最早进入**的条目。`unreadCount` 不是独立计数器，而是 `entries.values.count { it.unread }` —— 淘汰的若未读，未读数自动下降，与 `items` 永不分叉。

### resolve / markAllRead

- `markAllRead()`：全部置已读，条目保留（仍可在审核队列里操作）；
- `resolve(name)`：该条离开收件箱（批准/拒绝后调用），未读数随之减少。

## TopBar 改动逐行说明（改前 / 改后）

**1) import（第 40 行，新增 1 行）**

```diff
 import vade.ui.UiText
+import vade.ui.admin.SkillProposalInbox
 import vade.ui.component.liquid.BandRamp
```

**2) 签名（末尾追加两个带默认值的参数；既有调用点零改动）**

```kotlin
// 改前
    connection: ConnectionStatus? = null,
) {
// 改后
    connection: ConnectionStatus? = null,
    proposals: SkillProposalInbox? = null,
    onOpenProposals: () -> Unit = {},
) {
```

`proposals = null` 时**不组合任何节点**，所以 `AppShell.kt` 与 5 处桌面测试的现有 `TopBar(...)` 调用逐字节不变。

**3) Row 内插入块（在 ConnectionBadge 之后、actions 之前）**

```kotlin
// 改前
                if (connection != null) {
                    Spacer(Modifier.width(4.dp))
                    ConnectionBadge(status = connection, compact = compactConnection)
                }
                if (actions != null) actions()
// 改后
                if (connection != null) {
                    Spacer(Modifier.width(4.dp))
                    ConnectionBadge(status = connection, compact = compactConnection)
                }
                if (proposals != null && proposals.unreadCount > 0) {
                    Spacer(Modifier.width(4.dp))
                    SkillProposalBadge(count = proposals.unreadCount, onClick = onOpenProposals)
                }
                if (actions != null) actions()
```

`ConnectionBadge` 的分支、`Spacer`、`compactConnection` 判据**一行未动**；新增块是并列的 `if`，两者互不影响（可同时显示）。

**4) KDoc：仅新增 3 行 `@param`**（无删除）。

## 徽标规则

| 条件 | 表现 |
|---|---|
| `proposals == null`（默认） | 不组合任何节点 |
| `unreadCount == 0` | 不组合任何节点（不是透明隐藏） |
| `1..99` | 数字，`skin.colors.error` 药丸 + `onError` 文字，20dp 高 |
| `> 99` | `99+` |
| 点击 | `onOpenProposals()`（44dp 触摸目标，视觉药丸 20dp 居中） |
| 读屏 | `"技能提案待审核 N 条"`（`semantics(mergeDescendants = true)`） |

testTag：`vade.shell.topbar.proposals`（`TopBarProposalsTag`，internal，供后续 UI 测试取节点）。

**重组责任**：`SkillProposalInbox` 是纯数据（任务要求不依赖 Compose），集成棒次需把它放进 `mutableStateOf` 或用版本号 state 自增，否则徽标不会自动刷新——已写进 `TopBar` 的 `@param proposals` KDoc 与 `SkillProposalInbox` 类 KDoc。

## 测试（10 个，`SkillProposalInboxTest`）

1. 空 inbox → `unreadCount == 0`、`items` 空
2. 一条提案 → `1`、返回 `true`
3. 同 `name` 重复 → 仍 `1`、返回 `false`、最新 revision/baseRevision 生效
4. `markAllRead()` 后同 `name` 再来 → 仍 `0`（不复活）
5. 不同 `name` → `2`
6. `markAllRead()` → `0`，`items` 仍 2 条
7. `resolve(name)` → 只该条不再计数，其余保留
8. 超 `capacity` → 丢最旧 `a`，`items == [b, c]`，`unreadCount` 与 `items` 一致
9. 超上限时淘汰已读条目 → 未读只剩新来的 `c`（`1`）
10. `ingestProposal`：`SkillProposed` → `true` 且入箱；`ModuleStatus` → `false` 且零变化

## 静态检查清单（已做，全部通过）

- `tree_sitter_kotlin` 解析 4 个文件：`ERROR` / `MISSING` 节点 = **0**
- 自定义括号平衡扫描（跳过字符串 / 字符 / 行注释 / 块注释）：4 个文件 **OK**
- 符号 grep 确认存在：
  - `SkillProposedPayload`（`VadeEvents.kt:797`）、`SkillProposed`（`:1188`）、`ModuleStatus`（`:1174`）
  - `UiText(text, size, weight, color, maxLines)`（`UiText.kt:24-33`）
  - `SkinShapes.pill`（`Skin.kt:366`）、`SkinColors.error` / `onError`（`Skin.kt:292-293`）
- `git diff --name-status`：**无 `D`**（仅 TopBar 的 `M` + 3 个 untracked 新文件）
- 现有 `TopBar(...)` 调用点（`AppShell.kt` + 5 处测试）全部使用 ≤ 现有参数个数的命名/位置参数 → 追加默认参数不破坏签名

## 未做 / 交接

- **未编译、未运行测试**（本机约束）。以上仅为静态验证。
- **未接线**：`ingestProposal` 尚未插入 `handleEvent` 的 `when`，`AppShell` 尚未传 `proposals`/`onOpenProposals`——属集成棒次，函数与文档已就位。
- 徽标 UI 渲染未做 Compose UI 测试（本棒只要求行为测试）；testTag 已留。
