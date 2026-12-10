# 第 4B 棒 · 活动 / 能力 / 我的 / 技能 / 记忆 五个页面

- worktree：`/root/HermesWorkspace/vade-client-wt/r4b-pages`，分支 `tmp/r4b-pages`，基线 `45d5457`
- commit：`5ecc14b feat: 活动/能力/我的/技能/记忆 五个页面 + 接进 VadeApp（重构第 4B 棒）`
- 旧 `destinations/` **一个文件都没删**；`build.gradle.kts` **未改**

## 1. 新增 / 修改的文件

| 文件 | 行数 | 作用 |
|------|------|------|
| `pages/PageKit.kt`（新） | 601 | 五页共用的原语：`PageText` / `PageSectionLabel` / `PageStatusCard` / `PagePill` / `PageChip` / `PageRow` / `PageSwitchRow` / `PageTextButton` / `PageSubpageHeader` / `PageSearchField` / `PageDivider` / `PageListCard` |
| `pages/activity/ActivitySource.kt`（新） | 219 | 数据缝 `ActivitySource` + `ActivityState` 四态 + `FakeActivitySource` |
| `pages/activity/ActivityPage.kt`（新） | 379 | 活动时间线页 |
| `pages/capabilities/CapabilitiesSource.kt`（新） | 235 | `CapabilitiesSource` + 按类型分组 + `FakeCapabilitiesSource` |
| `pages/capabilities/CapabilitiesPage.kt`（新） | 331 | 能力 / 模块清单页 |
| `pages/profile/ProfileModel.kt`（新） | 123 | `VadeThemeMode`、`AdminBinding`、`ProfileAccount`、偏好开关规格 |
| `pages/profile/ProfilePage.kt`（新） | 672 | 我的页 + 5 个子页（技能 / 记忆 / 绑定管理面 / 连接 Core / 关于） |
| `pages/skills/SkillsSource.kt`（新） | 219 | `SkillsSource` + `SkillsState` + `FakeSkillsSource` |
| `pages/skills/SkillsPage.kt`（新） | 324 | 技能列表页 |
| `pages/memory/MemorySource.kt`（新） | 311 | `MemorySource` + `MemoryQuery` + `filterMemories` + `FakeMemorySource` |
| `pages/memory/MemoryPage.kt`（新） | 532 | 记忆列表页（搜索 / 筛选 / 编辑 / 删除） |
| `app/VadeApp.kt`（改） | +134 / −17 | 5 个页面接进 `ListPane`；主题状态上提到组合根；4 个数据源 `remember` 在组合根 |

## 2. 功能对照表（旧文件 → 新代码）

行号均为改后 `composeApp/src/commonMain/kotlin/` 下的**真实行号**。

### 2.1 活动：`destinations/ActivityScreen.kt` → `pages/activity/ActivityPage.kt`

| 旧功能 | 旧位置 | 新位置 | 说明 |
|--------|--------|--------|------|
| 「运行中」区块 + 空态卡 | 旧 L142-146 | `ActivityPage.kt:139`（`is ActivityState.Loaded`）/ `ActivityRow` L195 | 旧页三段空态卡合并成一条**运行时间线**，运行中的行带「运行中」药丸与已运行时长 |
| 「待审批」区块 + 空态卡 | 旧 L148-153 | `ActivityStatus.Queued`（`ActivitySource.kt:37`）+ 行内「排队中」药丸（`ActivityPage.kt:354`） | 排队 / 待审批在时间线上就是一个状态，不再单独一段 |
| 「最近失败」区块 + 空态卡 | 旧 L155-160 | `ActivityStatus.Failed` + 展开里的 `failureReason`（`ActivityPage.kt:275`） | 失败行在时间线里，展开看原因与失败那一步 |
| 加载态（旧无，接线后才有 loader） | — | `ActivityPage.kt:107` | 「正在读取活动记录」，明说不等于「没有活动」 |
| 空态 | — | `ActivityPage.kt:115` | 「core 已成功返回，时间线是空的」 |
| 失败 + 重试 / 方法不存在 | 旧 `isMethodMissingAnswer`（CapabilitiesScreen L441） | `ActivityPage.kt:123` | 可重试 → 危险色 + 重试；不可重试 → 警告色 + **没有**重试按钮 |
| 用量面板（`session/usage.get`） | 旧 L172-188 | **未搬**（本棒不接真 core） | 旧面板需要真读数；本棒不伪造 token 数，位置留给时间线，真读数随第 5 棒进 `ActivitySource` |
| 子代理面板（`subagent/list`） | 旧 L190-202 | **未搬** | 同上：`subagent/list` 是真方法，假数据画出来就是编数据 |
| 「查看范围」选择器 | 旧 L163-170 | **未搬** | 它是「按会话读用量」的宿主，用量面板没搬，它也就没有意义 |
| 点击进详情 | 旧无（只有空卡） | `ActivityPage.kt:195` 起 `ActivityRow`，`onClick` 切换 `expanded` | 行内展开：会话、工具次数、失败原因、步骤明细（L290） |
| 时间线视觉 | — | `ActivityRow` 左侧轨道：状态点 `dotColor()`（L371）+ 竖线 | 四状态各自的点色来自令牌（primary / textDisabled / success / danger） |

