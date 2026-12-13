# Vade 客户端 Android UI 重写 · 交接文档（给 GPT）

> **本文档完全自包含** —— 你（GPT）没有任何对话上下文，读完这一份就能接手。
> 编写时间：2026-12-13 ｜ 编写者：Hermes Agent（父代理）
> 所有数字都是**现算/实测**的，不是回忆。若与仓内现状不符，以仓内为准。

---

## 0. 一句话说要做什么

**把 Vade 客户端的 Android 端界面全量重写。** 旧的界面代码保留不动（作回退基线），新界面在 `androidApp` 模块里从零写。

**当前进度**：架构拆分已完成并验证；设计系统底座（A1）写到一半被中断，留有 888 行未验证的半成品。**你的第一件事是接着 A1 做完。**

---

## 1. 项目是什么

| 项 | 值 |
|---|---|
| 产品 | Vade —— 一个连本地 core 的 AI 客户端（中文名「偕行」） |
| 仓库 | `lshub2010/vade-client`，**PUBLIC** |
| 技术 | Kotlin Multiplatform + Compose Multiplatform |
| 后端 | `lshub2010/Vade`（core，Python + Rust）—— **本次不动后端** |
| 本地路径 | `/root/HermesWorkspace/vade-client`（主仓，`main`） |
| 容器 | Linux aarch64，POSIX 绝对路径，**无 Windows** |

**本次重构范围**：只改前端界面。后端 core 不动；协议层/数据源层保持现状，只要求「接线接好」（界面重写后仍能连真 core、收发消息、上传附件）。

---

## 2. 分支结构（6 个，全部已推送，本地 = 远程）

| 分支 | sha | 用途 |
|---|---|---|
| `main` | `5c82dc4` | **回退基线**。旧 UI 完整保留，**不要动、不要删** |
| `android-rewrite` | `bdad681` | Android 重写线（基线分支，A1/A2… 都从它或 `tmp/a0-arch` 派生） |
| `desktop-rewrite` | `16d611f` | Desktop 重写线（后做，占位，与 main 同 sha） |
| `web-rewrite` | `16d611f` | Web 重写线（后做，占位，与 main 同 sha） |
| `tmp/a0-arch` | `4ca045a` | **A0 架构拆分 + A0b CI 修复，已验证** ← A1 基于它 |
| `tmp/a1-ds` | `a123373` | **A1 半成品（888 行，未验证编译）** ← 你要接着做的 |

**worktree**（每个分支一个独立工作目录，并行棒用）：
```
/root/HermesWorkspace/vade-client                  main
/root/HermesWorkspace/vade-client-wt/android-rewrite
/root/HermesWorkspace/vade-client-wt/a0-arch       tmp/a0-arch
/root/HermesWorkspace/vade-client-wt/a1-ds         tmp/a1-ds
```

⚠ **worktree 有 sparse-checkout**：新建 worktree 后 `core/` 和 `androidApp/` 可能不在磁盘上。修法：
```bash
git sparse-checkout add core androidApp .github
```

---

## 3. 已完成的工作（父代理亲自复验过）

### A0：架构拆分 ✅

**问题**：AGP 9 警告 `com.android.application` 与 `kotlin("multiplatform")` 不能在同一模块，AGP 10 会移除绕过开关。

**做法**：单模块拆成三个：
```
:core        KMP library   纯逻辑    202 文件 / 55,631 行
:composeApp  KMP library   旧 UI     111 文件 / 24,168 行（保留不动）
:androidApp  com.android.application    1 文件 / 107 行（MainActivity）
```

**验证结果**（父代理亲跑）：
- `:androidApp:assembleDebug` → `BUILD SUCCESSFUL`，APK **27,120,939 字节**
- AGP 警告 `not compatible with 'com.android.application'` → `grep -c` = **0**
- `core/src` 里 compose UI import → **0 命中**
- 删除文件数 → **0**（零删除）

### A0b：CI 修复 ✅

