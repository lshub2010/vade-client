# Vade Android 端前端重构 · 需求收集与方案文档

> **文档性质**：活文档。用户的每一轮补充要求**追加**进第 2 节，不覆盖、不改写历史轮次。
> 收齐后由父代理整理成第 4 节「实施方案」，经用户确认后才动源码。
>
> - 范围：**三端（Android / Desktop / Web）各自独立的前端界面**，维护**三份 UI**。后端（core）不动；协议层 / 数据源层保持现状，只要求**接线接好**。实施顺序：先 Android。
> - 仓库：`/root/HermesWorkspace/vade-client`（GitHub `lshub2010/vade-client`，**PUBLIC**）
> - 基线：`main` @ `16d611f`（= `origin/main`，该 sha 的 CI run = success）
> - 分支：`android-rewrite`（先做）/ `desktop-rewrite` / `web-rewrite`（后做），三支同基于 `16d611f`
> - 开工纪律：见技能 `vade-dev-loop` + `minecraft-dev-delivery`（方案报告 → 用户确认 → 派棒 → 两轮独立只读审查 → 父代理复验 → 才 push/PR）

---

## 0. 状态

| 项 | 状态 |
|---|---|
| 需求收集 | 🟡 **进行中** — 第 3 轮已录，等第 4 轮 |
| 技术栈敲定 | ⬜ 待用户提出具体要求后重新敲定 |
| 分支建立 | ✅ **已完成** — `android-rewrite` / `desktop-rewrite` / `web-rewrite`，三支同基于 `16d611f` |
| 旧改动处置 | ✅ **已抛弃**（备份可还原，见 §1.8） |
| Handoff 文档 | ✅ **已归档** → `docs/archive/UI-REWRITE-HANDOFF-2026-12-11.md` |
| 实施方案（第 4 节） | ⬜ 未开始（需求收齐后整理） |
| 源码改动 | ⬜ **零**（未获确认前不改任何源码） |

---

## 1. 现状基线（只读盘点，2026-12-12 现算）

### 1.1 仓库与分支

| 项 | 值 |
|---|---|
| 仓 | `vade-client`，`main` = `origin/main` @ `16d611f` |
| 工作区 | 干净，仅 1 个未跟踪文件 `batch-results/ui-feature-inventory.md` |
| HEAD 的 CI | success |
| ⚠ 已知异常 | `main` 上 PR #44（`6382fec` 聊天页接真连接）那次 run 是 **failure**；后续 #45–#47 均 success。与本次重构无关，开工时顺手查清是偶发还是真缺口。 |

### 1.2 规模（现算，非印象）

| 源集 | 文件数 | 行数 |
|---|---|---|
| `commonMain` | 156 | 44,203 |
| `desktopTest` | 130 | 34,525 |
| `androidMain` | **9** | **365** |
| `desktopMain` | 9 | 358 |
| `wasmJsMain` | 10 | 455 |
| **合计** | **314** | **79,906** |

测试基线：124 个测试文件、**1,376 处 `@Test`**。

### 1.3 ⚠ 关键结构事实：Android 端没有独立的界面层

**这是本次重构最重要的前提。**

`androidMain` 只有 9 个文件 / 365 行，其中**没有一个是界面代码**——全部是平台 `actual` 实现 + 入口：

| 文件 | 行 | 性质 |
|---|---|---|
| `MainActivity.kt` | 107 | 入口（edge-to-edge / 系统栏配色 / 平台 Context 安装 / 调 `VadeApp()`） |
| `data/SourceConfig.android.kt` | 50 | `actual` 数据源配置（intent extras） |
| `protocol/VadeHttpClient.android.kt` | 49 | `actual` OkHttp 引擎 |
| `platform/Preferences.android.kt` | 49 | `actual` 偏好存储 |
| `data/PairingStore.android.kt` | 41 | `actual` SharedPreferences 配对凭据 |
| `ds/motion/ReducedMotion.android.kt` | 27 | `actual` 读 `ANIMATOR_DURATION_SCALE` |
| `app/BackHandler.android.kt` | 21 | `actual` `androidx.activity` BackHandler |
| `ds/platform/BackdropSupport.android.kt` | 14 | `actual` 玻璃能力探测（`SDK_INT >= 31 && isRenderEffectSupported()`） |
| `chat/TouchPlatform.android.kt` | 7 | `actual val isTouchPlatform = true` |

**全部界面（`ui/ds` 设计系统 + `ui/app` 外壳 + `ui/pages` 页面 + `ui/chat` 聊天）都在 `commonMain`**，三端共用同一棵树。Android 端 `MainActivity` 只做三件事后直接 `VadeApp(realSources = rememberRealSources())`。

⇒ **「只重构 Android 端前端界面」在当前架构下无法靠只改 `androidMain` 实现**，必须二选一（见第 3 节待决问题 Q1）。

### 1.4 commonMain 各目录行数（判断哪些属「界面」）

