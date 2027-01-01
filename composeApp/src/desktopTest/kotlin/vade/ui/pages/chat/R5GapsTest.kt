package vade.ui.pages.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import vade.ui.app.proposalBadgeLabel
import vade.ui.app.proposalCount
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ContentPart
import vade.ui.chat.ToolCall
import vade.ui.chat.ToolResult
import vade.ui.chat.ToolRunState
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.profile.NotificationKind
import vade.ui.pages.profile.NotificationPrefs
import vade.ui.pages.skills.SkillEntry
import vade.ui.pages.skills.SkillStatus
import vade.ui.pages.skills.SkillsState

/**
 * 第 5 棒 8 个缺口的**纯函数**半边：能脱离组合断言的部分全在这里。
 *
 * 为什么值得写：聚合判据、折叠阈值、引用摘要、通知开关的读回、徽标封顶都是「看起来显然」
 * 的规则 —— 显然的规则最容易在下一棒被"顺手改简单"，而它们每一个都有明确的边界
 * （1 张卡不成组 / 恰好 24 行 / 未知存储值回落默认 / 99 封顶）。
 */
class R5GapsTest {

    // --- FR-8.52 · 工具卡聚合 ------------------------------------------------

    private fun call(
        id: String,
        state: ToolRunState = ToolRunState.Succeeded,
        result: ToolResult? = null,
    ): ToolCall = ToolCall(
        id = id,
        turnId = "turn-1",
        name = "tool-$id",
        state = state,
        result = result,
    )

    private fun message(id: String): ChatItem = ChatItem.Message(
        ChatMessage(
            id = id,
            role = ChatRole.Assistant,
            parts = listOf(ContentPart.Text("正文")),
        ),
    )

    @Test
    fun consecutiveToolCardsFoldIntoOneGroup() {
        val items = listOf(
            message("m1"),
            ChatItem.Tool(call("a")),
            ChatItem.Tool(call("b")),
            ChatItem.Tool(call("c")),
            message("m2"),
        )
        val nodes = buildChatRowNodes(items) { false }
        assertEquals(3, nodes.size)
        assertIs<ChatRowNode.Item>(nodes[0])
        val group = assertIs<ChatRowNode.ToolGroup>(nodes[1])
        assertEquals(listOf("a", "b", "c"), group.calls.map { it.id })
        assertEquals(0, group.failed)
        assertIs<ChatRowNode.Item>(nodes[2])
    }

    @Test
    fun aSingleToolCardStaysASingleCard() {
        val nodes = buildChatRowNodes(listOf(ChatItem.Tool(call("a")))) { false }
        assertEquals(1, nodes.size)
        assertIs<ChatRowNode.Item>(nodes[0])
    }

    @Test
    fun anApprovalCardBreaksTheRunAndIsNeverSwallowed() {
        val items = listOf(
            ChatItem.Tool(call("a")),
            ChatItem.Tool(call("b")),
            ChatItem.Tool(call("approval:x")),
            ChatItem.Tool(call("c")),
            ChatItem.Tool(call("d")),
        )
        val nodes = buildChatRowNodes(items) { it.id.startsWith("approval:") }
        assertEquals(3, nodes.size)
        assertEquals(2, assertIs<ChatRowNode.ToolGroup>(nodes[0]).calls.size)
        assertEquals("approval:x", assertIs<ChatRowNode.Item>(nodes[1]).item.let {
            (it as ChatItem.Tool).call.id
        })
        assertEquals(2, assertIs<ChatRowNode.ToolGroup>(nodes[2]).calls.size)
    }

    @Test
    fun failuresAreCountedAndBadged() {
        val items = listOf(
            ChatItem.Tool(call("a")),
            ChatItem.Tool(call("b", state = ToolRunState.Failed)),
            ChatItem.Tool(call("c", result = ToolResult(ok = false, summary = "boom"))),
        )
        val group = assertIs<ChatRowNode.ToolGroup>(buildChatRowNodes(items) { false }[0])
        assertEquals(2, group.failed)
        assertEquals("使用了 3 个工具（2 失败）", toolGroupTitle(3, 2))
        // 全部成功时组头不出现「失败」二字。
        assertEquals("使用了 3 个工具", toolGroupTitle(3, 0))
        assertFalse(toolGroupTitle(3, 0).contains("失败"))
    }

