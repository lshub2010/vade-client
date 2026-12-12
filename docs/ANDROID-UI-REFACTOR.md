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

### 第 8 轮（2026-12-12）

> 「全部按你建议的来，UI 的排版和结构全部由你负责。要求实用，清楚，简约（不是简陋）」

| # | 约束 | 性质 |
|---|---|---|
| R8-1 | **§4.10 四项全部按父代理建议执行**（分棒顺序 / 53 条缺口全补 / 移除 haze / 测试分层） | 授权 |
| R8-2 | **UI 排版与结构由父代理全权负责** | 授权 |
| R8-3 | 设计总纲：**实用、清楚、简约（不是简陋）** | 硬 |

#### R8-1 逐项确认（父代理建议已生效）

| # | 问题 | 采纳 | 连带影响 |
|---|---|---|---|
| 1 | 分棒顺序（先 A0 拆架构） | ✅ | A0 必须先做 |
| 2 | 53 条缺口全补 | ✅ | 桌面/Web 专属 3 条（SHELL-37/38、PLAT-14）归另两支，Android 端不实现 |
| 3 | **移除 `haze`** | ✅ | ⚠ **删既有依赖，用户已明确授权**。连带：依赖 haze 的旧玻璃代码在 `android-rewrite` 分支上不再编译 ⇒ 该分支的旧 UI 需同步改造或不再维护（`main` 分支不受影响，旧 UI 完整保留） |
| 4 | 1,376 处 `@Test` | ✅ | 逻辑层测试原样保留（`data`/`protocol`/`chat` 未改动）；UI 测试随新界面重写 |

#### R8-3 设计总纲：实用、清楚、简约（不是简陋）

**「简约 ≠ 简陋」的判据**（父代理执行口径）：

| 简约（要） | 简陋（不要） |
|---|---|
| 信息层级清楚：主信息一眼可见，次要信息退后 | 信息缺失：该有的状态/操作没有 |
| 每屏一个视觉重心 | 一屏多个强调色/多处高亮 |
| 留白服务于分组，不是空旷 | 大片空白但功能没做完 |
| 动效有目的（提示状态变化） | 没有反馈、点了不知道发生什么 |
| 6 态齐全（Loading/Failed×2/Empty/Unpaired×2/正常） | 只有正常态，其余留白 |
| 用 token 保持一致的节奏 | 各页间距字号各写一套 |
| 玻璃只用在控制层（底栏/顶栏/弹层/输入框） | 满屏玻璃导致内容不可读 |

**具体执行**：
- **实用**：每个功能都能走通到底，不留死路；错误有下一步；加载有反馈
- **清楚**：标题/正文/辅助三级文字层次分明；操作按钮位置稳定；状态用图标+文字双通道
- **简约**：单一强调色占屏 ≤10%；UI 表面无装饰性渐变；图标统一 Miuix 矢量；一屏一个主操作

⚠ 排版与结构由父代理负责 ⇒ 实施期**不再就视觉细节逐项问用户**，按本总纲 + §4.5 视觉规范执行；子代理视觉审核按此口径评。

### 第 9 轮（2026-12-12）

> 「还有，之后如果是前端的就派 minimax 子代理，后端或者别的就派 Deepseek 子代理」
>
> 追问确认：「可以」（采纳 `auto/deepseek-v4.1-flash` + 方案 A「按棒切换全局配置」）

| # | 约束 | 性质 |
|---|---|---|
| R9-1 | **前端任务 → 派 `auto/minimax-m4` 子代理** | 硬 |
| R9-2 | **后端或其他任务 → 派 `auto/deepseek-v4.1-flash` 子代理** | 硬 |
| R9-3 | 派棒时必须**显式报出本棒用哪个模型 + 为什么** | 流程 |

**技术限制（父代理核实）**：`delegate_task` 的 task 没有 `model` 字段，模型由 `delegation.model` **全局**决定 ⇒ 同一波并行棒只能用同一模型。执行方式见 §4.9.1。

**适用范围判定**：