| 目录 | 文件 | 行 | 归类 |
|---|---|---|---|
| `pages` | 38 | 12,182 | 🎨 界面 |
| `data` | 20 | 5,619 | 🔌 数据源（不动） |
| `protocol` | 12 | 5,734 | 🔌 协议（不动） |
| `chat` | 16 | 5,213 | 🎨 界面（聊天状态与渲染） |
| `admin` | 10 | 4,389 | 🔌 绑定管理面（含表单 UI，边界待定） |
| `module` | 8 | 2,474 | 🎨 界面（模块页渲染） |
| `app` | 10 | 2,314 | 🎨 界面（外壳：导航/顶栏/返回栈/断点） |
| `ds` | 16 | 2,096 | 🎨 界面（设计系统：令牌/主题/8 玻璃组件/动效） |
| `meta` | 7 | 1,330 | 🟡 会话元数据/分组（状态，边界待定） |
| `search` | 4 | 720 | 🎨 界面 |
| `usage` | 2 | 651 | 🎨 界面 |
| `subagent` | 4 | 535 | 🎨 界面 |
| `icon` | 4 | 524 | 🎨 界面（图标映射） |
| `model` | 1 | 181 | 🟡 模型（边界待定） |
| `component` | 2 | 146 | 🎨 界面（insets） |
| `platform` | 2 | 95 | 🔌 平台抽象（不动） |

🎨 界面类合计约 **26,000 行**；🔌 协议+数据+平台约 **15,800 行**（应保持不动）。

### 1.5 Android 构建配置

| 项 | 值 |
|---|---|
| `namespace` | `vade.ui` |
| `applicationId` | `io.github.lshub2010.vade` |
| `minSdk` / `targetSdk` | 24 / 36 |
| `compileSdk` | 37.2（`release(37) { minorApiLevel = 2 }`） |
| `versionCode` / `versionName` | 8 / 派生自 `gradle.properties` 的 `vadeVersion` |
| JVM target | 17 |
| 工具链 | Gradle 9.6.1 + AGP 9.5.1 + Kotlin 2.4.20/2.4.21 + CMP 1.12.0→1.13.0 |
| 权限 | `INTERNET` |
| 特性 | edge-to-edge；`networkSecurityConfig`（cleartext 按 host 白名单：loopback / emulator host alias / `.local`） |
| Manifest 备注 | `tools:overrideLibrary="top.yukonga.miuix.kmp.blur"`（该库声明 minSdk 33，本应用保持 24） |

### 1.6 当前技术栈（**待用户重新敲定**）

| 层 | 现状 |
|---|---|
| 基础组件 | `top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc05` |
| 液态玻璃 | `io.github.kyant0:backdrop:2.0.2`（真折射）+ `io.github.kyant0:shapes:1.2.1` |
| 背景模糊 | `dev.chrisbanes.haze:haze:2.1.0` + `haze-blur:2.1.0`（与 backdrop **并存**，注释写明是临时状态） |
| 图标 | `com.composables:icons-tabler-{cmp,outline-cmp,filled-cmp}:2.2.1` |
| 网络 | Ktor 3.6.1（Android = OkHttp 引擎） |
| 加密 | `dev.whyoleg.cryptography:*:0.6.0`（Android 额外 `provider-jdk-bc`） |
| Android 专属 | `androidx.activity:activity-compose:1.9.3` |

设计系统现行口径见技能 `vade-dev-loop` → `references/design-system.md`（8 个玻璃组件、emil 动效常量、三端降级、wasmJs 主动降级）。

### 1.7 上一轮重构（12-09～12-11，14 个 PR）

387 文件变动，**+22,856 / −70,648**，删 233 文件、增 107 文件。

| PR | 棒 | 内容 |
|---|---|---|
| #33 | — | 升级 Compose 1.13 / Kotlin 2.4.21，引入 Liquid Glass |
| #34 | 1 | Liquid Glass 设计系统底座 |
| #35 | 2 | 应用外壳（导航/顶栏/返回栈/四档断点） |
| #36 / #37 | 3A / 3B | 会话列表页 + 详情页骨架 / 聊天渲染（14 种行形态）+ 输入框 + 滚动锚点 |
| #38 | 4A | 会话/详情/聊天页面接进 VadeApp |
| #39 | 4B | 活动/能力/我的/技能/记忆 5 个页面 |
| #40 | 5 | 补齐 8 个高价值缺口 |
| #41 | 6 | 补 153 条测试 + 修测试抓出的两个假源缺陷 |
| #42 | 7 | **删除旧 UI（skin/shell/destinations 共 2 万行）**，三端入口切到 VadeApp |
| #43 | 8 | 五个页面接真 core 数据源 |
| #44 | 9 | 聊天页接真连接（RealChatTurnGateway） |
| #45 | — | CI 去掉 android job 的 `continue-on-error` |
| #46 | 11 | 附件上传接真 blob 通道（RealAttachmentUploader） |
| #47 | 12 | 断线时禁用输入框（ChatPage connected 接线） |

验收基准表：`batch-results/ui-feature-inventory.md`（81KB / 1,042 行，A–O 十四类逐项标 `已实现 / 已实现但有缺陷 / 文档有·客户端缺 / core有·客户端缺 / 占位`）。

### 1.8 已执行的处置（2026-12-12，父代理执行，用户确认）

用户第 3 轮拍板：**「A 先抛弃，B 的话 Handoff 直接归档，C 是第一张，D 分支命名直接沿用」**。

