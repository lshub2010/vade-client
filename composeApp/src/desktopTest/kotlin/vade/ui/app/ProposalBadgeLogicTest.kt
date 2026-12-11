package vade.ui.app

import kotlin.test.Test
import kotlin.test.assertEquals
import vade.ui.pages.skills.SkillEntry
import vade.ui.pages.skills.SkillStatus
import vade.ui.pages.skills.SkillsState

/**
 * 徽标的两个纯函数（`R5GapsTest` 已钉住主路径，这里补它没覆盖的边界）。
 *
 * 「待审核才算」是产品口径：已启用 / 已停用 / 不可用都不是「等你决定」。把它们的
 * 数量算进来，徽标会常年挂着一个甩不掉的数字 —— 这是这个文件存在的理由。
 */
class ProposalBadgeLogicTest {

    private fun skill(id: String, status: SkillStatus) =
        SkillEntry(id = id, title = id, status = status)

    @Test
    fun anEmptyLoadedListHasNoProposals() {
        assertEquals(0, proposalCount(SkillsState.Loaded(emptyList())))
    }

    @Test
    fun disabledAndUnavailableAreNotProposals() {
        val loaded = SkillsState.Loaded(
            listOf(
                skill("enabled", SkillStatus.Enabled),
                skill("disabled", SkillStatus.Disabled),
                skill("unavailable", SkillStatus.Unavailable),
            ),
        )
        assertEquals(0, proposalCount(loaded), "只有 Pending 是「等你决定」")
    }

    @Test
    fun failedStatesHaveNoBadge() {
        assertEquals(0, proposalCount(SkillsState.Failed("boom", retryable = true)))
        assertEquals(0, proposalCount(SkillsState.Failed("boom", retryable = false, readOnly = true)))
    }

    @Test
    fun negativeCountsNeverRenderAnOutOfRangeNumber() {
        assertEquals("0", proposalBadgeLabel(-1), "负数按 0 处理（KDoc 明写）")
        assertEquals("0", proposalBadgeLabel(Int.MIN_VALUE))
    }

    @Test
    fun labelCapsAboveNinetyNine() {
        assertEquals("98", proposalBadgeLabel(98))
        assertEquals("99", proposalBadgeLabel(99))
        assertEquals("99+", proposalBadgeLabel(100))
        assertEquals("99+", proposalBadgeLabel(Int.MAX_VALUE))
    }
}
