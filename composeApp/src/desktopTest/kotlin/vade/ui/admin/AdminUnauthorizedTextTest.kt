package vade.ui.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import vade.ui.destinations.MEMORY_UNAUTHORIZED_TEXT
import vade.ui.destinations.SKILLS_UNAUTHORIZED_TEXT

/**
 * B10 · 未授权卡正文的两版口径。
 *
 * 为什么这两条要分开测：卡上**有没有按钮**决定这句话该说「点下面的按钮」还是「回到
 * 『我的』」。说错一句用户就会去找一个不存在的按钮 —— 这是文案 bug，不是视觉 bug，
 * 只能靠断言字符串钉住。
 *
 * 纯逻辑（`admin/AdminUnauthorized.kt` 不 import Compose），本机能用 kotlinc 真跑这一支。
 */
class AdminUnauthorizedTextTest {

    @Test
    fun withEntryPointsAtTheButton() {
        val text = adminUnauthorizedText(hasBindEntry = true)

        assertEquals(ADMIN_UNAUTHORIZED_TEXT_WITH_ENTRY, text)
        assertTrue(ADMIN_BIND_ENTRY_LABEL in text, "有按钮时正文必须点出按钮的名字")
        assertTrue("点下面" in text, "有按钮时必须说「点下面」，否则用户会去别处找")
        // 有按钮还让用户「回到『我的』」= 让用户无视眼前的按钮绕远路。
        assertFalse("回到" in text)
        // B9 之后绑定入口在 App 内：任何提到 core 管理面的句子都是过时文案。
        assertFalse("core 的管理面" in text)
    }

    @Test
    fun withoutEntryGivesThePathInsideTheApp() {
        val text = adminUnauthorizedText(hasBindEntry = false)

        assertEquals(ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY, text)
        assertTrue("回到「我的」" in text, "没有按钮时必须说明白去哪个页面")
        assertTrue("绑定管理面" in text, "必须点出「我的」里的那一行的名字")
        // 没有按钮就不能说「点下面」—— 下面什么都没有。
        assertFalse("点下面" in text)
        assertFalse("core 的管理面" in text)
        assertNotEquals(ADMIN_UNAUTHORIZED_TEXT_WITH_ENTRY, text, "两版必须是两句话")
    }

    /**
     * 技能页 / 记忆页的常量与这里同源：两页回答的是同一个问题，各写一份字面量必然漂移
     * （B10 之前就是逐字重复了两遍）。
     */
    @Test
    fun bothScreensShareTheSameNoEntryText() {
        assertEquals(ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY, SKILLS_UNAUTHORIZED_TEXT)
        assertEquals(ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY, MEMORY_UNAUTHORIZED_TEXT)
    }
}