| 步 | 动作 | 结果 |
|---|---|---|
| 1 | 备份 `android-rewrite` worktree 的 21 个未提交改动 | `/root/HermesWorkspace/vade-abandoned-backup/android-rewrite-uncommitted-20261212.patch`（115,010 字节 / 2,424 行，md5 `03802403dd8fda4ccf2cd8e0bd2165fc`，`git apply --check --reverse` 验证**可完整回放**） |
| 2 | 备份改动清单 | `…/android-rewrite-uncommitted-files.txt`（21 行） |
| 3 | 备份 Handoff 原件 | `…/UI-REWRITE-HANDOFF.original.md`（20,761 字节） |
| 4 | **丢弃** 21 个未提交改动（+972/−425） | `git checkout -- .` → 改动文件数 **0** |
| 5 | **归档** Handoff 文档 | `git mv docs/UI-REWRITE-HANDOFF.md docs/archive/UI-REWRITE-HANDOFF-2026-12-11.md` → 提交 `af0e6c8` |
| 6 | 建 `desktop-rewrite` / `web-rewrite` | 两支均基于 `16d611f`（merge-base 验证一致） |
| 7 | 解除 `android-rewrite` 对 `origin/main` 的 upstream | 现在是独立分支线（`git rev-parse @{upstream}` 报 no upstream） |

**被抛弃内容摘要**（用户已知悉并确认）：上一轮 UI 视觉升级，含 `GlassSurface.kt` 按压四重反馈（+226/−44）、`VadeTokens.kt` 大圆角阶梯 12/16/20/28/36/full（+137/−67）、`GlassBottomBar.kt` 可横向拖拽（+109/−21）、`VadeApp.kt` 转场改 `AnimatedContent`（+75/−40）、`GlassTopBar` 拆 `BlurBar`+`TopBarContent`、`ChatRows` 用户气泡大圆角+尖角、`VadeTokensTest.radiiAreLargeByDesign()` 新断言等。桌面上的 `Vade-android-重写版-1207.apk` / `Vade-android-顶栏修正-1207.apk` 即这套代码的产物。

⚠ **备份目录不入库**（`/root/HermesWorkspace/vade-abandoned-backup/`），需要时可 `git apply` 还原。

### 1.9 三端分支现状（2026-12-12 建）

| 分支 | HEAD | 说明 |
|---|---|---|
| `main` | `16d611f` | 旧 UI（`commonMain` 三端共用树），作为回退基线，**不动** |
| `android-rewrite` | `af0e6c8` | Android 重写线；比 `main` 多 2 个 docs 提交（`11d415f` 建 Handoff + `af0e6c8` 归档它） |
| `desktop-rewrite` | `16d611f` | Desktop 重写线，待开工 |
| `web-rewrite` | `16d611f` | Web 重写线，待开工 |

⚠ **三个分支远程都不存在**（`git ls-remote --heads origin` 对三个名字零命中），全是本地分支，**从未推送**。

---

## 2. 用户需求轮次（逐轮追加，不改写）

### 第 1 轮（2026-12-12）

> 「我需要先重构 Android 端，只重构前端界面，后端你不用管，只要接线接好就行了。技术栈可以在我提出具体要求后重新敲定。你需要写一个重构文档，把我接下来每轮补充的要求都写到重构文档中，最后整理方案，再实施。」

拆解为约束：

| # | 约束 | 性质 |
|---|---|---|
| R1-1 | **范围 = Android 端**（先做 Android，不含 Desktop / wasmJs） | 硬 |
| R1-2 | **只重构前端界面** | 硬 |
| R1-3 | **后端（core）不动** | 硬 |
| R1-4 | **接线要接好** —— 界面重写后仍能连真 core、收发消息、上传附件等 | 硬 |
| R1-5 | **技术栈等用户提出具体要求后重新敲定** —— 当前栈不算数 | 硬 |
| R1-6 | **本文档为需求收集载体**，逐轮追加，最后整理方案再实施 | 流程 |

### 第 2 轮（2026-12-12）

> 「A，三端全部独立，维护三分 UI，VadeClient 应该要有三个分支了」

| # | 约束 | 性质 |
|---|---|---|
| R2-1 | 采纳 **A 档**：新建端专属界面树，`commonMain` 旧界面不动 | 硬 |
| R2-2 | **三端全部独立** —— Android / Desktop / Web 各有一份自己的 UI | 硬（**扩展 R1-1**） |
| R2-3 | **维护三份 UI**（不是一份共用树） | 硬 |
| R2-4 | vade-client 要有**三个分支** | 硬 |

### 第 3 轮（2026-12-12）

> 「A 先抛弃，B 的话 Handoff 直接归档，C 是第一张，D 分支命名直接沿用」

此轮是对父代理四个提问的逐条裁决（对应 §1.8 已执行）：

| # | 提问 | 裁决 | 落地 |
|---|---|---|---|
| Q-A | 那 21 个未提交改动（+972/−425）怎么处理？ | **抛弃** | 已备份后 `git checkout -- .`，改动数归 0 |
| Q-B | `UI-REWRITE-HANDOFF.md` 与本文档什么关系？ | **Handoff 直接归档** | `git mv` → `docs/archive/UI-REWRITE-HANDOFF-2026-12-11.md`，提交 `af0e6c8` |
| Q-C | 三端独立 = 三份各自实现？还是 Android 做完搬给另两端？ | **第一张**（三份各自实现，不照搬代码） | 写入 §3 Q1 结论 |
| Q-D | 分支命名 | **直接沿用** `android-rewrite` / `desktop-rewrite` / `web-rewrite` | 已建三支 |

| # | 约束 | 性质 |
|---|---|---|
| R3-1 | 上一轮未提交的 21 文件视觉升级**全部抛弃**（含两个 APK 对应源码） | 硬 |
| R3-2 | Handoff 文档**归档**，不作为本轮设计规范依据（其设计口径作废） | 硬 |
| R3-3 | 三端**各自独立实现 UI**，不把 Android 代码搬给 Desktop/Web | 硬 |
| R3-4 | 分支名沿用 `android-rewrite` / `desktop-rewrite` / `web-rewrite` | 硬 |

