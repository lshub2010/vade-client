# 第 8 棒 · 接真 core 数据源（5 个 RealXxxSource）

分支 `tmp/r8-real`，基线 `7dc19ec`，**代码提交 `6fd5ff8`**（`feat: 五个页面接真 core 数据源（重构第 8 棒）`），本报告随后一个 `docs:` 提交。
未 push、未切分支。

## 结论

五个页面的数据缝各有一个真实现，全部落在新目录 `composeApp/src/commonMain/kotlin/vade/ui/pages/real/`：

| 文件 | 内容 |
|---|---|
| `RealSessionsSource.kt` | `session/list`（游标分页）+ `session/group.list` → `SessionsState`；同时实现 `SessionGroupActions`（assign / update / delete） |
| `RealActivitySource.kt` | `task/list` → `ActivityState` |
| `RealCapabilitiesSource.kt` | `ui/modules`（`ModuleCatalog`）→ `CapabilitiesState` |
| `RealSkillsSource.kt` | 管理面 `GET/PATCH /admin/api/skills*` → `SkillsState` |
| `RealMemorySource.kt` | 管理面 `/admin/api/memory*` → `MemoryState` |
| `RealSources.kt` | 统一构造入口 `RealSources` + `rememberRealSources()` + `RealCoreLink`（连接窄口）+ 两条共用的分类小工具 |

改动的既有文件只有四个接线点：`ui/app/VadeApp.kt`（新增 `realSources` 形参）、
`desktopMain/Main.kt`、`androidMain/MainActivity.kt`、`wasmJsMain/main.kt`。
数据源接口签名、状态类型、`build.gradle.kts` 一个字没改。

## 连接层还在（先按任务书 grep 了一遍）

```bash
$ ls composeApp/src/*/kotlin/vade/ui/data/
# commonMain 里有 RealSessionSource.kt / PairingStore.kt / SourceConfig.kt / ModuleCatalog.kt …
$ grep -rn "VadeClient(" composeApp/src/commonMain/kotlin/vade/ui/data/
composeApp/src/commonMain/kotlin/vade/ui/data/RealSessionSource.kt:252:  val created = VadeClient(config, connectFactory())
```

所以**不是**「连接层被删、只做 Source」那种情况：`RealSessionSource`、`PairingRuntime`、
`SourceConfig.sessionSourceFromEnvironment()`（env / intent extras / URL query 三端同一套解析）、
`AutoConnectingSessionSource`（懒连接 shim）、`AdminClient` / `AdminEndpointPrefs` /
`AdminTokenStore` 全在。本棒因此做了**完整接线**，没有把「重建连接层」留给第 9 棒。

## 每个 Source 的映射表

### 1. 会话 — `RealSessionsSource`

| core 字段（来源） | 状态字段 | 说明 |
|---|---|---|
| `session/list.session_id` | `SessionItem.id` | 空串行直接丢（不编 id） |
| `session/list.title`（`string\|null`） | `title` | `null`/空白 → 「（无标题）」，与旧投影 `sessionRowToSummary` 同一句 |
| —— | `preview` | **恒空**：`session/list` 是轻列表，没有正文；宁可不画摘要那行，不编一句话 |
| `session/list.updated_at` | `updatedAt` + `updatedLabel` | 标签复用全仓唯一一份 `relativeLabel(updatedAtMs, nowMs)` |
| `session/list.unread`（`0\|1`） | `unreadCount` | 契约就是 0/1，不是「未读数」，原样投影 |
| `session/list.pinned_at != null` | `pinned` | 契约没有布尔字段，置顶是「时间戳在不在」 |
| `session/list.archived_at != null` | `archived` | 同上；归档行单独拉一页（见下） |
| `session/list.group_id`（`string\|null`） | `groupId` | `null` = 未分组，进 `sessionsGroups` 的兜底桶 |
| —— | `isDraft` | 只有 `newSession()` 的占位行是 `true` |
| `session/group.list.group_id / name / icon / color` | `SessionGroup.id / title / iconName / colorHex` | 组顺序 = 记录顺序，未分组永远排最后（`sessionsGroups` 既有规则） |
| `session/group.assign` 回包 `group_id` | 行的 `groupId` | 用 **core 回显**的 membership，不是我们发出去的值 |
| `session/group.update` 回包 `group` 行 | 组记录 | 同上，用回显的 `name/icon/color` |
| `session/group.delete` 回包 `unassigned` | —— | 本地同步：删记录 + 成员 `groupId = null`（只删组不删会话，行一条不少） |