| 前端（minimax） | 后端或其他（deepseek） |
|---|---|
| 界面 / 排版 / 视觉 / 动效 | core / 协议 / 数据源 / 状态机 |
| 设计系统 / 页面 / 组件 | 构建 / CI / Gradle / 依赖 |
| 玻璃套用 / 图标 / 主题 | 文档 / 审查 / 盘点 / 其它 |

⚠ A0 棒（架构拆分 = 构建类）按新规则本该用 deepseek，但它在规则拍板前已派出且正在跑，**不中断**；规则从下一棒生效。

### 第 10 轮（待补充）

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

## 4. 实施方案

> 整理时间：2026-12-12 ｜ 整理者：父代理 ｜ 依据：§2 七轮需求 + §1 现算基线 + §3 已决裁决
> **状态：待用户确认。确认前不改任何源码。**

### 4.1 范围

| 项 | 内容 |
|---|---|
| **本次做** | Android 端前端界面全量重写，落在分支 `android-rewrite` |
| **不动** | 后端 core（`lshub2010/Vade`）；`main` 分支整体（旧 UI 原样保留作回退基线） |
| **不重写** | 纯逻辑层 **29,889 行**（见 §4.3）—— 协议 / 数据源 / 状态机 / 绑定流程 |
| **重写** | UI 绑定层 **14,314 行** + 新增 53 条缺口功能 |
| **后做** | `desktop-rewrite` / `web-rewrite`（各自独立实现，不搬 Android 代码） |

### 4.2 技术栈（已定稿，探针已绿）

| 用途 | 库 | 版本 | Maven 坐标 |
|---|---|---|---|
| 基础组件 | Miuix | `0.9.5-rc06` | `top.yukonga.miuix.kmp:miuix-ui` |
| 液态玻璃 | AndroidLiquidGlass | `2.0.2` | `io.github.kyant0:backdrop` |
| 形状 | shapes | `1.2.1` | `io.github.kyant0:shapes` |
| Kotlin / Compose MP / AGP / Gradle | | `2.5.0` / `1.13.0` / `9.5.1` / `9.6.1` | |

**玻璃口径（R7）**：液态玻璃**一律 backdrop**；**Miuix `Glass*` 系列不用**（自研 `miuix-glass`，无折射）。Miuix 只提供非玻璃组件骨架，backdrop 用 `drawBackdrop` 套上去。

### 4.3 删留边界（Q3 裁决依据 —— 现算数字）

父代理按「是否 import `androidx.compose.{ui,foundation,material,animation}`」逐文件判定：

| 目录 | UI 绑定（重写） | 纯逻辑（复用） | 处置 |
|---|---|---|---|
| `pages` | 8,299 / 21 文件 | 3,883 / 17 文件 | UI 重写；`*Source.kt` / `Real*.kt` 复用 |
| `ds` | 2,050 / 14 | 46 / 2 | **整层重写**（改用 Miuix + backdrop） |
| `app` | 2,046 / 7 | 268 / 3 | UI 重写；`BackStack.kt` 复用 |
| `chat` | **595 / 3** | **4,618 / 13** | **只重写 3 个文件**：`MarkdownView` / `FollowScroll` / `ChatViewport`；`ChatState.kt`(2,306) 等 13 个状态机原样复用 |
| `icon` | 524 / 4 | 0 | 重写（换 Miuix 图标体系） |
| `usage` | 413 / 1 | 238 / 1 | UI 重写 |
| `subagent` | 146 / 1 | 389 / 3 | UI 重写 |
| `component` | 146 / 2 | 0 | 重写（insets） |
| `meta` | 59 / 1 | 1,271 / 6 | `MetaColors.kt` 重写 |
| `platform` | 36 / 1 | 59 / 1 | `VadeFonts.kt` 重写 |
| `data` | **0** | 5,619 / 20 | ✅ **完全不动** |
| `protocol` | **0** | 5,734 / 12 | ✅ **完全不动** |
| `admin` | **0** | 4,389 / 10 | ✅ **完全不动** |
| `module` | **0** | 2,474 / 8 | ✅ **完全不动** |
| `search` | **0** | 720 / 4 | ✅ **完全不动** |
| `model` | **0** | 181 / 1 | ✅ **完全不动** |
| **合计** | **14,314** | **29,889** | |

