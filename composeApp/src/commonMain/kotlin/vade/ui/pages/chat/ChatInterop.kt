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

/**
 * 上传中（进度还在走）。
 *
 * 这里**用类型比较而不是 `state.name == "Uploading"`**：字符串比枚举名在枚举改名时
 * 不报编译错，只会静默变成永远 false（进度条消失、发送按钮永远不可用）。适配层本来
 * 就是唯一允许碰这个枚举的地方，import 一行换来编译期检查是划算的。
 */
internal fun StagedAttachment.isUploading(): Boolean =
    attachment.state == vade.ui.skin.AttachmentState.Uploading

/** 上传校验中（尚未开始传字节）。旧代码没区分它，这里单列以免落进「既非上传中也非失败」的裂缝。 */
internal fun StagedAttachment.isValidating(): Boolean =
    attachment.state == vade.ui.skin.AttachmentState.Validating

/** 上传失败（可原位重试）。 */
internal fun StagedAttachment.isUploadFailed(): Boolean =
    attachment.state == vade.ui.skin.AttachmentState.Failed

/** 上传完成（已可作为发送内容）。 */
internal fun StagedAttachment.isUploaded(): Boolean =
    attachment.state == vade.ui.skin.AttachmentState.Uploaded
