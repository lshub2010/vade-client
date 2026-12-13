# Vade 客户端 Compose UI 功能清单（重构验收基准 · v2 三路对照）

- 仓库：`/root/HermesWorkspace/vade-client`，`main` @ `940ef391`
- 范围：`composeApp/src/commonMain/kotlin/vade/ui/`（169 个 `.kt`，58,883 行，406 个 `@Composable`）+ 三端 `androidMain/desktopMain/wasmJsMain` 中与 UI 行为相关的文件
- **三路来源**：①需求文档 `Vade/docs/requirements.md`（FR-8.26～8.79、FR-8.14～8.20）、`docs/ALPHA.md` §三 21 条、`docs/design.md`；②core 契约 `Vade/schema/rpc.json`（C-05 **1.9.0 / 51 方法 / 37 个 `ui_to_core`**、C-06 20 个事件、`http_endpoints` 的 6 个 blob 端点）与 `core/vade/admin/*` 路由；③现有客户端源码
- 方法：逐目录读源码 + 提取交互原语（`onClick/onLongClick/onValueChange/Switch/TextField/combinedClickable/pointerInput/when(state)`）+ 逐条对照 FR 与 RPC 方法表
- 报告性质：**只读盘点，不改代码**

## 状态列口径（全文统一）

| 状态 | 含义 |
|---|---|
| `已实现` | 客户端有真实 UI，行为与文档/契约一致 |
| `已实现但有缺陷` | UI 在，但缺少文档要求的子能力、位置不对、或已知缺陷（写明差什么） |
| `文档有·客户端缺` | 需求文档/ALPHA 要求用户能做，但客户端**完全没有**这个 UI |
| `core有·客户端缺` | 契约（RPC/事件/HTTP 端点）支持，客户端协议层有封装，但**没有 UI 消费** |
| `占位` | 客户端画了占位卡/禁用行，明确标注未接线；不是可用功能 |

> 重构纪律：`已实现` = 必须原样保留；`已实现但有缺陷` = 保留现有能力并补齐括号内缺口；`文档有/ core有·客户端缺` = 验收时必须新增；`占位` = 可保留占位语义或由产品裁决删除，**不得伪装成已完成**。

---

## 一、主导航

四个主目的地固定在 `Destination` 枚举，**顺序是契约的一部分**（D87 / FR-8.77）：

| # | tab | 标签 | 图标 | 内容 | 点击行为 | 状态 | 位置 |
|---|---|---|---|---|---|---|---|
| 1 | `sessions` | 会话 | `VadeIcons.Chat` | 列表 / 详情 | 切页；已有选中时按形态退一层 | 已实现 | `Destinations.kt:26` |
| 2 | `activity` | 活动 | `VadeIcons.Activity` | 运行中/待审批/失败占位 + 用量 + 子代理 | 切页；离开会话页清选中 | 已实现但有缺陷（任务区是占位，FR-8.59～8.62 缺） | 同上 |
| 3 | `capabilities` | 能力 | `VadeIcons.Grid` | 模块清单 + 模块页面入口 + 技能/记忆占位 | 切页 | 已实现但有缺陷（技能/记忆是占位） | 同上 |
| 4 | `me` | 我的 | `VadeIcons.Person` | 外观、默认模型、技能/记忆/绑定/换 core/关于 | 切页 | 已实现 | 同上 |

**重复点当前 tab**（`UiState.select`，`shell/UiState.kt:474`）：

| 布局 | 行为 | 状态 |
|---|---|---|
| 双栏（`listBesideDetail=true`） | 会话页重复点 = no-op | 已实现 |
| 手机抽屉（`<600dp`）且已有选中 | 重复点 = 滑出列表、选中保留；已在列表 = no-op | 已实现 |
| rail 单栏（600–719）且已有选中 | 重复点 = `back()` 清选中回列表根 | 已实现 |
| 其他 tab | 重复点 = 清选中 | 已实现 |

⚠ 未接线：活动 tab 红色未读徽标依赖 `UiState.pendingApprovals`，恒 `0`（`UiState.kt:148,610`）→ `core有·客户端缺`（任务完成通知，FR-8.61）。

---

## 二、每个页面的功能清单

### 2.1 会话列表（`destinations/SessionsScreen.kt`，544 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 首次运行配对卡 | 卡片 | 未配对时插在列表最上方；已配对/不需要配对时零节点 | `needsFirstRunPairing` + `PairingRuntime` | 已实现 | `SessionsScreen.kt:192`，`PairingCard.kt:102` |
| 配对卡标题/说明 | 文本 | 「首次运行 · 连接你的 core」+ 码从哪来 | 常量 | 已实现 | `PairingCard.kt:1067,1116` |
| 凭据被拒提示 | 错误文本 | 上次凭据被拒（401/握手失败）时红字说明必须重新配对 | `Unpaired.credentialRejected` | 已实现 | `PairingCard.kt:148` |
| 已保存配对保留 | 文本 + 按钮 | core 暂不可达时「用已保存的配对重连」；重连中禁用并换文案 | `storedCredentialKept` | 已实现 | `PairingCard.kt:157-174` |
| 地址/端口输入 | TextField | 默认 127.0.0.1 / 8443；本地校验 1..65535；编辑作废 TLS 确认 | 本地 memory | 已实现 | `PairingCard.kt:394,409` |
| HTTPS 开关 | Switch + 整行 toggle | 默认关 | 本地 memory | 已实现 | `PairingCard.kt:451` |
| 配对码输入 + 「配对」 | TextField + 主按钮 | 码非空且在途才可点；提交中「正在配对…」 | `firstRunPairingAttempt` | 已实现 | `PairingCard.kt:475,488` |
| 配对失败三行 | 错误块 | 分类标题 + 传输原话（≤160 字）+ 下一步，指向已提交目标 | `PairingFailureKind` | 已实现 | `PairingCard.kt:521` |
| 自签证书确认层 | 内联弹卡 | 仅证书不被信任时出现；「仍然连接」用快照重试；「取消」零请求不烧码 | `TlsWarningDialog` | 已实现 | `PairingCard.kt:597` |
| 状态横幅 | 文本/错误卡 | 假数据 / 正在连接 endpoint / 无数据源 / 失败 + 自救命令 | `ListStatus` | 已实现 | `ListStatusBanner.kt:74-200` |
| 列表读失败横幅 | 错误卡 + 重试 | 分类、C-04 码、原话、hint、重试（在飞禁用） | `LoadErrorBanner` | 已实现 | `LoadErrorBanner.kt:186,261` |
| 新建会话失败横幅 | 错误卡 + 重试 | 与列表失败分开的第二条横幅 | 同上（NewSession） | 已实现 | `LoadErrorBanner.kt:199` |
| 空态卡 | 卡片 | 无会话且非连接中/未配对：标题 + 正文 + 唯一主行动「新建会话」 | `groups.isEmpty()` | 已实现 | `SessionsScreen.kt:224` |
| 分组头 | 列表行 | 时间桶名 + 数量 | `SessionGroup.bucket` | 已实现 | `SessionsScreen.kt:238` |
| 会话行 | 列表行 56dp | 组色点 → 置顶 → 归档 → 未读点 → 标题 → 时间 | `SessionSummary` | 已实现 | `SessionsScreen.kt:290-420` |
| 行点击 / 长按 | 手势 | 点击打开；长按弹上下文菜单（锚在该行矩形） | `onOpen/onLongPress` | 已实现 | `SessionsScreen.kt:327` |
| 选中态 / 焦点 | 背景 + a11y | accent 淡染块 + 圆角 + 左右内缩；抽屉重开焦点回选中行 | `selectedId` | 已实现 | `SessionsScreen.kt:263,314` |
| 草稿/占位会话行 | 列表行 | 本地草稿 `draft-N`、真源占位行按普通行渲染 | `UiState.drafts/createdRows` | 已实现 | `UiState.kt:355-432` |
| 会话操作动词全集 | 菜单 | 置顶、重命名、归档、删除、移动到分组、新建分组 | `SessionMenuItem` | 已实现但有缺陷（FR-8.26 还要求**导出、标记未读**，客户端缺） | `SessionMetaState.kt:18` |

### 2.2 会话详情（`destinations/SessionDetailScreen.kt`，556 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 双栏空态 | 文本 | 「在左侧选择一个会话」 | `compact=false` | 已实现 | `:396` |
| 单栏空态 | 卡片 | 「选一个会话开始」+ 说明 + 可选「打开会话列表」（无动作不画按钮） | `compact=true` + `LocalSessionListOpener` | 已实现 | `:404-425` |
| 详情表头 | 行 | 头像 + 标题 +「流式中」/「N 条排队」；`showTitle=false` 整块不画 | `ChatState` | 已实现 | `:449-500` |
| 连接中段横幅 | 横幅 | 断线/重连可见；健康态零节点 | `ConnectionStatus` | 已实现 | `:332-340` |
| 消息线程 | 组件 | 见第三节 | `ChatThread` | 已实现 | `:300-330` |
| 模型浮层 | 全屏浮层 | 点第二行 chip 打开；遮罩/✕/Esc/返回关闭；上报宿主 | `ModelPickerSheet` | 已实现 | `:420-448` |
| composer 第二行 | 可折叠行 | 默认收起、点输入区展开、点外部/切会话收起、发送后保持 | `composerExpanded` | 已实现 | `:225-235` |
| 点外部 | 手势 | 收起第二行 + `flushDraft()` | `observePointerTap` | 已实现 | `:270-286` |
| 底部栏让位 | 布局 | `bottomBarInset` 只加在内容链；浮层满屏 | `detailContentBottomInset` | 已实现 | `:100-130` |
| 会话内「子代理」入口 | 入口 | 文档 FR-8.56 要求在**会话内**提供子代理入口 | — | 文档有·客户端缺（只有活动页全局列表） | — |

### 2.3 活动页（`destinations/ActivityScreen.kt`，460 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 「运行中」区 | section + 空态卡 | 固定「暂无运行中的 turn」+ U1-d 说明 | 常量 | core有·客户端缺（`task.*` 方法/事件已有；FR-8.59 任务列表/进度/取消无 UI） | `:148-156` |
| 「待审批」区 | section + 空态卡 | 固定「暂无待审批」 | 常量 | 已实现但有缺陷（审批卡在会话内；文档 FR-8.53 还要求跨 tab 全局浮层，缺） | `:158-167` |
| 「最近失败」区 | section + 空态卡 | 固定「暂无失败记录」 | 常量 | core有·客户端缺（事件流已有，无汇总 UI） | `:169-176` |
| 查看范围选择器 | 横向 chip 行 | 「全部会话」+ 每会话药丸；切换重读面板 | `ActivityScope` | 已实现 | `:244` |
| 用量 · 全局范围 | 说明卡 | 契约限制说明，引导选会话 | `GlobalUsageNeedsSessionCard` | 已实现 | `:340` |
| 用量 · 按会话 | 面板 | Loading / Failed+重试 / 方法不存在三态 / 未选会话 / 真实面板 | `UsageLoader` | 已实现 | `:310-365` |
| 用量详情 | 行/进度条 | 本轮 9 项、会话累计（按模型、总不一致警告）、预算 | `UsagePanel` | 已实现 | `usage/UsageCard.kt:52-150` |
| 子代理列表 | 卡片列表 | Loading / Failed+重试 / 方法不存在 / 空 / 卡片 | `SubagentLoader` | 已实现但有缺陷（拉取式、无实时事件、无会话内入口） | `:370-420` |
| 子代理卡片 | 卡片 | 状态徽标、耗时、预览、脱敏说明、指纹、长度、错误码、父/子会话、runId | `SubagentRunView` | 已实现 | `subagent/SubagentCard.kt:101` |
| 分页提示 | 文本 | 「还有更多…后续批次接入」 | `nextCursor` | 已实现但有缺陷（无「加载更多」） | `SubagentCard.kt:451` |

