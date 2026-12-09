# R1 · Vade Liquid Glass 设计系统底座

分支 `tmp/r1-foundation`（基线 `27e8ee7`）。本棒只新增 `vade/ui/ds/`，未删除、未修改任何既有文件，`skin/` 原样保留，构建文件未动。

## 0. 一句话结论

新建了一套**不依赖旧 `Skin` 接口**的设计系统：语义令牌（亮/暗 + 动效曲线）→ `VadeTheme`（包 `MiuixTheme`）→ 8 个 backdrop 玻璃组件 → 三端能力探测/降级 → 一页可验收的展厅。全部代码**未经编译验证**（本机无 Gradle / Android SDK），见第 6 节。

## 1. 文件清单（21 个 .kt，2127 行）

| 文件 | 行数 |
|---|---|
| `commonMain/.../ds/tokens/VadeTokens.kt` | 304 |
| `commonMain/.../ds/theme/VadeTheme.kt` | 157 |
| `commonMain/.../ds/motion/VadeMotion.kt` | 53 |
| `commonMain/.../ds/motion/PressScale.kt` | 49 |
| `commonMain/.../ds/motion/ReducedMotion.kt`（expect） | 20 |
| `commonMain/.../ds/platform/BackdropSupport.kt`（expect） | 26 |
| `commonMain/.../ds/components/GlassSurface.kt` | 184 |
| `commonMain/.../ds/components/GlassCard.kt` | 61 |
| `commonMain/.../ds/components/GlassButton.kt` | 80 |
| `commonMain/.../ds/components/GlassIconButton.kt` | 69 |
| `commonMain/.../ds/components/GlassBottomBar.kt` | 146 |
| `commonMain/.../ds/components/GlassTopBar.kt` | 102 |
| `commonMain/.../ds/components/GlassSheet.kt` | 203 |
| `commonMain/.../ds/components/GlassDialog.kt` | 154 |
| `commonMain/.../ds/demo/DesignSystemGallery.kt` | 417 |
| `androidMain/.../ds/motion/ReducedMotion.android.kt` | 27 |
| `androidMain/.../ds/platform/BackdropSupport.android.kt` | 14 |
| `desktopMain/.../ds/motion/ReducedMotion.desktop.kt` | 21 |
| `desktopMain/.../ds/platform/BackdropSupport.desktop.kt` | 9 |
| `wasmJsMain/.../ds/motion/ReducedMotion.wasmJs.kt` | 17 |
| `wasmJsMain/.../ds/platform/BackdropSupport.wasmJs.kt` | 14 |

（`...` = `composeApp/src/<sourceSet>/kotlin/vade/ui`。）

## 2. 令牌与主题

`VadeTokens` = `VadeColors + VadeSpacing + VadeRadii + VadeTypography + VadeMotionTokens + VadeGlassTokens + isDark`，全部 `@Immutable data class`，经 `staticCompositionLocalOf`（`LocalVadeTokens`）下发，默认值是亮色令牌（漏包主题也不白屏）。

- **颜色 14 槽**：`background / surface / surfaceElevated / primary / secondary / danger / success / warning / onBackground / onSurface / onPrimary / onDanger / textSecondary / textDisabled / divider`（亮/暗两套值）。
  - 对比度已用 WCAG 公式核算：白字/`#2A62D4` 5.53:1；白字/`#C93030` 5.32:1；`#9A5B00` 在 `#F5F5F7` 上 4.98:1；暗色正文 16.84:1。
- **间距**：`space4/8/12/16/20/24/32/48`。
- **圆角**：`sm 8 / md 12 / lg 16 / xl 24 / full 999`。
- **字号**（含行高/字重）：`display 34/40 Bold`、`title 24/30 SemiBold`、`subtitle 17/24 SemiBold`、`body 15/22 Normal`、`caption 13/18 Normal`、`micro 11/14 Medium`。
- **动效**：`fastMs 120 / standardMs 200 / slowMs 300 / drawerMs 400` + `enter / move / drawer` 三条 `Easing`（数值唯一来源在 `motion/VadeMotion.kt`，令牌只是装进去）。
- **玻璃**：`blurRadius 20dp / lensHeight 12dp / lensAmount 24dp / tintAlpha 0.45 / borderAlpha 0.55`。

主题：

```kotlin
@Composable
fun VadeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
)
```

内部固定包 `MiuixTheme(controller = ThemeController(...))`。`dynamicColor=false` 用 `ColorSchemeMode.System`（读 `isDark = darkTheme`，可强制亮/暗）；`true` 用 `ColorSchemeMode.MonetSystem`（miuix 自己处理 Android 12+ 与其它平台回落）。Monet 生效后，`VadeColors` 从 `MiuixTheme.colorScheme` 反推背景/表面/强调/危险/文字层级，`success/warning` 保持固定值（动态色里没有语义上的成功/警告）。`VadeDesign` 是组件读取口（`VadeDesign.colors.primary` / `VadeDesign.spacing.space16`）。

## 3. 组件 API 签名

### `GlassSurface.kt`
```kotlin
val LocalVadeBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(VadeDesign.radii.lg),
    tint: Color = VadeDesign.colors.surface.copy(alpha = VadeDesign.glass.tintAlpha),
    blurRadius: Dp = VadeDesign.glass.blurRadius,
    lensHeight: Dp = VadeDesign.glass.lensHeight,
    lensAmount: Dp = VadeDesign.glass.lensAmount,
    backdrop: Backdrop? = LocalVadeBackdrop.current,
    highlight: Highlight? = Highlight.Ambient,
    borderColor: Color = VadeDesign.colors.divider.copy(alpha = VadeDesign.glass.borderAlpha),
    borderWidth: Dp = 1.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
)

@Composable
fun GlassBackdropHost(
    backdrop: LayerBackdrop,
    modifier: Modifier = Modifier,
    background: @Composable BoxScope.() -> Unit,
    content: @Composable () -> Unit,
)
```
支持时：`vibrancy + blur + lens(chromaticAberration=true) + Highlight`，`tint` 在 `onDrawSurface` 里画。`lens` 只对 `RoundedCornerShape`/`Capsule` 启用（其它形状自动只保留模糊，避免库在 draw 阶段抛 `UnsupportedOperationException`）。不支持时：`clip + background(tint) + 顶部 16% 白渐变 + 1dp 描边`。

### `GlassCard.kt`
```kotlin
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(VadeDesign.radii.lg),
    contentPadding: PaddingValues = PaddingValues(VadeDesign.spacing.space16),
    content: @Composable ColumnScope.() -> Unit,
)
```
`onClick != null` 时加 `clickable(indication = null)` + `pressScale(0.97 / 120ms / ease-out)`；否则纯展示。

### `GlassButton.kt`
```kotlin
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dangerous: Boolean = false,
    content: @Composable RowScope.() -> Unit,
)
```
`Capsule()` 底座，`minHeight 44dp`，底色 `primary/danger @92%`，文字色经 `LocalContentColor` 下发；按压 0.97 回弹。

### `GlassIconButton.kt`
```kotlin
@Composable
fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 44.dp,
    tint: Color = VadeDesign.colors.surface.copy(alpha = VadeDesign.glass.tintAlpha),
    contentColor: Color = VadeDesign.colors.onSurface,
    content: @Composable () -> Unit,
)
```
`Capsule()` + 正方形 = 圆；同样按压反馈。

### `GlassBottomBar.kt`
```kotlin
@Immutable
data class VadeTab(val title: String, val icon: @Composable () -> Unit)

@Composable
fun GlassBottomBar(
    tabs: List<VadeTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = Capsule(),
)
```
选中指示器 = 一个 tab 宽的胶囊，`offset` 按 `animateFloatAsState(index)` 滑动，`Move` 曲线 200ms；减少动效时 0ms 直接跳。底栏高 56dp + 外 6dp，含 `navigationBarsPadding`。