**A0 引入的两个问题**（独立审查棒查出来的）：
1. CI 只跑 `:composeApp:desktopTest`（330 条），**1045 条在 `:core` 里无任何 CI 执行**
2. APK 路径仍指 `:composeApp`（它已不是 application 模块，产不出 APK）

**修法**：`ci.yml:67` 改成
```yaml
gradle :core:desktopTest :composeApp:desktopTest --continue --rerun --no-daemon --console=plain -Pvade.excludeModulePageE2E=true
```
`--continue` 是关键：不加的话 `:core` 的环境性失败会让 Gradle 中止，`:composeApp` 的 330 条直接不跑。

**验证**：父代理亲跑 `:core:desktopTest` = **1045 tests completed, 12 failed, 1 skipped**，XML 交叉核对一致（`files=85 tests=1045 failures=12 errors=0 skipped=1`）。

### 测试基线（重要，别弄丢）

| 范围 | 数字 |
|---|---|
| `:core:desktopTest` | **1045 tests / 12 failed / 1 skipped** |
| `:composeApp:desktopTest` | **330 tests**（拆分后） |
| 合计 | 1376（拆分前基线 1375） |

**12 条失败全是环境性的，基线就红，不要修**：
- 3 × `VadeContractCoverageGuardTest` —— `contracts/vade` submodule 未 checkout（`git submodule status` → `-83c227a`，`-` = 未初始化）
- 5 × `RealCoreE2ETest` / `RestartSnapshot` —— 缺真 core 二进制
- 3 × `CoreBootDiagnosticsTest` —— 缺 Python/core 环境
- 1 × `SessionSummaryMetaFieldsTest`

---

## 4. 技术栈（已定稿，探针已绿，**不要换**）

| 用途 | Maven 坐标 | 版本 |
|---|---|---|
| 基础组件 | `top.yukonga.miuix.kmp:miuix-ui` | **`0.9.5-rc06`** |
| 液态玻璃 | `io.github.kyant0:backdrop` | **`2.0.2`** |
| 形状 | `io.github.kyant0:shapes` | **`1.2.1`** |

| 工具 | 版本 |
|---|---|
| Kotlin | `2.5.0` |
| Compose Multiplatform | `1.13.0` |
| AGP | `9.5.1` |
| Gradle | `9.6.1`（`/opt/gradle/gradle-9.6.1/bin/gradle`） |
| JDK | `21.0.13.1`（系统默认，**不用设 JAVA_HOME**） |
| compileSdk | `37.2` ｜ minSdk `24` ｜ targetSdk `36` |

**环境**（已就绪，不要重装）：
```bash
export ANDROID_HOME=/opt/android-sdk     # 有 android-34/36/37.0/37.2，build-tools 34.0.0/36.0.0/37.0.0
```
worktree 需 `local.properties`（写 `sdk.dir=/opt/android-sdk`，已 gitignore）。

⚠ **本机可以真编译 Android**（之前有文档写「无 Android SDK」是错的）。首次构建 3–5 分钟无输出属正常。

---

## 5. 视觉口径（用户拍板，硬要求）

### 5.1 玻璃：一律用 backdrop

**用户原话**：「那个液态玻璃的尽量都用 AndroidLiquidGlass 的，这个有全套的折射和动效」

⚠ **Miuix 的 `Glass*` 系列不许用** —— 实读源码确认它是自研 `miuix-glass`（依赖 `miuix-blur` + `miuix-material`），**没有折射透镜**。

**做法**：Miuix 只提供**非玻璃**组件骨架（`TextField` / `Card` / `Scaffold` / `TopAppBar` / `Preference`），backdrop 用 `Modifier.drawBackdrop(...)` **套上去**。

### 5.2 三个关键部位的现成示例

**① 底栏 → `LiquidBottomTabs`**（backdrop 官方示例）
```
Kyant0/AndroidLiquidGlass  分支 kmp
app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidBottomTabs.kt
```
用到：`drawBackdrop` / `effects.blur` / `effects.lens` / `effects.vibrancy` / `rememberLayerBackdrop` / `rememberCombinedBackdrop` / `highlight.Highlight` / `shadow.InnerShadow` / `shadow.Shadow` / `shapes.Capsule` / `Animatable` + `spring`（可拖拽）