### 2.2 能力：`destinations/CapabilitiesScreen.kt` → `pages/capabilities/CapabilitiesPage.kt`

| 旧功能 | 旧位置 | 新位置 | 说明 |
|--------|--------|--------|------|
| 模块清单三态：加载 | 旧 L207 `ModuleCatalogLoadingCard` | `CapabilitiesPage.kt:103` | 同样明说「还没有结果 ≠ 没有模块」 |
| 成功但 0 个模块 | 旧 L335 `ModuleCatalogEmptyCard` | `CapabilitiesPage.kt:111` | 「core 报告没有模块」 |
| 失败 + 重试 | 旧 L289 `ModuleCatalogFailedCard` | `CapabilitiesPage.kt:119`（retryable 分支） | 危险色 + 重试按钮 |
| 「方法不存在」（第三态，无重试） | 旧 L355 `ModuleCatalogMethodMissingCard` | `CapabilitiesPage.kt:119`（`unsupported` 分支） | 警告色、标题「core 还没有模块清单方法」、**没有**重试 |
| 模块行：显示名 / 身份 / 版本 / 在线态 / 页数 | 旧 L389 `ModuleRow` + L407 `moduleSubtitle` | `CapabilityRow`（`CapabilitiesPage.kt:217`），副标题 `id · v版本 / 版本未报` | 在线 → 「可用 / 不可用」药丸 |
| 按类型分组 | 旧无（清单顺序平铺） | `capabilityGroups()`（`CapabilitiesSource.kt:113`）+ `CapabilitiesPage.kt:145` | 工具 / 模型 / 技能 / 集成四组，空组不画标题 |
| 模块详情入口 | 旧 `ModulePageHost`（整页宿主） | `CapabilityRow` 展开（`CapabilitiesPage.kt:241` 起）：说明 / 页面数 / 权限 / 不可用原因 | 本棒不做模块页宿主（未接真页面体），行内给「N 个模块页面（宿主随模块页一棒接入）」而不是空白页 |
| 不可用原因 | 旧无（只有「离线」二字） | `module.unavailableReason`（`CapabilitiesSource.kt:62`）+ `CapabilitiesPage.kt:277` | 不可用但**不隐藏**，写明原因 |

### 2.3 我的：`destinations/ProfileScreen.kt` → `pages/profile/ProfilePage.kt`

