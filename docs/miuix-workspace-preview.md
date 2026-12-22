# Vade 桌面与 Web 工作区

JVM 桌面端与 Compose Web 默认打开 Miuix 工作区，共用亮色和暗色主题、页面、会话状态和权限检查。Android 和 Rust 入口不变。

## 启动与连接

- 桌面端用 `gradle :composeApp:run --args='--demo'` 试用。真实连接需要按仓库说明准备原生协议库，运行 `gradle :composeApp:run -PrequireDesktopNoise=true`。
- Web 用 `gradle :composeApp:wasmJsBrowserDistribution` 构建。在顶层浏览器标签页访问 Core 的同源 HTTPS 站点并配对。请勿将凭据放入 URL。
- 浏览器可用 `?demo=1` 打开本地样例，也支持在本机回环 HTTP 上演示。演示不能验证真实上传、服务端写入、模型推理和管理权限。
- 旧入口参数 `--miuix-workspace` 与 `?workspace=miuix` 仍能进入新版。需要对照旧界面时使用桌面参数 `--legacy-workspace` 或 Web 参数 `?workspace=legacy`。

## 从会话到工作区

1. 在左侧工作区选择器里创建或切换工作区。列表只展示 Core 确认的成员。读取失败时可以重试。旧版 Core 没有工作区方法时可继续使用共享会话。
2. 在「查看共享会话」中打开或新建会话。进入可写会话后，点「加入工作区」。归集不会改变原有的访问权限。共享列表中的「管理」提供分组和归档操作。工作区内搜索限于已载入的成员，跨会话搜索从共享列表进入。
3. 在输入框附近选择模型和思考强度。可筛选目录并请求上游发现，发现结果取决于 Core 配置。模型与强度按会话保存，强度选项取自当前模型声明，下一轮生效。写入结果不明时先刷新。
4. 在成员会话中可将符合条件的已完成回答保存为产物，文本上限为 16 KiB。从「产物」打开服务端保存的文档。聊天附件、工作区产物和桌面本地文件各自独立。参见[文档渲染与公式范围](miuix-workspace-documents.md)。
5. 右上角「会话工具」可切换详情、任务链、附件和输出。桌面本地终端需显式启动。窄窗下工具面板暂时替代对话，关闭后回到对话。窗口宽度不足 600 dp 时，侧栏和正文分屏切换。

## Core 客户端功能表

以下分组对应配套 Core 的 `schema/rpc.json` 中 `directions.ui_to_core`。有些方法由连接或页面生命周期自动调用。只读连接、服务端开关和模块授权会影响操作可用性。

| 页面或触发点 | 客户端调用 |
| --- | --- |
| 进入、离开会话，上传附件 | `ui/attach`、`ui/detach`、`ui/blob.token` |
| 发送、中断、取消排队、审批 | `ui/submit`、`ui/interrupt`、`ui/queue.cancel`、`approval/decide` |
| 补充输入、取消输入、重新生成、编辑重发 | `turn/input`、`turn/input.cancel`、`turn/regenerate`、`message/edit_resubmit` |
| 模型目录、上游发现与会话覆盖 | `model/list`、`model/discover`、`session/model.get`、`session/model.set` |
| 思考强度与用量 | `session/reasoning.get`、`session/reasoning.set`、`session/usage.get` |
| 工作区选择器、成员和归集 | `workspace/list`、`workspace/create`、`workspace/select`、`workspace/sessions.add`、`workspace/sessions.list` |
| 保存回答、浏览与读取产物 | `workspace/artifacts.save`、`workspace/artifacts.list`、`workspace/artifacts.get` |
| 活动中的任务、增量日志与取消 | `task/list`、`task/log_tail`、`task/cancel` |
| 活动中的子代理运行与任务消息 | `subagent/list`、`subagent/get`、`subagent/message` |
| 能力中的模块目录、页面、状态和工具 | `ui/modules`、`ui/page.get`、`ui/state.get`、`ui/tool.call` |
| 共享会话列表、搜索、改名和置顶 | `session/list`、`session/search`、`session/rename`、`session/pin` |
| 归档、关闭与删除会话 | `session/archive`、`session/close`、`session/delete` |
| 分组管理 | `session/group.list`、`session/group.create`、`session/group.update`、`session/group.delete`、`session/group.assign` |

## 权限与平台差异

- 子代理运行记录和可投递消息的子任务有区别。要允许任务消息，需在 Core 配置的 `[tasks]` 下设置 `subagent_message = true` 并重启。默认关闭。目标须为仍在运行且已绑定开放子会话的子代理任务。结果不明时先查看子会话，避免重复发送。
- 「我的」集中管理外观、连接、通知与管理入口。桌面管理能力需要单独绑定。Web 管理操作跳转到独立 HTTPS 管理站点，浏览器配对不会授予管理员权限。
- `tools/test-web-workspace.py` 验证默认入口、演示导航、窄窗和旧入口的浏览器控件。`tools/test-web-session.py` 加 `--models` 在隔离的 HTTPS Core 上验证新版配对、新建会话、发送和切换模型，随后检查旧版模型操作。