**② 顶栏 → 渐进模糊**（用户要求：高斯模糊 + 从屏幕顶端向下递减 + 占满宽度）
```
Kyant0/AndroidLiquidGlass  分支 kmp
app/src/commonMain/kotlin/com/kyant/backdrop/catalog/destinations/ProgressiveBlurContent.kt
```
核心代码（**三项要求全命中**）：
```kotlin
Box(
    Modifier
        .drawPlainBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },              // 无圆角、贴边
            effects = {
                blur(4f.dp.toPx())                   // 高斯模糊
                runtimeShaderEffect("AlphaMask", """
uniform shader content;
uniform float2 size;
layout(color) uniform half4 tint;
uniform float tintIntensity;
half4 main(float2 coord) {
    float blurAlpha = smoothstep(size.y, size.y * 0.5, coord.y);   // 自上而下递减
    float tintAlpha = smoothstep(size.y, size.y * 0.5, coord.y);
    return mix(content.eval(coord) * blurAlpha, tint * tintAlpha, tintIntensity);
}""", "content") {
                    setFloatUniform("size", size.width, size.height)
                    setColorUniform("tint", tintColor)
                    setFloatUniform("tintIntensity", 0.8f)
                }
            }
        )
        .height(128f.dp)
        .fillMaxWidth(),                              // 占满宽度
    contentAlignment = Alignment.Center
) { ... }
```

**③ 输入框 → backdrop 套 Miuix `TextField`**（**不是** `GlassTextField`）
```kotlin
Modifier.drawBackdrop(
    backdrop = backdrop,
    shape = { Capsule() },
    effects = {
        vibrancy()
        blur(2f.dp.toPx())
        lens(12f.dp.toPx(), 24f.dp.toPx())    // 真折射透镜
    },
    layerBlock = { /* pressProgress 驱动缩放/折射增强/高光 */ }
)
```

### 5.3 ⚠ 陷阱：`catalog.*` 不在发布物里

backdrop 官方只封装 **5 个**组件（`LiquidBottomTab` / `LiquidBottomTabs` / `LiquidButton` / `LiquidSlider` / `LiquidToggle`），且**都在示例 app 里，不在发布物中**。

`InteractiveHighlight` / `DampedDragAnimation` 也在 `catalog/utils/` —— **直接 import `com.kyant.backdrop.catalog.*` 会编不过**。要么自己实现等价物，要么只用库自带的。

**库自带的（发布物里，可用）**：`Backdrop` / `LayerBackdrop` / `CombinedBackdrop` / `CanvasBackdrop` / `EmptyBackdrop` / `effects.{blur,lens,vibrancy,colorFilter,runtimeShaderEffect}` / `highlight.Highlight` / `shadow.{Shadow,InnerShadow}` / `backdrops.{rememberLayerBackdrop,rememberCombinedBackdrop,layerBackdrop}`。

`drawBackdrop` 完整签名：
```kotlin
fun Modifier.drawBackdrop(
    backdrop: Backdrop,
    shape: () -> Shape,
    effects: BackdropEffectScope.() -> Unit,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    exportedBackdrop: LayerBackdrop? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit = DefaultOnDrawBackdrop,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null
): Modifier
```

---

## 6. 设计总纲：实用、清楚、简约（不是简陋）

**用户原话**：「UI 的排版和结构全部由你负责。要求实用，清楚，简约（不是简陋）」

| 简约（要） | 简陋（不要） |
|---|---|
| 信息层级清楚，主信息一眼可见 | 信息缺失，该有的状态没有 |
| 每屏一个视觉重心 | 一屏多个强调色 |
| 留白服务于分组 | 大片空白但功能没做完 |
| 动效有目的 | 点了不知道发生什么 |
| 6 态齐全 | 只有正常态 |
| token 保持一致节奏 | 各页间距字号各写一套 |
| 玻璃只用在控制层 | 满屏玻璃导致内容不可读 |