| 旧功能 | 旧位置 | 新位置 | 说明 |
|--------|--------|--------|------|
| 账户 / 连接（配对状态、core endpoint） | 旧 L240-246 `PairingRuntime.pairedEndpoint` | `AccountCard`（`ProfilePage.kt:290`）+ `ProfileAccount`（`ProfileModel.kt:59`） | 名称 / 现状 / 已连接或未配对药丸 / core 地址 / 设备 |
| 皮肤切换（material / miuix / glass） | 旧 L283-299 `SkinChip` | **按任务书删除** | 新架构只剩一套设计系统；卡片里写明「皮肤与底栏不再是设置项」 |
| 主题（跟随系统 / 亮 / 暗） | 旧 L303-308 `ThemeChip` | `AppearanceCard`（`ProfilePage.kt:379`）+ `VadeThemeMode.entries.forEach`（L393） | 状态在 `VadeApp`（`VadeApp.kt:139-146`），chip 直接改**整个 App** 的 `VadeTheme` |
| 底栏样式（停靠 / 悬浮 / 模糊） | 旧 L317-322 `BarChip` | **按任务书删除** | 形态由壳按断点决定 |
| 动态取色 | 旧只在展厅 | `PageSwitchRow("动态取色")`（`ProfilePage.kt:414`） | 写入组合根 `dynamicColorOn` |
| 默认模型选择器（`ModelPickerCard`） | 旧 L338-421 | `PageRow("默认模型")`（`ProfilePage.kt:158`） | 旧卡的 `ModelActions` / `ModelState` 在旧 `model` 包里、依赖旧皮肤；本棒不画假模型列表，写明「选择器随真模型清单接入（第 5 棒）」 |
| 技能入口 | 旧 L435-443 | `PageRow("技能")` → `ProfileSubpage.Skills`（`ProfilePage.kt:164-168`，子页 L241） | 全屏子页 + `BackPage`（L237），同一返回栈 |
| 记忆入口 | 旧 L444-452 | `PageRow("记忆")` → `ProfileSubpage.Memory`（L171-175，子页 L248） | 同上 |
| 绑定管理面（三种状态文案） | 旧 L457-473 + L688-730 `AdminBindPage` | `PageRow("管理面绑定")`（`ProfilePage.kt:338`）+ `adminBindingSubtitle`（L363）+ `AdminBindSubpage`（L437） | 状态文案保留三种；**绑定表单不搬**：没有真凭据来源，本页不收集假 token |
| 连接 / 更换 Core | 旧 L475-479 + `CoreSwitchPanel` | `PageRow("连接与更换 Core")`（L345）+ `CoreConnectSubpage`（L515） | 只报告状态；不画点了没反应的「配对」按钮 |
| 设备与通知（灰行） | 旧 L426 | 并入「偏好」开关组 | — |
| 关于 / 版本 / 许可 | 旧 L481-485 + L742 `AboutPage` | `PageRow("关于 Vade")`（L216）+ `AboutSubpage`（L571） | 版本 / 构建时间取 `VadeBuildConfig`；许可条目与 README 同源（L636 起） |
| 子页互相替换而非叠加 | 旧 L197-206 | 单个 `subpage` 状态（`ProfilePage.kt:106`），切换即替换 | 不会同时出现两层 |
| 各类设置开关 | 旧页无（只有灰行） | `ProfileSwitchSpecs`（`ProfileModel.kt:101`）→ `PageSwitchRow`（`ProfilePage.kt:190`） | 4 项：自动跟随 / 折叠长工具输出 / 发送后保留焦点 / 未读计数 |
| 偏好持久化 | 旧走 `AppearancePrefs` | 本棒**没有** | 页面底部写明「只记在本进程内存，重启回默认（随第 5 棒接偏好存储）」 |

### 2.4 技能：`destinations/SkillsScreen.kt` → `pages/skills/SkillsPage.kt`

| 旧功能 | 旧位置 | 新位置 | 说明 |
|--------|--------|--------|------|
| 加载态 | 旧 L394 `SkillsPhase.Loading` | `SkillsPage.kt:121` | — |
| 空态（core 没装技能） | 旧 L401 `SkillsPhase.Empty` | `SkillsPage.kt:129` | 明说「安装入口在管理面」 |
| 未授权（401）+ 去绑定入口 | 旧 L408-434（`adminUnauthorizedText` + `ADMIN_BIND_ENTRY_LABEL`） | `SkillsPage.kt:137`（`is SkillsState.Unauthorized`） | 有 `onBindAdmin` → 「去绑定管理面」按钮；没有 → 正文直接给路径（同一判据，不指向不存在的控件） |
| 只读（403） | 旧 L166-175 + L377-391 | `SkillsState.Failed(readOnly = true)`（`SkillsSource.kt:96`）+ `SkillsPage.kt:152` + 标题行「只读」药丸（L113） | 403 是权限结论，不回落；写操作整块不组合 |
| 传输失败 + 重试 | 旧 L176-180 | `SkillsPage.kt:152`（retryable 分支） | 只有传输失败给重试 |
| 待审核队列 | 旧 L437-447 | 汇总药丸「待审核 n」（`SkillsPage.kt:178` 起）+ 每行状态药丸 | 一块列表，待审核靠状态标签区分（不靠位置） |
| 全部技能列表 | 旧 L448-456 | `PageListCard` + `SkillRow`（`SkillsPage.kt:229`） | 名称 / 说明 / 来源 / rev |
| 启用 / 停用（`PATCH`） | 旧 L501-509 | 行尾 `Switch`（`SkillsPage.kt:274-280`）→ `SkillsSource.setEnabled`（`SkillsSource.kt:167`） | 只在已启用 / 已停用出现（`canToggle()`，`SkillsSource.kt:104`） |
| 批准 / 拒绝 / 回滚 | 旧 L510-531 | **未搬** | 需要真管理面（审批带 revision CAS、回滚要先读详情）；假数据上做会伪造审计 |
| 处理中提示 | 旧 L534-540 | `SkillRow` 的 `busy` 分支（`SkillsPage.kt:300` 附近） | — |

