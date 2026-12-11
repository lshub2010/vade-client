# Vade UI 重构交接文档

> 本文档是**唯一权威**的交接说明。接手者读完这一份即可开工，不需要翻聊天记录。
>
> 编写时间：2026-12-11
> 基线提交：`vade-client` @ `16d611f`（第 12 棒合并后）
> 分支：`android-rewrite`（基于 `16d611f`）

---

## 零、一句话说清要做什么

**把 Vade 客户端的 UI 全部推倒重写。先做 Android，做完再搬给 Web。**

旧的 16,592 行 UI 代码（`ui/ds` + `ui/app` + `ui/pages`）全部作废，20,955 行逻辑代码（`ui/protocol` + `ui/data` + `ui/chat` + `ui/admin`）原样保留。

---

## 一、为什么要重写

### 1.1 用户的原话

> 「还是做的好丑。不要 miuix 了，用 AndroidLiquidGlass 和那个技能。」
>
> 「UI 设计的颜色，渐变，排版，动效全都很丑。」
>
> 「丑在搭配，我不要渐变，只要简洁，模糊，玻璃。」

### 1.2 已经定位到的具体错误

不是猜测，是**读代码确认**的：

| # | 位置 | 问题 | 证据 |
|---|---|---|---|
| 1 | `ui/app/VadeApp.kt:560-600` `VadeBackground()` | **整屏铺蓝紫渐变 + 两个彩色光斑**，玻璃透出来的就是这个彩色雾 | `Brush.verticalGradient(primary 30% → background → secondary 24% → background)` + 两个 `radialGradient`（紫 32% / 蓝 28%） |
| 2 | `ui/ds/tokens/VadeTokens.kt` | **双强调色**（蓝 `#5B8DEF` + 紫 `#9B8CFF`）同时大面积使用 | 调研结论：只留一个强调色，占屏 ≤10% |
| 3 | 全局 | **miuix 组件骨架**，组件辨识度是「别人的」 | 用户明确要求去掉 miuix |
| 4 | `composeApp/build.gradle.kts` | **`com.android.application` 与 KMP 混在同一模块**，`gradle run` 跑不起来 | 报错：`Solution: Please change the structure of your project and move the usage of 'com.android.application' into a separate subproject. See https://kotl.in/gradle/agp-new-kmp` |

### 1.3 已经排除的错误（不要重复排查）

调研报告推断「深色主题做成假反转」，**这条是错的**。实测我们的 token：

| 项 | 我们的值 | 调研推荐 | 结论 |
|---|---|---|---|
| background | `#0B0B0E` L\*3.0 | `#0B0B0C` L\*3.0 | ✅ 一致 |
| surface | `#17171C` L\*7.9 | `#17171A` L\*7.9 | ✅ 一致 |
| surfaceElevated | `#22222A` | `#1F1F23` | ✅ 接近 |
| onBackground | `#EDEDF2` | `#EDEDED` | ✅ 一致 |

**颜色 token 层是对的。** 不要再改深色配色值，问题在背景渐变和组件搭配。

---

## 二、设计规范（已定稿，直接照做）

完整调研见 `/root/HermesWorkspace/design-research.md`（707 行，10 个项目，30+ 张数值表，每个数值标了来源）。下面是**执行摘要**，照这个写代码。

### 2.1 颜色令牌

```kotlin
// 浅色
bg               = #F7F7F8   // L*97.3  页面底
surface          = #FFFFFF   // L*100   卡片、列表容器
surfaceElevated  = #FFFFFF   // 弹层（靠阴影/描边区分）
border           = #E4E4E7   // 1dp 描边
textPrimary      = #171717   // 16.7:1
textSecondary    = #4D4D4D   // 8.5:1
textTertiary     = #6B7280   // 4.8:1
textDisabled     = 38% 前景

// 深色（已验证，与我们现有值一致，直接用现有的）
bg               = #0B0B0E   // L*3.0
surface          = #17171C   // L*7.9  (+4.9 L*)
surfaceElevated  = #1F1F23   // L*11.9 (+4.0 L*)
border           = rgba(255,255,255,0.08)
textPrimary      = #EDEDF2   // 16.8:1
textSecondary    = #9A9AA0   // 7.6:1
```