### 6.1 硬纪律

- 颜色/间距/字号/圆角 **全部走 token**，页面**禁写字面量**（前 12 棒最大教训）
- **单一强调色**，占屏 ≤10%
- **UI 表面不用装饰性渐变**（功能性渐隐遮罩保留）
- 玻璃**只用于控制层**（导航栏/底栏/弹层/菜单/HUD），内容层（列表卡片/消息气泡）不用
- 图标必须矢量，**禁用字符 / emoji**
- 每页 **6 态齐全**：Loading / Failed可重试 / Failed不支持(`-32601` **无重试按钮**) / Empty / Unpaired×2 / 正常

### 6.2 颜色参考值

```
浅色  bg #F7F7F8  surface #FFFFFF  border #E4E4E7  textPrimary #171717
      textSecondary #4D4D4D  textTertiary #6B7280
深色  bg #0B0B0E  surface #17171C  surfaceElevated #1F1F23
      border rgba(255,255,255,0.08)  textPrimary #EDEDF2  textSecondary #9A9AA0
```
层次先靠**表面色差**，再靠 **1dp 描边**，最后才用阴影。禁用态用 **38% 透明度**。

### 6.3 动效（emil 口径，**已翻成 Compose**）

⚠ 规则原本是 CSS/Web 词汇写的，**禁止把 CSS 属性名搬进 Kotlin**，也不要把 `@starting-style` / `clip-path` / `backdrop-filter` / `@media (hover)` 当可实现项。

| 场景 | Compose 写法 |
|---|---|
| 进入/退出 | `CubicBezierEasing(0.23f, 1f, 0.32f, 1f)` |
| 屏幕内移动 | `CubicBezierEasing(0.77f, 0f, 0.175f, 1f)` |
| 抽屉 | `CubicBezierEasing(0.32f, 0.72f, 0f, 1f)` |
| 时长 | 快 120 / 标准 200 / 慢 300 / 抽屉 400ms |
| 按压 | `pressScale` 0.97 / 120ms |

**铁律**：
- **键盘发起 / 每天 100+ 次的操作（发送消息、切会话、快捷键）不做动画**
- **禁 `scale(0)` 进入** —— 用 `scale(0.95f)` + `alpha 0f`
- **UI 动画 <300ms**（弹层/抽屉/sheet/toast 例外）
- **绝不用 `ease-in`**（起步慢，界面显迟钝）
- 可打断的用 `animateFloatAsState` / `Animatable`，**不用 `keyframes`**
- 只动 `transform` 和 `opacity`
- **退出比进入快**
- reduced-motion：**减动不减信息**（留透明度/颜色，去位移）
- 列表错峰 30–80ms、非均匀，**绝不阻塞交互**
- 拖拽关闭用**速度判定**（> `0.11 dp/ms` 即关），不等距离阈值
- 每个动效必须能回答「它为什么动？」；只是「好看」且高频 ⇒ 删掉

---

## 7. 你要接着做的：A1 设计系统底座

### 7.1 现状

`tmp/a1-ds` 有 **888 行未验证的半成品**（提交 `a123373`，信息已标 `wip` + 「未验证编译」）：

| 文件 | 行 |
|---|---|
| `androidApp/src/main/kotlin/vade/android/design/tokens/VadeTokens.kt` | 361 |
| `androidApp/src/main/kotlin/vade/android/design/glass/VadeGlass.kt` | 180 |
| `androidApp/src/main/kotlin/vade/android/design/motion/VadeMotion.kt` | 125 |
| `androidApp/src/main/kotlin/vade/android/design/theme/VadeTheme.kt` | 114 |
| `androidApp/src/main/kotlin/vade/android/design/glass/BackdropSupport.kt` | 108 |

`androidApp/build.gradle.kts` 已加三条依赖（miuix / backdrop / shapes）。

