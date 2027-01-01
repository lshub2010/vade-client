package vade.ui.admin

/**
 * B10 · 「未授权」卡的正文与出口标签。
 *
 * 为什么单独成文件（而不是继续留在 `SkillsScreen` / `MemoryScreen` 的 `const val` 里）：
 *  - 这里只有字符串常量与一个纯函数，**不 import 任何 Compose 类型**，所以本机就能用
 *    kotlinc 真跑；Compose 层（按钮画不画）只能靠 CI。
 *  - 技能页与记忆页的未授权卡是同一个问题、同一个答案，各写一份必然漂移。
 *
 * 文案为什么分两版：B9 之后绑定入口已经**在 App 内**（桌面工作台「设置」→「管理面绑定」），旧的
 * 「请在 core 的管理面完成设备绑定」会让用户去开浏览器找管理面 —— 白跑一趟。而卡上有没有
 * 按钮决定这句话是「点下面的按钮」还是「回到『我的』」：说错一句，用户就会去找一个不存在
 * 的按钮（或者说「就在下面」而下面什么都没有）。
 */
const val ADMIN_BIND_ENTRY_LABEL: String = "去绑定管理面"

/** Native Android also displays a 401 without a button when there is no navigation callback. */
const val ANDROID_ADMIN_REAUTH_TEXT: String =
    "请到「我的」→「绑定管理面」。已绑定的设备可用原密钥重新登录。"

private const val ADMIN_REAUTH_HINT: String =
    "已绑定的客户端可用原密钥重新登录。浏览器管理会话只读，不会授权此页。"

/**
 * 这一帧**没有** [ADMIN_BIND_ENTRY_LABEL] 按钮时的正文（子页里列表已渲染的只读行；独立
 * 目的地形态若将来出现也走这一版）：只能把路径说明白。
 */
const val ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY: String =
    "请回到「我的」或工作台「设置」，选择「管理面绑定」。$ADMIN_REAUTH_HINT"

/** 卡里**有** [ADMIN_BIND_ENTRY_LABEL] 按钮：指到那个按钮上，不再让用户自己找路。 */
const val ADMIN_UNAUTHORIZED_TEXT_WITH_ENTRY: String =
    "点下面的「$ADMIN_BIND_ENTRY_LABEL」。若打开了设置页，请选「管理面绑定」。$ADMIN_REAUTH_HINT"

/**
 * 未授权卡正文。
 *
 * [hasBindEntry] 必须与「这一帧是否真的画了按钮」同一个判据（即 `onBindAdmin != null`），
 * 否则文案会指向一个不存在的控件。判断留在渲染层，状态机只给「未授权」这个事实 ——
 * 状态机不知道宿主有没有接线，也不该知道。
 */
fun adminUnauthorizedText(hasBindEntry: Boolean): String =
    if (hasBindEntry) ADMIN_UNAUTHORIZED_TEXT_WITH_ENTRY else ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY
