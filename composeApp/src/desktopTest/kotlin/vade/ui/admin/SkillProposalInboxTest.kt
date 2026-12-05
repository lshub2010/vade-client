package vade.ui.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import vade.ui.protocol.ModuleStatus
import vade.ui.protocol.ModuleStatusPayload
import vade.ui.protocol.SkillProposed
import vade.ui.protocol.SkillProposedPayload
import vade.ui.shell.ingestProposal

/**
 * B4 · `skill.proposed` 收件箱状态机的行为测试。
 *
 * 断言的是**计数与淘汰规则**，不是「类存在」：
 *  - 同一个 `name` 的重试是同一件待办：覆盖内容、未读不 +1；
 *  - 已读之后同 `name` 再来，也不会把已读翻回未读；
 *  - 超上限丢最旧的、未读数与留下的条目一致（不存在和 items 脱节的独立计数器）；
 *  - `ingestProposal` 只认 [SkillProposed]，别的事件原样放行。
 */
class SkillProposalInboxTest {

    private fun proposal(
        name: String,
        revision: Int = 1,
        baseRevision: Int = 0,
        status: String = "pending",
    ): SkillProposedPayload = SkillProposedPayload(
        name = name,
        origin = "proposal",
        revision = revision,
        baseRevision = baseRevision,
        status = status,
    )

    private fun proposedEvent(payload: SkillProposedPayload, seq: Long = 0): SkillProposed =
        SkillProposed(seq = seq, coalesced = false, payload = payload)

    @Test
    fun anEmptyInboxHasNoUnreadAndNoItems() {
        val inbox = SkillProposalInbox()

        assertEquals(0, inbox.unreadCount)
        assertTrue(inbox.items.isEmpty())
    }

    @Test
    fun oneProposalIsOneUnread() {
        val inbox = SkillProposalInbox()

        val isNew = inbox.onProposed(proposal("writer"))

        assertTrue(isNew, "新 name 应报告为新增提案")
        assertEquals(1, inbox.unreadCount)
        assertEquals(listOf("writer"), inbox.items.map { it.name })
    }

    @Test
    fun repeatedNameIsASingleUnreadAndLatestPayloadWins() {
        val inbox = SkillProposalInbox()
        inbox.onProposed(proposal("writer", revision = 2))

        val isNew = inbox.onProposed(proposal("writer", revision = 3, baseRevision = 2))

        assertFalse(isNew, "同一 name 的重试不是新提案，徽标不应 +1")
        assertEquals(1, inbox.unreadCount)
        assertEquals(1, inbox.items.size, "同一 name 只占一个条目")
        assertEquals(3, inbox.items.single().revision, "用新的 payload 覆盖旧的")
        assertEquals(2, inbox.items.single().baseRevision)
    }

    @Test
    fun aRepeatAfterMarkAllReadStaysRead() {
        val inbox = SkillProposalInbox()
        inbox.onProposed(proposal("writer"))
        inbox.markAllRead()

        val isNew = inbox.onProposed(proposal("writer", revision = 2))

        assertFalse(isNew)
        assertEquals(0, inbox.unreadCount, "已读条目的覆盖不该把徽标翻回未读")
        assertEquals(1, inbox.items.size)
    }

    @Test
    fun differentNamesCountIndependently() {
        val inbox = SkillProposalInbox()

        assertTrue(inbox.onProposed(proposal("writer")))
        assertTrue(inbox.onProposed(proposal("reviewer")))

        assertEquals(2, inbox.unreadCount)
        assertEquals(listOf("writer", "reviewer"), inbox.items.map { it.name })
    }

    @Test
    fun markAllReadClearsTheBadgeButKeepsTheItems() {
        val inbox = SkillProposalInbox()
        inbox.onProposed(proposal("writer"))
        inbox.onProposed(proposal("reviewer"))

        inbox.markAllRead()

        assertEquals(0, inbox.unreadCount)
        assertEquals(2, inbox.items.size, "已读不等于删除：条目还在审核队列里")
    }

    @Test
    fun resolveRemovesOnlyThatEntryFromTheUnreadCount() {
        val inbox = SkillProposalInbox()
        inbox.onProposed(proposal("writer"))
        inbox.onProposed(proposal("reviewer"))

        inbox.resolve("writer")

        assertEquals(1, inbox.unreadCount)
        assertEquals(listOf("reviewer"), inbox.items.map { it.name })
    }

    @Test
    fun overflowDropsTheOldestAndKeepsUnreadConsistent() {
        val inbox = SkillProposalInbox(capacity = 2)
        inbox.onProposed(proposal("a"))
        inbox.onProposed(proposal("b"))

        inbox.onProposed(proposal("c"))

        assertEquals(listOf("b", "c"), inbox.items.map { it.name }, "超过上限丢最旧的 a")
        assertEquals(2, inbox.unreadCount, "丢掉的 a 是未读，未读数随之下降")
        assertEquals(inbox.items.size, inbox.unreadCount)
    }

    @Test
    fun overflowDoesNotResurrectReadEntries() {
        val inbox = SkillProposalInbox(capacity = 2)
        inbox.onProposed(proposal("a"))
        inbox.onProposed(proposal("b"))
        inbox.markAllRead()

        inbox.onProposed(proposal("c"))

        assertEquals(listOf("b", "c"), inbox.items.map { it.name }, "丢最旧的是已读的 a")
        assertEquals(1, inbox.unreadCount, "只有新来的 c 计入未读")
    }

    @Test
    fun ingestProposalConsumesOnlySkillProposed() {
        val inbox = SkillProposalInbox()
        val skillEvent = proposedEvent(proposal("writer"), seq = 7)
        val otherEvent: ModuleStatus = ModuleStatus(
            seq = 8,
            coalesced = false,
            payload = ModuleStatusPayload(
                moduleId = "mod",
                instanceId = "inst",
                online = true,
                version = null,
            ),
        )

        assertTrue(ingestProposal(inbox, skillEvent), "SkillProposed 应被消费")
        assertFalse(ingestProposal(inbox, otherEvent), "其他事件应原样放行")
        assertEquals(1, inbox.unreadCount, "只有被消费的那条提案进入收件箱")
        assertEquals(listOf("writer"), inbox.items.map { it.name })
    }
}