### 2.4 能力页（`destinations/CapabilitiesScreen.kt`，446 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 适配器降级说明 | 文本 | 页面源查找失败原因可见 | `seam.degraded` | 已实现 | `:207` |
| 模块区 · 未接线 | 空态卡 | 「core 未连接」不给假卡片 | 常量 | 已实现 | `:214` |
| 模块区 · 加载中 | 卡片 | 「正在拉取模块清单」 | `Loading` | 已实现 | `:260` |
| 模块区 · 失败 | 卡片 + 重试 | 分类 + hint + 重试 | `Failed` | 已实现 | `:283` |
| 模块区 · 方法不存在 | 空态卡 | 第三态，无重试 | `-32601` | 已实现 | `:348` |
| 模块区 · 空清单 | 空态卡 | 「core 报告没有模块」+ revision | `Ready.isEmpty` | 已实现 | `:330` |
| 模块区 · 有模块 | 卡片列表 | 名 / 身份 / 版本 / 页数 / 在线态 | `ModuleDeclaration` | 已实现 | `:390` |
| 「技能」区 | 空态卡 | 占位「技能页是原生页（D99）」 | 常量 | 占位（真实技能页在「我的」下） | `:237` |
| 「记忆」区 | 空态卡 | 占位「暂无记忆条目」 | 常量 | 占位 | `:243` |
| 模块页面入口 | 入口列表 | 按模块分组，页行（图标+名+›），高版本页提示 | `ModulePageEntryList` | 已实现 | `ModulePageRenderer.kt:95` |
| 模块页打开 | 页内导航 | 同 tab 内打开，不新增一级目的地 | `openEntry` | 已实现 | `:162` |

### 2.5 模块页宿主（`module/ModulePageRenderer.kt`）

| 元素 | 类型 | 行为 | 数据来源 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 顶栏 / 面包屑 | 行 | 44dp 返回 + 「模块 › 页 A › 页 B」 | `stack` | 已实现 | `:467` |
| 返回层 | 手势/键 | 深度 >1 退页；深度 1 退出；按深度登记同等返回层 | `BackLayer` | 已实现 | `:250` |
| 顶部横幅 | 横幅 | 离线 > 状态不可用/过期 > 需要会话 | `ModulePageBanner` | 已实现 | `:398` |
| 页面体三态 | 卡片 | 加载中 / 失败+重试+返回 / 解析拒绝原因 | `bodyState` | 已实现 | `:493-530` |
| 布局节点 | 节点 | Column / Row / Tabs / ListBlock | `PageNode` | 已实现 | `:649` |
| 文本节点 | 节点 | 5 档样式 + 7 种格式 | `TextLeaf` | 已实现 | `:751` |
| 7 个白名单组件 | 节点 | Button / TextField / Card / ListItem / Switch / ToolCallCard / AttachmentChip | `ComponentKind` | 已实现 | `:779` |
| 页面输入 | 状态 | 只存内存、换页即丢 | `inputs` | 已实现 | `:283` |
| 动作 | 交互 | Navigate / ToolCall / UiSubmit | `PageAction` | 已实现但有缺陷（`onToolCall` 宿主默认 no-op，AppShell 未传 → 点工具动作无反应；`ui/tool.call` core 有） | `:420` |
| 绑定状态 | 数据 | 只有 `page.state.*` 引用才发 `ui/state.get` | `needsState` | 已实现 | `:330` |

### 2.6 我的（`destinations/ProfileScreen.kt`，828 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 皮肤 chips | 按钮行 | 经典 / Miuix / 玻璃；未安装置灰「待安装」 | `SkinRegistry.installed()` | 已实现但有缺陷（glass 未注册，FR-8.14 要求 3 套必做） | `:286` |
| 主题 chips | 按钮行 | 跟随系统 / 亮 / 暗；即时生效 + 落盘 | `ThemeController` | 已实现 | `:315` |
| 底栏 chips | 按钮行 | 停靠 / 悬浮 / 悬浮+模糊；即时生效 + 落盘 | `BottomBarStyle` | 已实现 | `:326` |
| 外观记忆说明 | 文本 | 「这三项会记住」 | 常量 | 已实现 | `:336` |
| 默认模型卡 | 卡片 | 跟随默认 / 模型行 / 能力徽标 / 离线 / 只读 / 加载/失败/空 | `ModelState.forDefault` | 已实现 | `:345` |
| 刷新上游行 | 可点行 | 仅可发现且无失败时；刷新中禁用 | `discoverUpstream` | 已实现 | `:365` |
| 模型写入确认 / 失败重试 | 文本/行 | `lastNotice`；按失败来源分派重试 | `ModelState` | 已实现 | `:397-440` |
| 「设备与通知」 | 列表项 | 禁用占位，副标题「设备吊销 FR-8.68（U1-f）」 | 常量 | 文档有·客户端缺（FR-8.68 设备列表/吊销无 UI） | `:448` |
| 「技能」/「记忆」入口 | 列表项 | 打开子页；副标题按凭据切换 | `effectiveAdminApi` | 已实现 | `:455,466` |
| 「绑定管理面」 | 列表项 | 已连接/只存地址/未绑定三种副标题 | `AdminTokenStore` | 已实现 | `:481` |
| 「连接 / 更换 Core」 | 列表项 | 未配对=配对；已配对=换一台 | `PairingRuntime` | 已实现 | `:507` |
| 「关于」 | 列表项 | 版本副标题，开子页 | `VadeBuildConfig` | 已实现 | `:516` |
| 换 core 回执行 | 文本 | 「旧凭证吊销失败…/已切换到…」 | `CoreSwitchNotice` | 已实现 | `:524` |
| 子页互斥 + a11y | 结构 | 同时只一个；主列 `invisibleToUser()` | `subpageOpen` | 已实现 | `:250` |
| 子页返回层 | 手势/键 | 各登记一层 | `BackLayer` | 已实现 | `:465-560` |

### 2.7 关于子页（`ProfileScreen.kt:742`）

| 元素 | 类型 | 行为 | 数据来源 | 状态 |
|---|---|---|---|---|
| 返回 | 44dp 图标 | 关子页 | `onBack` | 已实现 |
| 版本卡 | 卡片 | 「Vade 客户端」/版本/构建时间/单一来源说明 | `VadeBuildConfig` | 已实现 |
| 许可证卡 | 列表 | KernelSU / Miuix / Tabler Icons / HarmonyOS Sans（预留位） | `VadeLicenseEntries` | 已实现 |
| 版权脚注 | 文本 | 指向 README | 常量 | 已实现 |

### 2.8 连接 / 更换 Core 子页（`PairingCard.kt:690`）

| 元素 | 类型 | 行为 | 数据来源 | 状态 |
|---|---|---|---|---|
| 返回 | 图标按钮 | 在途时不挂 clickable | `busy` | 已实现 |
| 当前连接卡 | 卡片 | 已连接 endpoint / 未连接 + 换 core 顺序说明 | `PairingRuntime` | 已实现 |
| 断开当前 core | 危险按钮 | 两步确认，3 秒窗口，超时自动回退 | `TwoStepConfirm` | 已实现 |
| 换 core 回执 | 文本 | liveRegion Assertive + 滚入视口；成功/单失败/双失败 | `CoreSwitchNotice` | 已实现 |
| 连接到另一台 core | 卡片 | 与首配共用表单；「配对并切换」/「正在连接新 core…」 | `PairingForm` | 已实现 |
| 在途拦截返回 | 手势 | 系统返回被 no-op 层消费 | `BackLayer(enabled=busy)` | 已实现 |

### 2.9 技能子页（`destinations/SkillsScreen.kt`，542 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 |
|---|---|---|---|---|
| 返回 + 标题 + 只读药丸 | 行 | 子页形态；只读标记 | `onBack/readOnly` | 已实现 |
| 只读说明 | 文本 | 401→绑定路径；403→只读 | `readOnlyReason` | 已实现 |
| 加载/空/失败 | 空态卡 | 401/403/501/传输四分支；只有传输失败给重试 | `SkillsPhase` | 已实现 |
| 待审核 / 全部技能 | 列表 | 分组 + 每行状态·来源·rev·不可用 | `Content` | 已实现 |
| 启停 / 批准 / 拒绝 / 回滚 | 按钮 | 按状态出现；busy 全禁用；回滚无历史给可读失败 | `SkillsController` | 已实现但有缺陷（FR-8.64 技能详情四段/diff/历史未实现；FR-8.66 提案徽标未接线） |
| 处理中 / 操作错误 | 文本 | 行内「处理中…」+ 红字 | `busy/actionError` | 已实现 |
| 安装流程 | 入口 | FR-8.63 要求复用 preview→pending→approve；客户端无安装入口 | — | 文档有·客户端缺（core admin `skills/install*` 存在，客户端 AdminApi 明确不做） |

### 2.10 记忆子页（`destinations/MemoryScreen.kt`，684 行）

| 元素 | 类型 | 行为 | 数据来源 | 状态 |
|---|---|---|---|---|
| 返回 + 标题 + 只读药丸 | 行 | 同技能 | `onBack/readOnly` | 已实现 |
| 层级筛选 / 状态筛选 | chip 行 | 4 项 / 5 项，切换重读 | `layerFilter/statusFilter` | 已实现 |
| 加载/空/失败 | 空态卡 | 401/403/501/传输；401 给绑定入口 | `MemoryPhase` | 已实现 |
| 记忆卡 | 卡片 | 正文 + 层级·状态·时间·namespace + tags | `MemoryItem` | 已实现但有缺陷（FR-8.65 要求 kind/confidence/evidence，未显示） |
| 晋升 / 归档 / 恢复 | 按钮 | 按操作矩阵出现 | `canPromote/canArchive/canRestore` | 已实现 |
| 归档理由 | 输入 + 确认/取消 | 必填 ≤300；空白不发请求 | `beginArchive/confirmArchive` | 已实现 |
| 处理中 / 错误 | 文本 | 行内 + 红字 | `busy/actionError` | 已实现 |
| `MEMORY_FULL` 引导 | 卡片 | FR-8.65 要求可读解释 + 「去整理」 | — | core有·客户端缺（错误码存在，UI 只显示通用失败） |

### 2.11 绑定管理面子页（`AdminBindPage.kt`，689 行）

见第四节专项（状态：已实现）。

---

## 三、聊天页专项（最复杂）

文件：`chat/ChatThread.kt`（1946 行）+ `chat/ChatState.kt`（2299 行）+ `chat/ChatInputDialog.kt`。

### 3.1 时间线行类型

| # | 行类型 | 触发条件 | 内容/结构 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 1 | 阶段行 · 加载中 | `Loading` | 「正在加载消息…」 | 已实现 | `ChatThread.kt:556` |
| 2 | 阶段行 · 失败 | `Failed` | 「消息加载失败」+ 原因 + 重试 | 已实现 | `:562` |
| 3 | 阶段行 · 空 | `Ready && items.isEmpty()` | 「还没有消息」+ 输入引导 | 已实现 | `:569` |
| 4 | 用户气泡 | `User` | 右侧气泡 + Markdown + 附件 chip | 已实现 | `:636-745` |
| 5 | 助手正文 | `Assistant` | 左侧无气泡，Markdown | 已实现但有缺陷（FR-8.29 代码块复制按钮、链接二次确认、GFM 表格未实现） | `:700-745` |
| 6 | 工具卡 | 非审批卡 | 名称、状态词、展开/收起、meta | 已实现 | `:862` |
| 7 | 审批卡 | PendingApproval 或已有 outcome | 标题/risk/工具名、args、✓/✕/⏷、结果态 | 已实现但有缺陷（FR-8.53 60s 倒计时进度条、跨 tab 全局浮层、browser_session 前置禁用未实现） | `:918` |
| 8 | 最后通知 | `lastNotice != null` | `StatusPill`（已停止等） | 已实现 | `:466` |
| 9 | 引用块 | FR-8.30 | 引用条/引用气泡/回跳原消息 | 文档有·客户端缺 | — |
| 10 | 多工具聚合 | FR-8.52 | 「使用了 N 个工具（M 失败）」折叠组 | 文档有·客户端缺 | — |
| 11 | 长消息折叠 | FR-8.45 | >4000 字/24 行折叠 + 「展开全文」 | 文档有·客户端缺 | — |

### 3.2 行内操作

