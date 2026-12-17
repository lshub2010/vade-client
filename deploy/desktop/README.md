# 桌面端分发（A5）

版本号的唯一来源是仓库根 `gradle.properties` 的 `vadeVersion`。构建时
`composeApp` 的 `generateVadeBuildConfig` 任务把它注入为
`vade.ui.buildconfig.VadeBuildConfig`，「关于」页读的就是这个常量；Android 的
`versionName` 与 jpackage 的 `packageVersion` 也由同一个值派生。**改版本只改
gradle.properties 一处**，不要在任何代码或脚本里写第二份。

## 产物

| 形态 | 命令 | 产物路径 | 打包机额外依赖 |
|---|---|---|---|
| 免安装 app-image（当前交付形态） | `gradle :composeApp:createDistributable` | `composeApp/build/compose/binaries/main/app/vade-ui/` | 无（jpackage 随 JDK 内置；产物自带 jlink 运行时） |
| MSI 安装包 | `gradle :composeApp:packageMsi` | `composeApp/build/compose/binaries/main/msi/` | WiX Toolset 3.x（见下） |

app-image 是**免安装目录**：双击其中的 `vade-ui.exe`（Windows）或
`bin/vade-ui`（Linux）即可运行，**运行机器不需要安装 JDK、Gradle 或
Android SDK** —— jlink 运行时已打进目录内。

## 怎么跑

在仓库根：

- Windows：`deploy\desktop\run.bat`
- Linux：`bash deploy/desktop/run.sh`（macOS 的 .app 目录结构不由此脚本处理）

两个脚本都会先找已构建的 app-image（`composeApp/build/compose/binaries/main/app/vade-ui/`），
找到就直接启动并把额外参数原样传给应用（如 `run.bat --dark`）；没找到会提示先执行
`gradle :composeApp:createDistributable`。

开发期替代：`gradle :composeApp:run`（需要 JDK + Gradle，且不走分发产物路径）。

## Windows 候选构建与核对

先在 Windows x64 的干净检出中按仓库说明准备固定版本的 `contracts/vade`，
使用 JDK 21、Gradle 9.6.1、Python 3.12 和本仓 Windows 构建任务锁定的 Rust 工具链。
根构建脚本使用 Kotlin 2.5.0、Compose 1.13.0 和 AGP 9.5.1。
即使只打包桌面版，也要按当前工作流为 KMP 配置准备好已授权的
Android SDK 37.2 和 Build Tools 37.0.0；这不是安装后运行时的依赖。

上表命令只描述打包任务。**正常候选不能静默降级为不含原生设备协议库的兼容版。**
准备 WiX 3.x 后，在仓库根执行（PowerShell，任何一步失败即停止）：

```powershell
python tools/build-desktop-noise.py
gradle :composeApp:createDistributable -PrequireDesktopNoise=true
$appDir = "composeApp/build/compose/binaries/main/app/vade-ui"
python tools/verify_desktop_noise.py $appDir
gradle :composeApp:packageMsi -PrequireDesktopNoise=true
```

候选工作流还从生成的启动器运行 `--verify-install`。针对已生成的免安装 ZIP，
在同一构建目录执行 `python tools/check_windows_archive.py "$appDir" "<候选 ZIP 路径>"`。
该只读检查比对 [JDK 21 的 Windows 镜像布局](https://docs.oracle.com/en/java/javase/21/jpackage/packaging-overview.html)、
本次 x64 构建标记和每个常规文件的大小与 SHA-256。它拒绝遗漏、额外文件和重名；
若 [Compress-Archive 忽略隐藏文件](https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.archive/compress-archive?view=powershell-7.5)，
必须先核对差异，不要盲目补入未知隐藏文件。仅比较打包后的本机目录和 ZIP，
不证明较早自检时目录未变，也不证明文件签名、MSI 负载或 Windows 安装、升级与启动成功。

MSI 的 ProductVersion 取 `vadeVersion` 第一个 `-` 前的数字部分。同一数字版本
的不同预发布包不是可直接覆盖升级的证据。在隔离、可回滚的系统中分别验证；
试用便携版时解压到新目录，保留旧安装及原用户资料。

## 启动参数

`composeApp/src/desktopMain/kotlin/vade/ui/Main.kt` 接受 `--dark`、`--dest=`、
`--size=`、`--reduce-motion` 和隔离演示 `--demo` 等参数。皮肤与底栏样式
在工作台的「我的 → 外观」调整，不使用旧的 `--skin=` 或 `--bar=`。

## FR-8.77 · Windows 深链验收边界

`--vade-open` 是专用的启动参数，不是安装注册器。只接受两个独立参数：标记本身和
一个原样的 `vade://session/{id}`、`vade://settings/appearance` 或
`vade://settings/about`。带其他参数、管理/绑定/模块链接、查询或片段的输入直接退出，
不回退到普通启动。隔离演示环境也不从这里打开真实工作区。合法输入仍只是提示：
必须恢复已有受信配对并经过当前工作区的路由、会话和待发内容检查，不能取得新权限。
不要把 URI 交给批处理文件或命令解释器。

- `--verify-install` 增加了内置示例的离线检查。它不向系统派发链接，也不验证关联。
  免安装 ZIP 如需测试，直接给其中的 `vade-ui.exe` 传上述两个参数；只记录为参数入口。
- 当前 MSI **没有新增协议注册**。在已授权、安装了受审 MSI 的 Windows 测试配置中，
  以该包的 ProductCode、PackageCode（摘要信息中的包代码，两个 GUID 均含大括号、
  大写）和数字 ProductVersion 为准，可读取安装身份与当前配置的关联：

  ```text
  python tools/check_windows_link.py --product-code "{PRODUCT-GUID}" --package-code "{PACKAGE-GUID}" --version X.Y.Z
  ```

  工具只读，要求默认动词和 `open` 都直接指向同一 MSI 目录的
  `"<安装目录>\vade-ui.exe" --vade-open "%1"`。查询失败、未关联或指向其他应用均不通过；
  不注册、不改变默认应用也不启动目标。通过只表示元数据相符，不代表文件签名、
  安装器写入来源、升级/卸载或链接实际派发已验。
- 最终另验同一受审包的冷启动、已有窗口时的外部点击、未配对和工作区切换。
  使用无凭据的合成会话与设置目标；核对实际落点、草稿和待发队列不变、无提交或审批。
  不能用参数测试替代系统派发，也不能把新开第二个进程当成已有窗口接收成功。