### 2.5 记忆：`destinations/MemoryScreen.kt` → `pages/memory/MemoryPage.kt`

| 旧功能 | 旧位置 | 新位置 | 说明 |
|--------|--------|--------|------|
| 层级筛选（全部 / 会话 / 全局） | 旧 L447-458 | `FilterBlock("层级")`（`MemoryPage.kt:159`） | — |
| 状态筛选（全部 / 待定 / 生效 / 已归档 / 已被取代） | 旧 L460-477 | `FilterBlock("状态")`（`MemoryPage.kt:169`） | — |
| 文字搜索 | 旧无 | `PageSearchField`（`MemoryPage.kt:150`）+ `MemoryQuery`（`MemorySource.kt:89`）+ `filterMemories`（L123，正文 / 标签 / 命名空间，大小写不敏感） | 200ms 防抖（L124-128 的 `LaunchedEffect`） |
| 加载态 | 旧 L480 | `MemoryPage.kt:182` | — |
| 空态 | 旧 L487 | `MemoryPage.kt:227` 内 `items.isEmpty()` 分支 | 分两种文案：有筛选 =「没有匹配」，无筛选 =「还没有记忆」 |
| 未授权（401） | 旧 L494-519 | `MemoryPage.kt:190` | 与技能页同一个绑定出口 |
| 只读（403）/ 传输失败 | 旧 L494-519 | `MemoryPage.kt:205` | 同上 |
| 条目列表（正文 / 层级 / 状态 / 时间 / 命名空间 / 标签） | 旧 L573-602 `MemoryRow` | `MemoryRow`（`MemoryPage.kt:416`） | 时间：`createdAtLabel` 优先，否则 `memoryTimeLabel()`（`MemorySource.kt:154`） |
| 编辑 | 旧**没有**（core 无 edit） | 行内「编辑」（`MemoryPage.kt:519`）→ 就地输入框（L462）+ 保存（L475）→ `MemorySource.updateText`（`MemorySource.kt:210`） | 见下方「诚实边界」 |
| 删除 | 旧用「归档 + 理由」 | 行内「删除」（`MemoryPage.kt:519`）→ `GlassDialog` 确认（L316）+ **必填理由**（L366，空理由不发请求）→ `MemorySource.delete`（`MemorySource.kt:218`） | 保留旧页「归档必须带理由」这条纪律 |
| promote / archive / restore | 旧 L604-643 | **未搬** | 需要真管理面；三个动作的可用性矩阵（`canPromoteMemory` 等）依赖条目自身 layer/status，本棒用 layer/status 药丸表达同一信息 |
| 归档理由上限 300 | 旧 `MEMORY_ARCHIVE_REASON_MAX` | `deleteReason = it.take(300)`（`MemoryPage.kt:368`） | — |

## 3. 接线方式（`app/VadeApp.kt`）

- **导航映射**：`ListPane`（`VadeApp.kt:564`）按 `selectedTab` 分派：
  - `0 -> SessionsPage`（L582，3A 原样）
  - `1 -> ActivityPage`（L593）
  - `2 -> CapabilitiesPage`（L600）
  - `3 -> ProfilePage`（L607）
  - `else -> PlaceholderPage`（L622，兜底下标，正常到不了；旧文件保留）
  - 双栏断点下只有 tab 0 并排（原逻辑未动），其它 tab 铺满内容列。
