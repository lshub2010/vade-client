package vade.ui.pages.chat

import vade.ui.chat.ChatState
import vade.ui.chat.StagedAttachment

/**
 * 新聊天页与旧状态机之间的**唯一**窄缝。
 *
 * `ChatState` 是被复用、不重写的（第 3B 棒的硬约束）。它有两个形参类型仍来自旧皮肤包：
 *
 *  - `ChatState.decideApproval(callId, Decision)` —— 审批卡的两个动作绕不开；
 *  - `StagedAttachment.attachment.state` —— 上传芯片的进度状态。
 *
 * 这里把它们收敛到两个文件里的几行适配，**不写 `import vade.ui.skin`**（只以全限定名
 * 引用那个被冻结的枚举）。这样其余所有页面文件对皮肤零引用，`grep "import vade.ui.skin"`
 * 在本目录里必须为空 —— 一个可检查的边界，而不是一句口号。
 */
internal fun ChatState.approveCall(callId: String): Boolean =
    decideApproval(callId, vade.ui.skin.Decision.Approve)

internal fun ChatState.denyCall(callId: String): Boolean =
    decideApproval(callId, vade.ui.skin.Decision.Deny)

/** 上传中（进度还在走）。用枚举名比较，避免把皮肤类型拖进页面。 */
internal fun StagedAttachment.isUploading(): Boolean = attachment.state.name == "Uploading"

/** 上传失败（可原位重试）。 */
internal fun StagedAttachment.isUploadFailed(): Boolean = attachment.state.name == "Failed"

/** 上传完成（已可作为发送内容）。 */
internal fun StagedAttachment.isUploaded(): Boolean = attachment.state.name == "Uploaded"
