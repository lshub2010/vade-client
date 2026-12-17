package vade.ui.pages.chat

import kotlinx.coroutines.flow.emptyFlow
import vade.ui.chat.AttachmentState
import vade.ui.chat.ApprovalReview
import vade.ui.chat.ChatState
import vade.ui.chat.Decision
import vade.ui.chat.ChatTranscriptSource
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
fun ChatState.approveCall(callId: String, review: ApprovalReview? = null): Boolean =
    decideApproval(callId, Decision.Approve, review)

fun ChatState.denyCall(callId: String, review: ApprovalReview? = null): Boolean =
    decideApproval(callId, Decision.Deny, review)

/**
 * 上传中（进度还在走）。
 *
 * 这里**用类型比较而不是 `state.name == "Uploading"`**：字符串比枚举名在枚举改名时
 * 不报编译错，只会静默变成永远 false（进度条消失、发送按钮永远不可用）。适配层本来
 * 就是唯一允许碰这个枚举的地方，import 一行换来编译期检查是划算的。
 */
internal fun StagedAttachment.isUploading(): Boolean =
    attachment.state == AttachmentState.Uploading

/** 上传校验中（尚未开始传字节）。旧代码没区分它，这里单列以免落进「既非上传中也非失败」的裂缝。 */
fun StagedAttachment.isValidating(): Boolean =
    attachment.state == AttachmentState.Validating

/** 上传失败（可原位重试）。 */
fun StagedAttachment.isUploadFailed(): Boolean =
    attachment.state == AttachmentState.Failed

/** 上传完成（已可作为发送内容）。 */
fun StagedAttachment.isUploaded(): Boolean =
    attachment.state == AttachmentState.Uploaded

/**
 * 新建会话的空态（第 4A 棒）。
 *
 * 新会话必须是**真的空**：`ChatState` 的假源构造会灌入一份演示对话（夹具），直接用它，
 * 新会话一打开就有示例消息 —— 那是凭空造内容。这里给它一条**空历史的读通道**：
 *
 *  - `isRealSource` 因此为 true ⇒ 不播种夹具；`phase` 走 Loading → Ready；
 *  - [ChatTranscriptSource.history] 的答案就是空表（合法答案），`ChatPage` 于是画自己的
 *    空态（「还没有消息 / 在下面输入第一条消息」），输入框照常可用；
 *  - `events()` 是空流：没有 core 可订阅，不与假数据混成「一半真一半假」。
 *
 * 发送仍走注入的通道（本棒是内存假网关），等第 5 棒换真源时把这两个通道一起换掉即可。
 */
fun emptyConversation(sessionId: String): ChatState = ChatState(
    sessionId = sessionId,
    transcript = ChatTranscriptSource.of(
        history = { emptyList() },
        events = { emptyFlow() },
    ),
)