| 行 | 操作 | 可见条件 | 行为 | 状态 | 代码位置 |
|---|---|---|---|---|---|
| 消息 · 排队 | 「排队中 #N」+✕ | `queuePosition>0` | 取消该条（真源发 `ui/queue.cancel`） | 已实现 | `:646`，`ChatState.kt:1297` |
| 消息 · 附件 | chip | 带 image/file | 图片点开预览；已发消息附件不可删 | 已实现 | `:670` |
| 消息 · 编辑入口 | 铅笔 | 最后一条用户消息、空闲；桌面 hover / 触屏常显 | 进入内联编辑 | 已实现 | `:712` |
| 消息 · 长按编辑 | 长按 | 同上 | 进入编辑 | 已实现 | `:680` |
| 消息 · 内联编辑 | 多行输入+✓/✕ | `editingId` | 确认重发（空内容禁用）/取消；⌘Enter/Esc；自动聚焦 | 已实现 | `:749-818` |
| 消息 · 版本/中断 | 角标 | edited/superseded/interrupted | 「已编辑」「旧版本」「已停止 · 已生成 N 字」；旧版本 alpha .55 | 已实现 | `Models.kt:151,340` |
| 消息 · 失败 | 红色正文 | `Failed` | 正文 error 色 | 已实现 | `:706` |
| 消息 · 重新生成/重试 | 刷新图标 | 最后一条助手、已收尾、空闲 | 「重新生成」/失败行「重试」 | 已实现 | `:735` |
| 消息 · 失败用户气泡 | 专用重试钮 | D7：失败用户气泡无重试，只能编辑重发 | — | 已实现但有缺陷 | — |
| 消息 · 复制/选择 | 菜单/选区 | FR-8.29 复制代码；通用复制 | — | 文档有·客户端缺（全仓无 SelectionContainer/剪贴板） | — |
| 流式 | 药丸 | `isStreaming` | 「正在生成 · 已 N 字」，16ms 合帧 | 已实现 | `:742,1577` |
| 工具卡 | 展开/收起 | 成功折叠、失败展开、审批不可折 | `toggleToolCard` | 已实现 | `:870` |
| 工具卡 meta | 文本行 | 展开时，缺字段整行消失 | 参数预览/耗时/批次/错误码/结果 ref/发起于 | 已实现 | `Models.kt:314` |
| 工具卡聚合 | 组头 | FR-8.52 | — | 文档有·客户端缺 | — |
| 审批卡 | ✓/✕/⏷ | Pending | 允许/拒绝（真源乐观+回滚）、展开详情 | 已实现 | `:1020` |
| 审批卡 | 超时 | `expires_at` | 读时判「已超时」 | 已实现 | `ChatState.kt:1572` |
| 审批卡 | 倒计时 | FR-8.53 | 60s 进度条 + 灰化「已自动拒绝」 | 文档有·客户端缺 | — |

### 3.3 composer / 浮层

| 元素 | 类型 | 行为 | 状态 | 代码位置 |
|---|---|---|---|---|
| 队列条 | 行 | N 条排队 + 摘要 + 取消全部 | 已实现 | `:1240` |
| 附件按钮 | 44dp 图标 | 添加附件 | 已实现但有缺陷（点它塞入的是**内置样例文件**，无真实 picker/拖拽/粘贴；FR-8.37） | `:1275` |
| 输入面板 | 玻璃面板 | 占位「输入消息…」；多行 ≤6；聚焦 accent 描边；附件槽/第二行 | 已实现但有缺陷（FR-8.36 桌面 10 行、上传中 `2/3` 计数未实现） | `:1300`，`MaterialParts.kt:615` |
| 发送球 | 48dp 三态 | Idle/Composing/Streaming，按压 0.92 | 已实现 | `:1360` |
| 发送键 | 快捷键 | ⌘Enter / Ctrl+Enter 发送 | 已实现但有缺陷（FR-8.36 要求桌面默认 Enter 发送、可反转；当前裸 Enter 永远换行） | `:1537` |
| 暂存附件 | chip 行 | 显示 2 个 + 「还有 N 个（上限 10）」；进度/失败重试/移除 | 已实现但有缺陷（无拖拽排序；数量手机 4/桌面 10 未分端） | `:1463` |
| 模型第二行 | 行 | 见 2.2 | 已实现 | `:1375` |
| 无障碍展开动作 | 自定义动作 | 「显示模型选项」 | 已实现 | `:1200` |
| 新内容胶囊 | 胶囊 | 上滚且有新内容；点击回底 | 已实现 | `:1707` |
| 跟随滚动 | 行为 | 贴底跟随、上滚不漂移 | 已实现 | `:250` |
| 图片预览 | 全屏浮层 | 遮罩关、手柄、文件名、✕、大小/尺寸/压缩说明 | 已实现但有缺陷（FR-8.37/8.40 本地缩略图与真实图片解码未接） | `:1805` |

### 3.4 ask-user 问答卡（`ChatInputDialog.kt`）

| 元素 | 行为 | 状态 |
|---|---|---|
| 遮罩 | 独立点击吞噬，模态 | 已实现 |
| 卡头 | 「需要你的回答」+ 类型 + 「剩余 Ns」（≤10 秒 warning） | 已实现 |
| 问题/详情 | prompt heading + detail | 已实现 |
| 自由文本 | ≤5 行，占位「输入回答…」 | 已实现 |
| 单选/多选 | Radio/Checkbox 语义、accent 选中 | 已实现 |
| confirm | 「是，继续」/「否，不继续」 | 已实现 |
| 取消/提交 | 非 confirm；提交按类型禁用 | 已实现 |
| 键盘 | Esc 取消；⌘Enter / Enter 按类型；触屏文案不同 | 已实现 |
| 倒计时超时 | 到点摘卡 + `turn/input.cancel(timeout)` + 「回答超时（未作答）」 | 已实现 |
| 返回层 | 栈顶，Esc 不退出会话 | 已实现 |

### 3.5 `ChatState` 暴露的用户可见状态

| 状态 | 类型/取值 | UI 表现 | 状态 | 位置 |
|---|---|---|---|---|
| `phase` | Loading/Ready/Failed | 阶段行三态 | 已实现 | `:127` |
| `loadError` | String? | 失败详情 | 已实现 | `:131` |
| `items` | 列表 | 时间线 | 已实现 | `:140` |
| `draft` | String | composer + 自动落盘 | 已实现 | `:151` |
| `staged` | 列表 | 附件 chip/进度/重试 | 已实现 | `:164` |
| `queue` | 列表 | 队列条 + 排队徽标 | 已实现 | `:167` |
| `preview` | Image? | 图片预览 | 已实现 | `:173` |
| `lastNotice` | String? | 状态行 | 已实现 | `:177` |
| `isStreaming` | Bool | 表头/发送球/输入态 | 已实现 | `:286` |
| `canSend` | Bool | 发送球 armed | 已实现 | `:332` |
| `inputMode` | Idle/Composing/Streaming | 三态 | 已实现 | `:346` |
| `editingId/editDraft/canConfirmEdit` | 状态 | 内联编辑 | 已实现 | `:737-745` |
| `queuePosition` | Int | 「排队中 #N」 | 已实现 | `:1374` |
| `approvalOutcome/...` | 状态 | 审批卡 | 已实现 | `:1572` |
| `pendingInputs/currentInput` | 列表 | 问答卡 | 已实现 | `:1845` |
| `liveAnomalies/liveDuplicates` | 诊断 | 无 UI | 已实现（仅诊断，非用户功能） | `:673` |
| 离线 outbox / 重发 | 队列 | FR-8.34 离线本地 outbox + 10s 超时标「网络超时」 | 文档有·客户端缺 | — |

---

## 四、绑定流程专项

三个文件分工：`AdminBindPage.kt`（组合）、`AdminBindFlow.kt`（1134 行，两跳握手/解析/`BindError`）、`AdminBindForm.kt`（本地校验/全部文案/落盘）。**状态：整条流程已实现**（core 的 `/admin/bind/info` + `/admin/bind` + 设备密钥；D12 已绑未保存不显示 deviceId 是已知缺陷）。

### 4.1 完整步骤

1. 「我的 → 绑定管理面」或技能/记忆未授权卡 → 子页
2. 填：邀请链接/26 位码、管理面地址（只输码时必填）、管理员密码（首次=设密码）
3. `planAdminBind` 本地校验 → 失败零请求
4. `GET /admin/bind/info`（`setup_required`/指纹）→ `POST /admin/bind`（带 ticket）
5. 成功 → `persistAdminBinding`（先端点后 token，回读确认）→ `onBound()` → 宿主重建 AdminApi
6. 失败/结果未知 → 结果卡 + 进程级中断回执

### 4.2 `BindError` → UI

| 分支 | 小标题 | 标题 | 详情 | 下一步 |
|---|---|---|---|---|
| `Unauthorized` | 绑定没有成功 | 密码不对，或者码已用过/过期 | — | 重新取码，确认密码 |
| `ClockSkew` | 同上 | 本机时间与 core 相差太多 | — | 调准时间（≤120s） |
| `DeviceLimit` | 同上 | 已绑满 5 台设备 | — | 管理面吊销一台 |
| `SetupLocked` | 同上 | 另一台设备正在首次设置 | — | 等十几秒 |
| `KeyUnsupported` | 同上 | 不接受本机设备密钥算法 | — | 两端升级 |
| `Overloaded` | 同上 | core 正忙 | — | 等限流窗口 |
| `AuthFailed` | 同上 | 密码尝试次数太多 | — | 等几分钟 |
| `OriginMismatch` | 同上 | 来源地址被拒（Host 不匹配） | — | 核对 `core.admin_host` |
| `FingerprintMismatch` | 同上 | 指纹与链接不一致 | — | 重新取链接 |
| `InvalidArgument` | 同上 | 请求格式不对（客户端） | — | 升级客户端，重试无用 |
| `Network(BeforeBind)` | 同上 | 没能完成这次请求 | 传输原话 | 核对地址；**重试安全** |
| `Network(AfterBindSent)` | **结果未知** | 没收到 core 回复（请求已发出） | 原话 | 先管理面确认，勿直接重试 |
| `BoundButUnreadable` | **已绑定，缺凭据** | 设备已登记，本机没凭据 | 解析原因 | 管理面吊销 + 新码重绑；首绑补「密码已生效」 |
| `Protocol` | 绑定没有成功 | core 响应不符合预期 | code · message | 确认是 Vade core / 升级 |

（D12：`BoundButUnreadable` 无 deviceId，用户只能按 fp8 反查 → `已实现但有缺陷`。）

### 4.3 结果卡与回执

| 卡 | 触发 | 内容 | 状态 |
|---|---|---|---|
| 本地校验失败卡 | `plan Invalid` | 黄色小标题 + 原话 + 「一个请求都没有发出去」 | 已实现 |
| 成功卡 | Success + Saved | 「已设置/已验证管理员密码…」+ 设备 id/有效期 + 未加密说明 + 「完成」 | 已实现 |
| 已绑未保存卡 | NotSaved | 「设备已在 core 登记，本机没有凭据」+ 原因正文 + 折叠详情 | 已实现但有缺陷（无 deviceId） |
| 失败卡 | Failure | 小标题/标题/详情/下一步；AfterBindSent 与 BoundButUnreadable 用 warning 色 | 已实现 |
| 结果未知回执 | 中断/丢响应/读不懂，跨组合 | 标题 + 详情 + 下一步 + 「我已确认，清除这条提示」 | 已实现 |
| 提交中 | submitting | 「正在绑定…」+ 两跳说明；返回不可点 | 已实现 |
| 存储说明 | 文本 | 三端位置 + **未加密**警告 | 已实现 |

---

## 五、外壳能力

### 5.1 响应式断点（`shell/Breakpoints.kt:47`）

| 宽度 | tier | 导航 | 面板 | 状态 |
|---|---|---|---|---|
| `<600dp` | Compact | 底栏 4 tab + 单栏 + 抽屉 | 无 | 已实现 |
| `600–719dp` | Medium | Rail 80dp + 单栏 | 无 | 已实现 |
| `720–839dp` | Medium | Rail 80dp + 列表 280 + 详情 | 无 | 已实现 |
| `840–1199dp` | Expanded | Rail 72 + 列表 300 + 详情 | 无 | 已实现 |
| `≥1200dp` | Large | 双栏 | 右面板 320dp（默认收起） | 已实现 |
| `miuix + floating` 在 600–839 **保持底栏不转 rail**（FR-8.20 例外） | — | — | — | 文档有·客户端缺（`metricsFor` 不看皮肤，恒转 rail） |

### 5.2 导航形态

| 形态 | 规格 | 行为 | 状态 |
|---|---|---|---|
| 贴底 `Fixed` | 64dp + nav inset + 1dp 发丝线 + 真模糊/降级 | 4 等分；选中 32dp 块 + 实心图标 + accent | 已实现 |
| 悬浮 `Floating` | 64dp 胶囊、28dp 边距、不透明容器 | 同上；空白吞点击 | 已实现 |
| 悬浮+模糊 `FloatingBlur` | 同胶囊 + 真玻璃 | 同上 | 已实现 |
| 浮动栏手势 | 按压放大 + 横拖切 tab + 4dp 橡皮筋 + 吸附加固 | 拖动≠点击 | 已实现 |
| Rail | 72/80dp 竖排 icon+label；可带徽标；底部「U1-a」 | 点击切页 | 已实现（「U1-a」是脚手架字样，重构可裁决删除） |
| 底栏常驻 | `<600dp` 详情也组合底栏 | 一键切 tab | 已实现 |
| 右面板 | 320dp 占位「模块页面宿主（U1-h · 等 C-19）」+ 关闭 | 占位 | 占位（FR-8.76 三栏右面板内容未实现） |

