# FR-8.77 · Windows 协议安装预检（未启用）

本页只记录可审查的打包设计和验收门槛。当前普通 MSI 和免安装 ZIP 不变，
不会注册协议或替用户设置默认应用。现有 `--vade-open` 仍只是经配对和路由检查的
导航提示，不能代替 Windows 系统实际派发。

## 已核实的入口

- 此候选根构建脚本使用 Compose 插件 **1.13.0**，Windows CI 选择 JDK 21，现行
  `:composeApp:packageMsi` 和 `:composeApp:createDistributable` 是不同产物。
- [Compose 1.13.0 的 Windows DSL](https://github.com/JetBrains/compose-multiplatform/blob/v1.13.0/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/desktop/application/dsl/PlatformSettings.kt#L88-L100)
  未暴露 URI 关联或 WiX 附加片段属性；公开的 `fileAssociation` 是文件扩展名。
  [打包任务](https://github.com/JetBrains/compose-multiplatform/blob/v1.13.0/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/desktop/application/tasks/AbstractJPackageTask.kt#L338-L435)
  仅在构建 app-image（或没有预制 image 时构建启动器）的分支传固定的受保护
  `--resource-dir`；普通 `packageMsi` 的预制 `--app-image` 路径不传这个参数。
  插件还在[准备阶段清空该目录](https://github.com/JetBrains/compose-multiplatform/blob/v1.13.0/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/desktop/application/tasks/AbstractJPackageTask.kt#L551-L582)。
  `appResourcesRootDir` 的内容进入应用负载，不是 jpackage 资源覆盖。
- [JDK 21 的 jpackage](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jpackage.html)
  操作 Windows MSI 的公开入口是 `--resource-dir`：可以替换 `main.wxs`、
  `bundle.wxf`，或者经 `overrides.wxi` 设置已有变量。
  [原版 main.wxs](https://github.com/openjdk/jdk21u/blob/master/src/jdk.jpackage/windows/classes/jdk/jpackage/internal/resources/main.wxs)
  在 `Product` 外包含变量覆盖文件；现成 Feature 只链接默认组。
  [WinMsiBundler](https://github.com/openjdk/jdk21u/blob/master/src/jdk.jpackage/windows/classes/jdk/jpackage/internal/WinMsiBundler.java)
  不把任意附加 `.wxs/.wxf` 自动链接成额外组件；
  [WixFragmentBuilder](https://github.com/openjdk/jdk21u/blob/master/src/jdk.jpackage/windows/classes/jdk/jpackage/internal/WixFragmentBuilder.java)
  读取的是指定文件的整体替换。光放一个 Fragment 或用 `--file-associations` 均不构成
  URI 处理器。不要改写 Compose 临时目录、篡改内部任务或复制整份动态文件清单。

## 需要单独审查的最小打包路径

- **独立完整 WiX 项目**：用显式的 WiX 工程打包同一个 Windows app-image，可正常链接
  自己的片段，但还要重新负责整个负载、产品身份、升级/卸载、诊断和签名，范围最大。
- **后续优先评估**：仍由 jpackage 为已验证的 Windows app-image 生成 MSI，另开一个
  手动选择、默认不执行的产物路径。一旦有可验证的 Windows 打包机，再用明确固定的
  JDK 21 构建和 WiX 3，对原版 `main.wxs` 的已审核哈希和唯一插入位置做硬性门禁；
  仅加入窄声明式组件并链接原有 Feature。未知模板拒绝，不覆盖生成的 bundle、
  不加安装脚本/自定义操作，不改原任务或便携目录。如果不能保证这个严格差异和
  升级一致性，保持普通 MSI；不要在发布流程开启实验。
- 只声明应用自己的 ProgID、Capabilities 和 RegisteredApplications。旧版
  [Default Programs 文档](https://learn.microsoft.com/en-us/windows/win32/shell/default-programs)
  只作为结构参考，不是现代 Windows 设置页支持的证据；在现代 Windows 中
  [用户经“设置”决定默认关联](https://learn.microsoft.com/en-us/windows/apps/develop/windows-integration/default-apps-platform)。
  不占用通用 `Software\Classes\vade`、不写 `UserChoice`，不删除或自动替换别的处理器。
  如果 Windows 设置页不能选择该自定义协议，这条方案不能算可用，也不得绕过。
  仅将一个经系统解出的 URI 参数交给包内 `vade-ui.exe`；不经过解释器、DDE、
  DelegateExecute 或其他执行入口。不做已有窗口的进程间转交。
- 保持普通 MSI 的 UpgradeCode 和安装范围契约，先比对实际 Property/Upgrade 表。
  [JDK 21u 的同名、同厂商、同版本默认 ProductCode 具有确定性](https://github.com/openjdk/jdk21u/blob/master/src/jdk.jpackage/windows/classes/jdk/jpackage/internal/WinMsiBundler.java#L259-L275)。
  同版本普通 MSI 和试验包分别在干净快照测试，不能当作可并存或直接覆盖升级；
  内容不同的包必须有[不同的 PackageCode](https://learn.microsoft.com/en-us/windows/win32/msi/package-codes)。
  不引入会同时写同一组件的平行通道。先证明唯一的 x64 组件身份和卸载条件；不要强制递归删除
  注册表树。分发签名、同一 app-image 的负载校验、关联清理必须另外验证。

## 可运行的离线表夹具

`tools/check_windows_protocol_tables.py` 只读指定目录中的 [MSI 表导出（IDT）](https://learn.microsoft.com/en-us/windows/win32/msi/archive-file-format)。
只接受没有代码页前缀的纯 ASCII，或第三行以 `65001<TAB>` 起头、正文严格解码为
UTF-8 的 IDT。其他代码页须由独立抽取程序确认编码后无损转码，并把第三行前缀
规范为 `65001<TAB>`；不能盲改数字或以替换字符修复。
输入为 `Registry`、`RemoveRegistry`、`Component`、`Feature`、`FeatureComponents`、
`File`；若 `_Tables` 证实一个可空表不存在，交给独立抽取程序生成该表只有三行表头的
归一化输入，不要把导出失败视为缺表。对工程生成的普通
MSI 用 `--mode plain`，对将来的试验产物用 `--mode opt-in`。输入必须来自已核对
摘要/身份的对应 MSI。此脚本不负责抽取、认证或重建 MSI。

试验结构是一组由同一组件拥有的值：专有 ProgID 的协议标记与开启动词、能力描述、
单一 `vade` 映射和应用注册。开启动词是 `"[#FILE]" --vade-open "%1"`，
`FILE` 是 [MSI 的真实 File 表标识](https://learn.microsoft.com/en-us/windows/win32/msi/formatted)，
必须指向唯一的 `vade-ui.exe`：启动器组件位于安装目录，以该文件作 KeyPath，无条件、
只本地安装、并且和不承载任何文件的协议组件同属启用的根 `DefaultFeature`。
[微软的一般建议](https://learn.microsoft.com/en-us/windows/win32/msi/defining-installer-components)
是文件及其指向的注册表值同组件。这里把单独的注册表组件当作待验证的窄例外，
参照 [jpackage 为文件关联生成的非 advertised 动词](https://github.com/openjdk/jdk21u/blob/master/src/jdk.jpackage/windows/classes/jdk/jpackage/internal/WixAppImageFragmentBuilder.java)，
避免改动现有启动器组件身份；不由此推定修复、升级或卸载顺序正确。
协议组件的 [Registry KeyPath 和位数](https://learn.microsoft.com/en-us/windows/win32/msi/component-table)
不可被更改、重用或设为永久；普通 [Registry 表](https://learn.microsoft.com/en-us/windows/win32/msi/registry-table)
值随该组件的卸载移除，而不是用 RemoveRegistry 或树删除绕过。测试覆盖普通/试验
误判、错误目标和参数、共享方案/默认项、删除冲突、重复组件、缺失导出、错误代码页、
协议组件错误拥有文件或启动器不是同一功能的本地组件。

**离线总有盲区**：夹具和表比对未运行 WiX、未证明系统识别设置页，也不能证明
签名、未抽取的表、安装顺序、执行行为或卸载。未知和格式化的其他表项也要另做差异
审查。当前没有产生任何试验 MSI。后续验收应在获准的隔离 Windows 环境：
同一候选的 MSI 表完整差异（二者只增加审定组件，不增加自定义动作）、签名和
安装身份 → 安装且不改原默认值 → 用户在系统设置显式选择 → 用无凭据的合成链接
测试冷启动、拒绝输入和初始无配对 → 修复/升级/卸载不触及其他应用关联 →
另验已有窗口且不破坏草稿或触发写操作。没有这些证据不标 FR-8.77 或发布验收通过。