### 第 4 轮（2026-12-12）

> 「验收标准是代码能跑，然后子代理审核（模型也改成 auto/minimax-m4）视觉美观性（通过读代码）」

| # | 约束 | 性质 |
|---|---|---|
| R4-1 | **验收标准① = 代码能跑**（编译通过、能启动、不崩） | 硬 |
| R4-2 | **验收标准② = 子代理审核视觉美观性**，方式为**通过读代码**（不要求截图/实机） | 硬 |
| R4-3 | 子代理模型改为 **`auto/minimax-m4`** | 硬 |
| R4-4 | **不需要**实机/模拟器截图证据（读代码即可） | 硬 |

**配置落地**（2026-12-12，父代理执行）：

```bash
hermes config set delegation.model auto/minimax-m4
# 回读：auto/minimax-m4
# provider=magpie / base_url=http://127.0.0.1:3425/v1 / api_mode=chat_completions
#   ↑ 三项与主模型一致（技能要求：显式设 model 时必须同时对齐，否则子代理解析不到模型）
# 改前确认 delegate_task list 为 0 个在跑子代理
```

⚠ 该配置**只对之后新派的子代理生效**，对已在跑的无影响。

### 第 5 轮（2026-12-12）

> 「我需要你使用 Miuix 组件库最新版和 AndroidLiquidGlass 组件库（都能在 github 找到，仓库名就是这个）」
>
> 追问「直接全部升掉」→ **版本全部升到最新，不做保守取舍**。

| # | 约束 | 性质 |
|---|---|---|
| R5-1 | 组件库 = **Miuix 最新版** + **AndroidLiquidGlass 最新版** | 硬 |
| R5-2 | **版本全部升到最新**（用户明确「直接全部升掉」） | 硬 |

**核实结果（对着 Maven Central 发布物核，非印象）**：

| 库 | GitHub 仓 | 最新版 | 发布日 | Maven 坐标 | star |
|---|---|---|---|---|---|
| Miuix | `compose-miuix-ui/miuix` | **`0.9.5-rc06`** | 2026-12-10 | `top.yukonga.miuix.kmp:miuix-ui` | 1,933 |
| AndroidLiquidGlass | `Kyant0/AndroidLiquidGlass` | **`2.0.2`** | 2026-12-02 | `io.github.kyant0:backdrop` | 5,064 |

⚠ **`AndroidLiquidGlass` 的发布物名是 `backdrop`**（仓库名 ≠ 坐标名）；配套形状库 `io.github.kyant0:shapes:1.2.1`。

**从 `.module` 元数据读出的依赖声明**：

```
miuix-ui:0.9.5-rc06
  ├─ org.jetbrains.compose.foundation:foundation:1.13.0
  ├─ org.jetbrains.kotlin:kotlin-stdlib:2.5.0
  ├─ androidx.navigationevent:navigationevent-compose:1.2.0
  └─ org.jetbrains.compose.material3:material3-window-size-class:1.13.0

backdrop:2.0.2
  ├─ org.jetbrains.kotlin:kotlin-stdlib:2.4.21
  ├─ org.jetbrains.compose.foundation:foundation:1.13.0
  ├─ org.jetbrains.compose.ui:ui:1.13.0
  └─ io.github.kyant0:shapes:1.2.1
```

**Android 变体存在性已核**：`miuix-ui` 有 `androidApiElements-published` / `androidRuntimeElements-published`；`backdrop` 有 `androidApiElements-published` / `androidRuntimeElements-published` / `desktopApiElements` / `wasmJsApiElements`。

**当前仓内矩阵 vs 升级后**（`android-rewrite` @ `af0e6c8`）：

| 项 | 现状 | 目标 | 动作 |
|---|---|---|---|
| `miuix-ui` | `0.9.5-rc05` | **`0.9.5-rc06`** | ⬆ 升级 |
| `backdrop` | `2.0.2` | `2.0.2` | ✅ 已是最新 |
| `shapes` | `1.2.1` | `1.2.1` | ✅ 已是最新 |
| Kotlin | `2.5.0` | `2.5.0` | ✅ 已满足 rc06 的 stdlib 2.5.0 要求 |
| Compose MP | `1.13.0` | `1.13.0` | ✅ 已是最新 |
| AGP | `9.5.1` | `9.5.1` | ✅ |
| Gradle | `9.6.1` | `9.6.1` | ✅ |

⇒ **实际只需改一行**：`miuix-ui` 从 `rc05` → `rc06`。Kotlin 已是 2.5.0（满足 rc06 的 stdlib 要求），其余全部已是最新。

**环境核实（修正了 §1 的旧判断）**：

| 项 | 事实 |
|---|---|
| 本机 Android SDK | ✅ **存在** `/opt/android-sdk`（此前文档写「本机无 Android SDK」是错的） |
| platforms | `android-34` / `android-36` / **`android-37.2`**（build 需要的已在） |
| build-tools | `34.0.0` / `36.0.0` —— ⚠ **缺 `37.0.0`**（CI 装的是 `build-tools;37.0.0`） |
| `ANDROID_HOME` | 未设（需 `local.properties` 或 env） |
| JDK | 21.0.13.1 |
| Gradle | 9.6.1（`/opt/gradle/gradle-9.6.1/bin/gradle`） |