### 5.3 转场动画

| 转场 | 规格 | 状态 |
|---|---|---|
| 页面进场 | 淡入 + 8dp 上浮 ≤220ms；reduced-motion 100ms/0 位移 | 已实现 |
| 详情 pane 进场 | 键=会话 id，列表不参与 | 已实现 |
| 顶栏标题⇄副标题 | 纯淡入淡出 200/160ms | 已实现 |
| 手机抽屉 | 左滑 260ms + 45% 遮罩；详情常驻 | 已实现 |
| 审批卡进场 | 淡入 + 12dp 上滑 180ms | 已实现 |
| 新内容胶囊 | 淡入 + 0.92 缩放 | 已实现 |
| 发送球按压 | 0.92 | 已实现 |

### 5.4 手势 / 快捷键 / 返回

| 输入 | 行为 | 状态 |
|---|---|---|
| 系统返回 | 返回栈：栈顶先关；栈空交还系统 | 已实现 |
| 返回优先级 | TLS 警告 = ALERT 100 | 已实现 |
| Esc | 先派发返回栈 | 已实现 |
| 抽屉遮罩点击 | 收起（仅详情存在时可点） | 已实现 |
| 点 composer 外部 | 收起第二行 + flush 草稿 | 已实现 |
| 长按会话行 / 消息 | 上下文菜单 / 编辑 | 已实现 |
| 浮动栏横拖 | 切 tab | 已实现 |
| `⌘K / Ctrl+K`、搜索 `↑↓ Enter Esc`、`⌘/Ctrl+Enter` | 已实现 | 已实现 |
| 桌面 `⌘N`、`⌘1–4`、`⌘B`、`⌘,`、`⌘\` | FR-8.74 要求 | 文档有·客户端缺（源码注释明确留给 U1-g） |
| 桌面 Shift+Enter 换行 / 可反转 Enter 发送 | FR-8.36/8.74 | 文档有·客户端缺 |

### 5.5 顶栏 / 连接指示

| 元素 | 行为/文案 | 状态 |
|---|---|---|
| 玻璃胶囊 + 顶栏带 | 56dp 胶囊 + 72dp 渐变模糊带；26%/34% | 已实现 |
| 标题/副标题 | 目的地或会话名；断点+会话数；详情态用量副标题 | 已实现 |
| 返回 / 主页 / 搜索 / 新建 / 右面板开关 | 按条件出现 | 已实现 |
| 连接徽标 | 圆点+文案；窄胶囊只留圆点；四相位配色 | 已实现 |
| 重连文案 | 「重连中 1.5s」+ 次数/等待 | 已实现 |
| 提案徽标 | >0 才画、99+ 封顶 | 文档有·客户端缺（组件在，`AppShell` 不传 `proposals`） |

---

## 六、皮肤系统

### 6.1 `Skin` 接口（`skin/Skin.kt:49`）

| 成员 | 类型 | 状态 |
|---|---|---|
| `id` / `colors` / `shapes` / `typography` / `motion` / `glass` / `orb` | token | 已实现 |
| 组件 1–12：Button/TextField/Card/ListItem/Switch/BottomBar/ApprovalDialog/MessageBubble/AttachmentChip/ToolCallCard/InputBar/SendOrb | 组件 | 已实现 |

### 6.2 三套皮肤

| 皮肤 | 状态 | 视觉差异 | 位置 |
|---|---|---|---|
| `material`「经典」 | 已实现（注册、默认、可选） | 石墨中性 + 单强调色、六档圆角、两层阴影、填充型按钮、90/180/260ms | `skin/material/` |
| `miuix`「Miuix」 | 已实现（注册、可选） | 更圆更重、气泡切角+6dp 尾、outline-first、48dp 行/32dp 按钮、120/160/200ms | `skin/miuix/` |
| `glass`「玻璃」 | 文档有·客户端缺（代码完整但 `Skins.installBuiltIns()` **不注册**，设置页显示「待安装」且不可选；FR-8.14 要求 3 套必做） | 真玻璃 `GlassSurface`/`GlassPaint`/`MotionBlur`，能力不足降级 TintStroke | `skin/glass/GlassSkin.kt`，`Skins.kt:31` |

skin 目录：20 文件 / 7,785 行 / 154 `@Composable`。

### 6.3 注册与运行时切换

- 注册：`SkinRegistry.register(id) { factory }`；占位 `registerPlaceholder`
- 安装：`Skins.installBuiltIns()`（幂等）只注册 material + miuix
- 切换：`UiState.setSkin` → `App` `remember(skinId, currentDark())` → 只换 `LocalSkin`，不重建树
- 主题：`ThemeController.choose` → 落盘 + remember key 变；`systemDarkTheme()` 三端 actual
- 暗色旗标：`--dark` / `VADE_DARK=1` 写皮肤工厂的 `dark`，不入用户偏好
- 失效 id：`resolveSkinId` / `appearanceOnRebuild` 收敛，永不抛

### 6.4 新增皮肤

1. 实现 `Skin`（12 组件 + 5 组 token）
2. `XxxSkinEntry { var dark; fun register() }`
3. `Skins.installBuiltIns()` 调用（或先 `registerPlaceholder`）
4. 设置页 chip 由 `installed()` 自动出现/可选；`ThemeController.currentDark()` 已统一同步 `dark`

---

## 七、设置 / 偏好项

| 键 | 存储 | 取值 | 对应 UI | 状态 | 位置 |
|---|---|---|---|---|---|
| `vade.appearance.skin` | 平台偏好 | `material`/`miuix`/`glass` | 皮肤 chips | 已实现 | `Preferences.kt:69` |
| `vade.appearance.theme` | 同上 | `follow`/`light`/`dark` | 主题 chips | 已实现 | `:70` |
| `vade.appearance.bottomBar` | 同上 | `fixed`/`floating`/`floating-blur` | 底栏 chips | 已实现 | `:71` |
| `vade.admin.endpoint` | 同上 | scheme://host:port | 绑定地址初值 | 已实现 | `AdminEndpointPrefs.kt:379` |
| `vade.admin.bind.deviceId` | 同上 | 设备 id | 绑定行副标题 | 已实现 | `AdminTokenStore.kt:110` |
| `vade.admin.bind.accessToken` | 同上 | Bearer（未加密） | 技能/记忆鉴权 | 已实现 | `:111` |
| `vade.admin.bind.refreshToken` | 同上 | refresh（未加密） | 同上 | 已实现（当前无刷新 UI） | `:112` |
| `vade.admin.bind.expiresAt` | 同上 | 过期时间 | 绑定行判定 | 已实现 | `:113` |
| `vade.draft.<sessionId>` | 同上 | 草稿全文 | 草稿恢复 | 已实现 | `DraftStore.kt:159` |
| 配对凭据 | 平台 PairingStore | 版本化 JSON + cookie | 启动恢复/换 core | 已实现 | `data/PairingStore.kt` |
| 通知四开关（FR-8.70） | 本机 | 审批/任务/提案/失败 | 无 UI | 文档有·客户端缺 | — |
| 诊断导出（FR-8.71） | 本机文件 | 版本/连接事件/脱敏日志 | 无 UI | 文档有·客户端缺 | — |

---

## 八、平台差异

| 能力 | Android | Desktop | Web/Wasm | 状态 |
|---|---|---|---|---|
| 系统返回 | `BackHandler` | 无；Esc | 浏览器后退 = 返回栈镜像 | 已实现 |
| 安全区 | 根 `statusBarsPadding` + `imePadding`；系统栏图标跟随主题 | 无 inset | viewport | 已实现 |
| 输入设备 | `isTouchPlatform=true`（铅笔常显） | false（hover） | `(pointer: coarse)` | 已实现 |
| 玻璃能力 | API≥31 Blur；24–30 TintStroke | Blur（验过） | Blur「尽力」 | 已实现 |
| 降级/主题 | 系统动画缩放 / uiMode | `--reduce-motion` / 系统主题 | `prefers-*` | 已实现 |
| 启动配置错误 | `ConfigErrorScreen` | 同左 | 同左 | 已实现 |
| 字体 | 系统 | 系统 | 随包 CJK 子集 + `?font=` | 已实现 |
| 分屏 / 200% 字号（FR-8.72） | 未验证，无专门处理 | — | — | 文档有·客户端缺（未验） |
| Web 只读横幅（FR-8.75） | — | — | `browser_session` 只读提示/禁用 | 文档有·客户端缺（前端不禁用，只靠后端拒） |
| 桌面最小窗口 960×640（FR-8.74） | — | 默认 466×893，低于 960 自动单栏 | — | 文档有·客户端缺（无最小尺寸限制） |

---

## 八·五、需求文档 / core 契约 三路对照

### 8.5.1 FR-8.26～8.79（客户端功能全集）

| FR | 文档要求（摘要） | 状态 | 客户端现状 / 缺口 |
|---|---|---|---|
| 8.26 | 会话列表、排序分组、动词集合：置顶/重命名/归档/删除/导出/标记未读 | 已实现但有缺陷 | 前 5 项（含移动分组）已接；**导出、标记未读**无 UI |
| 8.27 | 搜索覆盖层、3 字触发、防抖、标题高亮、当前会话全文、本地降级可见 | 已实现但有缺陷 | 覆盖层/高亮/防抖 150ms/本地范围都有；**远端 `session/search` 未接线**（`SearchState()` 无 remote），当前会话内全文无 |
| 8.28 | 流式 16–33ms 合帧、80dp 跟随、胶囊、停止、已停止 chip | 已实现 | `FollowThreshold`/16ms/胶囊/停止/已停止都有 |
| 8.29 | CommonMark+GFM、禁 HTML、代码复制、链接确认、表格横滚、图片 320dp | 已实现但有缺陷 | 标题/列表/代码/链接/粗斜体有；**GFM 表格、代码复制、链接二次确认**缺 |
| 8.30 | 引用回复（引用条+content part+回跳） | 文档有·客户端缺 | 无任何 quote UI |
| 8.31 | 重新生成、旧 turn `superseded` 灰化 | 已实现 | `turn/regenerate` + 旧版本标签 |
| 8.32 | 编辑重发、分叉 v1 后置 | 已实现 | `message/edit_resubmit` + 内联卡；无分支入口 |
| 8.33 | 会话导出 Markdown/JSON | 文档有·客户端缺 | 无导出 |
| 8.34 | 重连 `last_seq` replay、超窗快照提示、离线 outbox 幂等重发 | 已实现但有缺陷 | replay/快照/去重有；**离线 outbox、10s 超时标记**无 |
| 8.35 | 排队位置/取消、等待审批明示、中断 partial 跨端 | 已实现 | 排队/取消（`ui/queue.cancel` 已接）/中断 partial 都有 |
| 8.36 | 1/6/10 行、Enter 策略、IME composing、发送可用、上传计数 `2/3` | 已实现但有缺陷 | 6 行/发送可用有；**桌面 10 行、Enter 发送策略、`2/3` 计数**缺 |
| 8.37 | 附件采集：手机 sheet/相册/拍照/文件；桌面拖入/对话框/粘贴；Web input/拖拽/paste | 文档有·客户端缺 | 只有「塞样例文件」按钮，无真实 picker |
| 8.38 | MIME 嗅探、大小/数量/尺寸/模型能力校验、拒绝原因 | 文档有·客户端缺 | 无校验 UI |
| 8.39 | blob 上传、分片、重试、进度、只读拒 | 已实现 | `BlobLoaderReal`（`ui/blob.token` + HTTP begin/part/complete）已接真适配器 |
| 8.40 | 本地缩略图、上传后台、失败回落类型图标 | 已实现但有缺陷 | 有 chip/进度；缩略图是 `MockImage` 占位，无本地 URI |
| 8.41 | 排序、删除 abort、上限手机 4/桌面 10/硬 20 | 已实现但有缺陷 | 移除/取消上传/上限 10 有；**拖拽排序、分端上限**缺 |
| 8.42 | content parts text/image/file/audio、仅附件提交 | 已实现但有缺陷 | text/image/file 有；**audio 无** |
| 8.43 | 语音输入/端上转写 | 文档有·客户端缺 | `voiceAvailable=false` 恒不画麦克风 |
| 8.44 | 草稿按会话、500ms 防抖、失焦即存、恢复光标 | 已实现 | 除光标位置外全部有 |
| 8.45 | 32k 软上限、HTML 粘贴降级、长消息折叠 | 文档有·客户端缺 | 均无 |
| 8.46 | 模型列表、会话级/全局切换、无 RPC 降级只读 | 已实现 | `model/list/discover`、会话/全局、只读降级 |
| 8.47 | 能力标签：模态/上下文/图片/工具 | 已实现 | `ModelPickerCard` 徽标 + `imageLimitSummary` |
| 8.48 | 高级参数（temperature/max tokens/system prompt） | 文档有·客户端缺 | 无 UI |
| 8.49 | 本轮+累计 token、预算阈值提示与阻断解释 | 已实现 | 用量面板两口径 + 预算条 |
| 8.50 | 视觉不支持三层降级（选图提示/UNSUPPORTED/压缩标注） | 已实现但有缺陷 | 有「已压缩」说明与错误分类；**选图即时提示「切换模型/仍然发送」**缺 |
| 8.51 | 工具卡全字段、三态、运行中/结果未知、耗时缺省省略 | 已实现 | 字段/meta/折叠规则都有 |
| 8.52 | 相邻工具调用聚合「N 个工具（M 失败）」 | 文档有·客户端缺 | 无聚合组 |
| 8.53 | 审批内联卡 + 跨 tab 全局浮层、60s 倒计时、浏览器禁用、只认 resolved | 已实现但有缺陷 | 内联卡/决定/超时/只认事件有；**全局浮层、倒计时进度条、前置禁用**缺 |
| 8.54 | ask-user 四控件、waiting_input、超时取消 | 已实现 | 卡/四控件/倒计时/取消全有 |
| 8.55 | 多端一致、幂等、审计、只读拒 | 已实现 | 事件广播 + 快照重建 pending_inputs |
| 8.56 | 子代理列表/状态、会话内入口、≤1s 实时 | 已实现但有缺陷 | 活动页有列表/状态/详情卡；**会话内入口、实时事件**缺 |
| 8.57 | 父子缩进树、并发计数、深度折叠 | 文档有·客户端缺 | 平铺列表 |
| 8.58 | 子代理点击进详情/返回保位置 | 文档有·客户端缺 | 无跳转 |
| 8.59 | 后台任务列表/进度/取消、关 UI 不中断 | core有·客户端缺 | `task/list|log_tail|cancel` + `task.*` 事件已有，活动页是静态占位 |
| 8.60 | 任务日志尾部 200 行、跟随开关 | core有·客户端缺 | `task/log_tail` 已有，无 UI |
| 8.61 | 任务完成通知（应用内 badge + 系统） | core有·客户端缺 | `task.finished` 已有；无通知/badge |
| 8.62 | 任务历史 50 条、失败原因、幂等重试 | core有·客户端缺 | `task/list` 已有，无 UI |
| 8.63 | 技能列表/启停/审核入口 | 已实现 | 列表/启停/批准/拒绝/回滚；安装入口缺（见 2.9） |
| 8.64 | 技能详情四段、revision diff、只读 | 文档有·客户端缺 | AdminApi 有 `getSkill`（rollback 用），无详情页 |
| 8.65 | 记忆两层/分区/删除/证据/`MEMORY_FULL` | 已实现但有缺陷 | 筛选/归档/晋升/恢复有；**evidence、kind/confidence、MEMORY_FULL 引导**缺 |
| 8.66 | 自进化提案 badge/通知/审核 | 已实现但有缺陷 | `SkillProposalInbox` + `SkillProposalBadge` 组件在；顶栏未传、无通知 |
| 8.67 | 外观 3 皮肤 × 3 底栏 × 3 主题 = **9 组合** | 已实现但有缺陷 | material/miuix × 3 底栏 × 3 主题 = 6；**glass 未注册** |
| 8.68 | 设备列表/吊销/绑定 | 文档有·客户端缺 | 「设备与通知」是禁用占位；`core/vade/admin/devices.py` 存在 |
| 8.69 | E2E 标识（device_key vs browser_session） | 文档有·客户端缺 | 无 |
| 8.70 | 通知四开关 + 应用内审批通道 | 文档有·客户端缺 | 无 |
| 8.71 | 诊断导出（脱敏、≤5MB） | 文档有·客户端缺 | 无 |
| 8.72 | Android 返回/滚动/分屏/200% 字号/IME | 已实现但有缺陷 | 返回/滚动有；分屏/字号未验 |
| 8.73 | 无障碍：对比度、48dp、读屏顺序、流式播报、reduced motion | 已实现但有缺陷 | 语义/44–48dp/reduced motion 有；**流式状态每 3s 播报**缺 |
| 8.74 | 桌面六快捷键、最小 960×640、Tab 顺序 | 已实现但有缺陷 | 仅 ⌘K/Esc；其余缺 |
| 8.75 | Web `browser_session` 只读 + 常驻横幅 | 已实现但有缺陷 | 后端会拒；前端无横幅/禁用 |
| 8.76 | 四断点 + 右面板；`miuix+floating` 600–839 保持底栏 | 已实现但有缺陷 | 断点/面板有；**miuix 例外未实现** |
| 8.77 | 三端 IA 一致（4 tab、两级、排序、动词、返回、深链） | 已实现但有缺陷 | 4 tab/两级/排序/返回有；**`vade://session/{id}` 深链无** |
| 8.78 | 模块 UI 页面原生 schema：4 布局、7 组件白名单、3 动作、禁止脚本、越界拒渲 | 已实现但有缺陷 | 解析/渲染/白名单/拒渲全有；**`tools/call` 动作宿主未接线**（`onToolCall` no-op） |
| 8.79 | 模块页面入口：桌面右面板 + 手机「能力」tab；无页面不显示；可深链 | 已实现但有缺陷 | 手机入口/空入口隐藏有；**桌面右面板仍是占位**、无模块页深链 |