### `GlassTopBar.kt`
```kotlin
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    largeTitle: Boolean = false,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    shape: Shape = RoundedCornerShape(VadeDesign.radii.xl),
)
```
大标题走 `display`，小标题走 `title`；内部 `WindowInsets.statusBars.only(Top)`。

### `GlassSheet.kt`
```kotlin
@Composable
fun GlassSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
)
```
页面级覆盖层。进场 400ms `Drawer` 曲线，退出 400ms `Enter`（ease-out）；遮罩透明度跟 `progress`。`VelocityTracker` 判速：向下拖过 35% 或松手速度 > **0.11 dp/ms** 即关；未过关则 200ms 回弹。`rememberUpdatedState(onDismissRequest)` 防 `pointerInput(Unit)` 捕获旧回调。减少动效：只留遮罩淡出。

### `GlassDialog.kt`
```kotlin
@Composable
fun GlassDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    confirmText: String? = null,
    dismissText: String? = null,
    onConfirm: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
)
```
页面级覆盖层。`scale = 0.95 + 0.05*progress` + `alpha = progress`，200ms ease-out；减少动效时 scale 恒 1、只留透明度。最大宽 420dp，内容走 `GlassSurface(xl 圆角)`。

### `DesignSystemGallery.kt`
```kotlin
@Composable
fun DesignSystemGallery(modifier: Modifier = Modifier)
```
一页包含全部 8 个组件 + 亮/暗 `Switch` + Monet `Switch` + 色板；高饱和渐变 + 三个光斑作为 backdrop 背景（否则玻璃看不出模糊/折射）。底部 4 个 tab：聊天 / 搜索 / 模块 / 设置。接线方式写在 KDoc：`@Composable fun App() { DesignSystemGallery() }`。

## 4. 动效参数表（对照 emil 标准）

| emil 规则 | 本实现 | 位置 |
|---|---|---|
| UI 动画 < 300ms | fast 120 / standard 200 / slow 300 | `VadeMotion`、`VadeMotionTokens` |
| 模态/抽屉可到 500ms | 抽屉 400ms | `VadeMotion.DrawerMs` |
| 进入/退出只用 ease-out，永不用 ease-in | 进入 `Enter`，退出也用 `Enter`（Sheet/Dialog） | `GlassSheet`、`GlassDialog` |
| 强 ease-out `0.23,1,0.32,1` | `VadeMotion.Enter = CubicBezierEasing(0.23f,1f,0.32f,1f)` | `motion/VadeMotion.kt` |
| 屏幕内移动 `0.77,0,0.175,1` | `VadeMotion.Move`；底栏指示器用 | `GlassBottomBar` |
| 抽屉 `0.32,0.72,0,1` | `VadeMotion.Drawer`；Sheet 进场用 | `GlassSheet` |
| 按钮按压缩放 0.97，100–160ms | `pressScale(pressedScale=0.97, duration=120)` | `motion/PressScale.kt` |
| 进入禁止 scale(0) | Dialog 用 `0.95 → 1` | `GlassDialog` |
| 列表 stagger 30–80ms | 本棒没有列表动画（不属于 8 组件），未引入 | — |
| reduced-motion：减动不减信息 | `rememberReducedMotion()`；Sheet/Dialog 保留 alpha、去掉位移/缩放；指示器 0ms；按压缩放关闭 | 各组件 + `ReducedMotion.*` |
| 高频操作不加动画 | 本棒没有快捷键路径；`pressScale` 只在点击类组件上 | — |

`rememberReducedMotion()` 三端：Android `Settings.Global.ANIMATOR_DURATION_SCALE == 0`；Desktop `awt.reduceMotion` 桌面属性 → `vade.reducedMotion` 系统属性；wasmJs `matchMedia('(prefers-reduced-motion: reduce)')`。全部 `runCatching`，拿不到返回 false。

## 5. 三端降级策略

| 平台 | `platformBackdropSupported()` | 结果 |
|---|---|---|
| Android | `SDK_INT >= 31 && isRenderEffectSupported()` | 12+ 走真模糊+折射；7–11 降级纯色+描边+高光 |
| Desktop (JVM/Skiko) | `isRenderEffectSupported()` | 走真模糊+折射 |
| Wasm | **硬编码 `false`** | 一律降级纯色+描边+高光（`RenderEffect` 在 canvas 后端未做像素验证，不押注） |