⇒ **好消息**：真正要重写的只有 14,314 行（占 32%），68% 是可复用逻辑。`chat/` 尤其乐观 —— 5,213 行里只有 595 行绑了 UI。

⚠ **红线**：用户不容忍删除既有内容（已违反两次）。上表「重写」= **在 `android-rewrite` 分支上新建 Android 专属实现**，`main` 上的旧代码一律不删。

### 4.4 功能覆盖（R6-1「覆盖所有功能」）

**验收基准**：`batch-results/ui-feature-inventory.md` —— **340 条**验收项，父代理已按真实格式解析复核：

| 状态 | 条数 | 处置 |
|---|---|---|
| `已实现` | **274** | **必须原样保留**（行为等价） |
| `已实现但有缺陷` | **13** | 保留能力 + 补齐缺口 |
| `文档有·客户端缺` | **36** | **本轮必须新增** |
| `core有·客户端缺` | **10** | **本轮必须新增** |
| `占位` | **7** | 不得伪装成已完成；落地或明确裁决 |
| **待补合计** | **53** | |

**53 条待补分布**（按验收表分类）：

| 类 | 待补 | 主要内容 |
|---|---|---|
| CHAT | **12** | 引用回复 / 多工具聚合 / 长消息折叠 / 代码块复制+GFM表格 / 审批60s倒计时+全局浮层 / Enter发送策略 / 附件采集+校验+排序 / 离线outbox / 模型不支持提示 / 语音输入 |
| GAP | 8 | 消息复制 / 顶栏提案徽标 / 活动badge / 语音 / 4 个占位（`GlassNavBar` / `SessionMetaHost` / 活动页三态 / 能力页技能记忆） |
| ACT | 7 | 任务列表+进度+取消 / 最近失败 / 日志尾部200行 / 任务历史50条 / 完成通知badge / 子代理树 / 子代理详情 |
| SHELL | 6 | 右面板内容 / 600–839保底栏 / 桌面六快捷键 / 最小窗口960×640 / 技能提案徽标 / 活动badge |
| PRO | 4 | 设备列表+吊销 / E2E标识 / 通知四开关 / 诊断导出 |
| PLAT | 3 | 分屏+200%字号 / Web只读横幅 / 流式读屏播报 |
| SESS | 2 | 会话导出（MD/JSON）/ 标记未读 |
| SKL | 2 | 技能详情四段+diff / 安装 preview→approve |
| SRCH | 2 | 远端 `session/search` 接线 / 会话内全文查找 |
| CAP | 2 | 技能占位卡 / 记忆占位卡 |
| AB / DET / MEM / MOD / SKIN | 各 1 | 设备吊销 / 会话内子代理入口 / `MEMORY_FULL` 解释 / 高级参数 / glass 注册可选 |

⚠ **桌面/Web 专属项**（SHELL-37 桌面快捷键、SHELL-38 最小窗口、PLAT-14 Web 横幅）在 Android 端**不适用** ⇒ 归入 `desktop-rewrite` / `web-rewrite`，本轮不实现（需在验收清单里标注归属）。

### 4.5 视觉规范（R6 / R7）

| 部位 | 实现方式 | 官方示例出处 |
|---|---|---|
| **底栏** | 官方 `LiquidBottomTabs` + `LiquidBottomTab`（可拖拽 + 折射） | `catalog/components/LiquidBottomTabs.kt` |
| **顶栏** | `drawPlainBackdrop` + `blur(4.dp)` + `runtimeShaderEffect("AlphaMask")` 渐变遮罩（`smoothstep(size.y, size.y*0.5, coord.y)` 自上而下递减）+ `RectangleShape` + `fillMaxWidth()` | `catalog/destinations/ProgressiveBlurContent.kt` |
| **输入框** | Miuix `TextField`（**非** `GlassTextField`）+ `drawBackdrop` + `Capsule` + `vibrancy/blur/lens` + `InteractiveHighlight` | 套用模式见 §2 第 7 轮 |
| 按钮 / 开关 / 滑块 | 官方 `LiquidButton` / `LiquidToggle` / `LiquidSlider` | `catalog/components/` |
| 其余组件 | Miuix 非玻璃组件（`Card` / `Scaffold` / `TopAppBar` / `Preference` / 浮层系列） | `docs/demo/src/commonMain/kotlin/*Demo.kt`（73 个） |

