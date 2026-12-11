package vade.ui.pages.sessions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `sessionsGroups` / `sortSessions` / `groupOf`：分组记录的纯投影。
 *
 * 三条规则各有真实后果：组记录顺序即组顺序（右侧菜单按它排）、「未分组」永远垫底
 * （它是兜底桶不是分类）、查不到组的行不许丢（丢行 = 数据凭空消失）。
 * 组内排序是「置顶优先，其次 updatedAt 降序」。
 */
class SessionsGroupsTest {

    private fun row(
        id: String,
        groupId: String? = null,
        updatedAt: Long = 0L,
        pinned: Boolean = false,
    ) = SessionItem(id = id, title = id, groupId = groupId, updatedAt = updatedAt, pinned = pinned)

    @Test
    fun recordsKeepTheirOrderAndDefaultBucketAlwaysComesLast() {
        val groups = sessionsGroups(
            records = listOf(
                GroupRecord("g-b", "乙"),
                GroupRecord("g-a", "甲"),
            ),
            rows = listOf(row("r1", "g-b"), row("r2", "g-a")),
        )
        assertEquals(listOf("g-b", "g-a", DEFAULT_GROUP_ID), groups.map { it.id })
        assertEquals("乙", groups[0].title, "组顺序 = 记录顺序，不按 id 排")
        assertTrue(groups.last().isDefault)
        assertEquals(DEFAULT_GROUP_TITLE, groups.last().title)
    }

    @Test
    fun rowsWithNullOrUnknownGroupFallIntoTheDefaultBucket() {
        val groups = sessionsGroups(
            records = listOf(GroupRecord("g-a", "甲")),
            rows = listOf(
                row("known", "g-a"),
                row("null-group"),
                row("ghost-group", "g-deleted"),
            ),
        )
        val default = groups.last()
        assertEquals(
            listOf("null-group", "ghost-group"),
            default.sessions.map { it.id },
            "指向已删记录的行必须落进「未分组」，不许凭空消失",
        )
    }

    @Test
    fun pinnedRowsComeFirstThenUpdatedAtDescending() {
        val groups = sessionsGroups(
            records = listOf(GroupRecord("g-a", "甲")),
            rows = listOf(
                row("old", "g-a", updatedAt = 10),
                row("pinned-old", "g-a", updatedAt = 5, pinned = true),
                row("new", "g-a", updatedAt = 20),
                row("pinned-new", "g-a", updatedAt = 7, pinned = true),
            ),
        )
        assertEquals(
            listOf("pinned-new", "pinned-old", "new", "old"),
            groups[0].sessions.map { it.id },
        )
    }

    @Test
    fun anEmptyListStillProducesTheGroupBuckets() {
        val groups = sessionsGroups(
            records = listOf(GroupRecord("g-a", "甲")),
            rows = emptyList(),
        )
        assertEquals(2, groups.size)
        assertTrue(groups.all { it.sessions.isEmpty() })
        assertEquals(DEFAULT_GROUP_ID, groups.last().id)
    }

    @Test
    fun groupMetadataIsCopiedOntoTheProjection() {
        val groups = sessionsGroups(
            records = listOf(GroupRecord("g-a", "甲", iconName = "briefcase", colorHex = "#3B82F6")),
            rows = emptyList(),
        )
        assertEquals("briefcase", groups[0].iconName)
        assertEquals("#3B82F6", groups[0].colorHex)
    }

    @Test
    fun sortSessionsIsStableForEqualKeys() {
        // 全部同键时顺序必须原样保留：刷新时列表不许自己抖动。
        val rows = listOf(row("a", updatedAt = 1), row("b", updatedAt = 1), row("c", updatedAt = 1))
        assertEquals(listOf("a", "b", "c"), sortSessions(rows).map { it.id })
    }

    @Test
    fun groupOfFallsBackToTheDefaultBucket() {
        val groups = sessionsGroups(
            records = listOf(GroupRecord("g-a", "甲")),
            rows = listOf(row("r", "g-a")),
        )
        assertEquals("g-a", groupOf(row("x", "g-a"), groups)?.id)
        assertEquals(DEFAULT_GROUP_ID, groupOf(row("x", null), groups)?.id)
        assertEquals(
            DEFAULT_GROUP_ID,
            groupOf(row("x", "g-gone"), groups)?.id,
            "查不到组时菜单落到兜底桶（动作因此整条禁用）",
        )
    }
}