**硬规则：**

1. 层次先靠**表面色差**（浅色每级 ~2 L*，深色 4–6 L*），再靠 **1dp 描边**，最后才用阴影。
2. **只用 1 个强调色。** 浅色 `L 44–48 / S 70–95`，深色 `L 65–72 / S 70–95`。占屏 ≤10%。
3. 深色下主文字不用纯白，用 `#EDEDED` 一档。
4. 禁用态用 **38% 透明度**，不另造灰色。

### 2.2 字号阶梯（7 档）

| 角色 | 字号 | 行高 | 字重 | 字距 |
|---|---|---|---|---|
| Display | 32sp | 38sp | 600 | −0.02em |
| H1 | 28sp | 34sp | 600 | −0.02em |
| H2 | 22sp | 28sp | 600 | −0.01em |
| H3 | 18sp | 24sp | 600 | 0 |
| Body | 16sp | **26sp** | 400 | 0 |
| BodyS | 14sp | 22sp | 400 | +0.01em |
| Caption | 12sp | 18sp | 500 | +0.01em |

**中文行高比拉丁 +7%**（Body 16/26 而非 16/24）。

### 2.3 间距 / 圆角 / 动效

```
基准          4dp；布局栅格 8dp
间距阶梯      4 / 8 / 12 / 16 / 20 / 24 / 32 / 40 / 48 / 64
页面边距      16dp
卡片内边距    16dp（紧凑 12dp）
列表行高      单行 56 / 双行 72 / 三行 88
触控目标      ≥48×48dp

圆角阶梯      4 / 8 / 12 / 16 / 24 / 28 / Full
  输入框 12 | 按钮 12 或 Full | 卡片 16 | 弹层 24–28 | 头像 Full
  嵌套：内层 = 外层 − 内边距（外层 24 + padding 16 → 内层 8）

动效时长      按下 100–150ms | 选择 200ms | 弹层 250–300ms
              页面 300ms | 容器转场 300–400ms | 上限 600ms
缓动          标准 (0.2, 0, 0, 1)
              进入 (0, 0, 0, 1) | 退出 (0.3, 0, 1, 1)
```

### 2.4 渐变：**默认不用**

用户明确说「我不要渐变」。调研结论一致：

- **UI 表面（按钮/卡片/输入框/文字）绝对不用渐变。**
- 唯一允许：大面积背景（`11°` 偏垂直、2 色 + 透明、色相差 ≤20–30°）。**但本项目不用。**
- 功能性的渐隐遮罩（长消息底部淡出到背景色）**保留**——那不是装饰。

### 2.5 玻璃：只给浮层，小模糊 + 高光边框

**这是本项目的视觉核心。** 参数来自 KernelSU 底栏与 SaltUI 实测：

```
容器        surface 40% 透明度
模糊        4dp（小浮层/底栏/胶囊）
            45dp（仅大面积背景，本项目不用）
噪点        1%（消除色带，必须有）
边框高光    1dp，深色 12% / 浅色 35%
            上下亮、中间透明
阴影        半径 10dp，alpha 0.10（浅）/ 0.20（深）
圆角        胶囊 Full 或 24–28
```

**关键认知：** 真实产品的玻璃不是「blur 30px + 白色 20% 一把梭」。小浮层 **4dp 模糊 + 40% 表面 + 1px 高光 + 1% 噪点** 就够，多了就是「磨砂塑料」。

**玻璃只用于控制层**（导航栏、底栏、弹层、菜单、HUD），**不要用在内容层**（列表卡片、消息气泡）。

### 2.6 阴影

```
浅色卡片    0 1px 2px rgba(0,0,0,.05)
浅色悬浮    0 8px 24px -12px rgba(0,0,0,.18) + 1px border
弹层/菜单   0 8px 24px -8px rgba(0,0,0,.18) + 0 0 0 1px rgba(0,0,0,.06)
深色浮层    0 8px 24px rgba(0,0,0,.40) + inset 0 0 0 1px rgba(255,255,255,.08)
```

**规则：** y 偏移 1–8dp、模糊 2–24dp、透明度 0.05–0.18。深色下阴影几乎不可见，**真正起作用的是 1px 高光边框**。