分页：`limit = 50`（复用 `SESSION_LIST_PAGE_LIMIT`），游标不前进或到 20 页仍不终止 → `PROTOCOL_MISMATCH`（复用 `SESSION_LIST_MAX_PAGES`）。

归档行：第二遍带 `archived = true` 拉**一页**并入同一列表（页面行上的归档徽标才有真对象）。只拉一页是刻意的 —— 归档区不是本页主数据集，为它翻 20 页会拖慢首屏；且这一遍失败**不算整页失败**（老 core 对未知筛选值回 NOT_FOUND 时不能把会话列表打成错误横幅）。这条限制写在这里，不假装拉全了。

`newSession()`：`link.client()` 确保连接 → `RealSessionSource.createSession()`（`ui/attach(session_id=null)`，core 铸 id）→ **立刻**插一条 `isDraft = true` 的占位行并发布 → 再做一次 best-effort 重读把 core 的真标题/时间换进来。重读失败保留占位行（`isDraft` 会告诉界面它还没被权威列表接管），不把刚建好的会话从屏上抹掉。

### 2. 活动 — `RealActivitySource`

| core 字段（`task/list`） | 状态字段 | 说明 |
|---|---|---|
| `task_id` | `id` | 空串行丢掉 |
| `name` | `title` | 缺失退 `summary`，再退 `task_id`（三者都是 core 原话） |
| `kind` + `state` | `summary` | 「子代理 · 状态 running」——四态是压缩过的，**状态原词**留在行上可核对 |
| `state` | `status` | `queued`/`waiting_approval`→Queued；`running`/`cancelling`→Running；`completed`→Completed；`failed`/`cancelled`/未知→Failed |
| `started_at` | `timeLabel` | `relativeLabel` |
| `elapsed_ms` | `durationLabel` | 运行中「已运行 2 分 04 秒」，已结束「耗时 51 秒」；`<=0` 不出标签 |
| —— | `sessionTitle` | **恒空**：`task/list` 不带会话标题，不拿 session_id 冒充标题 |
| —— | `toolCount` / `steps` | 恒 `0` / 空表：计数与每一步都在 `task/log_tail` 里，列表页每行一次 RPC 不可接受 |
| `state = failed/cancelled/unknown` | `failureReason` | 说清是哪个状态终止的 + core 是否标了可重试；`unknown` 明说「本客户端不认识这个状态」 |

`TaskState.UNKNOWN` → `ActivityStatus.Failed`（未完成就是未完成，绝不画成成功）。

### 3. 能力 — `RealCapabilitiesSource`

| core（`ui/modules` → `ModuleDeclaration`） | 状态字段 | 说明 |
|---|---|---|
| `instance_id`（空则 `module_id`） | `CapabilityModule.id` | 一个模块可有多个实例，instance 才是稳定标识 |
| `display_name` | `title` | 原样 |
| —— | `kind` | 恒 `Integration`：清单里的是外部模块（MCP / 插件） |
| `version`（`string\|null`） | `version` | `null` → 空串（页面写「版本未报」） |
| `online` | `available` | `false` 时附一句「core 报告该模块当前离线（online = false）」 |
| `pages[]` | `pageCount` | 声明的页面数 |
| —— | `description` / `permissions` | 清单里没有这两个字段 → 恒空，不编 |

状态映射：`ModuleCatalogState.Loading → Loading`；`Ready(empty) → Empty`（core 明说 0 个模块，不是失败）；`Ready(n) → Loaded`；`Failed(error) → Failed(message = error.label, retryable = 分类是否可重试/需重连, unsupported = error.capabilityMissing)`。

订阅方式：`snapshotFlow { moduleCatalog?.state }`。`ModuleCatalogState` 是 snapshot state 不是 Flow，组合外只有 `snapshotFlow` 能收到通知；它同时跟踪外层的 `moduleCatalog`（连接后 loader 才出现），所以「先组合、后连上」能推到界面（否则能力页永远停在 Loading）。

### 4. 技能 — `RealSkillsSource`

