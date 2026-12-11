# 重构第 6 棒 · 给新 UI 补测试

分支 `tmp/r6-tests`，基线 `3e9eb4f`，提交 `51b3463`。

## 结论

- 新增 **16 个测试文件、153 条测试**（152 个新测试方法 + 1 条扩进 `MaterialImportGuardTest` 的守卫）。
- 全量实测：**2320 tests / 1 failed / 2 skipped**。唯一失败是已知的 `RealCoreModulePageE2ETest`（需要私有仓，本机没有），与新增测试无关。
- 基线对账：2320 − 153 = **2167**，即本树基线实为 2167 条（任务书写 2166，差 1 条，按实测为准）。
- 生产代码一行未改；`build.gradle.kts` 未动；只新增测试 + 扩了一个既有守卫文件。

验证命令（三个环境变量 + `xvfb-run` 缺一不可）：

```bash
cd /root/HermesWorkspace/vade-client-wt/r6-tests
export VADE_PYTHON=/root/HermesWorkspace/Vade/.venv/bin/python
export VADE_CORE_PKG_DIR=/root/HermesWorkspace/Vade/core
export VADE_PROTOCOL_PY_DIR=/root/HermesWorkspace/Vade/protocol/core/python
xvfb-run -a /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:desktopTest --no-daemon --console=plain
```

## 新增文件清单

### `desktopTest/kotlin/vade/ui/app/`（45 条）

| 文件 | 条数 | 测什么 |
|---|---|---|
| `BreakpointsTest.kt` | 8 | `shellLayoutFor` 四档边界（599/600、719/720、839/840、1199/1200 两侧全钉）、导航形态、列表宽度、右面板、`contentLabel` |
| `AppNavigationTest.kt` | 13 | `selectTab` 重复点当前 tab 的三语义（双栏 no-op / 手机保留选中 / 侧栏单栏清选中）、换 tab、越界钳制、tab 契约顺序、`back()`、面板开关、`closeDetail` vs `clearSelection` |
| `AppBackStackTest.kt` | 9 | `dispatch()` 三级优先：层先于页 → 页 LIFO → `false` 交还系统；同优先级后压入者胜；`PriorityAlert` 压住普通层；按句柄出栈；深度记账 |
| `TopBarCollapseTest.kt` | 10 | `topBarCollapseProgress` 阈值 48px、负回弹、过半收起（23/24px）、上限 clamp、自定义阈值、阈值 ≤0 防除零、NaN、值域恒在 0..1 |
| `ProposalBadgeLogicTest.kt` | 5 | 补 `R5GapsTest` 没覆盖的边：`Loaded(empty)`、Disabled/Unavailable 不计数、Failed 不计数、负数标签按 0、99+ 封顶到 `Int.MAX_VALUE` |

### `desktopTest/kotlin/vade/ui/ds/`（25 条）

| 文件 | 条数 | 测什么 |
|---|---|---|
| `motion/VadeMotionTest.kt` | 12 | 四个时长精确值 + 单调 + emil 上限（UI ≤300、抽屉 ≤500）；三条曲线用 `CubicBezierEasing` 求值逐点比对；曲线端点 0/1；Enter/Drawer 必须 ease-out、Move 是对称位移曲线；`tween` 默认 200ms + Enter |
| `tokens/VadeTokensTest.kt` | 10 | 亮暗选择、4 基准间距阶梯、圆角单调、字号递减且行高 ≥ 字号、动效令牌与 `VadeMotion` 同源、玻璃参数值域、两套主题 6 组文字对 ≥ 4.5:1（WCAG 公式实算）、亮暗画布/文字亮度方向、divider 半透明 |
| `platform/BackdropSupportTest.kt` | 3 | `backdropSupportOverride` 强制降级/强制玻璃两条路径、清除后回到平台探测；`try/finally` 还原全局缝 |

### `desktopTest/kotlin/vade/ui/pages/`（82 条）

| 文件 | 条数 | 测什么 |
|---|---|---|
| `sessions/SessionsFailureTest.kt` | 11 | `-32601` → Unsupported/不可重试；`NOT_FOUND + unknown method` → Unsupported；**普通 `NOT_FOUND` 资源不存在 → Read/可重试**；TIMEOUT 可重试；PERMISSION_DENIED / PROTOCOL_MISMATCH / C-04 `UNSUPPORTED` 不可重试；非协议异常回落可重试；空 message 用 code / 类名兜底 |
| `sessions/SessionsGroupsTest.kt` | 7 | 记录顺序即组顺序、未分组永远垫底、`null`/指向已删组的行不丢、组内「置顶优先 + updatedAt 降序」、空行仍产出组桶、组元数据投影、`sortSessions` 稳定、`groupOf` 兜底 |
| `sessions/FakeSessionsSourceTest.kt` | 18 | 五态迁移（Loading/Loaded/Empty 缺陷/两个 Unpaired/两种 Failed）；新建草稿（标题、归属、排序、不伪造）；两条新建；Unpaired 下新建 no-op；移动（含移出、未知 id）；重命名 trim/空串保留；图标/颜色设置与清除；**删组只删组：9 行一条不少、原组行 `groupId` 置 null 进未分组**；连删两组只剩兜底桶 |
| `memory/MemoryFilterTest.kt` | 11 | 空 query 全量按 createdAt 降序；正文/标签/命名空间三处命中且大小写不敏感；trim；纯空白不筛；层级、状态、三维 AND；无命中空表；输入顺序不影响输出顺序 |
| `memory/MemoryLabelsTest.kt` | 7 | 层级/状态四态中文标签；`createdAt<=0` → 时间未知（不编 1970）；无 now → 空串；今天/昨天/N 天前/一个月以前；整日不进位；`MemoryQuery` 默认 null = 不筛 |
| `memory/FakeMemorySourceTest.kt` | 13 | 四态迁移（8 条夹具、空表、401、可重试失败）；query 生效；promote 改层、archive 空理由不发/改 Archived、restore 改 Active；未知 id no-op；三写动作不增删条目、不改顺序 |
| `activity/ActivitySourceTest.kt` | 6 | `counts()` 四键恒在（空表也画 0）、逐状态计数、非 Loaded 全 0；三态迁移；失败文案带重试次数 |
| `capabilities/CapabilitiesSourceTest.kt` | 9 | 分组按 `CapabilityKind.entries` 固定顺序、空组不画标题、空输入空输出、组内保序；四态迁移；Unsupported 不可重试；夹具 7 模块 4 类、不可用必带原因 |