---

## 三、技术选型

### 3.1 保留

| 依赖 | 版本 | 用途 |
|---|---|---|
| Kotlin | 2.5.0 | |
| Compose Multiplatform | 1.13.0 | |
| `io.github.kyant0:backdrop` | 2.0.2 | **液态玻璃（真折射透镜）** |
| `io.github.kyant0:shapes` | 1.2.1 | 圆角形状 |

### 3.2 删除

| 依赖 | 原因 |
|---|---|
| `top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc05` | 用户明确要求去掉 |
| `dev.chrisbanes.haze:haze:2.1.0` + `haze-blur` | 被 backdrop 取代 |

### 3.3 新增（Android 独有，已核实可用）

| 依赖 | 版本 | 用途 | 核实结果 |
|---|---|---|---|
| `io.coil-kt.coil3:coil-compose` | 3.7.0 | 图片加载 | star 11,980，三端支持 |
| `net.engawapg.lib:zoomable` | 2.17.0 | 图片缩放（附件预览） | star 761，三端支持 |

**可选（本轮不用，后续考虑）：**

| 依赖 | 用途 | 为什么暂不用 |
|---|---|---|
| `GetActivity:XXPermissions` | 权限申请 | 目前不需要运行时权限 |
| `SmartToolFactory:Compose-Cropper` | 图片裁剪 | 附件流程未定 |
| `cashapp:paparazzi` | 截图测试 | 需要单独配置，本轮先不做 |

### 3.4 来源

用户提供的酷安「开源许可」截图。逐项核实了 star 数、最后更新、KMP 平台支持（读 Maven `.module` 文件的 `platform.type` 变体）。**只选三端或 Android 可用的，且必须仍在维护。**

---

## 四、架构

### 4.1 现状问题

```
composeApp/
  ← com.android.application + KMP 三端混在同一模块
  ← gradle run 报错，桌面端从未真正跑起来过
```

AGP 官方原文：

> There isn't a direct replacement for configuring a Kotlin Multiplatform module using `com.android.application` plugin. To migrate, **extract your Android application to a separate Gradle module**.

### 4.2 目标结构

```
vade-ui/
├── core/                          KMP library（com.android.kotlin.multiplatform.library）
│   └── src/commonMain/kotlin/vade/
│       ├── protocol/   5,734 行   VadeClient、绑定协议、传输
│       ├── data/       5,619 行   数据源、模型
│       ├── chat/       5,213 行   ChatState 状态机、Markdown
│       └── admin/      4,389 行   管理面、绑定流程
│
├── androidApp/                    com.android.application（本轮重点）
│   └── src/main/kotlin/vade/android/
│       ├── design/                设计系统（token + 组件）
│       ├── shell/                 外壳（导航、顶栏、底栏）
│       └── pages/                 各页面
│
├── desktopApp/                    后做
└── webApp/                        搬 Android 设计
```

### 4.3 分层规则（硬约束）

| 层 | 允许 | 禁止 |
|---|---|---|
| `core/protocol` | 纯 Kotlin、协程、序列化 | **任何 Compose 依赖** |
| `core/data` | Compose runtime（`mutableStateOf`） | Compose UI |
| `core/chat` | Compose runtime | Compose UI |
| `core/admin` | Compose runtime | Compose UI |
| `androidApp/design` | Compose UI、backdrop、shapes | 业务逻辑 |
| `androidApp/pages` | 全部 | 直接写颜色/字号字面量 |

**所有颜色、间距、字号必须走 token，禁止字面量。** 这是前 12 棒最大的教训——每个页面手写颜色，必然漂移。

---

## 五、页面清单（全部要重写）

### 5.1 主页面（6 个）

| 页面 | 路径 | 核心内容 |
|---|---|---|
| 会话列表 | `pages/sessions/` | 分组、长按菜单、六态横幅（Loading/Failed/Unsupported/Empty/Unpaired×2/假数据） |
| 聊天详情 | `pages/chat/` | 14 种行形态、输入框、附件、审批卡片、工具调用 |
| 活动 | `pages/activity/` | 运行记录、审批队列 |
| 能力 | `pages/capabilities/` | 模块列表、工具清单、健康状态 |
| 我的 | `pages/profile/` | 主题、配对、关于、子页入口 |
| 技能 | `pages/skills/` | 技能列表、安装、详情 |
| 记忆 | `pages/memory/` | 记忆列表、promote / archive(必带 reason) / restore |