| core（`skills.py` `_summary()`） | 状态字段 | 说明 |
|---|---|---|
| `name` | `id` **与** `title` | core 没有显示名字段：名称就是标题，不编中文名 |
| `description` | `description` | 原话 |
| `status` + `available` | `status` | `active`/`disabled`/`pending`/`stale`→同名；`available = false` **压过** status；未知 status → `Unavailable` 且原因里保留原词 |
| `origin` | `origin` | 原样（`manual` / 提案来源…） |
| `revision` | `revision` | 整数原样 |
| `unavailable_reason` | `unavailableReason` | core 说了就说，没说就空（认识的状态不编原因） |

四种管理面结果各走各的状态：`Ok → Loaded/Empty`、`401 → Unauthorized`、`403 → Failed(readOnly = true)`、`501 → Failed(retryable = false)`、其它 `Failure → Failed(retryable = 按 C-04 表)`。

`setEnabled`：先查当前行必须 `canToggle()`（只有 Enabled/Disabled 可切），`PATCH {"status":"active"|"disabled"}`，成功后**立刻**把那一行换成 core 回显的 summary；失败落成 `Failed` 状态而不抛 —— `SkillsPage` 的开关是裸 `scope.launch { source.setEnabled(…) }`，抛出去会打断组合作用域（整页崩）。

### 5. 记忆 — `RealMemorySource`（**管理面**，已核实）

任务书要求确认「记忆走数据面还是管理面」：**管理面**。

```bash
$ grep -rni "memory" composeApp/src/commonMain/kotlin/vade/ui/protocol/
VadeException.kt:67:    const val MEMORY_FULL = "MEMORY_FULL"
VadeTransport.kt:30: * client through an in-memory implementation of this interface.
# VadeClient 上没有任何 memory/* 方法
```

| core（`memory.py` `_view()`） | 状态字段 | 说明 |
|---|---|---|
| `id` / `text` | `id` / `text` | 原样，不截断 |
| `layer`（`session\|global`） | `layer` | `global` → Global，其余（含未知）→ Session |
| `status` | `status` | `staging`/`active`/`archived`/`superseded`；未知 → `Staging`（不冒充「生效」） |
| `created_at` | `createdAt` + `createdAtLabel` | 标签复用 `memoryTimeLabel`；`0` → 「时间未知」，不编 1970 |
| `namespace` / `tags` | `namespace` / `tags` | 原样 |
| `session_id` / `turn_id` / `hit_count` / `expires_at` | —— | 状态类型里没有对应字段，不硬塞 |

筛选（文字 / 层级 / 状态）直接透传成 `q` / `layer` / `status`，**不在客户端二次过滤**（服务端是筛选的真相；本地再按 text/namespace/tags 过一遍会误删服务端在别的字段上匹配到的行）。

写动作 `promote` / `archive` / `restore`：成功后先就地改状态再返回（`MemoryPage` 随后自己 `refresh(query)` 用服务端真相覆盖）；失败**抛** `VadeException` —— 页面的三个动作都包在 `submit { }` 里，它 catch 了所有 Throwable 并把原因显示在页面上。空 `reason` 直接 `INVALID_ARGUMENT`（core 侧必填）。

## 没接的 RPC 及原因

| RPC | 为什么没接 |
|---|---|
| `session/rename` / `session/pin` / `session/archive` / `session/delete` | 新 UI 没有会话级的写接口（只有 `SessionGroupActions`），页面上没有入口；接进来会变成「实现了但没人调」 |
| `session/group.create` | `SessionGroupActions` 只有改名/图标/颜色/删除，`GroupMenu` 没有「新建分组」入口 |
| `session/search` | 壳顶栏的搜索还是第 3A 棒的静态 `SearchEntrySheet`（占位 sheet），搜索面板那一棒才谈得上接 |
| `task/log_tail` / `task/cancel` | `ActivitySource` 只有 `refresh()`；页面没有展开日志 / 取消按钮的宿主接口（`steps` 与 `toolCount` 因此恒空） |
| `subagent/list` / `subagent/get` / `subagent/message` | 活动页本棒用 `task/list`（subagent 是 task 的一个 `kind`），拉两套会把同一次运行画两遍；子代理详情页不在新 UI 里 |
| `session/usage.get` / `session/model.get|set` | 状态类型（`SessionsState` / `ActivityState`）没有用量/模型字段，塞不进去；硬塞要改状态类型（硬约束不许） |
| 记忆的 edit / delete | core 没有：`PATCH` 是 405，`store.py` 写明「从不物理 DELETE」 |

