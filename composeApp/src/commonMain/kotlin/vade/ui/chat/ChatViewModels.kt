package vade.ui.chat

import androidx.compose.runtime.Immutable

/*
 * 会话域的**视图模型**：页面（`pages/chat`）与状态机（[ChatState]）之间交换的那几个
 * 语义类型。
 *
 * 它们原先声明在 `vade.ui.skin.Skin.kt` 里 —— 那是「页面只认皮肤契约」年代的遗留：
 * 组件工厂接口和它收到的参数放在同一个文件。皮肤层（material / miuix / glass）已整体
 * 删除，新 UI 只有一套 `vade.ui.ds`，这些类型只剩「页面与状态机之间说什么」这一个职责，
 * 所以搬回会话包：谁的语言，谁持有。
 *
 * 不变量（与搬迁前逐字一致，测试钉住的取值范围不变）：
 *  - 枚举只表达**语义状态**，不含任何颜色 / 圆角 / 时长；
 *  - 解码（协议 → 这里的类型）仍集中在 `chat/Models.kt`，陌生值一律落到显式中性档
 *    （如 [ToolCardState.Collapsed]），不猜一个近似值。
 */

/** 消息气泡的说话人角色。系统提示居中、无气泡。 */
enum class BubbleRole { User, Assistant, System }

/**
 * 输入框的三种形态（RFC-0011）：
 *  - [Idle] 空；[Composing] 有内容待发；[Streaming] 正在流式回复（发送球变停止）。
 *
 * 页面据此决定发送球的语义，状态机（[ChatState.inputMode]）是唯一真源。
 */
enum class InputMode { Idle, Composing, Streaming }

/** 审批结论。页面只发这两个值；scope（once/session）由协议层另管。 */
enum class Decision { Approve, Deny }

/** 工具卡片的展开形态。失败自动展开、审批中保持展开，由页面策略决定（见 `Models.kt`）。 */
enum class ToolCardState { Collapsed, Expanded, PendingApproval }

/** 附件上传的四个状态；[AttachmentView.progress] 只在 [Uploading] 时有意义。 */
enum class AttachmentState { Validating, Uploading, Uploaded, Failed }

/** 一条可渲染的消息。正文之外的角标承载「已压缩」「模型未读取」这类事实（D92/D96）。 */
@Immutable
data class MessageView(
    val id: String,
    val text: String,
    /** Corner badges, e.g. "已压缩" / "模型未读取" (D92/D96). */
    val badges: List<String> = emptyList(),
    val isError: Boolean = false,
)

/** 输入框里的一枚附件芯片：文件标识、mime 与上传进度。 */
@Immutable
data class AttachmentView(
    val fileId: String,
    val fileName: String,
    val mime: String,
    val state: AttachmentState,
    /** 0f..1f, only meaningful while [state] is [AttachmentState.Uploading]. */
    val progress: Float = 0f,
    val detail: String? = null,
)

/** 一张工具调用卡片：脱敏后的参数与结果，外加风险档（FR-8.51）。 */
@Immutable
data class ToolCallView(
    val id: String,
    val name: String,
    /** Redacted argument text. */
    val args: String,
    val result: String? = null,
    /** "low" | "medium" | "high" (FR-8.51). */
    val risk: String = "low",
    val isError: Boolean = false,
)