### 8.5.2 其他 UI 相关 FR（8.14～8.20）

| FR | 要求 | 状态 | 现状 |
|---|---|---|---|
| 8.14 | 三种皮肤 `material/miuix/glass` **均为 v1 必做** | 已实现但有缺陷 | glass 代码有、未注册 |
| 8.15 | 底栏与皮肤解耦，三态任意组合可用 | 已实现 | 3 种底栏 × 2 皮肤可用 |
| 8.16 | 外观偏好只存本机 | 已实现 | 三键本地存储 |
| 8.17 | 跟随系统（自动明暗；系统取色取不到回落） | 已实现 | 明暗跟随；无 Monet 取色（文档允许回落） |
| 8.18 | 运行时切换不重建树 | 已实现 | `LocalSkin` |
| 8.19 | 皮肤进程内实现 | 已实现 | — |
| 8.20 | 横屏大屏 floating→rail；`miuix+floating` 例外 | 已实现但有缺陷 | 转 rail 有；例外没有 |

### 8.5.3 core 契约 `ui_to_core`（37 方法）→ 客户端 UI 消费

| 方法 | 客户端封装 | UI 消费 | 状态 |
|---|---|---|---|
| `ui/attach` | 有 | 会话打开/历史 | 已实现 |
| `ui/detach` | 有 | 关闭/切会话（生产调用点少） | 已实现但有缺陷（D10 双 attach、少 detach） |
| `ui/submit` | 有 | 发送 | 已实现 |
| `ui/interrupt` | 有 | 停止 ■ | 已实现 |
| `ui/queue.cancel` | 有 | 取消排队 | 已实现（ALPHA D6 已过期） |
| `approval/decide` | 有 | 审批卡 ✓/✕ | 已实现 |
| `model/list` / `model/discover` | 有 | 模型选择/刷新 | 已实现 |
| `session/model.get` / `.set` | 有 | 会话级模型 | 已实现 |
| `session/usage.get` | 有 | 活动页/顶栏副标题 | 已实现 |
| `turn/input` / `.cancel` | 有 | ask-user 卡 | 已实现 |
| `turn/regenerate` | 有 | 重新生成/失败重试 | 已实现 |
| `message/edit_resubmit` | 有 | 编辑重发 | 已实现 |
| `task/list` | 有 | 无 | core有·客户端缺 |
| `task/log_tail` | 有 | 无 | core有·客户端缺 |
| `task/cancel` | 有 | 无 | core有·客户端缺 |
| `subagent/list` / `subagent/get` | 有 | 活动页子代理 | 已实现 |
| `subagent/message` | 有 | 无 | core有·客户端缺（应为子代理详情/消息） |
| `ui/page.get` / `ui/state.get` | 有 | 模块页 | 已实现 |
| `ui/tool.call` | 有 | 模块页动作（默认 no-op） | 已实现但有缺陷（宿主未接线） |
| `ui/modules` | 有 | 能力页模块清单 | 已实现 |
| `session/list` | 有 | 会话列表 | 已实现 |
| `session/rename|pin|archive|delete` | 有 | 长按菜单 | 已实现 |
| `session/group.list|create|update|delete|assign` | 有 | 分组管理 | 已实现 |
| `session/search` | 有 | **无**（SearchState remote=null） | core有·客户端缺 |
| `ui/blob.token` | 有 | 附件上传 | 已实现 |

**事件覆盖**（C-06 20 类）：`session.attached/turn.*/queue.updated/module.status/usage.budget/turn.superseded/message.edited` 已消费；`task.started/status/progress/finished` **无 UI**；`subagent.*` 在 20 类清单里没有（契约用 pull），FR-8.56 的“实时事件”本身是文档待 RFC 项。

### 8.5.4 管理面 HTTP（`core/vade/admin/*`）→ 客户端

| 路由族 | 客户端 | 状态 |
|---|---|---|
| `/admin/api/skills`（list/detail/patch/approve/reject/rollback/install） | 用了前 6 个；install 未用 | 已实现但有缺陷（安装/详情页缺） |
| `/admin/api/memory`（list/promote/archive/restore） | 全用 | 已实现 |
| `/admin/api/devices`（list/revoke） | 未用 | core有·客户端缺（FR-8.68） |
| `/admin/api/config` / topology / usage 汇总 | 未用 | 属管理面网页职责，客户端不要求 |

### 8.5.5 ALPHA §三 21 条中与 UI 直接相关的判定

| 条目 | 状态 | 说明 |
|---|---|---|
| A1-1 本机连 core | 已实现 | 真源显式开启 |
| A1-2 首次配对、token 不落日志 | 已实现 | 引导卡 + 守卫 |
| A1-3 自动重连 + 界面连接状态 | 已实现 | 顶栏徽标 + 中段横幅（ALPHA 旧文 D3 已因 T1 过期） |
| A2-1 submit 回包 | 已实现 | — |
| A2-2 流式 delta | 已实现 | — |
| A2-3 落库/重启恢复 | 已实现但有缺陷 | 读侧快照有；“重启→重连→恢复”无端到端证据 |
| A2-4 中断保留 partial | 已实现 | — |
| A2-5 34 错误码四类呈现 | 已实现 | `VadeErrorCategory` |
| A3-1 工具卡渲染 | 已实现 | 模型侧真调用 e2e 另计 |
| A3-2 模块离线提示 | 已实现 | 三横幅 |
| A3-3 审批内联卡 | 已实现 | 全局浮层仍缺（FR-8.53） |
| A4-1 会话 CRUD | 已实现 | 新建已出网 |
| A4-2 分组 CRUD | 已实现 | — |
| A5-2 关于页版本 | 已实现 | — |
| A6 Android 运行时 | 已实现但有缺陷 | CI 仅 assembleDebug，无运行时测试（D13） |

---

## 九、功能清单总表（重构验收表）

> 每一项 **`[状态]`** 是硬判据：`已实现` 必须原样保留；`已实现但有缺陷` 保留并补齐括号内缺口；`文档有·客户端缺` / `core有·客户端缺` 是重构验收时必须新增的项；`占位` 不得伪装成完成。

### A. 外壳与导航