### 5.2 子页面

| 页面 | 说明 |
|---|---|
| 设备管理 | 设备列表 + 吊销（**step-up 密码**，core 侧 password 是可选的，客户端强制） |
| 附件预览 | 图片缩放（Zoomable）、文件下载 |
| 配对流程 | 绑定码输入、指纹确认 |
| 管理面登录 | Bearer 凭据（与数据面配对是两套登录） |

### 5.3 每页必须覆盖的状态

**每个页面都要有这 6 态**，缺一不可：

1. **Loading** — 骨架屏或 spinner
2. **Failed（可重试）** — 错误信息 + 重试按钮
3. **Failed（不支持）** — `-32601` 盾图标，「重试永远不会变好」，**无重试按钮**
4. **Empty** — 空态文案 + 引导操作
5. **Unpaired** — 分首次运行 / 凭据被拒两套文案
6. **正常** — 数据渲染

**核心不变量：**

```kotlin
// 不支持的错误永远不给重试按钮
val showRetry = state.retryable && onRetry != null
```

---

## 六、必须遵守的既有约定

这些是前 12 棒踩出来的，**不要重新发明**：

### 6.1 未授权文案必须走共享函数

```kotlin
// ui/admin/AdminUnauthorized.kt
fun adminUnauthorizedText(hasBindEntry: Boolean): String
```

**教训：** 技能页和记忆页各抄一份字面量，漂移过两次。测试 `AdminUnauthorizedTextTest.bothPagesCallTheSharedFunctionInsteadOfCopyingTheLiteral` 断言「调用共享函数」且「没有自抄字面量」。

### 6.2 「失败 ≠ 空 ≠ 不支持」

| 情况 | 处理 |
|---|---|
| `-32601`（方法不存在） | `FailureKind.Unsupported`，盾图标，无重试 |
| 网络失败 | 可重试 |
| 空列表 | 空态，不是错误 |
| 未配对 | 引导配对 |

### 6.3 记忆页只做 core 真实支持的三个动作

| 动作 | 端点 | 注意 |
|---|---|---|
| promote | `memory/admin/promote` | |
| archive | `memory/admin/archive` | **reason 必填** |
| restore | `memory/admin/restore` | |

**没有 PATCH（405）、没有 DELETE。** core 注释：「从不物理 DELETE」。「删除」落成「归档 + 理由」。

### 6.4 `connected` 只认 `Connected`

```kotlin
// Connecting 会挂队列、Failed 直接 UNAVAILABLE，两种都不该让用户按发送
val connected = state is RealSessionState.Connected
```

假源路径（`realSources == null`）恒 `true`，保证展厅/单测行为不变。

### 6.5 图标必须用矢量

`vade.ui.icon.VadeIcons` + `VadeIcon`，**禁用字符/汉字/emoji 当图标**。

### 6.6 动效遵守 emil 规则

- < 300ms
- ease-out
- 禁止 `scale(0)`
- 尊重 reduced-motion

---

## 七、工作流（硬性）

### 7.1 分支

| 分支 | 用途 |
|---|---|
| `main` | 保持现状（旧 UI），作为回退基线 |
| `android-rewrite` | Android 重写 |
| `desktop-rewrite` | 后做 |
| `web-rewrite` | 搬 Android 设计 |

**不删除 `main` 上的旧代码，直到新 UI 验收通过。**

### 7.2 派棒规则

1. 父代理**不写实现**，只派棒、复验、合并（例外：小的收尾/修正父代理亲自做）
2. 每棒任务书必须写：**「不要 push，不要切分支，不要碰其它 worktree」**
3. 只读审查代理必须写：**「只读，不改任何文件，不跑构建」**
4. **代码写完立刻 commit，再写报告**（前两棒因迭代上限被截断，报告没写、代码没提交）
5. 报告路径必须写**绝对路径**

