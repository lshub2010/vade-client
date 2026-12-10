package vade.ui.pages.profile

import androidx.compose.runtime.Immutable

/**
 * 主题模式（新架构下的「皮肤」位）。
 *
 * 旧的 `destinations/ProfileScreen.kt` 有三件事：皮肤（material / miuix / glass）、
 * 主题（跟随系统 / 亮 / 暗）、底栏（停靠 / 悬浮 / 悬浮 + 模糊）。新架构只剩**一套**
 * 设计系统（`ui/ds`）：皮肤没有可选项了，底栏由壳按断点决定，所以这一页只保留
 * 真正还有意义的一维 —— 主题模式 —— 外加一个动态取色开关。
 *
 * 枚举放在 `pages/profile` 而不是 `vade.ui.skin`：新页面不允许 import 旧皮肤包，
 * 而 `VadeApp` 需要读它来把 [darkTheme] 传给 `VadeTheme`。两个包都能看见它。
 */
enum class VadeThemeMode {

    /** 跟随系统（默认）。 */
    FollowSystem,

    /** 强制亮色。 */
    Light,

    /** 强制暗色。 */
    Dark;

    /** 用户可读名（两字以上，绝不用单字当标签 —— 那会被字符图标守卫拦下）。 */
    fun label(): String = when (this) {
        FollowSystem -> "跟随系统"
        Light -> "亮色"
        Dark -> "暗色"
    }
}

/** 管理面绑定的三种状态。`Unbound` 与 `EndpointOnly` 的区别要能被用户看见。 */
sealed interface AdminBinding {

    /** 什么都没有：技能页 / 记忆页会显示未授权。 */
    data object Unbound : AdminBinding

    /** 地址存了，但没有凭据 —— 还差一次绑定。 */
    data class EndpointOnly(val baseUrl: String) : AdminBinding

    /** 已绑定：地址与凭据对得上。 */
    data class Bound(val baseUrl: String, val deviceId: String? = null) : AdminBinding
}

/**
 * 账户 / 连接信息（本棒全部由组合根注入；默认是「未配对」这一诚实状态）。
 *
 * @param name 账户显示名（本地工作区 / 设备名）。
 * @param subtitle 一句话现状。
 * @param connected 是否已连接 core。
 * @param coreLabel 已连接的 core 地址；`null` = 未连接（不编一个地址）。
 * @param deviceLabel 设备标识；`null` = 真源没给。
 * @param admin 管理面绑定状态。
 */
@Immutable
data class ProfileAccount(
    val name: String = "本地工作区",
    val subtitle: String = "还没有配对 core：会话与活动都还没有真数据源。",
    val connected: Boolean = false,
    val coreLabel: String? = null,
    val deviceLabel: String? = null,
    val admin: AdminBinding = AdminBinding.Unbound,
)

/** 页面上那些开关的稳定 id（文案与默认值见 [ProfileSwitchSpec]）。 */
enum class ProfileSwitchId {
    /** 流式回复时列表自动跟随到底部。 */
    AutoFollowStream,

    /** 长工具输出默认折叠（只显示前几行）。 */
    CollapseToolOutput,

    /** 发送后输入框保留焦点，方便连续输入。 */
    KeepComposerFocus,

    /** 列表显示未读计数徽标。 */
    UnreadBadges,
}

/**
 * 一个开关的规格：标题 / 副标题 / 默认值。
 *
 * 默认值写在这里而不是页面里：`remember` 出来的状态要有一个**唯一**初值来源，
 * 否则「重置」与「首帧」会各说各话。
 */
@Immutable
data class ProfileSwitchSpec(
    val id: ProfileSwitchId,
    val title: String,
    val subtitle: String,
    val default: Boolean = true,
)

/** 四个开关的规格（顺序即渲染顺序）。 */
val ProfileSwitchSpecs: List<ProfileSwitchSpec> = listOf(
    ProfileSwitchSpec(
        id = ProfileSwitchId.AutoFollowStream,
        title = "自动跟随流式输出",
        subtitle = "回复还在生成时，列表跟着最新内容走；手动上滑后停止跟随。",
    ),
    ProfileSwitchSpec(
        id = ProfileSwitchId.CollapseToolOutput,
        title = "折叠长工具输出",
        subtitle = "工具结果超过若干行时先折叠，点开再看完整内容。",
    ),
    ProfileSwitchSpec(
        id = ProfileSwitchId.KeepComposerFocus,
        title = "发送后保留输入焦点",
        subtitle = "发送一条后光标仍停在输入框里，方便连续追问。",
    ),
    ProfileSwitchSpec(
        id = ProfileSwitchId.UnreadBadges,
        title = "显示未读计数",
        subtitle = "会话列表在行尾显示未读数；关掉只看标题与摘要。",
    ),
)

/** 开关的默认值表。 */
fun defaultProfileSwitches(): Map<ProfileSwitchId, Boolean> =
    ProfileSwitchSpecs.associate { it.id to it.default }