## 接线方式

`VadeApp` 新增形参 `realSources: RealSources? = null`：

```kotlin
// 这一行被 EntrySourceRememberPinTest 逐字钉住，必须原样保留
val fixtureSource = sessionsSource ?: remember { FakeSessionsSource() }
val source: SessionsSource = sessionsSource ?: realSources?.sessions ?: fixtureSource
val activitySource = remember(realSources) { realSources?.activity ?: FakeActivitySource() }
// capabilities / skills / memory 同上
```

- `realSources == null`（默认 / 展厅 / 截图 / 单测）→ **逐字节**保持第 7 棒的夹具路径；
- 注入的 `sessionsSource` 优先于真源（测试要能固定住一份源）；
- 另外四条用 `remember(realSources)`：`realSources` 不变则实例身份恒定，页面的 `LaunchedEffect(source)` 不会被反复触发。

三端入口：

```kotlin
VadeApp(realSources = rememberRealSources())   // desktop / android / wasm 各一行
```

`rememberRealSources()` 内部是 `remember { RealSources.fromEnvironment() }` + `DisposableEffect { onDispose { close() } }`：**组合期只建一次**，销毁时 `disconnect()`。为什么必须是 composable：裸调 `fromEnvironment()` 每次重组都会新建一条 `RealSessionSource` + `VadeClient`（`EntrySourceRememberPinTest` 钉住的那类事故）。

`RealSources.fromEnvironment()` **不重写第二份开关解析**，直接复用 `sessionSourceFromEnvironment()`（env / intent extras / URL query + 已配对的桥），再把结果反查成 `RealSessionSource`：

```kotlin
is RealSessionSource -> source
is AutoConnectingSessionSource -> source.delegate   // internal，同模块可见
else -> null                                        // 夹具 / 未配对空源 → 保持假源
```

管理面：`adminApiFromPrefs()` 从 `AdminEndpointPrefs.endpoint()` + `AdminTokenStore.accessTokenFor(baseUrl)` 现取（token 按端点取，换绑后旧 token 不会发给新地址）；没有地址时 `AdminApi` 为 `null`，技能/记忆落到 **`Unauthorized`（未授权）** 而不是空列表。

**一处需要评审点头的边界**：反查真源用了 `AutoConnectingSessionSource.delegate`（`internal`，原 KDoc 写的是「Test/diagnostic access」）。替代方案是在 `SourceConfig` 里加一个返回 `RealSessionSource` 的入口，那要在数据层再拆一遍 config 构造逻辑（两份装配必然漂移）。这里选了前者：不改数据层，装配规则只有 `sessionSourceFromEnvironment()` 一份。若评审认为越界，改成后者是一处 10 行的改动。

## 错误分类：只有一份

所有源统一 `try/catch` → `sessionsFailureOf(t)`（既有函数）：

- `-32601` / `NOT_FOUND + unknown method` → `FailureKind.Unsupported`、`retryable = false`；
- 其余按 C-04 四桶 → 可重试 / 需重连 = true，需要用户操作 / 致命 = false。

各页面的 `Failed` 类型字段不同，映射如下：

| 源 | 映射 |
|---|---|
| 会话 | `sessionsFailureOf(t)` 原样 |
| 活动 | `Failed(message = realFailureMessage(f), retryable = f.retryable)`（`ActivityState.Failed` 没有 kind 字段，所以「不支持」写进文案） |
| 能力 | `Failed(message = error.label, retryable, unsupported = error.capabilityMissing)`（loader 已分类，逐字搬） |
| 技能 / 记忆 | 管理面 `AdminResult` 四态各自映射，`Failure` 用 `VadeErrorMapping.categoryOf(code)` 判可重试 |

「失败 ≠ 空 ≠ 不支持」三态都保持：

- 失败 → `Failed(…)`，**绝不**改成空列表；
- 读到了且为空 → `Empty`（会话 / 活动 / 能力）或 `Loaded(emptyList())`（记忆，页面按 query 决定文案）；
- 方法不存在 → `Unsupported` / `unsupported = true` / `retryable = false`。

**`SessionsState.Unpaired` 本棒不产出**：`RealSources` 只在确实有一条真连接时才被构造（夹具 / 未配对时 `fromEnvironment()` 返回 `null`），所以「没有数据源」这个态在这里构造不出来。运行期凭据失效走 `AUTH_FAILED` / `BIND_UNAUTHORIZED` → `sessionsFailureOf` → `Failed(retryable = true)`（横幅说「需要重连」，那正是协议客户端重连循环能修的事）。重新配对入口（`SessionsPage` 的 `onPair`）还没接，现在切 `Unpaired(lostRealData = true)` 只会给一个按了没反应的按钮 —— 等配对卡那一棒。

## 写动作后立即更新（第 6 棒的坑）

| 写动作 | 立即更新 |
|---|---|
| `newSession` | 插 `isDraft = true` 的占位行并发布（随后 best-effort 重读换真理） |
| `moveSession` | 用回包 `group_id` 改那一行并发布 |
| `renameGroup` / `setGroupIcon` / `setGroupColor` | 用回包 `group` 行改组记录并发布 |
| `deleteGroup` | 删记录 + 成员 `groupId = null` 并发布 |
| `setEnabled` | 用回包 summary 换那一行（`SkillsState.Loaded` 重新发出） |
| `promote` / `archive` / `restore` | 改那一行的 layer / status 并发布 |

五个源的 `refresh()` 都是 stale-while-revalidate：屏上已有 `Loaded` 时不退回 `Loading`（不闪空）。

## 验证（真跑）

```
# 桌面 + 测试
$ xvfb-run -a gradle :composeApp:desktopTest --no-daemon
BUILD SUCCESSFUL in 7m 17s
suites=121  tests=1344  failures=0  errors=0  skipped=1
# 基线 1328 + 本棒新增 16（RealSourcesMappingTest）= 1344，0 failed

# wasm + android 编译
$ gradle :composeApp:compileKotlinWasmJs :composeApp:compileDebugKotlinAndroid --no-daemon
BUILD SUCCESSFUL in 7m 19s      # ANDROID_HOME=/opt/android-sdk
```

新增 16 条测试（`desktopTest/.../pages/real/RealSourcesMappingTest.kt`，纯映射、不碰 socket / HTTP / 组合）：

- 模块声明 → `CapabilityModule`（instance id 回落、`online=false` 的原因、版本/说明/权限不编）；
- `Ready(empty) → Empty`、`Ready(n) → Loaded`、`capabilityMissing → unsupported 且不可重试`；
- 技能五种 status、`available=false` 压过 `active`、未知 status 不画成「已启用」；
- 记忆 layer/status 映射、未知 status → Staging、时间戳缺失 → 「时间未知」、`MemoryQuery` 只在设了值时带参数；
- `durationLabel` 的四种形状；
- `RealSources.of(FakeSessionSource()) == null`（夹具不被包成真源）。

## 哪些没验证

1. **真 core 端到端**：本机没有起 core，**没有**对真 socket / 真 HTTP 跑过任何一条 RPC。RPC 名与参数形状由 `VadeClient` / `AdminApi` 的 typed 包装在编译期钉住，但「core 真的这么答」这一层没跑过（`task/list` 的 `states` 默认集、`session/list` 归档筛选的行为都只是照契约读的）。
2. **管理面链路**：没有可用的 `/admin/api` 端点与令牌，`skills` / `memory` 的 `Ok` 分支只有纯映射测试，`HttpAdminApi` 的真回包格式没实跑过。
3. **Compose 层**：换真源后页面的实际渲染、滚动、空/失败/不支持三态横幅的外观，没有截图或交互验证。
4. **能力页的 `snapshotFlow` 重算**：单元层面验不了（依赖 Compose snapshot 在组合外的通知）；冷启动「先组合后连上」这个时序只在注释里论证过。
5. **归档行只拉一页（50 条）**：超过 50 条归档会话的数据集未验证。
6. **`close()` 的关连接路径**：`DisposableEffect` 在桌面窗口关闭 / Android Activity 销毁时是否真跑到，没做进程级验证。
7. 聊天仍未接真：`rememberSessionChat` 还是 `ChatState(id)`（夹具对话），本棒的连接只服务五个页面源。聊天那一棒必须复用 `RealSources.session`，不能另建一条 —— 否则同一个 core 会有两条 WebSocket。
