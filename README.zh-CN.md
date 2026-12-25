# Vade 客户端

[English](README.md) | **简体中文**

![Release build](https://github.com/lshub2010/vade-client/actions/workflows/release.yml/badge.svg)
![CI](https://github.com/lshub2010/vade-client/actions/workflows/ci.yml/badge.svg)

**Vade**（中文名「偕行」）是一个内核极薄、能力全靠模块的 Agent 运行时：连接、路由、回合循环、密钥与审计留在 core，模型、工具、记忆和客户端都以独立进程接入。

本仓库是它的**客户端**：Android、桌面（JVM）与 Web（wasmJs）共用同一套 Compose Multiplatform UI。协议内核、契约与设计文档在 **[lshub2010/Vade](https://github.com/lshub2010/Vade)**。客户端自身不包含模型，**必须连接一个 core** 才能工作。

桌面与 Web 默认使用 [Miuix 工作区](docs/miuix-workspace-preview.md)。Web 真实配对需要在顶层标签页打开同源 HTTPS 站点。

> [!WARNING]
> **项目处于 alpha 阶段。** 功能尚不完整，协议、数据格式与界面行为都可能随版本变化。不要用于生产环境，也不要用它存放不可恢复的重要数据；升级前请自行备份。

> [!WARNING]
> **本项目由 AI 辅助开发。** 代码在 AI 生成的基础上经过了自动化测试与人工审查，但不保证风格统一、可读性良好、注释完备，也不保证所有边界条件与异常路径都已覆盖。用于关键场景前，请自行审计、加固并补充测试。

## 发布状态

- [公开版本与下载](https://github.com/lshub2010/vade-client/releases)：请使用与所安装版本配套的 Core。
- 当前源码对应 **`v0.8.0-beta.1`**（[发布说明与已知限制](docs/release/v0.8.0-beta.1.md)）。仅构建成功不代表已经发布。
- 下方是 `0.0.5-alpha` 的历史下载，旧 APK 使用 [debug 签名](#debug-签名说明)。

## 三端状态

| 平台 | 状态 | 说明 |
|---|---|---|
| Android | 🟡 提供 APK 构建目标 | minSdk 24，targetSdk 36，compileSdk 37.2。候选版尚未验证真机安装和覆盖升级。 |
| 桌面 · Windows | ✅ 支持 Windows 客户端 | 历史发布提供 MSI 或免安装 zip（自带运行时），不代表候选版已通过安装验收。 |
| 桌面 · macOS / Linux | ⚠️ 未验证 | 源码与构建路径相同，但没有现成产物，也没有记录在案的验证结果。需自备 JDK 21 从源码构建。 |
| Web · wasmJs | 🟡 候选构建已在隔离的 Chromium 中验证，尚未发布 | 生产构建从匹配 Core 的 HTTPS 数据面同源加载，完成了配对和聊天；不代表托管发布版已验收。 |

## 历史下载（0.0.5-alpha）

发布页：**<https://github.com/lshub2010/vade-client/releases/tag/v0.0.5-alpha>**

| 产物 | 平台 | 安装方式 |
|---|---|---|
| `vade-ui-0.0.5-alpha-android.apk` | Android | 允许「未知来源」后侧载安装。 |
| `vade-ui-0.0.5-alpha-windows-x64.msi` | Windows | 运行安装器。若某次发布没有 MSI（WiX 步骤允许失败），改用 zip。 |
| `vade-ui-0.0.5-alpha-windows-x64.zip` | Windows | 解压到任意目录，运行 `vade-ui.exe`。自带 jlink 运行时，目标机器不需要 JDK。 |
| `vade-ui-0.0.5-alpha-web.zip` | Web | 历史压缩包。解压后通过静态服务器打开，不能直接使用 `file://`。当前源码的用法见下方 Web 说明。 |

### debug 签名说明

历史 APK 和候选版的 debug 构建仅供测试和侧载，不用于应用商店或正式分发。不同机器或 CI 构建的 debug APK 可能使用不同签名密钥。

**Android 提示签名不一致时，请保留旧版，不要卸载。** [Android 更新规则](https://developer.android.com/google/play/app-updates)要求覆盖升级使用已核实匹配的签名，或由该 Android 版本认可的有效签名轮换记录。候选版尚无从旧 APK 覆盖升级的已验证路径。卸载会清掉本机应用数据，包括未发送的草稿和设置；全新安装不会自动恢复这些数据。需要测试全新安装时，请使用另一台设备或独立的 Android 系统；同一系统里的第二用户或工作资料不能用来并装不同签名的同包名 APK。

### Windows MSI 与 alpha 版本

`jpackage` 生成 MSI 的 `ProductVersion` 时会去掉 `-alpha` 后缀。数字部分相同的两个 alpha（例如 `0.0.5-alpha.1` 与 `0.0.5-alpha.2`）在 Windows Installer 看来是同一个版本：请先卸载旧版本，或改用免安装 zip。从 `0.0.3` 升到 `0.0.4` 属于正常版本变化。

## 连接 core

要使用真实会话、模型和工具，请先启动 Core，再连接客户端。当前 Web 客户端默认打开连接页；附加 `?demo=1` 可预览本地示例，不会连接 Core。

### 1. 启动 core

在受支持的 Linux 主机上运行配套的 [Vade Core](https://github.com/lshub2010/Vade)。从源码启动请查看对应版本 Core 仓库中的 `docs/QUICKSTART.md`；使用已核验的 Linux 压缩包请看 `docs/DEPLOYMENT.zh-CN.md`。

Windows 桌面客户端用于连接 Core，不支持在 Windows 上原生部署 Core。WSL2 或 Linux 虚拟机可作为 Linux 环境备选，但候选版尚未验收安装、本机端口转发及来宾系统重启后的重连。

core 启动后会打印一行配对码，形如：

```text
pair_code=茶源-45JV2U purpose=browser expires_in=600s
```

配对码是**一次性**的，有效期 **600 秒（10 分钟）**。过期后重启 core 取新的。

### 2. 让客户端连上 core

下面的原生端启动示例使用 **`source`**、**`host`**、**`port`**、**`pair_code`**。这些不是 Web 地址栏参数；Web 请按下文在页面内配对。

| 键 | 是否必填 | 含义 |
|---|---|---|
| `source` | 否 | 只有精确值 `real` 才切到真实 core；缺省或其它值都保持假数据模式。 |
| `host` | 否 | core 地址，默认 `127.0.0.1`。 |
| `port` | 否 | core 端口，默认 `8443`；非空但格式非法时直接报错，不会静默回落到默认值。 |
| `pair_code` | 使用配对码时必填 | 一次性配对码，不是设备密钥。 |

**Android** —— 用 ADB 传 intent extras。键名是**裸键**（`source`，不是 `vade.source`）：

```bash
adb shell am start -n io.github.lshub2010.vade/vade.ui.MainActivity \
  --es source real --es host 192.168.1.10 --es port 8443 --es pair_code ABCDEFGH
```

**桌面** —— 环境变量（示例为免安装目录内的可执行文件；Windows 下是 `vade-ui.exe`）：

```bash
VADE_SOURCE=real VADE_HOST=192.168.1.10 VADE_PORT=8443 VADE_PAIR_CODE=ABCDEFGH ./bin/vade-ui
```

```powershell
$env:VADE_SOURCE="real"; $env:VADE_HOST="192.168.1.10"; $env:VADE_PORT="8443"; $env:VADE_PAIR_CODE="ABCDEFGH"; .\vade-ui.exe
```

**Web（当前源码）** —— 用 `gradle :composeApp:wasmJsBrowserDistribution` 构建。从与匹配 Core **数据面**相同的受信任 HTTPS 源托管产物（协议、主机、端口一致），不要从 `file://` 或独立管理站点加载。本地 HTTP 工具 [`tools/wasm-serve.py`](tools/wasm-serve.py) 只用于预览构建，不用于联机。

打开站点并核对地址，在**连接到 Core** 页面填入新的一次性浏览器配对码，点击**配对并连接**。连接目标就是当前站点，不要在地址栏里放配对码或其他凭据。浏览器托管会话 cookie；需要防护的请求还会附带页面的 CSRF 校验凭据。页面脚本拿不到会话 token。已连接时要重新配对，先在**我的 → 连接与更换 Core**里断开；重新加载页面需要重新配对。独立的浏览器管理站点保持只读，也不会授权聊天页。

### 3. 开始使用

1. 在工作区选择**新建会话**，桌面端也可以按 **⌘N / Ctrl+N**。会话在 Core 上创建，不是本地草稿。浏览器保留快捷键时，请用页面按钮。
2. 在底部悬浮输入框输入，点右侧圆形按钮发送。
3. 想换模型：点输入框右下角的**模型 chip**；面板里的刷新按钮会让 core 重新拉取上游 `/models` 列表（0.0.3）。
4. 工具调用需要审批时，请在已授权的原生设备上处理：✓ 只允许这一次调用，✕ 拒绝。浏览器不能批准。超时未处理则拒绝该调用。

## 功能概览

- **会话** —— 新建、打开、重命名、置顶、归档、分组、删除；操作失败会整行回滚并显示错误，不会出现「界面改了、core 没改」。
- **聊天** —— 回复逐字流式上屏；生成中点 ■ 中断，已生成的部分保留。
- **审批** —— 内联卡片显示工具名与参数摘要，决定只对本次调用生效。浏览器会话按设计不能审批，请在设备端操作。
- **模型与用量** —— 会话内可单独指定模型，顶栏显示本会话累计 token 用量。
- **附件** —— 输入框左侧 **+** 添加图片或文件；纯图片消息也可以发送。
- **搜索** —— 至少输入 3 个字符触发，防抖 200 ms，命中片段高亮。
- **分组与外观** —— 分组支持图标与颜色，删组不删会话；`material` / `miuix` 两套皮肤，主题支持跟随系统 / 亮 / 暗。

## 从源码构建

要求：

- **JDK 21**
- **Gradle 9.6.1**，需在 `PATH` 上 —— 本工程不生成 wrapper
- **Android SDK**，需有 `platforms;android-37.0` 与 `build-tools;37.0.0`（仅构建 APK 时需要）
- 在 `local.properties` 里用正斜杠写 `sdk.dir`（该文件不入库）

```properties
sdk.dir=D:/Android/Sdk
```

在仓库根目录执行：

```bash
gradle :composeApp:run                          # 桌面：直接从源码运行
gradle :composeApp:createDistributable          # 桌面：自带运行时的免安装目录
gradle :composeApp:packageMsi                   # 桌面：MSI 安装器
gradle :composeApp:assembleDebug                # Android APK
gradle :composeApp:compileKotlinWasmJs          # Web：编译检查
gradle :composeApp:wasmJsBrowserDistribution    # Web：静态站点
gradle :composeApp:desktopTest --rerun          # 桌面全量测试
```

合并前必须让三道门禁全绿：

```bash
gradle :composeApp:desktopTest --rerun
gradle :composeApp:assembleDebug
gradle :composeApp:compileKotlinWasmJs
```

测试数以 `composeApp/build/test-results/desktopTest/TEST-*.xml` 汇总为准，只看一句 `BUILD SUCCESSFUL` 不算数。Gradle daemon 会缓存环境变量，改了 `JAVA_HOME` 或 `ANDROID_HOME` 后先执行 `gradle --stop`。构建矩阵与防回退约束见 [`docs/DEVELOPING.md`](docs/DEVELOPING.md)，每个版本为什么钉死见 [`docs/ENVIRONMENT.md`](docs/ENVIRONMENT.md)。

## 数据与隐私

- Web 配对码只在你信任的站点表单中输入，不要放在 URL 里，也不要分享。
- Web 会话 cookie 由 Core 下发、浏览器托管，页面脚本拿不到会话 token。
- 假数据模式**不发出任何网络请求**。

## 已知限制

1. **Web 配对和聊天需要 Core 的 HTTPS 数据面同源。** 单独托管的静态预览不是联机客户端。不要用跨源托管代替同源部署，也不要为此放宽服务端校验。
2. **会话中段没有连接状态指示。** 断线会自动重连（指数退避，上限 30 秒），但连接状态只在会话列表首次加载时显示。
3. **同一会话在一条连接上可能 attach 两次。** 这是既有基线问题。正常使用基本无感，但长连接下事件可能被处理两次；重启客户端即可回收。

**Web 验证缺口。** 尚未发布的候选已在隔离的 Chromium 环境通过静态托管、配对与重配、聊天与文件上传、同一登录内的草稿恢复和合成输入法事件测试。联机测试使用同源回环 HTTPS/WSS、匹配的 Core 和脚本模型。托管部署、Safari、操作系统的真实拼音输入法和最终发布 ZIP（含第三方元数据复核）不在这批测试范围内。见[客户端验收说明](docs/CLIENT-VERIFICATION.md)，了解测试范围、命令及各原生端单独的验收要求。

## 文档

| 想看什么 | 去哪 |
|---|---|
| 整个项目的设计、协议、决策台账 | [lshub2010/Vade](https://github.com/lshub2010/Vade) 的 `docs/` |
| 分步搭建与常见错误 | [`docs/QUICKSTART.md`](docs/QUICKSTART.md) |
| 构建矩阵 / 门禁 / 防回退约束 | [`docs/DEVELOPING.md`](docs/DEVELOPING.md) |
| 构建环境与版本矩阵 | [`docs/ENVIRONMENT.md`](docs/ENVIRONMENT.md) |
| 视觉规范（圆角 / 阴影 / 模糊 / token） | [`docs/visual-language.md`](docs/visual-language.md) |
| 协议契约原文（rpc / events / schema） | [`contracts/vade`](contracts/vade)（git submodule） |
| alpha 台账与已知缺陷 | [主仓 `docs/ALPHA.md`](https://github.com/lshub2010/Vade/blob/main/docs/ALPHA.md) |

## 许可

**Apache License 2.0** —— 完整条款见 [`LICENSE`](LICENSE)，署名与第三方声明见 [`NOTICE`](NOTICE)。

二次修改与再分发时，请保留 `LICENSE` 与 `NOTICE`，在改动过的文件里显著声明「你改过」，不要暗示原作者为你背书，也不要使用项目商标。一句话：可以改、可以商用、可以不开源，但不能抹掉原作者，也不能把改过的版本说成原版。

## 引用

如果你在论文、文章或产品里用到 Vade，请按 [`CITATION.cff`](CITATION.cff) 中的元数据引用：

```bibtex
@software{vade2026,
  title     = {Vade: a thin-core, module-first agent runtime},
  author    = {{Vade contributors}},
  year      = {2026},
  url       = {https://github.com/lshub2010/vade-client},
  note      = {Client for Android / Desktop / Web (Kotlin Multiplatform)}
}
```

## 第三方组件与许可

本项目站在这些开源组件上。它们各自的许可与本项目许可相互独立，但再分发二进制时必须保留它们的声明。版本取自本仓库的构建文件，许可标识以上游项目公布的元数据为准。

| 组件 | 版本 | 许可 | 用途 / 链接 |
|---|---|---|---|
| Compose Multiplatform | 1.12.0 | Apache-2.0 | 三端 UI 运行时 · [JetBrains](https://github.com/JetBrains/compose-multiplatform) |
| Kotlin | 2.4.20 | Apache-2.0 | 语言运行时 |
| Ktor Client（core / websockets / content-negotiation / cio / okhttp / js） | 3.6.1 | Apache-2.0 | 传输层与 WebSocket · [Ktor](https://ktor.io) |
| AndroidX Activity Compose | 1.9.3 | Apache-2.0 | Android 入口 |
| **Miuix**（`miuix-ui`） | 0.9.4 | **Apache-2.0** | 主题、回弹与组件集 · [miuix](https://github.com/miuix-kotlin-multiplatform/miuix) |
| **haze**（haze / haze-blur） | 2.1.0 | **Apache-2.0** | 真高斯背景模糊 · [haze](https://github.com/chrisbanes/haze) |
| **Tabler Icons**（icons-tabler-cmp / outline / filled） | 2.2.1 | **MIT** | 矢量图标，经 [composeicons](https://github.com/composablehorizons/composeicons) 打包；图标集 Copyright (c) 2018-2026 Tabler contributors |
| **KernelSU**（浮动胶囊交互移植） | — | **Apache-2.0** | 阻尼拖拽指示器、按压缩放、速度拉伸、橡皮筋、内层阴影 · Copyright (c) 2023-2026 weishu & contributors · [KernelSU](https://github.com/tiann/KernelSU)（原实现改编自 compose-miuix-ui 的 `IosLiquidGlassNavigationBar`） |

以上组件均为 Apache-2.0 或 MIT，与本项目的 Apache-2.0 分发不冲突。它们的版权与许可声明随源码和二进制一同保留，详见 [`NOTICE`](NOTICE)。