    // --- FR-8.45 · 长消息折叠 ------------------------------------------------

    @Test
    fun longMessagesCollapseAtTheDocumentedThresholds() {
        assertFalse(isLongMessage("短消息"))
        assertFalse(isLongMessage("a".repeat(LongMessageChars)))
        assertTrue(isLongMessage("a".repeat(LongMessageChars + 1)))
        // 恰好 24 行不折，第 25 行折。
        assertFalse(isLongMessage(List(CollapsedLines) { "行" }.joinToString("\n")))
        assertTrue(isLongMessage(List(CollapsedLines + 1) { "行" }.joinToString("\n")))
    }

    // --- FR-8.30 · 引用摘要 --------------------------------------------------

    @Test
    fun quoteJumpUsesReverseScrollAndShowsStaleOrMissingSnapshotState() {
        assertEquals(900, quoteScrollOffset(900, 0))
        assertEquals(550, quoteScrollOffset(900, 350))
        assertEquals(0, quoteScrollOffset(900, 1400))
        assertEquals(0, quoteScrollOffset(0, 380))
        assertTrue("原消息已变更" in quoteLabel(changed = true, available = true))
        assertFalse("原消息已变更" in quoteLabel(changed = false, available = true))
        assertTrue("原消息不在当前记录中" in quoteLabel(changed = true, available = false))
        assertFalse("回到原消息" in quoteLabel(changed = true, available = false))
    }

    // --- FR-8.53 · 审批倒计时读数 -------------------------------------------

    @Test
    fun countdownLabelRoundsUp() {
        assertEquals("剩余 60s", approvalCountdownLabel(60_000))
        assertEquals("剩余 10s", approvalCountdownLabel(10_000))
        assertEquals("剩余 1s", approvalCountdownLabel(1))
        assertEquals("剩余 0s", approvalCountdownLabel(0))
    }

    // --- FR-8.70 · 通知四开关的持久化 ---------------------------------------

    @Test
    fun notificationPrefsRoundTripThroughTheStore() {
        val store = InMemoryPreferenceBackend()
        val prefs = NotificationPrefs(store)
        // 没存过 = 规格默认（四个都是开）。
        NotificationKind.entries.forEach { assertTrue(prefs.isEnabled(it)) }

        prefs.setEnabled(NotificationKind.Failure, false)
        assertEquals("off", store.snapshot()["vade.notifications.v1.failure"])
        assertFalse(NotificationPrefs(store).isEnabled(NotificationKind.Failure))
        assertTrue(NotificationPrefs(store).isEnabled(NotificationKind.Approval))
    }

    @Test
    fun unknownStoredValuesFallBackToTheSpecDefault() {
        val store = InMemoryPreferenceBackend(mapOf("vade.notifications.v1.approval" to "yes"))
        assertTrue(NotificationPrefs(store).isEnabled(NotificationKind.Approval))
    }

    // --- FR-8.74 · 提案徽标 --------------------------------------------------

    private fun skill(id: String, status: SkillStatus) =
        SkillEntry(id = id, title = id, status = status)

    @Test
    fun onlyPendingProposalsAreCounted() {
        val loaded = SkillsState.Loaded(
            listOf(
                skill("a", SkillStatus.Pending),
                skill("b", SkillStatus.Enabled),
                skill("c", SkillStatus.Pending),
                skill("d", SkillStatus.Unavailable),
            ),
        )
        assertEquals(2, proposalCount(loaded))
        assertEquals(0, proposalCount(SkillsState.Empty))
        assertEquals(0, proposalCount(SkillsState.Unauthorized()))
        assertEquals(0, proposalCount(SkillsState.Loading))
    }

    @Test
    fun badgeLabelCapsAtNinetyNine() {
        assertEquals("1", proposalBadgeLabel(1))
        assertEquals("99", proposalBadgeLabel(99))
        assertEquals("99+", proposalBadgeLabel(100))
        assertEquals("0", proposalBadgeLabel(0))
    }
}