- **技能 / 记忆是「我的」的子页**：`ProfilePage` 内部 `subpage` 状态 + `BackPage`（L237），与旧 `ProfileScreen` 的五个 `show*` 覆盖层同形态（但收敛成一个状态，避免两层同时出现）。技能页 / 记忆页的「去绑定管理面」把子页切到 `AdminBind`（L245 / L252）。
- **主题状态上提**：`VadeApp` 在 `VadeTheme` 之前持有 `themeMode` / `dynamicColorOn`（L139-146），`ProfilePage` 只是显示与回调 —— 改主题真的换整棵树，而不是只换本页。
- **数据源 `remember` 在组合根**（L167-170）：切 tab 会换掉页面组合，但 `FakeActivitySource` / `FakeCapabilitiesSource` / `FakeSkillsSource` / `FakeMemorySource` 不重建，所以刚启停的技能、刚删掉的记忆在切回来时还在。
- **滚动偏移上报**：四个新页面都接 `onScrollOffsetChange`（各自 `LazyListState` 的 `snapshotFlow`），壳顶栏的收起形态跟随当前在屏那一页 —— 与 3A 的同一条口径，不用外层那个恒为 0 的 `ScrollState`。
- `insets` 作为 `contentPadding` 交给页面的 `LazyColumn`：内容能滚到顶栏 / 底栏下面。

## 4. 编译验证（真跑）

```
$ /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinDesktop --no-daemon --console=plain
...
> Task :composeApp:compileKotlinDesktop
BUILD SUCCESSFUL in 7m 2s
4 actionable tasks: 3 executed, 1 up-to-date
```

（整轮跑了两次，均 `BUILD SUCCESSFUL`；第一次 6m50s，第二次 7m2s。新代码只有既有风格的告警，无 `e:` 错误。）

## 5. 硬约束自查

| 约束 | 检查 | 结果 |
|------|------|------|
| 图标只用 `VadeIcons` + `VadeIcon` | `grep -rn "com.composables.icons.tabler" pages/` | 无命中 |
| 无字符 / 汉字图标 | 用 `IconGuardTest` 的同一套判据（`VOCAB` 符号 1..4 + 单个汉字，剔注释）扫 `pages/**.kt` | 0 处 offender |
| 不 import material3 | `grep -rn "androidx.compose.material3" pages/` | 唯一命中是 `chat/ChatText.kt` 的注释（3A 已有，不是 import） |
| 不 import `vade.ui.skin` | `grep -rn "^import vade.ui.skin" pages/` | 0（`ChatInterop.kt` 只用全限定名，也没有 import） |
| 动效 < 300ms / ease-out / 无 scale(0) / reduced-motion | 新代码只有：`PageChevron` 旋转 120ms `VadeMotion.Enter`、`pressScale` 0.97/120ms（都读 `rememberReducedMotion()` 归零）；页面切换沿用壳的 200ms `Crossfade` | 符合 |
| 不改 `build.gradle.kts` | `git status` | 未改 |
| 不删旧 `destinations/` | `git status` | 未删，一个文件都没动 |
| 三端可编译 | 本机只跑了 `compileKotlinDesktop` | 见「未验证」 |

## 6. 诚实边界（哪些没做 / 为什么）

1. **真 core 一律没接**：五个页面的数据全部来自各自的假源，页面顶部都挂「假数据」提示（`PageFixtureNote`）。真源接线只在组合根换实现（`FakeXxxSource` → 真 `XxxSource`），页面不用改。
2. **记忆的「编辑 / 删除」在真 core 上不成立**：core 只有 promote / archive / restore，`PATCH` 是 405，也没有 delete。本棒按任务书实现了编辑 / 删除（假源真实现），并在页面底部把这条约束写给用户和下一棒看；真源接线时必须把删除映射成「带理由归档」、编辑撤掉。
3. **旧页的用量 / 子代理面板（活动）与批准 / 拒绝 / 回滚（技能）没搬**：它们全部依赖真读数或真管理面写操作，假数据画出来就是编数据。
4. **管理面绑定只有状态页，没有表单**：不收集假 token（假「已绑定」会让技能页 / 记忆页在真机上稳定 401）。
5. **偏好开关不持久化**：只在本进程内存里，页面明写，不假装记得住。
6. **模块页宿主（`ModulePageHost`）没搬**：要真页面体与页内导航；本棒只在模块行里显示「N 个页面」并说明入口随那一棒接入。

## 7. 未验证

