package vade.ui.pages.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 记忆页的纯标签函数：层级 / 状态中文文案、时间标签。
 *
 * 时间标签的契约是「不编时间」：`createdAt <= 0` 写「时间未知」，而不是硬算成 1970；
 * 没有 `now` 时返回空串（真源没给时间就别猜）。
 */
class MemoryLabelsTest {

    @Test
    fun layerLabelsAreUserFacing() {
        assertEquals("会话", MemoryLayer.Session.label())
        assertEquals("全局", MemoryLayer.Global.label())
    }

    @Test
    fun statusLabelsCoverAllFourStates() {
        assertEquals("待定", MemoryStatus.Staging.label())
        assertEquals("生效", MemoryStatus.Active.label())
        assertEquals("已归档", MemoryStatus.Archived.label())
        assertEquals("已被取代", MemoryStatus.Superseded.label())
    }

    @Test
    fun missingTimestampSaysUnknownInsteadOf1970() {
        assertEquals("时间未知", memoryTimeLabel(0L, nowMs = 1_700_000_000_000L))
        assertEquals("时间未知", memoryTimeLabel(-5L, nowMs = 1_700_000_000_000L))
    }

    @Test
    fun withoutANowValueTheLabelStaysEmpty() {
        assertEquals("", memoryTimeLabel(1_000L, nowMs = 0L))
    }

    @Test
    fun dayBuckets() {
        val now = 1_000L * 86_400_000L
        assertEquals("今天", memoryTimeLabel(now, nowMs = now))
        assertEquals("今天", memoryTimeLabel(now + 3_600_000L, nowMs = now), "未来时间按今天处理")
        assertEquals("昨天", memoryTimeLabel(now - 86_400_000L, nowMs = now))
        assertEquals("5 天前", memoryTimeLabel(now - 5 * 86_400_000L, nowMs = now))
        assertEquals("29 天前", memoryTimeLabel(now - 29 * 86_400_000L, nowMs = now))
        assertEquals("一个月以前", memoryTimeLabel(now - 30 * 86_400_000L, nowMs = now))
    }

    @Test
    fun dayCountIsWholeDaysNotHoursRoundedUp() {
        val now = 10 * 86_400_000L
        // 差 1 天 23 小时仍是「昨天」，两天整才是「2 天前」。
        assertEquals("昨天", memoryTimeLabel(now - 86_400_000L - 82_800_000L, nowMs = now))
        assertEquals("2 天前", memoryTimeLabel(now - 2 * 86_400_000L, nowMs = now))
    }

    @Test
    fun queryDefaultsToNoFilterAtAll() {
        val query = MemoryQuery()
        assertEquals("", query.text)
        assertTrue(query.layer == null, "null = 不筛这一维，不是空串")
        assertTrue(query.status == null)
        assertFalse(query.text.isNotEmpty())
    }
}
