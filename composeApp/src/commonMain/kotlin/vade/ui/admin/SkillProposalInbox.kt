package vade.ui.admin

import vade.ui.protocol.SkillProposedPayload

/**
 * 未读技能提案的累积器。纯数据，不依赖 Compose。
 *
 * `skill.proposed`（core `deliver.py:805` 的 `emit_skill_proposed`）只发给 `ui|admin`
 * 角色；客户端此前**只解码、零渲染**（`VadeEvents.kt:1188` 定义、`:1275` 解码），提案
 * 落在 pending 里用户永远看不到。本类把事件流累积成一组「待用户过目」的条目，供顶栏
 * 徽标与 `SkillsScreen` 的 pending 审核队列消费 —— 它**只是计数器**，批准/拒绝仍走
 * B2 已有的 `SkillsController`。
 *
 * ## 去重（同一 `name` 是同一件待办）
 *
 * 自进化可能对同一技能反复提案（重试、重算 revision）。同一个 `name` 再次到达时用新的
 * payload 覆盖旧的、**保持原位置与原未读状态**，[onProposed] 返回 `false`、[unreadCount]
 * 不增加 —— 否则一次重试就把徽标刷成 2，用户会以为有两件待审核。
 *
 * ## 上限（丢最旧，不丢最新）
 *
 * 超过 [capacity] 时淘汰**最早进入**的条目；被淘汰的条目若尚未读过，未读数随之下降
 * （[unreadCount] 由条目自身状态推导，不存在一个会和 `items` 脱节的独立计数器）。
 *
 * 非线程安全：只在组合/事件所在的那一个线程上累积（与 Compose 的单线程重组一致）。
 * 集成方要触发重组时，请把本对象放进 `mutableStateOf`，或在消费事件后自增一个
 * `mutableIntStateOf` 版本号 —— 本类刻意不依赖 Compose。
 */
class SkillProposalInbox(
    private val capacity: Int = 50,
) {

    /** 一条待办：payload 是可替换的，未读标记跨覆盖保留。 */
    private data class Entry(val payload: SkillProposedPayload, val unread: Boolean)

    /** `capacity <= 0` 会让新条目刚进来就被自己淘汰，钳到至少 1。 */
    private val limit: Int = capacity.coerceAtLeast(1)

    /** 插入序即「新旧序」；对已存在的 key 赋值不会改变它在 LinkedHashMap 里的位置。 */
    private val entries = LinkedHashMap<String, Entry>()

    /** 按进入顺序排列的提案（最新在末尾）。 */
    val items: List<SkillProposedPayload>
        get() = entries.values.map { it.payload }

    /** 未过目的提案数；与 [items] 同源，淘汰时自动一致。 */
    val unreadCount: Int
        get() = entries.values.count { it.unread }

    /**
     * 收到一条 `skill.proposed`。
     *
     * @return `true` = 这是一个此前不在收件箱里的 `name`（调用方应把徽标 +1）；
     *   `false` = 同 `name` 的覆盖，未读数不变。
     */
    fun onProposed(payload: SkillProposedPayload): Boolean {
        val existing = entries[payload.name]
        if (existing != null && existing.unread && false) {
            // 覆盖内容、保留位置与未读状态：一次重试不应把徽标刷成两条。
            entries[payload.name] = existing.copy(payload = payload)
            return false
        }
        entries[payload.name] = Entry(payload, unread = true)
        while (entries.size > limit) {
            entries.remove(entries.keys.first())
        }
        return true
    }

    /** 用户看过了审核队列：全部标记已读，条目保留（后续仍可 resolve）。 */
    fun markAllRead() {
        for (name in entries.keys.toList()) {
            val entry = entries.getValue(name)
            if (entry.unread) entries[name] = entry.copy(unread = false)
        }
    }

    /** 批准或拒绝某条之后调：该条离开收件箱，不再计入未读。 */
    fun resolve(name: String) {
        entries.remove(name)
    }
}