- **Android / wasmJs 编译**：只在本机跑了 `:composeApp:compileKotlinDesktop`（任务书要求的那条命令）。新代码没有 `expect/actual`、没有平台 API、没有新增依赖，理论上三端同源，但**没有真跑**另外两端。
- **`desktopTest` 全量**（含 `IconGuardTest` 本体）：用同一份判据的脚本扫过 `pages/`（0 offender），但没跑完整测试套件；后续棒请跑一遍。
- **UI 没有真跑起来看过**：没有截图 / 真机点击验证（主题切换、时间线展开、记忆编辑删除对话框的实际观感都只经过编译期检查）。
- **真实 core / 管理面的行为**：假源只验证了 UI 路径，401/403/501 分支的真实触发方式未验证。


---

# 4B 补丁：记忆页撤掉编辑/删除，改接 promote / archive / restore

（分支 `tmp/r4b-pages`，基于 `09d6267`；commit `6a0850a`）

## 改了什么

`ui/pages/memory/MemoryPage.kt`

1. **删除行内编辑**：`editingId` / `editText` / `onEditTextChange` / 编辑输入框 / 保存取消按钮全部移除，`MemoryRow` 不再有 `editing` 分支。core 的 `PATCH` 是 405，编辑入口没有对应的真实动作。
2. **「删除」→「归档」**：行内按钮文案改为「归档」（dangerous 色调）；弹层标题「归档这条记忆？」；弹层内含必填理由输入框（≤ 300 字符），理由为空时「确认归档」按钮 `enabled=false`，并就地说明「填写理由后才能归档（core 侧 reason 必填）」；确认后调 `archive(id, reason.trim())`。
3. **新增「提升为全局」**：仅当 `layer == Session && status != Archived` 时显示；二次确认弹层「提升为全局？」，正文写明「提升后所有会话都能看到这条记忆，而且 core 没有『降回会话级』的端点」，确认后调 `promote(id)`。
4. **新增「恢复」**：仅当 `status == Archived` 时显示，直接调 `restore(id)`，无需确认。
5. **底部说明改成陈述现状**：「core 只支持 promote / archive / restore，本页与之对齐：会话级记忆可以提升为全局；归档必须带理由，之后随时能恢复；没有物理删除，也没有就地编辑。」
6. **状态收敛**：删掉 `editingId` / `editText` / `deletingId` / `deleteReason`，改为 `archivingId` + `archiveReason`（归档弹层）与 `promotingId`（提升确认弹层）；三个写动作共用 `submit()` 收尾：成功重读当前筛选，异常把原因写回页面（不静默吞写失败）。

`ui/pages/memory/MemorySource.kt`

- 只改 KDoc：删除「本棒接口带 updateText / delete」的过时说法，改成「接口只有 promote / archive / restore」；`FakeMemorySource` 注释里的「编辑 / 删除」改为「提升 / 归档 / 恢复」。**代码未动**（三方法已在 `09d6267` 就位）。

## 验证

```
$ /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:compileKotlinDesktop --no-daemon --console=plain
...
> Task :composeApp:compileKotlinDesktop
BUILD SUCCESSFUL in 7m 21s
4 actionable tasks: 3 executed, 1 up-to-date
```

自查（均在本 worktree 真跑）：

| 检查 | 命令 | 结果 |
|------|------|------|
| 旧调用点已清空 | `grep -rn "updateText\|\.delete(" ui/pages/memory/` | 空 |
| 编辑残留 | `grep -rn "editingId\|editText\|onEditTextChange\|deleteReason\|deletingId" ui/pages/memory/` | 空 |
| 不 import material3 / skin | `grep -rn "androidx.compose.material3\|^import vade.ui.skin"` | 空 |
| 无字符/单汉字图标 | 正则扫 `MemoryPage.kt` 的单汉字字符串字面量 | 空（图标仍走 `VadeIcons` + `PageStatusCard`/`VadeIcon`） |
| `build.gradle.kts` | `git status --short` | 未改（只 2 个记忆页文件） |

## 未验证 / 边界

- **Android / wasmJs 未编译**：只跑了任务书指定的 `compileKotlinDesktop`。
- **UI 未真跑**：归档理由置灰、提升确认弹层的实际观感没有截图/真机点击验证，只过编译。
- **`GlassDialog` 没有 `confirmEnabled` 参数**：为满足「理由为空时确认按钮禁用」且不改 `ds/`，归档/提升弹层改为 `title` + 自绘按钮行（`PagePrimaryButton(enabled=...)` + `PageTextButton("取消")`），未给共享对话框加参数。
- **写动作错误路径**：假源不抛异常，`submit()` 的 catch 分支只在真源接线后才能被真实触发；未验证。
