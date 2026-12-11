package vade.ui.pages.profile

import androidx.compose.runtime.Immutable

/**
 * FR-8.70 · 通知四开关。
 *
 * 四类提醒各一个开关：审批待处理、任务完成、技能提案、失败/中断 —— 这是客户端**真正
 * 会产生提醒**的四个来源（别的一律不在设置里出现，避免「开关很多、管用的没几个」）。
 *
 * 持久化走**现有的偏好存储窄口**（`vade.ui.skin.Preferences` 的三端实现：桌面
 * `java.util.prefs`、Android SharedPreferences、Web localStorage）。但 pages 层不允许
 * import `vade.ui.skin`（C-09 纪律），所以这里只声明自己的 [PreferenceBackend] 窄口，
 * 由 `vade.ui.app` 的实现把三端存储接进来（见 `SkinPreferenceBackend`）。
 *
 * 存储只放稳定短标识（`on` / `off`），不放文案：文案会改，键不会。读不到 / 读到不认识
 * 的值一律回落到 [NotificationSpec.default] —— 绝不猜一个"近似"的值。
 */
enum class NotificationKind(val key: String) {

    /** 有审批卡在等你（阻塞中的工具调用）。 */
    Approval("approval"),

    /** 一轮任务跑完了。 */
    TaskDone("taskDone"),

    /** 技能页有新的待审核提案。 */
    SkillProposal("skillProposal"),

    /** 回合失败 / 被中断（含工具失败）。 */
    Failure("failure"),
}

/** 一个通知开关：标题 / 副标题 / 默认值。默认值只写在这里（页面不另存一份初值）。 */
@Immutable
data class NotificationSpec(
    val kind: NotificationKind,
    val title: String,
    val subtitle: String,
    val default: Boolean = true,
)

/** 四个开关（顺序即渲染顺序）。 */
val NotificationSpecs: List<NotificationSpec> = listOf(
    NotificationSpec(
        kind = NotificationKind.Approval,
        title = "审批提醒",
        subtitle = "有工具调用在等你批准时提醒；超时会自动拒绝。",
    ),
    NotificationSpec(
        kind = NotificationKind.TaskDone,
        title = "任务完成提醒",
        subtitle = "一轮回复跑完时提醒；只在你不在这个会话里时出声。",
    ),
    NotificationSpec(
        kind = NotificationKind.SkillProposal,
        title = "技能提案提醒",
        subtitle = "技能页出现待审核提案时提醒，顶部徽标同步显示数量。",
    ),
    NotificationSpec(
        kind = NotificationKind.Failure,
        title = "失败提醒",
        subtitle = "回合失败、被中断或工具报错时提醒；失败的气泡上本来就有红色标记。",
    ),
)

/**
 * 偏好存储的窄口：只回答「某个键的字符串值」。
 *
 * 与 `vade.ui.skin.PreferenceStore` 同形但**不同一接口**：pages 层不认识皮肤包，
 * 接入由 `vade.ui.app` 做（`SkinPreferenceBackend`）。测试用 [InMemoryPreferenceBackend]。
 */
interface PreferenceBackend {

    /** 该键当前的值；没存过 = null。 */
    fun read(key: String): String?

    /** 写入该键；传 null = 删除。 */
    fun write(key: String, value: String?)
}

/** 进程内后端：测试注入用，也是没有平台存储时的兜底（关掉 App 就忘）。 */
class InMemoryPreferenceBackend(initial: Map<String, String> = emptyMap()) : PreferenceBackend {

    private val values = initial.toMutableMap()

    /** 测试断言「真的写了哪几对键值」用。 */
    fun snapshot(): Map<String, String> = values.toMap()

    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

/**
 * 四个开关的读写器。
 *
 * @param backend 存储窄口（生产 = 平台存储，测试 = 内存）。
 * @param prefix 键前缀（唯一一处拼键；改前缀 = 一次性失忆，所以它带版本号语义）。
 */
class NotificationPrefs(
    private val backend: PreferenceBackend,
    private val prefix: String = DEFAULT_PREFIX,
) {

    /** [kind] 当前是否开启；没存过 / 值不认识 → 规格里的默认值。 */
    fun isEnabled(kind: NotificationKind): Boolean = when (backend.read(key(kind))) {
        ON -> true
        OFF -> false
        else -> defaultOf(kind)
    }

    /** 写一个开关。写失败由后端自己吞掉（缺一条偏好不该让设置页崩）。 */
    fun setEnabled(kind: NotificationKind, enabled: Boolean) {
        backend.write(key(kind), if (enabled) ON else OFF)
    }

    /** 四个开关的当前值（页面首帧一次性读，避免每行各读一次存储）。 */
    fun snapshot(): Map<NotificationKind, Boolean> =
        NotificationKind.entries.associateWith(::isEnabled)

    private fun key(kind: NotificationKind): String = prefix + kind.key

    private fun defaultOf(kind: NotificationKind): Boolean =
        NotificationSpecs.firstOrNull { it.kind == kind }?.default ?: true

    companion object {
        /** 存储键前缀（带 `v1`：语义变了就升级版本，而不是猜旧值）。 */
        const val DEFAULT_PREFIX: String = "vade.notifications.v1."

        private const val ON = "on"
        private const val OFF = "off"
    }
}