`isBackdropSupported()` 是公共入口：`backdropSupportOverride ?: runCatching { platformBackdropSupported() }.getOrDefault(false)`。任何探测异常都收敛到 `false`，`GlassSurface` 走 `fallbackGlass`，不会崩、不会白屏。`backdropSupportOverride` 是 `internal` 测试缝，后续单测可以让降级路径真正被执行。

Wasm 若后续截图确认 `RenderEffect` 可用，把 `BackdropSupport.wasmJs.kt` 改成 `isRenderEffectSupported()` 一个词即可，组件侧零改动 —— 这正是把能力判定从组件里抽出来的原因。

## 6. 验证到什么程度（**未经编译**）

**已做：**
1. 21 个文件全部用 Kotlin 编译器（Gradle 自带 1.9.24）做**语法级**解析：0 syntax error（86 万行上下文里的 unresolved reference 全部来自缺失 Compose/miuix 类路径）。
2. 每个三方符号都与 **Maven Central 上 0.9.5-rc05 / 2.0.2 / 1.2.1 的 sources jar** 对照过：
   - `MiuixTheme(controller, textStyles, content)`、`ThemeController(colorSchemeMode, lightColors, darkColors, isDark)`、`ColorSchemeMode.MonetSystem`；
   - `Colors.copy(...)` 的 34 个具名参数逐个存在于 `Colors` 构造器（53 个参数）中；
   - `drawBackdrop` 的 `highlight/shadow/onDrawSurface`、`blur`、`lens(refractionHeight, refractionAmount, chromaticAberration)`、`vibrancy()`；
   - `LayerBackdrop` / `layerBackdrop` / `rememberLayerBackdrop`；`Capsule() : RoundedRectangularShape`；
   - miuix `Text` / `Switch` / `LocalContentColor` / `defaultTextStyles()`。
3. `grep` 确认 `ds/` 内**没有** `androidx.compose.material3` 直接 import，**没有** `vade.ui.skin` import（注释里提到不算）。
4. `git status` 确认只有 `ds/` 四个新目录，无既有文件改动。

**没做 / 需要 CI 或真机：**
- **完整编译未跑**：本机无 Android SDK、无 `gradlew`；尝试用 Maven 上的 Compose/desktop 产物拼类路径时，`org.jetbrains.compose.runtime:runtime-desktop:1.13.0` 是 4KB 空包，缺 `foundation-layout` / `ui-graphics` / `ui-text` 等真实类，无法完成类型检查。**靠 push 后的 CI 编译。**
- 未跑任何 UI 截图；展厅的视觉（模糊/折射强度、亮暗可读性）需要截图验收。
- Wasm 上 `RenderEffect` 是否真的可用：未验证，所以本棒直接降级。
- Android Monet（`MonetSystem`）在真机上的取色结果未验证；`MiuiTheme` 内部路径可信，但没有设备。
- Desktop `awt.reduceMotion` 在不支持该桌面属性的桌面环境里会回落到 false（这是设计）。
- Sheet 速度阈值按 **dp/ms** 解释（0.11 dp/ms = 110 dp/s）；若验收要的是 px/ms，需要改 `DismissVelocityDpPerMs` 的换算。
- 未处理 RTL（底栏指示器/拖拽按 LTR 写）；未处理横屏/平板多栏。

## 7. 给下一棒的接口

- 接页面时用 `VadeTheme { GlassBackdropHost(backdrop = rememberLayerBackdrop(), background = { 背景画布 }) { 页面内容 } }`；
- 所有玻璃组件读 `LocalVadeBackdrop`，页面只要包一层 Host，不需要逐个传 backdrop；
- 组件样式开关优先用参数（`tint/shape/largeTitle`），不要在页面复制颜色字面量；
- 旧 `skin/` 与本套 `ds/` 在本棒没有引用关系，后续删除旧组件时不会牵连这里。