### 第 6 轮（2026-12-12）

> 「要求前端覆盖所有功能。底栏使用液态玻璃组件，整体都是 MIUIX，参考组件库的组件示例，不要自己写。顶栏要求高斯模糊，从屏幕顶端向下模糊递减，顶栏占满宽度的。会话中输入框也是悬浮液态玻璃，组件库都有示例的」

| # | 约束 | 性质 |
|---|---|---|
| R6-1 | **前端覆盖所有功能** —— 不留占位、不留缺口 | 硬 |
| R6-2 | **底栏 = 液态玻璃组件** | 硬 |
| R6-3 | **整体都是 Miuix** —— 全局组件用 Miuix | 硬 |
| R6-4 | **参考组件库的组件示例，不要自己写** —— 能用官方示例就不要自造 | 硬 |
| R6-5 | **顶栏 = 高斯模糊，从屏幕顶端向下模糊递减，占满宽度** | 硬 |
| R6-6 | **会话输入框 = 悬浮液态玻璃** | 硬 |

#### 官方示例已核实（父代理实读源码，非凭文件名）

**① 顶栏（R6-5）→ `AndroidLiquidGlass` 的 `ProgressiveBlurContent.kt`**

路径：`app/src/commonMain/kotlin/com/kyant/backdrop/catalog/destinations/ProgressiveBlurContent.kt`（分支 `kmp`）

**完全命中三项要求**，核心代码：

```kotlin
Box(
    Modifier
        .drawPlainBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },
            effects = {
                blur(4f.dp.toPx())                      // ← 高斯模糊
                runtimeShaderEffect("AlphaMask", """
    uniform shader content;
    uniform float2 size;
    layout(color) uniform half4 tint;
    uniform float tintIntensity;
    half4 main(float2 coord) {
        float blurAlpha = smoothstep(size.y, size.y * 0.5, coord.y);   // ← 自上而下递减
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
        .fillMaxWidth(),                                 // ← 占满宽度
    contentAlignment = Alignment.Center
) { ... }
```

⇒ `blur(4.dp)` + `smoothstep(size.y, size.y*0.5, coord.y)`（y 从底到顶逐渐减弱）+ `fillMaxWidth()` + `RectangleShape`（无圆角、贴边）。

**② 底栏（R6-2）→ `AndroidLiquidGlass` 的 `LiquidBottomTabs.kt`**

路径：`app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidBottomTabs.kt`

实读 import 证实用到：`drawBackdrop` / `effects.blur` / `effects.lens`（真折射）/ `effects.vibrancy` / `backdrops.rememberLayerBackdrop` / `rememberCombinedBackdrop` / `highlight.Highlight` / `shadow.InnerShadow` / `shadow.Shadow` / `shapes.Capsule` / `DampedDragAnimation` / `InteractiveHighlight` / `Animatable` + `spring` + `snapshotFlow`（可拖拽）。

配套还有 `LiquidBottomTab.kt`（单个 tab）、`LiquidButton.kt` / `LiquidSlider.kt` / `LiquidToggle.kt`。

**③ 输入框（R6-6）→ Miuix 的 `GlassTextFieldDemo.kt`**

路径：`docs/demo/src/commonMain/kotlin/GlassTextFieldDemo.kt`

```kotlin
import top.yukonga.miuix.kmp.glass.GlassTextField   // ← Miuix 自带玻璃输入框

GlassTextField(state = usernameState, label = "Username")
GlassTextField(state = placeholderState, label = "Input something...", useLabelAsPlaceholder = true)
```

#### Miuix 官方示例全清单（73 个 `*Demo.kt`，`docs/demo/src/commonMain/kotlin/`）

**Glass 系列（15 个，直接可用）**：`GlassBottomSheetDemo` / `GlassCardDemo` / `GlassDialogDemo` / `GlassDropdownPopupDemo` / `GlassDropdownPreferenceDemo` / `GlassFloatingActionButtonDemo` / `GlassFloatingToolbarDemo` / `GlassIconButtonDemo` / `GlassNavigationBarDemo` / `GlassNavigationRailDemo` / `GlassPopupDemo` / `GlassSearchOverlayDemo` / `GlassSecondaryPopupDemo` / `GlassTabRowDemo` / `GlassTextFieldDemo` / `GlassTopAppBarDemo` / `GlassTransformPopupDemo`

**基础组件**：`BasicComponentDemo` / `ButtonDemo` / `CardDemo` / `CheckboxDemo` / `DividerDemo` / `IconButtonDemo` / `IconDemo` / `ProgressIndicatorDemo` / `RadioButtonDemo` / `SliderDemo` / `SwitchDemo` / `TextDemo` / `TextFieldDemo` / `BadgeDemo` / `SurfaceDemo` / `TooltipDemo` / `SnackbarDemo` / `NumberPickerDemo` / `ColorPaletteDemo` / `ColorPickerDemo`

**导航/骨架**：`ScaffoldDemo` / `TopAppBarDemo` / `NavigationBarDemo` / `NavigationRailDemo` / `NavExpandDemo` / `TabRowDemo` / `BreadcrumbBarDemo` / `SmallTitleDemo` / `FloatingActionButtonDemo` / `FloatingToolbarDemo` / `SearchBarDemo` / `PullToRefreshDemo`