**设计纪律**：
- 颜色 / 间距 / 字号 / 圆角 **全部走 token**，页面禁写字面量（前 12 棒最大教训）
- **单一强调色**，占屏 ≤10%
- **UI 表面不用装饰性渐变**（功能性渐隐遮罩保留）
- 玻璃**只用于控制层**（导航栏 / 底栏 / 弹层 / 菜单 / HUD），内容层（列表卡片 / 消息气泡）不用
- 图标必须矢量（Miuix 图标体系），禁用字符 / emoji
- 动效遵守 emil（详见 §4.5.1）
- 每页 **6 态齐全**：Loading / Failed可重试 / Failed不支持(`-32601` 无重试按钮) / Empty / Unpaired×2 / 正常

#### 4.5.1 emil 设计工程口径（已加载技能 `emil-design-eng`，2026-12-12）

⚠ **该技能用 CSS/Web 词汇写成，客户端是 Compose —— 必须翻译后落地，禁止把 CSS 属性名搬进 Kotlin，也不许把 Web 专属手法（`@starting-style`、`clip-path`、`backdrop-filter`、`@media (hover)`）写进验收项。**

**① 动效决策框架（先问「该不该动」，再谈怎么动）**

| 使用频率 | 决策 | 本项目对应 |
|---|---|---|
| 100+ 次/天 | **不做动画，永远不做** | 发送消息、切会话、键盘快捷键、搜索框开关 |
| 几十次/天 | 移除或大幅减弱 | 列表项 hover、tab 切换、消息进入 |
| 偶尔 | 标准动画 | 弹层、抽屉、toast、审批卡 |
| 罕见/首次 | 可以加趣味 | 首次配对、完成庆祝 |

**铁律：键盘发起的动作绝不加动画**（Raycast 的开关面板没有动画 —— 那是每天几百次的操作，加动画只会让人觉得慢）。

**② 缓动（Compose 写法）**

| 场景 | CSS 曲线 | **Compose 写法** |
|---|---|---|
| 进入 / 退出 | `cubic-bezier(0.23, 1, 0.32, 1)` | `CubicBezierEasing(0.23f, 1f, 0.32f, 1f)` |
| 屏幕内移动 / 变形 | `cubic-bezier(0.77, 0, 0.175, 1)` | `CubicBezierEasing(0.77f, 0f, 0.175f, 1f)` |
| 抽屉（iOS 感） | `cubic-bezier(0.32, 0.72, 0, 1)` | `CubicBezierEasing(0.32f, 0.72f, 0f, 1f)` |
| 颜色变化 | `ease` | `LinearOutSlowInEasing` 或短 `tween` |

**绝不用 `ease-in`** —— 它起步慢，界面显得迟钝。同样 300ms，`ease-out` 感觉比 `ease-in` 快，因为用户最先看到的那一下是立即的。

**③ 时长表**

| 元素 | 时长 |
|---|---|
| 按钮按压反馈 | 100–160ms |
| 小浮层 / tooltip | 125–200ms |
| 下拉 / 选择 | 150–250ms |
| 弹层 / 抽屉 | 200–500ms |
| **UI 动画一律 <300ms**（弹层/抽屉/sheet/toast 是例外） | |

**④ 硬规则（子代理视觉审核必查）**