### 7.3 验证（本机能真跑 Gradle）

```bash
cd /root/HermesWorkspace/vade-client-wt/android-rewrite

# 编译（首次 3–5 分钟无输出，别以为挂了）
/opt/gradle/gradle-9.6.1/bin/gradle :androidApp:assembleDebug --no-daemon --console=plain

# 测试
VADE_PYTHON=/root/HermesWorkspace/Vade/.venv/bin/python \
VADE_CORE_PKG_DIR=/root/HermesWorkspace/Vade/core \
VADE_PROTOCOL_PY_DIR=/root/HermesWorkspace/Vade/protocol/core/python \
xvfb-run -a /opt/gradle/gradle-9.6.1/bin/gradle :composeApp:desktopTest --rerun-tasks --no-daemon
```

**必须编到 `BUILD SUCCESSFUL` 再交。**

### 7.4 复验纪律

**父代理不得采信子代理结论。** 关键结论亲自复验：

- 测试数、失败数从日志 grep
- 文件增删用 `git diff --numstat` + `--diff-filter=D`
- 删行必须逐条确认是「过时内容」而非「功能代码」

---

## 八、已完成 / 未完成

### 8.1 已完成（旧 UI，将废弃但可参考逻辑）

| 棒 | 内容 | 提交 |
|---|---|---|
| 1 | 设计系统底座 `ui/ds/` | `7833411` |
| 2 | 应用外壳 `ui/app/` | `f459d23` / PR #35 |
| 3A | 会话列表 + 详情骨架 | `687c02c` |
| 3B | 聊天渲染 + 输入框 | `3a09eb9` |
| 4A | 接线 | PR #38 |
| 4B | 活动/能力/我的/技能/记忆 5 页 | `5ecc14b` |
| 5 | 8 个高价值缺口 | — |
| 6 | 补 153 条测试 | — |
| 7 | 删旧 UI（239 文件 / 69,392 行） | — |
| 8–9 | 真数据源 + 聊天接真连接 | — |
| 10 | CI 去掉 `continue-on-error` | PR #45 |
| 11 | blob 上传通道 | PR #46 |
| 12 | 断线禁用输入框 | PR #47 / `16d611f` |

**测试基线：1375 条 / 0 失败。**

### 8.2 未完成（本轮要做）

| 项 | 说明 |
|---|---|
| **全部 UI 重写** | 本文档的主体任务 |
| 设备管理页 | worktree `r13-devices` 有未提交代码，逻辑可复用 |
| 会话导出 | Markdown / JSON |
| 诊断导出 | |
| 技能安装流程 | 依赖 core 的 preview→approve |
| Web 只读横幅 | |
| 子代理树 | 会话内入口 |
| 附件采集 | 手机 sheet / 相册 / 拍照 |
| **Noise 设备配对** | 解锁附件上传（core 要求设备身份，客户端只有 cookie） |

### 8.3 已知缺陷（不阻塞 UI 重构，但要记录）

| ID | 内容 | 位置 |
|---|---|---|
| D11 | `close()` 期间 `_state`/`transport` 短暂不一致 | `ui/protocol/VadeClient.kt:510→515` |
| D12 | `BoundButUnreadable` 不带 deviceId | `ui/admin/AdminBindFlow.kt:398-402` |
| D13 | Android 运行时零验证（CI 只 `assembleDebug`） | `ci.yml:89-93` |
| D14–D16 | SPKI/DER 口径、whitelist 手工维护等 | `Vade/docs/ALPHA.md` §八 |

---

## 九、陷阱清单（前 12 棒踩过的坑）

### 9.1 「快机器才暴露」的测试缺陷（已修 4 个）

| 症状 | 根因 |
|---|---|
| 断言 `Loading` 但已是 `Ready` | 响应在断言前完成 |
| 期望 `ui/detach` 拿到 `ui/attach` | 队列里有残留帧 |
| `ConcurrentModificationException` | 协程在写、测试在遍历 `ArrayList` → 改 `CopyOnWriteArrayList` |

**模式：测试假设了某个中间状态或时序，而真实并发不保证。** 本地机器慢，时序恰好错开；CI 快，就炸。

### 9.2 Kotlin 编辑事故