**Preference 系列**：`ArrowPreferenceDemo` / `CheckboxPreferenceDemo` / `RadioButtonPreferenceDemo` / `SwitchPreferenceDemo` / `OverlayDropdownPreferenceDemo` / `OverlaySpinnerPreferenceDemo` / `WindowDropdownPreferenceDemo` / `WindowSpinnerPreferenceDemo` / `GlassDropdownPreferenceDemo`

**浮层（Overlay / Window 两套）**：`OverlayBottomSheetDemo` / `OverlayDialogDemo` / `OverlayDropdownMenuDemo` / `OverlayListPopupDemo` / `OverlayCascadingListPopupDemo` / `OverlayIconDropdownMenuDemo` / `OverlayIconCascadingDropdownMenuDemo` / `WindowBottomSheetDemo` / `WindowDialogDemo` / `WindowDropdownMenuDemo` / `WindowListPopupDemo` / `WindowCascadingListPopupDemo` / `WindowIconDropdownMenuDemo` / `WindowIconCascadingDropdownMenuDemo`

#### AndroidLiquidGlass 官方示例全清单（14 个 `*Content.kt`，`catalog/destinations/`）

`AdaptiveLuminanceGlassContent` / `BottomTabsContent` / `ButtonsContent` / `ControlCenterContent` / `DialogContent` / `GlassPlaygroundContent` / `HomeContent` / `LazyScrollContainerContent` / `LockScreenContent` / `MagnifierContent` / `ProgressiveBlurContent` / `ScrollContainerContent` / `SliderContent` / `ToggleContent`

**backdrop 库核心 API**（`backdrop/src/commonMain/kotlin/`）：`Backdrop` / `LayerBackdrop` / `CombinedBackdrop` / `CanvasBackdrop` / `EmptyBackdrop` / `Blur` / `Lens` / `ColorFilter` / `Highlight` / `InnerShadow` / `Shadow` / `Outline` / `RenderEffect` / `RuntimeShader` / `Shaders` / `ShapeProvider` / `LayerRecorder` / `DrawBackdropModifier` / `InverseLayerScope`

#### 「覆盖所有功能」的基准（R6-1）

验收基准表：`batch-results/ui-feature-inventory.md`（81KB / 1,042 行，A–O 十四类），逐项标 `已实现 / 已实现但有缺陷 / 文档有·客户端缺 / core有·客户端缺 / 占位`。

**重构纪律**（该表已写明）：
- `已实现` = **必须原样保留**
- `已实现但有缺陷` = 保留现有能力并补齐缺口
- `文档有·客户端缺` / `core有·客户端缺` = **本轮必须新增**
- `占位` = 不得伪装成已完成

⇒ R6-1「覆盖所有功能」= 上述五类全部落到 `已实现`，**无占位残留**。实施前须把该表逐项转成可勾验清单。

### 第 7 轮（2026-12-12）

> 「那个液态玻璃的尽量都用 AndroidLiquidGlass 的，这个又全套的折射盒动效」
>
> 澄清追问：「不是输入框示例，是组件直接套上去」

| # | 约束 | 性质 |
|---|---|---|
| R7-1 | **液态玻璃一律优先用 AndroidLiquidGlass（backdrop）** | 硬（**修正 R6-6**） |
| R7-2 | 理由：backdrop 有**全套折射 + 动效** | 依据 |
| R7-3 | 做法 = **把 backdrop 玻璃底座直接套在 Miuix 组件上**（不是找「输入框示例」） | 硬 |

#### ⚠ 修正第 6 轮的输入框方案

第 6 轮我指向 Miuix `GlassTextField`（`GlassTextFieldDemo.kt`）—— **按第 7 轮改为 backdrop 套 Miuix 组件**。

**理由（父代理实读源码核实）**：

| 项 | 事实 |
|---|---|
| backdrop 官方封装组件 | **只有 5 个**：`LiquidBottomTab` / `LiquidBottomTabs` / `LiquidButton` / `LiquidSlider` / `LiquidToggle` |
| backdrop 有输入框组件吗 | **没有**（全仓 grep `textfield|input|edittext|search` 零命中） |
| Miuix glass 底层 | **不是 backdrop** —— 是自研的 `miuix-glass`，依赖 `miuix-blur` + `miuix-material`，实现 `glassPanel`/`glass`/`glassShadow`/`glassSurface`，**无折射透镜** |
| backdrop 玻璃底座 API | `Modifier.drawBackdrop(backdrop, shape, effects, layerBlock, …)` —— **可套在任意 Composable 上** |

⇒ 结论：**Miuix 的 `Glass*` 系列不要用**（它是另一套玻璃实现，没有折射）。液态玻璃统一走 backdrop；Miuix 只提供**非玻璃**的组件骨架（`TextField` / `Card` / `Scaffold` / `TopAppBar` / `Preference` 等），再由 backdrop 套上玻璃底座。

#### 「套上去」的 API（父代理实读 `DrawBackdropModifier.kt`）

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

**折射三件套**（`effects` 块内，来自 `LiquidButton.kt` 实读）：

```kotlin
effects = {
    vibrancy()                        // 鲜艳度
    blur(2f.dp.toPx())                // 高斯模糊
    lens(12f.dp.toPx(), 24f.dp.toPx())  // 真折射透镜（尺寸, 折射高度）
}
```

**动效核心**（`catalog/utils/`，实读）：