| 规则 | Compose 落地 |
|---|---|
| **禁止从 `scale(0)` 进入** | 起始 `scale(0.95f)` + `alpha 0f`；现实里没有东西凭空出现 |
| **按压必须有反馈** | `pressScale` 0.95–0.98（backdrop 的 `InteractiveHighlight` 已提供 `pressProgress`） |
| **popover 从触发点缩放** | `transformOrigin` 对齐触发器；**弹层/对话框例外，保持居中** |
| **可打断的用 transition 不用 keyframes** | 用 `animateFloatAsState` / `Animatable`（可中途改目标）；不用 `keyframes` |
| **只动 transform 和 opacity** | 不动 `padding`/`margin`/`height`/`width`（触发 layout+paint） |
| **退出比进入快** | 例：进入 250ms / 退出 200ms |
| **reduced-motion：减动不减信息** | 保留透明度与颜色过渡，**去掉位移**；时长归 0 |
| **列表错峰进入** | 30–80ms 间隔、非均匀；**绝不阻塞交互** |
| **用模糊遮盖不完美转场** | 交叉淡入觉得生硬时加 `blur(2.dp)`（上限 20px） |
| **拖拽用速度判定关闭** | 速度 > `0.11 dp/ms` 即关，不等距离阈值；越界加阻尼；拖拽开始捕获指针；忽略后续触点 |

**⑤ 弹簧 vs 时长动画**

| 用弹簧 | 用时长 |
|---|---|
| 带动量的拖拽、可中途打断的手势、要有「活气」的元素 | 固定时长的进入/退出、颜色变化 |

backdrop 的 `DampedDragAnimation`（`spring(1f, 1000f)`）与 `InteractiveHighlight`（`spring(0.5f, 300f)`）已提供，**不要自己写第二套**。

**⑥ 审查输出格式（技能强制）**

子代理视觉审核**必须**用 `| Before | After | Why |` 三列 markdown 表格，**禁止**用「Before: … / After: …」分行列表。每行一条问题，`Why` 列写简短理由。

**⑥-b 动效审核的 10 条非协商标准**（技能 `review-animations`，2026-12-12 加载）

视觉审核棒按这 10 条逐条判，**默认挑刺，通过要靠挣**：

| # | 标准 | 违规即 finding |
|---|---|---|
| 1 | **动效要有理由** | 答不出「为什么动」= block；只是「好看」且高频 = block |
| 2 | **频率匹配** | 键盘发起 / 100+次每天 = **零动画**；几十次 = 减弱；偶尔 = 标准 |
| 3 | **缓动要跟手** | 进入/退出用 `ease-out` 或强自定义曲线；**UI 上用 `ease-in` = block** |
| 4 | **UI < 300ms** | 弹层/抽屉/sheet/toast 是例外；其余超标需给理由 |
| 5 | **原点与物理正确** | popover 从触发点缩放；**禁 `scale(0)`**（用 0.9–0.97 + opacity；弹层例外居中） |
| 6 | **可打断** | 高频/手势驱动必须可中途改目标（transition 或弹簧），不用 keyframes |
| 7 | **只动 GPU 属性** | 只 `transform`/`opacity`；动 `width`/`height`/`margin`/`padding` = 性能 finding |
| 8 | **无障碍** | 尊重 reduced-motion（更温和而非归零：留透明度/颜色，去位移） |
| 9 | **进入退出不对称** | 蓄意动作（按压/长按/破坏性确认）慢，系统响应快；对称 = finding |
| 10 | **一致性** | 动效匹配组件性格与产品整体；不协调或生硬交叉淡入（该用轻微模糊桥接）= finding |

**见到就硬挑的触发条件**（Compose 语境）：`scale(0)` 进入 / UI 上的 `ease-in` / 键盘快捷键加动画 / 无理由 >300ms / popover 用居中原点 / 高频元素用 keyframes / 动布局属性 / 缺 reduced-motion / 列表同时全部出现（本该 30–80ms 错峰）。

**修复优先级**（从高到低）：① 删掉动画 → ② 减弱 → ③ 修缓动 → ④ 修原点/物理 → ⑤ 改可打断 → ⑥ 移到 GPU → ⑦ 改不对称时序 → ⑧ 打磨（模糊/错峰/弹簧）→ ⑨ 无障碍与一致性。

**审核结论必须显式二选一**：**Block**（有 feel-breaking 回归 / 键盘高频加动画 / `scale(0)` 或 `ease-in` / 非 GPU 动画有简单 GPU 修法）或 **Approve**。

