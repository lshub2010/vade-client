package vade.ui.pages.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `filterMemories`：文字 / 层级 / 状态三维过滤 + 时间排序。
 *
 * 文字检索匹配正文、标签、命名空间三处（大小写不敏感、首尾空白要 trim）。
 * 层级与状态用 `null` 表示「不筛」，不是空串 —— 这条口径错了，两个下拉会互相吞掉。
 */
class MemoryFilterTest {

    private fun item(
        id: String,
        text: String = "",
        layer: MemoryLayer = MemoryLayer.Session,
        status: MemoryStatus = MemoryStatus.Active,
        createdAt: Long = 0L,
        namespace: String = "",
        tags: List<String> = emptyList(),
    ) = MemoryItem(
        id = id,
        text = text,
        layer = layer,
        status = status,
        createdAt = createdAt,
        namespace = namespace,
        tags = tags,
    )

    private val fixtures = listOf(
        item("a", "用户偏好：结论先写", MemoryLayer.Global, MemoryStatus.Active, 300, "preferences", listOf("风格")),
        item("b", "构建必须用 Gradle 任务", MemoryLayer.Session, MemoryStatus.Active, 200, "build", listOf("gradle")),
        item("c", "活动页只画真事件", MemoryLayer.Session, MemoryStatus.Staging, 100, "ui", listOf("纪律")),
        item("d", "分页器换游标（待复核）", MemoryLayer.Global, MemoryStatus.Staging, 400, "pager", emptyList()),
    )

    @Test
    fun emptyQueryReturnsEverythingNewestFirst() {
        val result = filterMemories(fixtures, MemoryQuery())
        assertEquals(listOf("d", "a", "b", "c"), result.map { it.id })
    }

    @Test
    fun textMatchesTheBodyCaseInsensitively() {
        assertEquals(listOf("b"), filterMemories(fixtures, MemoryQuery(text = "gRaDlE")).map { it.id })
    }

    @Test
    fun textMatchesTags() {
        // 「纪律」只出现在 c 的标签里，正文没有。
        assertEquals(listOf("c"), filterMemories(fixtures, MemoryQuery(text = "纪律")).map { it.id })
    }

    @Test
    fun textMatchesTheNamespace() {
        assertEquals(listOf("a"), filterMemories(fixtures, MemoryQuery(text = "preferences")).map { it.id })
    }

    @Test
    fun textIsTrimmedBeforeMatching() {
        assertEquals(
            filterMemories(fixtures, MemoryQuery(text = "游标")),
            filterMemories(fixtures, MemoryQuery(text = "  游标  ")),
        )
    }

    @Test
    fun aWhitespaceOnlyQueryFiltersNothing() {
        assertEquals(4, filterMemories(fixtures, MemoryQuery(text = "   ")).size)
    }

    @Test
    fun layerFilterKeepsOnlyThatLayer() {
        assertEquals(
            listOf("d", "a"),
            filterMemories(fixtures, MemoryQuery(layer = MemoryLayer.Global)).map { it.id },
        )
        assertEquals(
            listOf("b", "c"),
            filterMemories(fixtures, MemoryQuery(layer = MemoryLayer.Session)).map { it.id },
        )
    }

    @Test
    fun statusFilterKeepsOnlyThatStatus() {
        // 过滤后仍按 createdAt 降序：d(400) 在 c(100) 之前。
        assertEquals(
            listOf("d", "c"),
            filterMemories(fixtures, MemoryQuery(status = MemoryStatus.Staging)).map { it.id },
        )
    }

    @Test
    fun dimensionsCombineWithAnd() {
        val result = filterMemories(
            fixtures,
            MemoryQuery(text = "游标", layer = MemoryLayer.Global, status = MemoryStatus.Staging),
        )
        assertEquals(listOf("d"), result.map { it.id })
    }

    @Test
    fun noMatchIsAnEmptyListNotAnError() {
        assertTrue(filterMemories(fixtures, MemoryQuery(text = "不存在的关键词")).isEmpty())
    }

    @Test
    fun resultOrderIsByCreatedAtDescendingRegardlessOfInputOrder() {
        val reversed = fixtures.reversed()
        assertEquals(
            filterMemories(fixtures, MemoryQuery()).map { it.id },
            filterMemories(reversed, MemoryQuery()).map { it.id },
        )
    }
}