- [ ] SHELL-01 [已实现] 四个 tab 固定 会话/活动/能力/我的，顺序不变、矢量图标 —— `Destinations.kt:26`
- [ ] SHELL-02 [已实现] 点 tab 切页；离开会话页清选中 —— `UiState.kt:474`
- [ ] SHELL-03 [已实现] 双栏重复点会话 tab = no-op —— `UiState.kt:486`
- [ ] SHELL-04 [已实现] 手机抽屉详情态重复点会话 tab = 滑出列表、选中保留 —— `:489`
- [ ] SHELL-05 [已实现] rail 单栏详情态重复点 = 清选中回列表根 —— `:492`
- [ ] SHELL-06 [已实现] 四断点导航/栏数 —— `Breakpoints.kt:47`
- [ ] SHELL-07 [已实现] 双栏 ≥720dp：列表 280/300 + 详情 —— `AppShell.kt:905`
- [ ] SHELL-08 [已实现] ≥1200dp 右面板默认收起、按钮开合 —— `:738,1041`
- [ ] SHELL-09 [占位] 右面板内容（现为「模块页面宿主（U1-h · 等 C-19）」占位） —— `:1041`
- [ ] SHELL-10 [已实现] 底栏三形态都能切 tab —— `BottomBar.kt:97`
- [ ] SHELL-11 [已实现] 浮动栏按压放大/横拖/橡皮筋/吸附 —— `FloatingBottomBar.kt:233`
- [ ] SHELL-12 [已实现] 拖动≠点击（位移 < slop） —— `:145`
- [ ] SHELL-13 [已实现] 重复点当前 tab 三形态都上报 —— `:306`
- [ ] SHELL-14 [已实现] rail 选中块/实心图标/文字变色 —— `NavSelection.kt:120`
- [ ] SHELL-15 [已实现] rail 底部「U1-a」脚手架字样 —— `NavRail.kt:92`
- [ ] SHELL-16 [已实现] 顶栏玻璃胶囊 + 顶栏带 —— `TopBar.kt:130`
- [ ] SHELL-17 [已实现] 标题列表/详情淡换 —— `:190`
- [ ] SHELL-18 [已实现] 副标题断点+会话数/用量 —— `AppShell.kt:670`
- [ ] SHELL-19 [已实现] 用量副标题失败可点重试 —— `TopBarUsage.kt`
- [ ] SHELL-20 [已实现] 详情态返回按钮 —— `AppShell.kt:680`
- [ ] SHELL-21 [已实现] 非列表根「主页」按钮 —— `:715`
- [ ] SHELL-22 [已实现] 列表根「搜索」「新建」按钮 —— `:730`
- [ ] SHELL-23 [已实现] 连接徽标四相位 + 窄胶囊只圆点 —— `ConnectionStatus.kt:166`
- [ ] SHELL-24 [已实现] 断线/重连顶栏 + 中段横幅同步 —— `:207`
- [ ] SHELL-25 [已实现] 页面进场淡入+8dp ≤220ms；reduced-motion —— `PageTransition.kt`
- [ ] SHELL-26 [已实现] 详情换会话只动详情 pane —— `AppShell.kt:930`
- [ ] SHELL-27 [已实现] 手机抽屉左滑 + 45% 遮罩 + 点遮罩收起 —— `RouteTransition.kt:177`
- [ ] SHELL-28 [已实现] 抽屉开合不重建详情 —— `RouteTransition.kt:1-90`
- [ ] SHELL-29 [已实现] 手机详情底栏常驻 —— `AppShell.kt:377`
- [ ] SHELL-30 [已实现] 返回栈：层先关、栈空交还系统 —— `BackDispatch.kt:109`
- [ ] SHELL-31 [已实现] TLS 警告 ALERT 优先级 —— `:128`
- [ ] SHELL-32 [已实现] ⌘K/Ctrl+K 开关搜索 —— `AppShell.kt:1190`
- [ ] SHELL-33 [已实现] 搜索 ↑↓ Enter Esc —— `:1218`
- [ ] SHELL-34 [已实现] 状态栏/IME/导航条安全区 —— `MainActivity.kt`
- [ ] SHELL-35 [已实现] 内容留白而非容器留白 —— `AppShell.kt:390`
- [ ] SHELL-36 [文档有·客户端缺] `miuix + floating` 在 600–839 保持底栏（FR-8.20） —— `Breakpoints.kt:47`
- [ ] SHELL-37 [文档有·客户端缺] 桌面六快捷键 ⌘N/⌘1–4/⌘B/⌘,/⌘\（FR-8.74） —— `AppShell.kt:1180`
- [ ] SHELL-38 [文档有·客户端缺] 桌面最小窗口 960×640（FR-8.74） —— `Main.kt`
- [ ] SHELL-39 [文档有·客户端缺] 顶栏技能提案徽标接线 —— `TopBar.kt:205`
- [ ] SHELL-40 [core有·客户端缺] 活动 tab 任务完成 badge（`task.finished`） —— `UiState.kt:148`

### B. 会话列表

- [ ] SESS-01 [已实现] 首次运行配对卡显示/隐藏 —— `SessionsScreen.kt:192`
- [ ] SESS-02 [已实现] 配对卡标题 + 码来源说明 —— `PairingCard.kt:106`
- [ ] SESS-03 [已实现] 凭据被拒红字 —— `:148`
- [ ] SESS-04 [已实现] 已保存配对重连按钮 + 在途态 —— `:157`
- [ ] SESS-05 [已实现] 地址/端口输入 + 端口本地校验 —— `:394,409,1187`
- [ ] SESS-06 [已实现] HTTPS 开关 —— `:451`
- [ ] SESS-07 [已实现] 配对码输入 + 非空可提交 —— `:475,488`
- [ ] SESS-08 [已实现] 「正在配对…」 —— `:1187`
- [ ] SESS-09 [已实现] 失败三行 + 指向已提交目标 —— `:521`
- [ ] SESS-10 [已实现] 自签证书警告/确认/取消 —— `:597`
- [ ] SESS-11 [已实现] 假数据横幅 —— `ListStatusBanner.kt:74`
- [ ] SESS-12 [已实现] 正在连接 endpoint —— `:167`
- [ ] SESS-13 [已实现] 无数据源横幅 —— `:157`
- [ ] SESS-14 [已实现] 失败横幅 + 自救命令 —— `:177`
- [ ] SESS-15 [已实现] 列表读失败卡 + 重试 —— `LoadErrorBanner.kt:186`
- [ ] SESS-16 [已实现] 新建失败卡 + 独立重试 —— `:199`
- [ ] SESS-17 [已实现] 空态卡 + 新建主行动 —— `SessionsScreen.kt:224`
- [ ] SESS-18 [已实现] 分组头桶名+数量 —— `:238`
- [ ] SESS-19 [已实现] 组色点（无组不占位） —— `:346`
- [ ] SESS-20 [已实现] 置顶图标 + 语义 —— `:355`
- [ ] SESS-21 [已实现] 已归档图标 + 语义 —— `:364`
- [ ] SESS-22 [已实现] 未读点 + 语义 —— `:371`
- [ ] SESS-23 [已实现] 标题省略 + 时间右对齐 —— `:380,398`
- [ ] SESS-24 [已实现] 行点击打开 —— `:327`
- [ ] SESS-25 [已实现] 行长按菜单（锚在行下） —— `:327`
- [ ] SESS-26 [已实现] 选中块几何/淡染 —— `:314`
- [ ] SESS-27 [已实现] 抽屉重开焦点回选中行 —— `:263`
- [ ] SESS-28 [已实现] 草稿/占位会话可见 —— `UiState.kt:355`
- [ ] SESS-29 [文档有·客户端缺] 会话**导出**（Markdown/JSON，FR-8.33） —— 无
- [ ] SESS-30 [文档有·客户端缺] **标记未读**动词（FR-8.26） —— 无

### C. 会话详情

- [ ] DET-01 [已实现] 双栏空态 —— `SessionDetailScreen.kt:396`
- [ ] DET-02 [已实现] 单栏空态 + 说明 —— `:404`
- [ ] DET-03 [已实现] 单栏「打开会话列表」（有动作才画） —— `:420`
- [ ] DET-04 [已实现] 表头头像/标题/流式/排队 —— `:449`
- [ ] DET-05 [已实现] pushed detail 隐藏表头 —— `:430`
- [ ] DET-06 [已实现] 连接中段横幅 —— `:332`
- [ ] DET-07 [已实现] 模型浮层开关 —— `:420`
- [ ] DET-08 [已实现] 第二行默认收起、点输入展开 —— `:225`
- [ ] DET-09 [已实现] 点外部收起+flush —— `:270`
- [ ] DET-10 [已实现] 浮层打开上报宿主 —— `:250`
- [ ] DET-11 [已实现] 详情是返回栈一层 —— `AppShell.kt:880`
- [ ] DET-12 [文档有·客户端缺] 会话内「子代理」入口（FR-8.56） —— 无

### D. 聊天

- [ ] CHAT-01 [已实现] 加载中阶段行 —— `ChatThread.kt:556`
- [ ] CHAT-02 [已实现] 失败阶段行 + 重试 —— `:562`
- [ ] CHAT-03 [已实现] 空会话阶段行 —— `:569`
- [ ] CHAT-04 [已实现] 用户气泡 —— `:636`
- [ ] CHAT-05 [已实现但有缺陷] 助手 Markdown 正文（缺 GFM 表格/代码复制/链接二次确认） —— `:700`
- [ ] CHAT-06 [已实现] 失败红字 —— `:706`
- [ ] CHAT-07 [已实现] 旧版本降透明 + 角标 —— `Models.kt:340`
- [ ] CHAT-08 [已实现] 「已编辑」角标 —— `:341`
- [ ] CHAT-09 [已实现] 中断「已停止 · 已生成 N 字」 —— `:151`
- [ ] CHAT-10 [已实现] 排队徽标 + 取消 —— `ChatThread.kt:646`
- [ ] CHAT-11 [已实现] 消息附件可预览 —— `:670`
- [ ] CHAT-12 [已实现] 编辑入口 hover/常显 —— `:712`
- [ ] CHAT-13 [已实现] 长按编辑 —— `:680`
- [ ] CHAT-14 [已实现] 内联编辑卡 —— `:749`
- [ ] CHAT-15 [已实现] 确认/取消 + 空内容禁用 —— `:800`
- [ ] CHAT-16 [已实现] 编辑键盘 ⌘Enter/Esc —— `:823`
- [ ] CHAT-17 [已实现] 重新生成/失败重试 —— `:735`
- [ ] CHAT-18 [已实现] 流式「正在生成 · 已 N 字」 —— `:742`
- [ ] CHAT-19 [已实现] 16ms 合帧 —— `:1577`
- [ ] CHAT-20 [已实现] 工具卡名称/状态词 —— `MaterialParts.kt:459`
- [ ] CHAT-21 [已实现] 工具卡折叠规则 —— `ChatThread.kt:870`
- [ ] CHAT-22 [已实现] 工具卡参数预览 —— `Models.kt:316`
- [ ] CHAT-23 [已实现] 工具卡耗时/批次/错误码/结果 ref/发起于 —— `:322`
- [ ] CHAT-24 [已实现] high risk 永远展开 —— `ChatThread.kt:895`
- [ ] CHAT-25 [已实现] 审批卡头/risk/工具名 —— `:985`
- [ ] CHAT-26 [已实现] 审批 args 预览 —— `:1010`
- [ ] CHAT-27 [已实现] 审批 ✓/✕/⏷ —— `:1020`
- [ ] CHAT-28 [已实现] 审批结果就地演进 + T+Ns —— `:1005`
- [ ] CHAT-29 [已实现] 审批超时读时判 —— `ChatState.kt:1578`
- [ ] CHAT-30 [已实现] 审批失败文案 —— `:1654`
- [ ] CHAT-31 [已实现] 状态行「已停止…」 —— `ChatThread.kt:466`
- [ ] CHAT-32 [已实现] 队列条 + 取消全部 —— `:1240`
- [ ] CHAT-33 [已实现但有缺陷] 附件按钮（只塞内置样例文件，无真实 picker） —— `:1275`
- [ ] CHAT-34 [已实现] 输入占位/多行 —— `MaterialParts.kt:708`
- [ ] CHAT-35 [已实现] 聚焦描边 —— `:667`
- [ ] CHAT-36 [已实现] 发送球三态 —— `ChatThread.kt:1360`
- [ ] CHAT-37 [已实现] ⌘/Ctrl+Enter 发送 —— `:1537`
- [ ] CHAT-38 [已实现] 暂存附件 2 个 + 还有 N 个 —— `:1463`
- [ ] CHAT-39 [已实现] 上传进度/重试/移除/取消 —— `:1470`
- [ ] CHAT-40 [已实现] 模型第二行 —— `:1375`
- [ ] CHAT-41 [已实现] 无障碍「显示模型选项」 —— `:1200`
- [ ] CHAT-42 [已实现] 新内容胶囊 —— `:1707`
- [ ] CHAT-43 [已实现] 跟随滚动 —— `:250`
- [ ] CHAT-44 [已实现但有缺陷] 图片预览（图片是 `MockImage` 占位，无真实解码） —— `:1805`
- [ ] CHAT-45 [已实现] 预览返回层 —— `:450`
- [ ] CHAT-46 [已实现] 问答卡头/倒计时 —— `ChatInputDialog.kt:307`
- [ ] CHAT-47 [已实现] 自由文本 —— `:340`
- [ ] CHAT-48 [已实现] 单选/多选 —— `:375`
- [ ] CHAT-49 [已实现] confirm 是/否 —— `:270`
- [ ] CHAT-50 [已实现] 取消/提交 + 禁用 —— `:258`
- [ ] CHAT-51 [已实现] 超时摘卡 + 提示 —— `:160`
- [ ] CHAT-52 [已实现] 问答键盘 + 触屏文案 —— `:118,431`
- [ ] CHAT-53 [已实现] 问答返回层 —— `ChatThread.kt:484`
- [ ] CHAT-54 [已实现] 问答不挡顶栏/底栏 —— `SessionDetailScreen.kt:246`
- [ ] CHAT-55 [文档有·客户端缺] 引用回复（FR-8.30） —— 无
- [ ] CHAT-56 [文档有·客户端缺] 多工具聚合（FR-8.52） —— 无
- [ ] CHAT-57 [文档有·客户端缺] 长消息折叠 + 32k 超长限制（FR-8.45） —— 无
- [ ] CHAT-58 [文档有·客户端缺] 代码块复制 + 链接二次确认 + GFM 表格（FR-8.29） —— `MarkdownView.kt`
- [ ] CHAT-59 [文档有·客户端缺] 审批 60s 倒计时 + 跨 tab 全局浮层（FR-8.53） —— 无
- [ ] CHAT-60 [文档有·客户端缺] 桌面 Enter 发送策略 + 10 行输入 + 上传 `2/3` 计数（FR-8.36） —— `ChatThread.kt:1345`
- [ ] CHAT-61 [文档有·客户端缺] 真实附件采集（picker/拖拽/粘贴，FR-8.37） —— `:1275`
- [ ] CHAT-62 [文档有·客户端缺] 附件校验/MIME/大小/数量（FR-8.38） —— 无
- [ ] CHAT-63 [文档有·客户端缺] 附件拖拽排序 + 分端上限（FR-8.41） —— `:1463`
- [ ] CHAT-64 [文档有·客户端缺] 离线 outbox + 10s 网络超时标记（FR-8.34） —— `ChatState.kt`
- [ ] CHAT-65 [文档有·客户端缺] 视觉不支持的「切换模型/仍然发送」提示（FR-8.50） —— 无
- [ ] CHAT-66 [文档有·客户端缺] 语音输入（FR-8.43） —— 无