⚠ **Compose 翻译提醒**：该技能的触发条件写的是 CSS（`transition: all`、`transform-origin: center`、Motion `x`/`y` props）。审核 Compose 代码时按**语义**对应，不要因为「没看到 CSS 属性名」就判通过，也不要要求写 CSS 写法。

**⑦ 与「实用、清楚、简约」总纲（R8-3）的衔接**

emil 的核心是「看不见的细节复利」—— 正好是「简约 ≠ 简陋」的技术解释：
- **不动画**高频操作 = 实用（不拖慢用户）
- **按压必有反馈** = 清楚（界面在听用户说话）
- **6 态齐全** = 不简陋（该有的状态都在）

⚠ **一个必须先答的问题**：每个动效都要能回答「它为什么动？」。合法目的只有四种：空间一致性 / 状态指示 / 解释 / 反馈 / 防止突兀变化。若只是「好看」且用户会频繁看到 ⇒ **删掉**。

**必须保留的既有约定**（前 12 棒踩出来的，不重新发明）：
- 未授权文案走共享函数 `adminUnauthorizedText(hasBindEntry)`
- 「失败 ≠ 空 ≠ 不支持」第三态
- 记忆页只做 core 真实支持的三个动作（promote / archive 必带 reason / restore）
- `connected` 只认 `Connected`
- 返回栈层序：层栈 → 页栈 → 交还系统

### 4.6 分棒计划

技能硬规矩：**每棒 3–4 个文件上限、120 次工具调用**；一棒一主题；**代码先 commit 再写报告**；worktree 隔离；子代理不 push 不开 PR。

| 棒 | 主题 | 范围 | 依赖 | 产出 |
|---|---|---|---|---|
| **A0** | 架构拆分 | `com.android.application` 与 KMP 混在同一模块（AGP 9 已警告，AGP 10 移除绕过开关）⇒ 拆 `core/`（KMP library）+ `androidApp/` | — | 骨架能编译 |
| **A1** | 设计系统底座 | token + 主题 + backdrop 玻璃封装（`GlassSurface` 单一底座）+ 动效常量 + 三端降级 `platformBackdropSupported()` | A0 | 展厅可看 |
| **A2** | 应用外壳 | 导航 / 顶栏（渐进模糊占满宽）/ 底栏（`LiquidBottomTabs`）/ 返回栈 / 四档断点 | A1 | 壳能跑通 |
| **A3** | 会话列表 + 详情 | 列表 / 分组 / 长按菜单 / 6 态横幅 | A1,A2 | — |
| **A4** | 聊天页 | 14 种行形态 / 输入框（backdrop 套 Miuix `TextField`）/ 滚动锚点 | A1,A2,A3 | 最复杂 |
| **A5** | 其余主页面 | 活动 / 能力 / 我的 + 子页 | A1,A2 | — |
| **A6** | 接线 | 五个页面接真 core 数据源（复用 `data/` + `protocol/` + `chat/` 状态机） | A3–A5 | R1-4 |
| **A7** | 补 53 条缺口 | 按 §4.4 分布分批（CHAT 12 / GAP 8 / ACT 7 / SHELL 6 …） | A6 | R6-1 |
| **A8** | 测试 + 收口 | Android 单测 / 视觉审核 / 全量验证 | 全部 | — |

**并行策略**：A3 / A4 / A5 在 A2 完成后可并行（各用独立 worktree）；A7 按分类拆多棒并行。并发上限 6，实际跑 4–6 路。**A0 必须先做**（架构不拆，后面全白做）。

### 4.7 验收标准（R4）

| # | 标准 | 证据 |
|---|---|---|
| ① | **代码能跑** | 本机 `assembleDebug` 出 APK（已验证可行：探针 7m18s 绿，APK 29,643,265 字节）+ CI 三端编译绿 + 单测通过 |
| ② | **视觉美观性** | 只读子代理（`auto/minimax-m4`）**读代码**审核，给 `文件:行号` 级意见。**不要截图/实机** |

**报告纪律**：不得声称「看起来对不对」「界面好看」—— 只能声称「编译通过、测试通过」+ 子代理的代码级评审意见。

**视觉审核口径**：token 无字面量 / 层次靠表面色差+1dp描边 / emil 动效时长缓动 / 玻璃只用于控制层 / 图标矢量 / 无装饰性渐变 / 单一强调色 / 每页 6 态齐全。

### 4.8 风险与前置

| 风险 | 应对 |
|---|---|
| **AGP 9 与 KMP 同模块**（已警告） | A0 优先拆模块，否则 AGP 10 会移除绕过开关 |
| **53 条缺口里有 core 侧依赖**（`task/*` / `subagent/message` / `session/search` / `/admin/api/devices`） | 先核 core 契约是否真有这些方法，再排期；core 不动（R1-3）⇒ 只做客户端消费 |
| **CHAT 12 条缺口最重**（附件采集/校验/排序、离线 outbox、语音） | 拆成独立棒，不与聊天页主体混做 |
| **玻璃在旧 Android 降级** | `platformBackdropSupported()` 单点判定；不支持时降级为「半透明纯色 + 1dp 描边 + 顶部高光」，不崩不白屏 |
| **1,376 处 `@Test` 处置未定** | 实施时补：逻辑层测试应原样保留（`data`/`protocol`/`chat` 未改动）；UI 测试随新界面重写 |
| **`main` 上 PR #44 的 CI failure** | 与本次重构无关，A0 开工时顺手查清 |

### 4.9 交付（按技能规矩）

```
方案确认 → 派棒（worktree 隔离）→ 每棒自测 + commit（不 push）
→ 两轮独立只读审查（规格 + 产物）→ 父代理亲自复验
→ 全量 test → package → git diff --check → git status
→ 才 push / 开 PR
```

- **未经用户明确要求不提交、不推送、不部署**
- 一个 PR 只做一件事；合并由仓库 owner 做，我们不自行合并
- 每轮完成后更新本文档 §5 变更记录

### 4.9.1 子代理模型分派规则（第 9 轮，用户拍板）

| 任务类型 | 模型 | 涵盖范围 |
|---|---|---|
| **前端** | `auto/minimax-m4` | 界面 / 排版 / 视觉 / 动效 / 设计系统 / 页面 / 组件 / 玻璃套用 |
| **后端或其他** | `auto/deepseek-v4.1-flash` | core / 协议 / 数据源 / 状态机 / 构建 / CI / 文档 / 审查 / 其它 |

**模型名已对网关实查核实**（`curl http://127.0.0.1:3425/v1/models`，2026-12-12）：两者均存在，且同属 `auto/` 前缀通道，切换风险最低。

#### ⚠ 技术限制与执行方式

`delegate_task` 的 task **没有 `model` 字段** —— 模型由 `delegation.model` **全局**决定，一次只能一个值。故：

```
1. 派棒前先 `delegate_task list` 确认无在跑子代理（技能铁律：改前停代理）
2. `hermes config set delegation.model <模型>`（禁手改 config.yaml）
3. `hermes config get delegation.model` 回读核对
4. 派棒；派完立刻报出「本棒用哪个模型 + 为什么」
5. 一波内只放同类型棒；混了前端与后端 ⇒ 拆成两波，波间切配置
```

**当前状态**：`delegation.model = auto/minimax-m4`（A0 棒正在跑，已由 `delegate_task list` 实读确认其 `model` 字段 = `auto/minimax-m4`）。**规则从下一棒开始生效** —— A0 是架构拆分（构建类），按新规则本该用 deepseek，但它已在跑，不中断。

### 4.10 待用户确认

| # | 问题 | 建议 |
|---|---|---|
| 1 | 上述分棒顺序（先 A0 拆架构）是否认可？ | 建议按此 |
| 2 | 53 条缺口是否**全部**本轮补齐？其中桌面/Web 专属 3 条（SHELL-37/38、PLAT-14）建议归入另两支 | 建议全部，桌面/Web 除外 |
| 3 | `haze`（`dev.chrisbanes.haze`）在技术栈定稿后是否移除？ | 建议移除（backdrop 已覆盖，且 `Glass*` 不用）—— **属删既有依赖，需你明确确认** |
| 4 | 1,376 处 `@Test` 处置：逻辑层保留 + UI 层重写？ | 建议如此 |