| 类 | 作用 | 关键实现 |
|---|---|---|
| `InteractiveHighlight` | 按压/落点高光 | `spring(0.5f, 300f, 0.001f)` + `Animatable` + `RuntimeShader` + `pointerInput`；暴露 `pressProgress` / `offset` |
| `DampedDragAnimation` | 阻尼拖拽 | `spring(1f, 1000f, visibilityThreshold)` + `MutatorMutex` + `VelocityTracker` + `snapshotFlow` |
| `layerBlock` | 按压联动 | 由 `pressProgress` 驱动 scale / 折射增强 / 底色加深 / 落点高光 |

⇒ 「全套折射和动效」= `lens` 真折射 + `vibrancy` + `blur` + `InteractiveHighlight` 按压高光 + `DampedDragAnimation` 拖拽，**全部由 backdrop 提供，不需要自己写**。

#### 套用模式（本轮口径）

| 目标 | Miuix 骨架 | backdrop 套用 |
|---|---|---|
| **底栏** | — | 直接用官方 `LiquidBottomTabs` + `LiquidBottomTab` |
| **顶栏** | `TopAppBar` 内容 | `drawPlainBackdrop` + `blur` + `runtimeShaderEffect("AlphaMask")` 渐变遮罩 + `RectangleShape` + `fillMaxWidth()` |
| **输入框** | `TextField`（**非** `GlassTextField`） | `drawBackdrop` + `Capsule` + `vibrancy/blur/lens` + `InteractiveHighlight` |
| 按钮 | — | 官方 `LiquidButton` |
| 开关 / 滑块 | — | 官方 `LiquidToggle` / `LiquidSlider` |
| 卡片 / 弹层 / 抽屉 | `Card` / `Scaffold` 等 | `drawBackdrop` + 对应 shape |

⚠ 仍遵守 R6-4「参考组件库示例，不要自己写」：能用官方 5 个 `Liquid*` 组件就直接用；需要玻璃但官方没封装的（如输入框、顶栏），**只写「套用」那几行**（`drawBackdrop` + effects + 动效类），不自造玻璃渲染管线。

### 第 8 轮（待补充）

_（等用户补充）_

---

## 3. 待决问题（需用户裁决，勿自行脑补）

### Q1 · 端专属界面怎么落地？ ✅ **已决（第 3 轮）**

**裁决：A 档 + 三端全部独立，维护三份 UI。**

| 端 | 界面树 | 分支 | 顺序 |
|---|---|---|---|
| Android | `androidMain`（或独立模块）下的**专属**界面树，`MainActivity` 指向它 | `android-rewrite` | **先做** |
| Desktop | Desktop 专属界面树（**独立实现**，不搬 Android 代码） | `desktop-rewrite` | 后做 |
| Web | Web 专属界面树（**独立实现**，不搬 Android 代码） | `web-rewrite` | 后做 |

- `commonMain` 的旧界面树（`ui/ds` + `ui/app` + `ui/pages` + `ui/chat`）**在 `main` 上原样保留**，作为回退基线，**不动、不删**。
- 三端可共用**设计规范**（令牌值、动效常量等可作为口径一致），但**代码各自实现**。
- 各端是否复用 `commonMain` 的非视觉部分（`chat` 状态机 / `protocol` / `data`）→ 见 Q3。

### Q2 · 技术栈 ✅ **已决（第 5 轮）**

**组件库定稿**（对着 Maven Central 发布物核实，非印象）：

| 用途 | 库 | 版本 | Maven 坐标 |
|---|---|---|---|
| 基础组件 | **Miuix** | `0.9.5-rc06`（最新，2026-12-10） | `top.yukonga.miuix.kmp:miuix-ui` |
| 液态玻璃 | **AndroidLiquidGlass** | `2.0.2`（最新，2026-12-02） | `io.github.kyant0:backdrop` |
| 形状（backdrop 配套） | shapes | `1.2.1` | `io.github.kyant0:shapes` |

**构建矩阵**（版本全部升到最新，用户「直接全部升掉」）：

| 项 | 版本 | 状态 |
|---|---|---|
| Kotlin | `2.5.0` | ✅ 已是最新，满足 miuix rc06 的 stdlib 2.5.0 要求 |
| Compose Multiplatform | `1.13.0` | ✅ 已是最新 |
| AGP | `9.5.1` | ✅ |
| Gradle | `9.6.1` | ✅ |
| compileSdk | `37.2` | ✅ |

⇒ **实际只需改一行**：`miuix-ui` `0.9.5-rc05` → `0.9.5-rc06`。其余已是最新。

⚠ **技能硬规矩：换库必须先跑探针**（加依赖 + 3 行最小调用 + 一条标准向量断言 → 推分支跑 CI，约 6 分钟），绿了才写实现。miuix 升 rc06 属「换库」，按规矩要走探针。

⚠ 备注：`haze`（`dev.chrisbanes.haze:haze:2.1.0`）与 `backdrop` 在现仓**并存**，build 注释写明是临时状态。本轮技术栈定稿后是否删 haze → 属删留边界，见 Q3。

### Q3 · 删留边界

| 目录 | 建议 | 待确认 |
|---|---|---|
| `pages` / `ds` / `app` / `search` / `usage` / `subagent` / `icon` / `component` | 重写 | ⬜ |
| `chat`（5,213 行，含 `ChatState.kt` 2,306 行） | 拆：纯状态机保留，Compose 渲染重写 | ⬜ |
| `meta` / `model` / `module` / `admin` | 逐个判定（状态 vs 界面） | ⬜ |
| `protocol` / `data` / `platform` | **不动**（R1-3 / R1-4） | ⬜ |