### E. 活动 / 任务

- [ ] ACT-01 [core有·客户端缺] 「运行中」任务列表/进度/取消（FR-8.59） —— `ActivityScreen.kt:152`
- [ ] ACT-02 [已实现但有缺陷] 「待审批」汇总（现为占位；审批只在会话内） —— `:162`
- [ ] ACT-03 [core有·客户端缺] 「最近失败」汇总 —— `:171`
- [ ] ACT-04 [已实现] 查看范围选择器 —— `:244`
- [ ] ACT-05 [已实现] 用量全局说明卡 —— `:340`
- [ ] ACT-06 [已实现] 用量加载中 —— `UsageCard.kt:220`
- [ ] ACT-07 [已实现] 用量失败+重试 —— `:239`
- [ ] ACT-08 [已实现] 用量方法不存在第三态 —— `ActivityScreen.kt:352`
- [ ] ACT-09 [已实现] 用量未选会话空态 —— `:330`
- [ ] ACT-10 [已实现] 本轮 9 项 —— `UsageCard.kt:100`
- [ ] ACT-11 [已实现] 会话累计 + 按模型 + 总不一致警告 —— `:120`
- [ ] ACT-12 [已实现] 预算条 + 说明 —— `:140`
- [ ] ACT-13 [已实现] 缺字段「暂无数据」不补 0 —— `:80`
- [ ] ACT-14 [已实现但有缺陷] 子代理加载/失败/方法不存在（拉取式、无实时事件、无会话内入口） —— `SubagentCard.kt:433`
- [ ] ACT-15 [已实现] 子代理空态范围文案 —— `:75`
- [ ] ACT-16 [已实现] 子代理卡片徽标/耗时/预览/脱敏 —— `:101`
- [ ] ACT-17 [已实现] 子代理指纹/长度/错误码/父/子/runId —— `:160`
- [ ] ACT-18 [已实现但有缺陷] 分页提示（无「加载更多」） —— `:451`
- [ ] ACT-19 [core有·客户端缺] 任务日志尾部 200 行 + 跟随（FR-8.60） —— `task/log_tail` 未用
- [ ] ACT-20 [core有·客户端缺] 任务历史 50 条 + 失败原因 + 重试（FR-8.62） —— 无
- [ ] ACT-21 [core有·客户端缺] 任务完成通知/badge（FR-8.61） —— 无
- [ ] ACT-22 [文档有·客户端缺] 子代理父子树/并发计数（FR-8.57） —— 无
- [ ] ACT-23 [文档有·客户端缺] 子代理详情跳转（FR-8.58） —— 无

### F. 能力与模块页

- [ ] CAP-01 [已实现] 适配器降级说明 —— `CapabilitiesScreen.kt:207`
- [ ] CAP-02 [已实现] 模块未接线占位 —— `:214`
- [ ] CAP-03 [已实现] 模块加载中 —— `:260`
- [ ] CAP-04 [已实现] 模块失败+重试 —— `:283`
- [ ] CAP-05 [已实现] 模块方法不存在第三态 —— `:348`
- [ ] CAP-06 [已实现] 空清单 + revision —— `:330`
- [ ] CAP-07 [已实现] 模块行信息 —— `:390`
- [ ] CAP-08 [占位] 技能占位卡 —— `:237`
- [ ] CAP-09 [占位] 记忆占位卡 —— `:243`
- [ ] CAP-10 [已实现] 模块页面入口列表 —— `ModulePageRenderer.kt:95`
- [ ] CAP-11 [已实现] 高版本页提示 —— `:150`
- [ ] CAP-12 [已实现] 模块页顶栏/面包屑 —— `:467`
- [ ] CAP-13 [已实现] 面包屑 ≤3 层 —— `:430`
- [ ] CAP-14 [已实现] 返回层=深度 —— `:250`
- [ ] CAP-15 [已实现] 离线横幅/动作禁用 —— `:400`
- [ ] CAP-16 [已实现] 状态加载/失败/过期横幅 —— `:385`
- [ ] CAP-17 [已实现] 需要会话横幅 —— `:412`
- [ ] CAP-18 [已实现] 页面体三态 —— `:493-530`
- [ ] CAP-19 [已实现] 布局/文本/组件渲染 —— `:649-800`
- [ ] CAP-20 [已实现] 输入只存内存 —— `:283`
- [ ] CAP-21 [已实现] 三种动作分派 —— `:420`
- [ ] CAP-22 [已实现] 仅状态引用才发 `ui/state.get` —— `:330`
- [ ] CAP-23 [已实现但有缺陷] 模块页工具动作实际可执行（`onToolCall` 未接线） —— `:420`

### G. 我的 / 关于 / 换 Core

- [ ] PRO-01 [已实现但有缺陷] 皮肤 chips（glass 不可选） —— `ProfileScreen.kt:286`
- [ ] PRO-02 [已实现] 主题 chips + 记忆 —— `:315`
- [ ] PRO-03 [已实现] 底栏 chips + 记忆 —— `:326`
- [ ] PRO-04 [已实现] 三项记忆说明 —— `:336`
- [ ] PRO-05 [已实现] 默认模型卡 —— `:345`
- [ ] PRO-06 [已实现] 刷新上游行 —— `:365`
- [ ] PRO-07 [已实现] 写入确认行 —— `:397`
- [ ] PRO-08 [已实现] 加载失败重试行 —— `:410`
- [ ] PRO-09 [文档有·客户端缺] 「设备与通知」设备列表/吊销（FR-8.68） —— `:448`
- [ ] PRO-10 [已实现] 技能入口 —— `:455`
- [ ] PRO-11 [已实现] 记忆入口 —— `:466`
- [ ] PRO-12 [已实现] 绑定管理面三态副标题 —— `:481`
- [ ] PRO-13 [已实现] 连接/更换 Core 入口 —— `:507`
- [ ] PRO-14 [已实现] 关于入口 —— `:516`
- [ ] PRO-15 [已实现] 换 core 回执行 —— `:524`
- [ ] PRO-16 [已实现] 子页互斥 + invisibleToUser —— `:250`
- [ ] PRO-17 [已实现] 关于页版本/构建/许可证 —— `:742`
- [ ] PRO-18 [已实现] 关于页返回 —— `:760`
- [ ] PRO-19 [已实现] 换 core 当前连接 + 顺序说明 —— `PairingCard.kt:780`
- [ ] PRO-20 [已实现] 断开两步确认 —— `:806`
- [ ] PRO-21 [已实现] 换 core 回执 —— `:860`
- [ ] PRO-22 [已实现] 与首配共用表单 —— `:880`
- [ ] PRO-23 [已实现] 在途拦截返回 —— `:760,745`
- [ ] PRO-24 [已实现] 进程级提交 scope —— `:905`
- [ ] PRO-25 [文档有·客户端缺] E2E 标识（FR-8.69） —— 无
- [ ] PRO-26 [文档有·客户端缺] 通知四开关（FR-8.70） —— 无
- [ ] PRO-27 [文档有·客户端缺] 诊断导出（FR-8.71） —— 无

### H. 技能 / 记忆

- [ ] SKL-01 [已实现] 返回/标题/只读药丸 —— `SkillsScreen.kt:360`
- [ ] SKL-02 [已实现] 只读说明 —— `:390`
- [ ] SKL-03 [已实现] 加载/空 —— `:405`
- [ ] SKL-04 [已实现] 401/403/501/传输四分支 —— `:420`
- [ ] SKL-05 [已实现] 待审核 + 全部技能 —— `:455`
- [ ] SKL-06 [已实现] 启用/停用 —— `:500`
- [ ] SKL-07 [已实现] 批准/拒绝 —— `:515`
- [ ] SKL-08 [已实现] 回滚 + 无历史失败 —— `:530`
- [ ] SKL-09 [已实现] 处理中/操作错误 —— `:545`
- [ ] SKL-10 [文档有·客户端缺] 技能详情四段/diff/历史（FR-8.64） —— 无
- [ ] SKL-11 [文档有·客户端缺] 技能安装 preview→pending→approve（FR-8.63） —— `AdminApi.kt:12`
- [ ] SKL-12 [已实现但有缺陷] 提案 badge/通知接线（FR-8.66） —— `TopBar.kt:205`
- [ ] MEM-01 [已实现] 返回/标题/只读 —— `MemoryScreen.kt:410`
- [ ] MEM-02 [已实现] 层级/状态筛选 —— `:450,462`
- [ ] MEM-03 [已实现] 加载/空/四类失败 —— `:480`
- [ ] MEM-04 [已实现] 记忆卡正文/副标题/tags —— `:573`
- [ ] MEM-05 [已实现] 晋升/归档/恢复矩阵 —— `:610-628`
- [ ] MEM-06 [已实现] 归档理由输入/确认/取消 —— `:640`
- [ ] MEM-07 [已实现] 空白理由不发请求 —— `:200`
- [ ] MEM-08 [已实现] 处理中/错误 —— `:660`
- [ ] MEM-09 [已实现但有缺陷] evidence/kind/confidence 展示（FR-8.65） —— 无
- [ ] MEM-10 [core有·客户端缺] `MEMORY_FULL` 可读解释 + 去整理（FR-8.65） —— 无

### I. 绑定管理面

- [ ] AB-01 [已实现] 返回（在途不可点） —— `AdminBindPage.kt:330`
- [ ] AB-02 [已实现] 码来源说明 —— `:350`
- [ ] AB-03 [已实现] 邀请/码输入 —— `:365`
- [ ] AB-04 [已实现] 管理面地址 —— `:378`
- [ ] AB-05 [已实现] 密码框圆点/密码键盘/关自动纠正 —— `:390,571`
- [ ] AB-06 [已实现] scheme 说明 —— `:402`
- [ ] AB-07 [已实现] 开始绑定 + 明显未填完置灰 —— `:410`
- [ ] AB-08 [已实现] 提交中提示 —— `:418`
- [ ] AB-09 [已实现] 本地校验失败零请求 —— `:430`
- [ ] AB-10 [已实现] 设置/验证密码两种成功标题 —— `:455`
- [ ] AB-11 [已实现] 设备 id + 有效期 —— `AdminBindForm.kt:631`
- [ ] AB-12 [已实现] 已保存说明 + 完成 —— `AdminBindPage.kt:462`
- [ ] AB-13 [已实现但有缺陷] 已绑未保存卡（无 deviceId，D12） —— `:470`
- [ ] AB-14 [已实现] 14 个 BindError 文案分支 —— `AdminBindForm.kt:186-300`
- [ ] AB-15 [已实现] 结果未知跨组合回执 + 清除 —— `:580`
- [ ] AB-16 [已实现] 未加密存储说明 —— `:645`
- [ ] AB-17 [已实现] 成功通知宿主 —— `:455`
- [ ] AB-18 [core有·客户端缺] 设备列表/吊销（FR-8.68；`/admin/api/devices`） —— 无