| 事故 | 怎么发现 |
|---|---|
| import 插到文件末尾（裸 `find` 子串匹配） | `Syntax error: imports are only allowed in the beginning` |
| 删掉类的闭合 `}` | 括号计数 `{ = 109, } = 108` |
| 变量跨作用域（定义在 `VadeApp`，用在 `AppContent`） | `Unresolved reference` |

**教训：编辑后必须数括号、本地编译。** 本地编译 4 分钟，CI 往返 15 分钟。

### 9.3 任务书写错（父代理犯过）

| 错误 | 正确 |
|---|---|
| 要求「记忆编辑/删除」 | core 只有 promote/archive/restore，无 PATCH/DELETE |
| 说「吊销设备必须输密码」 | core 侧 `password` 是**可选**的，客户端强制是产品决策 |
| 设备字段列了 7 个 | 实际 9 个（多了 `attested` / `added_from_ip`） |

**教训：派棒前先 grep core 源码，不要凭印象填参数。**

### 9.4 构建

| 陷阱 | 说明 |
|---|---|
| `com.android.application` + KMP 同模块 | `gradle run` 跑不起来，必须拆模块 |
| `desktopJar` 产物无 manifest | 不能 `java -jar`，要用 `gradle run` |
| 首次编译 3–5 分钟无输出 | 不是挂了 |
| 任务名是 `compileKotlinDesktop` | 不是 `compileKotlinJvm` |

---

## 十、验收标准

### 10.1 视觉

- [ ] **全屏无装饰性渐变**（`grep -rn "Brush.verticalGradient\|radialGradient"` 只应命中玻璃高光 + 功能遮罩）
- [ ] **只有一个强调色**
- [ ] 玻璃只出现在浮层（导航栏/底栏/弹层），内容层无玻璃
- [ ] 所有颜色/间距/字号走 token，页面里无字面量
- [ ] 深色主题卡片比页面亮（+4.9 L*），有 1px 描边

### 10.2 结构

- [ ] `core` 模块无任何 Compose UI 依赖
- [ ] `androidApp` 能 `assembleDebug` 出 APK
- [ ] 三端代码不再混在同一模块

### 10.3 功能

- [ ] 6 个主页面 + 4 个子页面全部实现
- [ ] 每页 6 种状态齐全
- [ ] `-32601` 无重试按钮
- [ ] 断线时输入框禁用
- [ ] 未授权文案走共享函数

### 10.4 测试

- [ ] 现有 1375 条测试全部通过（逻辑层测试应原样保留）
- [ ] 新增 UI 组件测试
- [ ] CI 三端全绿

---

## 十一、参考文件

| 文件 | 内容 |
|---|---|
| `/root/HermesWorkspace/design-research.md` | **完整设计调研**（707 行，必读） |
| `vade-client/batch-results/` | 前 12 棒报告 |
| `Vade/docs/ALPHA.md` | 已知缺陷 D1–D16 |
| `vade-client/docs/design/ui-refactor-inventory.md` | UI 功能盘点（46 个缺口） |

### 关键源码位置（旧代码，逻辑可参考）

| 路径 | 说明 |
|---|---|
| `ui/protocol/VadeClient.kt` | 连接状态机 |
| `ui/data/RealSources.kt` | 真数据源装配 |
| `ui/chat/ChatState.kt` | 聊天状态机（2299 行） |
| `ui/admin/AdminBindFlow.kt` | 绑定流程 |
| `ui/admin/AdminUnauthorized.kt` | 共享文案 |

---

## 十二、给接手者的话

**这个项目的 UI 已经重写失败过一次。**

失败原因不是技术，是**顺序错了**：先写 1.6 万行代码，最后才问「好不好看」。

所以这次：

1. **先定规范**（本文档 §二已完成）
2. **再定每页设计**（逐页画出来，确认后再写）
3. **最后写代码**

不要跳过第 2 步。不要「先搭个架子看看」。不要用渐变。不要用两个强调色。

**用户的原话：「丑在搭配，我不要渐变，只要简洁，模糊，玻璃。」**

---

*文档结束。有疑问先读 `design-research.md`，那里有每个数值的来源。*