✅ **第 8 轮已全部确认**（见 §2 第 8 轮），上表仅留档。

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
| 2026-12-12 | **方案整理** | 父代理写完 §4 实施方案（10 小节）。关键现算结论：① 删留边界 —— 逐文件判定 import，**UI 绑定仅 14,314 行（32%）要重写，纯逻辑 29,889 行（68%）可复用**；`chat/` 5,213 行里只有 595 行绑 UI（`MarkdownView`/`FollowScroll`/`ChatViewport`），`ChatState.kt` 2,306 行原样复用。② 功能覆盖 —— 按真实格式解析验收表复核 **340 条 = 274 已实现 + 13 有缺陷 + 36 文档缺 + 10 core缺 + 7 占位（待补 53）**，并列出 53 条逐条明细。③ 分棒 A0–A8（A0 拆架构必须先做）。**待用户确认 4 项，未确认前不改源码** |
| 2026-12-12 | 第 8 轮 | **用户授权**：§4.10 四项全部按建议执行（含**移除 haze**，已明确授权删既有依赖）；**UI 排版与结构由父代理全权负责**；设计总纲 = **实用、清楚、简约（不是简陋）**。父代理已写入「简约≠简陋」七条判据 + 三项具体执行口径；实施期不再就视觉细节逐项问用户。**方案定稿，可开工** |
| 2026-12-12 | 加载设计技能 | 加载 `emil-design-eng`（设计工程总纲）+ `review-animations`（动效审核标准），写入 §4.5.1：① 动效决策框架（先问「该不该动」；**键盘发起/100+次每天 = 零动画**）② 缓动 CSS→Compose 翻译表（禁 `ease-in`）③ 时长表（UI <300ms）④ 10 条硬规则的 Compose 落地（禁 `scale(0)`、按压必有反馈、popover 原点对齐、只动 transform/opacity、退出比进入快、reduced-motion 减动不减信息、错峰 30–80ms、拖拽速度 >0.11dp/ms 即关）⑤ 弹簧 vs 时长 ⑥ **审核强制输出格式**（`| Before | After | Why |` 三列表格，禁分行列表）⑥-b `review-animations` 的 **10 条非协商标准** + 硬挑触发条件 + 9 级修复优先级 + **Block/Approve 显式二选一** ⑦ 与 R8-3 总纲的衔接。⚠ 已注明技能是 CSS 词汇，**必须翻成 Compose，禁止把 CSS 属性名搬进 Kotlin** |
| 2026-12-12 | **A0 派棒** | miuix rc06 升级已提交（`bdad681`）；建独立 worktree `/root/HermesWorkspace/vade-client-wt/a0-arch`（分支 `tmp/a0-arch`）；派出 A0 架构拆分棒（6 条完成判据：assembleDebug 绿 / APK 字节数+时间戳 / AGP 警告消失 / core 零 compose UI import / desktopTest 念出 `Tests run:` / 已 commit）。后台运行中 |
| 2026-12-12 | 第 9 轮 | **子代理模型分派规则**：前端 → `auto/minimax-m4`；后端或其他 → `auto/deepseek-v4.1-flash`。父代理核实：① `delegate_task` 的 task **无 `model` 字段**，模型由 `delegation.model` 全局决定 ⇒ 一波内只能同模型，混类型拆两波；② 两个模型名对网关 `/v1/models` 实查存在，且**实测 `/v1/chat/completions` 两者均返回正常**（deepseek 实际路由 `group/auto-deepseek-v4-1-flash`，minimax 路由 `group/auto-minimax-m4`）；③ 执行方式写入 §4.9.1（派棒前 `list` 确认无在跑 → `config set` → `config get` 回读 → 派棒 → **显式报出本棒模型 + 原因**）。A0 棒在规则拍板前已派出且在跑，不中断；规则从下一棒生效 |