### 守卫（扩展既有文件，+1 条）

- `MaterialImportGuardTest.newUiPackagesDoNotImportMaterial3`：扫 `ds/` `app/` `pages/`，**只匹配 import 行**（`pages/chat/ChatText.kt` 在注释里提到 material3，用 `contains` 会误报），发现 `androidx.compose.material3` 即失败。旧扫描只覆盖 `destinations/` `shell/` `search/` `chat/`，新树此前无人看守。

## 覆盖对照（任务清单）

| 优先级 | 项目 | 状态 |
|---|---|---|
| P1 | `shellLayoutFor` / `selectTab` / `dispatch` / `proposalCount` / `proposalBadgeLabel` / `sessionsFailureOf` / `filterMemories` / `VadeMotion` / `topBarCollapseProgress` | 全部覆盖 |
| P2 | `SessionsState` 转换、`FakeSessionsSource` 删组不删会话、`FakeMemorySource` 三动作 | 全部覆盖 |
| P3 | `MaterialImportGuardTest` 扩到新目录 | 已扩；`IconGuardTest` 本就覆盖，未重复 |

## 发现的生产代码问题（本棒不改，留给下一棒）

1. **`FakeScenario.Empty` 不可达**（`pages/sessions/SessionsSource.kt:306`）
   `Empty` 与 `Fixtures` 共用分支且只判断 `rows.isEmpty()`，而 `rows` 恒为 9 条夹具 —— 选 `Empty` 实际得到 `Loaded(3 组 9 行)`。会话页的「空态」无法用假源复现，展厅/截图/回归都看不到它。测试 `emptyScenarioIsCurrentlyIndistinguishableFromFixtures` 先钉住「不是 Failed/Unpaired」，修好后应改为断言 `Empty`。
2. **`FakeMemorySource` 三个写动作发射旧快照**（`pages/memory/MemorySource.kt:229/238/245`）
   `_state.value = Loaded((_state.value as? Loaded)?.items.orEmpty())` 取的是**当前状态里的列表**，不是刚更新过的 `items` 字段。结果是 promote / archive / restore 之后 UI 立刻看不到变化，必须再 `refresh()`。测试按「写已落到源、重读后可见」钉住并注明；建议改成 `Loaded(items.toList())`（若要保留筛选，还应重新 `filterMemories`）。

另：任务表里 `proposalBadgeLabel(0)` 写的是「空串」，实际代码返回 `"0"`（`SkillProposalBadge.kt:94`）。因为 `count <= 0` 时组件不画徽标，`"0"` 永远不可见；测试按实际行为钉住，并在报告记录这处文案与实现的差异。

## 没测及原因

| 没测 | 原因 |
|---|---|
| `ds/` 8 个组件的 Compose 渲染（GlassButton/Card/Dialog/Sheet/TopBar/BottomBar/IconButton/Surface） | 需要 `runComposeUiTest`，任务明确排除（本机环境不稳、UI 还会变）。组件只测了它们消费的令牌。 |
| `VadeTheme` 的组合行为（miuix `ThemeController`、dynamicColor 派生） | 需要 composition + miuix 主题；纯数据令牌已单独测。 |
| `AppShell` / `VadeApp` / 各 `*Page` 的接线与语义树 | 同上（渲染测试）。真源接线由既有 `RealCore*E2E` 覆盖。 |
| `sessionsFailureOf` 区分 Retryable vs NeedsReconnect | API 只暴露布尔 `retryable`，两种分类在 UI 上等价；断言布尔口径即可，硬造区分会测实现细节。 |
| `FakeSessionsSource` 的 stale-while-revalidate「刷新期间不闪空」 | 需要可控调度（`kotlinx-coroutines-test` 不在测试源集依赖里）；`runBlocking` 观测中间态必然竞态，写出来是假绿。 |
| `ProposalBadge` / `SkillProposalBadge` 组件本身 | 渲染测试；纯函数已测。 |
| 记忆写动作的「理想即时发射」 | 现状就是旧快照；断言理想值会红，而本棒不许改生产代码。缺陷已记录。 |
| chat / skills / profile 页面的纯逻辑 | 不在本棒清单；部分已由 `R5GapsTest` 与既有 admin 测试覆盖。 |

## 测试名与文件规模

- 全部测试名可读（中文注释 + 英文方法名），无 `assertNotNull(对象)` 这类占位断言。
- 最大文件 `FakeSessionsSourceTest.kt` 235 行（< 300 行上限）。