### J. 搜索

- [ ] SRCH-01 [已实现] 手机玻璃覆盖卡 —— `SearchOverlay.kt:141`
- [ ] SRCH-02 [已实现] 桌面命令面板 —— `:201`
- [ ] SRCH-03 [已实现] 打开即聚焦 —— `:288`
- [ ] SRCH-04 [已实现] 占位/计数/超长 —— `:322`
- [ ] SRCH-05 [已实现] 清空输入 —— `:182`
- [ ] SRCH-06 [已实现] 范围药丸（remoteAvailable 才可点） —— `:348`
- [ ] SRCH-07 [已实现] 范围说明随来源变化 —— `:378`
- [ ] SRCH-08 [已实现] 空/太短/太长提示 —— `:417`
- [ ] SRCH-09 [已实现] 无结果（区分范围） —— `:445`
- [ ] SRCH-10 [已实现] 远端失败+重试（不折叠成空） —— `:438,522`
- [ ] SRCH-11 [已实现] 结果行高亮/时间/选中条 —— `:577`
- [ ] SRCH-12 [已实现] 键盘导航 + 结果数 —— `:255`
- [ ] SRCH-13 [已实现] 遮罩/关闭 —— `:160`
- [ ] SRCH-14 [已实现] 关闭后保留查询/结果/滚动 —— `SearchState.kt:50`
- [ ] SRCH-15 [core有·客户端缺] 远端 `session/search` 接线（`SearchState()` 无 remote） —— `UiState.kt:223`
- [ ] SRCH-16 [文档有·客户端缺] 当前会话内全文查找（FR-8.27） —— 无

### K. 元数据 / 分组

- [ ] META-01 [已实现] 菜单头部会话标题 —— `SessionContextMenu.kt:128`
- [ ] META-02 [已实现] 六项菜单 —— `SessionMetaState.kt:18`
- [ ] META-03 [已实现] 置顶/归档文案与图标翻转 —— `SessionContextMenu.kt:170`
- [ ] META-04 [已实现] 删除 error 色 + 必经确认 —— `:180`
- [ ] META-05 [已实现] 菜单键盘可达 —— `:100,200`
- [ ] META-06 [已实现] 重命名弹层 —— `MetaSheets.kt:193`
- [ ] META-07 [已实现] 删除确认 + 失败不关 —— `:217`
- [ ] META-08 [已实现] 移动到分组（含未分组） —— `:255`
- [ ] META-09 [已实现] 编辑分组/新建分组入口 —— `:270,290`
- [ ] META-10 [已实现] 分组编辑器 39 图标 + 10 色 —— `:364`，`MetaPickers.kt:41,122`
- [ ] META-11 [已实现] 清除图标/颜色（仅编辑态） —— `:400`
- [ ] META-12 [已实现] 删除分组危险区（不删会话） —— `:430`
- [ ] META-13 [已实现] 失败横条 —— `SessionMetaHost.kt:330`
- [ ] META-14 [已实现] 乐观更新 + 失败回滚 —— `SessionMetaState.kt:70`

### L. 模型

- [ ] MOD-01 [已实现] composer chip —— `ModelComposerChip.kt:52`
- [ ] MOD-02 [已实现] 浮层标题/刷新/关闭 —— `ModelPickerSheet.kt:200`
- [ ] MOD-03 [已实现] 五种状态行 —— `:240`
- [ ] MOD-04 [已实现] 跟随默认行 —— `ModelPickerCard.kt:261`
- [ ] MOD-05 [已实现] 模型行能力/上限/离线/只读 —— `:304`
- [ ] MOD-06 [已实现] 点选模型 —— `:314`
- [ ] MOD-07 [已实现] 五态内容 —— `ModelPickerSheet.kt:258`
- [ ] MOD-08 [已实现] 页脚说明 —— `SessionDetailScreen.kt:435`
- [ ] MOD-09 [已实现] Esc/遮罩/返回只关浮层 —— `:123,150`
- [ ] MOD-10 [已实现] 设置页刷新/重试 —— `ProfileScreen.kt:365,410`
- [ ] MOD-11 [文档有·客户端缺] 高级参数 temperature/max tokens/system prompt（FR-8.48） —— 无

### M. 皮肤 / 偏好

- [ ] SKIN-01 [已实现] 12 组件三套实现 —— `skin/Skin.kt:82-275`
- [ ] SKIN-02 [已实现] 五组 token + orb —— `:285-580`
- [ ] SKIN-03 [已实现] material 默认可选 —— `Skins.kt:31`
- [ ] SKIN-04 [已实现] miuix 可选 —— `Skins.kt:38`
- [ ] SKIN-05 [文档有·客户端缺] glass 注册可选（FR-8.14） —— `GlassSkin.kt:600`
- [ ] SKIN-06 [已实现] 切皮肤只换 LocalSkin —— `App.kt:150`
- [ ] SKIN-07 [已实现] 主题三态 + 重启恢复 —— `ThemeMode.kt:46`
- [ ] SKIN-08 [已实现] 暗色 token 全覆盖 —— `SessionsScreen.kt:70`
- [ ] SKIN-09 [已实现] 偏好三键读写/坏值收敛 —— `Preferences.kt:69`
- [ ] SKIN-10 [已实现] reduced-motion ≤100ms/0 位移 —— `Skin.kt:518`
- [ ] SKIN-11 [已实现] 玻璃层数 ≤3/能力降级 —— `GlassCapability.kt:126`
- [ ] SKIN-12 [已实现] 全矢量图标、39 元数据白名单 —— `VadeIcons.kt`

### N. 平台

- [ ] PLAT-01 [已实现] Android 系统返回 —— `BackDispatch.android.kt:19`
- [ ] PLAT-02 [已实现] Desktop Esc 返回 —— `BackDispatch.desktop.kt`
- [ ] PLAT-03 [已实现] Web 浏览器后退镜像 —— `BackDispatch.wasmJs.kt`
- [ ] PLAT-04 [已实现] Android edge-to-edge/IME/导航条 —— `MainActivity.kt`
- [ ] PLAT-05 [已实现] 系统栏图标跟随主题 —— `:160`
- [ ] PLAT-06 [已实现] 触屏/鼠标判定 —— `TouchPlatform.kt`
- [ ] PLAT-07 [已实现] Android 31 以下 TintStroke —— `GlassCapability.android.kt`
- [ ] PLAT-08 [已实现] Desktop 真模糊 / Web 尽力 —— `GlassCapability.*`
- [ ] PLAT-09 [已实现] 启动配置错误屏 —— `ConfigErrorScreen.kt:44`
- [ ] PLAT-10 [已实现] Web 字体子集/晚到重建 —— `VadeFontWasm.kt`
- [ ] PLAT-11 [已实现] 桌面启动旗标 —— `Main.kt:30-80`
- [ ] PLAT-12 [已实现] Web query 旗标 —— `main.kt:25-60`
- [ ] PLAT-13 [文档有·客户端缺] 分屏/200% 字号验收（FR-8.72） —— 未验
- [ ] PLAT-14 [文档有·客户端缺] Web 只读常驻横幅/控件禁用（FR-8.75） —— 无
- [ ] PLAT-15 [文档有·客户端缺] 流式状态读屏每 3s 播报（FR-8.73） —— 无

### O. 已确认的占位 / 死代码（重构时可裁决，不得谎报）

- [ ] GAP-01 [文档有·客户端缺] 消息复制/文本选择 —— 全仓无
- [ ] GAP-02 [文档有·客户端缺] 顶栏提案徽标接线 —— `TopBar.kt:205`
- [ ] GAP-03 [core有·客户端缺] 活动 tab badge —— `UiState.kt:148`
- [ ] GAP-04 [文档有·客户端缺] 语音输入 —— `ChatThread.kt:1350`
- [ ] GAP-05 [已实现] `sendHint` 无 UI 消费（无用代码，可删） —— `ChatState.kt:364`
- [ ] GAP-06 [占位] `GlassNavBar` 仅测试引用 —— `GlassNavBar.kt:49`
- [ ] GAP-07 [占位] `SessionMetaHost` 整页宿主未调用（生产用 Overlay） —— `SessionMetaHost.kt:53`
- [ ] GAP-08 [占位] 活动页三个状态区是静态占位 —— `ActivityScreen.kt:148`
- [ ] GAP-09 [占位] 能力页技能/记忆占位 —— `CapabilitiesScreen.kt:237`
- [ ] GAP-10 [已实现但有缺陷] 子代理无「加载更多」 —— `SubagentCard.kt:451`
- [ ] GAP-11 [已实现但有缺陷] 技能拒绝无理由输入 —— `SkillsScreen.kt:515`

---

## 附：统计与结论

- 文件数：**169** 个 `.kt`（`vade/ui/`；全仓 `composeApp/src` 449 个）
- 行数：**58,883**；`@Composable`：**406**
- 契约：C-05 **1.9.0 / 51 方法**，其中 `ui_to_core` **37 个**（客户端协议层 37/37 有类型封装）；C-06 **20 类事件**；HTTP blob **6 端点**
- 功能点：**340** 条验收项 —— 现有可保留 **287** 条（`已实现` 274 + `已实现但有缺陷` 13）；待补 **53** 条（`文档有·客户端缺` 36 + `core有·客户端缺` 10 + `占位` 7）。分布见第九节状态标签
- 最大文件：`ChatState.kt 2299` / `ChatThread.kt 1946` / `PairingCard.kt 1260` / `AppShell.kt 1239` / `AdminBindFlow.kt 1134` / `ProfileScreen.kt 828` / `AdminBindPage.kt 689` / `MemoryScreen.kt 684` / `SessionDetailScreen.kt 556` / `SessionsScreen.kt 544` / `SkillsScreen.kt 542`

**最复杂的 3 个页面**

1. **聊天页**（`ChatThread` + `ChatState` + `ChatInputDialog`）：11 种行形态、就地状态最多（编辑/排队/审批/上传/流式/预览/问答），每一种都有错误/空/超时分支
2. **绑定管理面**（`AdminBindPage` + `AdminBindFlow` + `AdminBindForm`）：两跳握手、14 个错误分支、3 种「结果未知」回执、跨组合回执与在途返回拦截
3. **应用外壳**（`AppShell` + `RouteTransition` + `ModulePageHost`）：4 断点 × 3 导航形态 × 抽屉/双栏/右面板 × 返回栈 × 玻璃层结构；任何一处遗漏都表现为「某个尺寸下功能消失」

**重构时最容易丢的功能（按风险排序）**

1. **「失败 ≠ 空 ≠ 不支持」第三态**：搜索远端失败不折叠成空、`-32601` 不画重试、`Unpaired` 不说成 0 个会话、用量缺字段不补 0
2. **长按菜单 → 分组管理整链**：6 项菜单、改名、删除二次确认、移动分组、39 图标/10 色/清除/删除组（删组不删会话）、菜单锚在行下
3. **绑定/换 core 回执体系**：`AfterBindSent` 结果未知、`BoundButUnreadable` 已绑缺凭据（且缺 deviceId）、中断回执跨组合、「我已确认」、吊销失败、在途禁返回
4. **聊天就地状态**：编辑重发、排队取消、审批就地演进/超时、上传进度/重试、新内容胶囊与跟随滚动
5. **返回栈层序**：搜索/预览/模型/问答/抽屉/模块页面面包屑/子页/TLS 警告优先级；少一层就「按返回退出 App」
6. **外观真实持久化 + glass 诚实置灰**：切皮肤不重建树、主题跟随、底栏三形态；「玻璃（待安装）」不得被当成可用

**三路对照的净结论**

- 客户端**已实现**的主体（会话列表/详情、聊天流式与就地状态、审批、ask-user、模块页、分组管理、绑定/换 core、model、usage、skill/memory 管理、外观、三端外壳）是可靠的，重构应以「原样保留」为基线
- **文档有·客户端缺**的最大块：附件真实采集/校验/排序、引用回复、导出、长消息折叠、语音、高级参数、任务中心、子代理树、设备页、通知设置、诊断导出、技能详情、审批全局浮层、桌面快捷键
- **core 有·客户端缺**的最大块：`task/list|log_tail|cancel`（任务中心）、`subagent/message`（子代理详情）、`session/search`（远端搜索）、`/admin/api/devices`（设备吊销）；`ui/tool.call` 有封装但宿主未接线