⚠ 用户**不容忍删除既有内容**（已违反两次）。任何要删的已合并成果，父代理必须先复述连带影响并拿到明确确认。

### Q4 · 验收标准 ✅ **已决（第 4 轮）**

**两条验收标准，缺一不可：**

| # | 标准 | 怎么验 |
|---|---|---|
| ① | **代码能跑** | 编译通过（Android `assembleDebug` 出 APK）+ 启动不崩。本容器无 Android 设备 ⇒ 靠 CI 编译 + 单元测试作证据 |
| ② | **视觉美观性** | 派**只读子代理通过读代码**审核（模型 `auto/minimax-m4`）。**不要截图/实机证据** |

⚠ **不要求**实机/模拟器截图 —— 用户明确「通过读代码」。这意味着：
- 报告里**不得声称**「看起来对不对」「界面好看」这类无法从代码判定的结论；
- 只能声称「编译通过、测试通过」+ 子代理读代码给出的视觉评审意见（`文件:行号` 级）。

**子代理视觉审核的评审口径**（父代理拟，待实施时细化）：颜色/间距/字号是否走 token（无字面量）、层次是否靠表面色差 + 1dp 描边、动效时长与缓动是否符合 emil 规则、玻璃是否只用于浮层、图标是否矢量、是否有装饰性渐变、是否单一强调色 —— 每条给 `文件:行号` + 问题 + 修法。

**仍待定（不阻塞开工，实施时补）**：`desktopTest` 的 1,376 处 `@Test` 如何处置（保留 / 迁移 / 新增 Android 专属）；CI 门禁是否要求 Android job 必须绿（#45 已去掉 `continue-on-error`）。

### Q5 · 旧界面处置 ✅ **已决（第 3 轮）**

`commonMain` 的旧界面树（`ui/ds` + `ui/app` + `ui/pages` + `ui/chat`，约 26,000 行）**在 `main` 上原样保留**，作为回退基线，**不动、不删**。三端各自的界面树落在各自分支（`android-rewrite` / `desktop-rewrite` / `web-rewrite`），与 `main` 并行存在。

---

## 4. 实施方案（需求收齐后由父代理整理，**待填**）

_（未开始。需求收齐 + Q1–Q5 裁决后填写：范围 / 功能 / 方案 / 依赖 / 分棒 / 测试交付）_

---

## 5. 变更记录

| 日期 | 轮次 | 内容 |
|---|---|---|
| 2026-12-12 | 文档创建 | 建立需求收集文档；完成 §1 只读基线盘点（现算数字） |
| 2026-12-12 | 第 2 轮 | 用户拍板 A 档 + 三端全部独立 + 三分支 |
| 2026-12-12 | 第 3 轮 | 裁决 Q-A～Q-D：抛弃 21 文件未提交改动（已备份可还原）/ 归档 Handoff / 三端各自实现 / 分支名沿用；父代理执行完毕（§1.8），建三分支（§1.9），Q1 与 Q5 标为已决 |
| 2026-12-12 | 第 4 轮 | 验收标准 = 代码能跑 + 子代理读代码审视觉美观性（不要求截图/实机）；`delegation.model` 改为 `auto/minimax-m4`（provider/base_url/api_mode 与主模型一致）；Q4 标为已决 |
| 2026-12-12 | 第 5 轮 | 技术栈定稿：Miuix `0.9.5-rc06` + AndroidLiquidGlass（`backdrop`）`2.0.2` + `shapes` `1.2.1`，版本全部升到最新；经 Maven Central `.module` 元数据核实依赖与 Android 变体；**修正 §1 旧判断——本机确有 Android SDK**（`/opt/android-sdk`，有 `android-37.2`，缺 `build-tools;37.0.0`）；Q2 标为已决 |
| 2026-12-12 | 第 5 轮落地 | `miuix-ui` rc05→rc06 已改（`composeApp/build.gradle.kts:160`）；补装 `build-tools;37.0.0` + 写 `local.properties`（gitignore 覆盖）；**探针绿**：`assembleDebug` BUILD SUCCESSFUL in 7m18s，APK 29,643,265 字节 @ 20:58:27，rc06 Android AAR 确认落盘参与构建 |
| 2026-12-12 | 第 6 轮 | 视觉要求：覆盖所有功能 / 底栏液态玻璃 / 整体 Miuix / **参考官方示例不自造** / 顶栏高斯模糊自上而下递减且占满宽 / 输入框悬浮液态玻璃。父代理实读两库示例源码核实：`ProgressiveBlurContent.kt`（顶栏三项要求全命中）、`LiquidBottomTabs.kt`（底栏）、`GlassTextFieldDemo.kt`（输入框）；已录入 Miuix 73 个 Demo + backdrop 14 个 Content 全清单 |
| 2026-12-12 | 第 7 轮 | **修正第 6 轮输入框方案**：液态玻璃一律用 AndroidLiquidGlass（backdrop），**Miuix `Glass*` 系列不用**（实读确认它是自研 `miuix-glass` + `miuix-blur`，无折射透镜）。backdrop 官方只封装 5 个 `Liquid*` 组件且**无输入框**，故做法 = 把 `drawBackdrop` 玻璃底座**直接套在 Miuix 非玻璃组件上**；已录入 `drawBackdrop` 完整签名、折射三件套（`vibrancy`/`blur`/`lens`）、动效核心（`InteractiveHighlight`/`DampedDragAnimation`）与套用模式表 |