⚠ **先读这 5 个文件再动手**，判断能否复用。它们**从未编译过**，可能有 API 用错。

### 7.2 A1 的完成判据（缺一即未完成）

1. `:androidApp:assembleDebug` 输出 `BUILD SUCCESSFUL`，报 APK **字节数 + 时间戳**
2. **玻璃只有一个底座**：`grep -rn 'drawBackdrop\|drawPlainBackdrop' androidApp/src` **只命中 `glass/VadeGlass.kt`**
3. **能力降级单点**：`BackdropSupport.kt` 判 `SDK_INT >= 31 && isRenderEffectSupported()`；不支持时降级为「半透明纯色 + 1dp 描边 + 顶部高光」，**不崩不白屏**；降级路径**只在这个文件**
4. **零字面量**：`grep -rn 'Color(0x' androidApp/src/main/kotlin/vade/android/design` **只命中 tokens 文件**
5. **无 Miuix Glass\***：`grep -rn 'miuix.*[Gg]lass' androidApp/src` **输出为空**
6. **展厅覆盖**：token 每一类（色/间距/圆角/字号/动效）+ 玻璃底座（正常 + 降级两态）都能看到
7. 改动已 commit

### 7.3 后续分棒计划（A2–A8）

| 棒 | 主题 | 依赖 |
|---|---|---|
| **A2** | 应用外壳：导航 / 顶栏（渐进模糊占满宽）/ 底栏（`LiquidBottomTabs`）/ 返回栈 / 四档断点 | A1 |
| **A3** | 会话列表 + 详情 | A1,A2 |
| **A4** | 聊天页：14 种行形态 / 输入框（backdrop 套 Miuix `TextField`）/ 滚动锚点 | A1,A2,A3 |
| **A5** | 其余主页面：活动 / 能力 / 我的 + 子页 | A1,A2 |
| **A6** | 接线：五个页面接真 core 数据源（复用 `core` 的状态机） | A3–A5 |
| **A7** | 补 53 条功能缺口 | A6 |
| **A8** | 测试 + 收口 | 全部 |

**每棒纪律**：3–4 个文件上限、120 次工具调用、一棒一主题、**代码先 commit 再写报告**、worktree 隔离、不 push 不开 PR。

---

## 8. 功能覆盖要求

**用户原话**：「要求前端覆盖所有功能」

**验收基准表**：`batch-results/ui-feature-inventory.md`（**81,277 字节**，340 条验收项）

| 状态 | 条数 | 处置 |
|---|---|---|
| `已实现` | **274** | **必须原样保留**（行为等价） |
| `已实现但有缺陷` | **13** | 保留能力 + 补齐缺口 |
| `文档有·客户端缺` | **36** | **本轮必须新增** |
| `core有·客户端缺` | **10** | **本轮必须新增** |
| `占位` | **7** | 不得伪装成已完成 |
| **待补合计** | **53** | |

**待补最多的三类**：
- **CHAT 12 条**：引用回复 / 多工具聚合 / 长消息折叠 / 代码块复制+GFM表格 / 审批60s倒计时+全局浮层 / Enter发送策略 / 附件采集+校验+排序 / 离线outbox / 模型不支持提示 / 语音输入
- **GAP 8 条**：消息复制 / 顶栏提案徽标 / 活动badge / 语音 / 4 个占位
- **ACT 7 条**：任务列表+进度+取消 / 最近失败 / 日志尾部200行 / 任务历史50条 / 完成通知badge / 子代理树 / 子代理详情

⚠ **3 条桌面/Web 专属**（SHELL-37 桌面快捷键、SHELL-38 最小窗口、PLAT-14 Web 横幅）**Android 端不实现**，归另两支。

### 8.1 删留边界（现算）

按「是否 import `androidx.compose.{ui,foundation,material,animation}`」逐文件判定：

| | 行数 | 占比 |
|---|---|---|
| **UI 绑定（要重写）** | **14,314** | 32% |
| **纯逻辑（可复用）** | **29,889** | 68% |

**好消息**：`chat/` 5,213 行里**只有 595 行绑了 UI**（`MarkdownView` / `FollowScroll` / `ChatViewport`）；`ChatState.kt` 2,306 行状态机**原样复用**。`data` / `protocol` / `admin` / `module` / `search` / `model` **零 UI 绑定，完全不动**。

---

## 9. 必须保留的既有约定（前 12 棒踩出来的，别重新发明）

- 未授权文案走共享函数 `adminUnauthorizedText(hasBindEntry)`
- 「**失败 ≠ 空 ≠ 不支持**」第三态：`-32601`（方法不存在）画盾图标、**无重试按钮**；网络失败可重试；空列表是空态不是错误；未配对引导配对
- 记忆页只做 core 真实支持的三个动作：`promote` / `archive`（**reason 必填**）/ `restore`。**没有 PATCH、没有 DELETE**
- `connected` **只认 `Connected`**（`Connecting` 会挂队列、`Failed` 直接 UNAVAILABLE，都不该让用户按发送）
- 返回栈层序：层栈 → 页栈 → 都空交还系统

---

## 10. 验收标准（用户拍板）

| # | 标准 | 怎么验 |
|---|---|---|
| ① | **代码能跑** | 本机 `:androidApp:assembleDebug` 出 APK + 启动不崩 + 单测通过 |
| ② | **视觉美观性** | 子代理**读代码**审核，给 `文件:行号` 级意见。**不要截图/实机证据** |

⚠ **报告里不得声称**「看起来对不对」「界面好看」—— 只能声称「编译通过、测试通过」+ 代码级评审意见。

**视觉审核口径**（10 条非协商标准，默认挑刺，通过要靠挣）：
1. 动效要有理由（答不出「为什么动」= block）
2. 频率匹配（键盘发起 / 100+次每天 = **零动画**）
3. 缓动跟手（**UI 用 `ease-in` = block**）
4. UI <300ms
5. 原点与物理正确（**禁 `scale(0)`**）
6. 可打断
7. 只动 GPU 属性
8. 无障碍（reduced-motion 更温和而非归零）
9. 进入退出不对称
10. 一致性

**审核输出格式强制**：`| Before | After | Why |` 三列 markdown 表格，**禁止**「Before: … / After: …」分行列表。结论必须显式 **Block** 或 **Approve**。

---

## 11. 红线（违反会出事）

1. **不要删任何既有内容/文件/动画** —— 用户明确不容忍删除（已违反两次）。要删先复述连带影响并拿到明确确认
2. **不要动 `main` 上的旧 UI**（`ui/ds` + `ui/app` + `ui/pages` + `ui/chat`）—— 那是回退基线
3. **不要改后端 core**
4. **不要引入未列出的第三方依赖**；换库前先跑**探针**（加依赖 + 3 行最小调用 + 一条标准向量断言 → 推分支跑 CI，约 6 分钟），绿了才写实现
5. **不要把 CSS 属性名搬进 Kotlin**
6. **不要 import `com.kyant.backdrop.catalog.*`**（不在发布物里，编不过）
7. **不要用 Miuix `Glass*` 系列**（无折射）
8. **不要 `git add .` / `git add -A`** —— 只暂存目标文件
9. **未经用户明确要求不提交、不推送、不部署**；一个 PR 只做一件事；**合并由仓库 owner 做，我们不自行合并**
10. commit message 用中文，格式 `<type>: <中文描述>`（type = feat/fix/perf/chore/balance/refactor/docs）

---

## 12. 已知陷阱清单

### 构建
- `com.android.application` + KMP 同模块 → AGP 9 警告，AGP 10 移除绕过开关（**A0 已解决**）
- AGP 9 有**内置 Kotlin**，apply `org.jetbrains.kotlin.android` 直接报错
- `androidTarget()` 与 `com.android.kotlin.multiplatform.library` 不兼容，必须用 `kotlin { android { } }`
- 首次编译 3–5 分钟无输出，**不是挂了**
- worktree 的 sparse-checkout 会让 `core/` `androidApp/` 消失 → `git sparse-checkout add`

### 测试
- **`Tests run: 0` + `BUILD SUCCESSFUL` = 一条测试都没跑**
- 数字只看控制台汇总行，**不对 surefire 目录求和**
- `-Dtest=A,B` 用逗号（`+` 是方法连接符，会静默空跑）
- 「快机器才暴露」的缺陷：测试假设了某个中间状态或时序，本地慢时序错开，CI 快就炸

### Git
- `gh` token **有** `workflow` scope（`'gist', 'read:org', 'repo', 'workflow'`）—— 之前文档说缺是错的
- GitHub 出口走本机 FastGithub（`http.https://github.com.proxy=http://127.0.0.1:38457`）
- `mvn clean` 会删掉已打包的 jar（`test` 阶段不产 jar）→ **打包排在所有审查之后**

### 文档权威排序
1. `docs/ANDROID-UI-REFACTOR.md`（951 行，**本次重构的活文档**：现状基线 + 9 轮用户需求 + 实施方案 + 变更记录）
2. `batch-results/ui-feature-inventory.md`（340 条验收项）
3. `docs/QUICKSTART.md`（构建步骤仍有效）
4. ~~`docs/visual-language.md`~~、~~`docs/DEVELOPING.md`~~、~~`docs/ENVIRONMENT.md`~~ —— **已归档**到 `docs/archive/`（描述已废弃的 `skin/` 架构与 haze 依赖）

---

## 13. 子代理模型分派规则

| 任务类型 | 模型 |
|---|---|
| **前端**（界面/排版/视觉/动效/设计系统/页面/组件/玻璃套用） | `auto/minimax-m4` |
| **后端或其他**（core/协议/数据源/状态机/构建/CI/文档/审查） | `auto/deepseek-v4.1-flash` |

⚠ `delegate_task` 的 task **没有 `model` 字段** —— 模型由 `delegation.model` **全局**决定 ⇒ **一波内只能同模型**，混了前端与后端就拆两波。派棒前先 `delegate_task list` 确认无在跑子代理。

---

## 14. 立刻可做的第一步

```bash
cd /root/HermesWorkspace/vade-client-wt/a1-ds
git sparse-checkout add core androidApp .github   # 若缺目录
export ANDROID_HOME=/opt/android-sdk
echo "sdk.dir=/opt/android-sdk" > local.properties

# 1. 先读 5 个半成品文件，判断能否复用
find androidApp/src/main/kotlin/vade/android/design -name '*.kt' -exec wc -l {} +

# 2. 试着编译，看半成品有多少错
/opt/gradle/gradle-9.6.1/bin/gradle :androidApp:assembleDebug --no-daemon --console=plain

# 3. 按 §7.2 的 7 条判据补完，每完成一项就 commit
```

**别重做 A0/A0b**（已完成并验证）。**别从零重写 A1**（有 888 行可复用）。

---

## 15. 关键文件索引

| 路径 | 内容 |
|---|---|
| `docs/ANDROID-UI-REFACTOR.md` | **活文档**，951 行：现状基线 / 9 轮需求 / 实施方案 / 变更记录 |
| `batch-results/ui-feature-inventory.md` | 340 条验收项（81KB） |
| `batch-results/a0-arch.md` | A0 拆分报告 |
| `batch-results/a0-contract-guard-review.md` | A0 契约守卫审查报告（17KB） |
| `batch-results/a0b-ci-fix.md` | A0b CI 修复报告 |
| `batch-results/docs-archive-push.md` | 文档归档与推送报告 |
| `docs/archive/` | 已归档的 3 份过时文档 |
| `androidApp/src/main/kotlin/vade/android/design/` | **A1 半成品（你要接着做的）** |

---

*文档结束。有疑问先读 `docs/ANDROID-UI-REFACTOR.md`，那里有每一轮用户需求的原话与决策依据。*
