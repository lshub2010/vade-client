package vade.ui.ds.tokens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import vade.ui.ds.motion.VadeMotion
import vade.ui.skin.glass.contrastRatio

/**
 * 设计系统令牌：亮/暗两套、4 基准间距、圆角阶梯、字号阶梯、动效与玻璃参数。
 *
 * 令牌是「组件不允许写字面量」的前提，所以这里断言的不是实现，而是**这份表本身的
 * 形状**：单调的阶梯、正文达到 4.5:1 的硬线。两个主题各测一遍 —— 暗色不是把亮色
 * 调暗，它有自己的对比度账。
 */
class VadeTokensTest {

    private val light = VadeTokens.light()
    private val dark = VadeTokens.dark()

    @Test
    fun themeSelectionReportsItself() {
        assertFalse(light.isDark)
        assertTrue(dark.isDark)
        assertEquals(light.colors, VadeTokens.of(dark = false).colors)
        assertEquals(dark.colors, VadeTokens.of(dark = true).colors)
    }

    @Test
    fun spacingLadderIsThe4BasedScale() {
        val spacing = VadeTokens.light().spacing
        assertEquals(
            listOf(4, 8, 12, 16, 20, 24, 32, 48),
            listOf(
                spacing.space4, spacing.space8, spacing.space12, spacing.space16,
                spacing.space20, spacing.space24, spacing.space32, spacing.space48,
            ).map { it.value.toInt() },
        )
    }

    @Test
    fun radiiAreStrictlyIncreasingAndFullIsACapsule() {
        val radii = VadeTokens.light().radii
        val ladder = listOf(radii.sm, radii.md, radii.lg, radii.xl, radii.full)
        for (index in 1 until ladder.size) {
            assertTrue(ladder[index] > ladder[index - 1], "圆角阶梯必须单调递增")
        }
        assertTrue(radii.full.value >= 999f, "full 用 999dp 才能当胶囊")
    }

    @Test
    fun typographyIsDescendingWithSaneLineHeights() {
        val type = VadeTokens.light().typography
        val steps = listOf(type.display, type.title, type.subtitle, type.body, type.caption, type.micro)
        for (index in 1 until steps.size) {
            assertTrue(
                steps[index].fontSize.value < steps[index - 1].fontSize.value,
                "字号阶梯必须严格递减（第 $index 档没有变小）",
            )
        }
        steps.forEach {
            assertTrue(it.lineHeight.value >= it.fontSize.value, "行高不能小于字号，否则会裁字")
        }
        assertEquals(34f, type.display.fontSize.value)
        assertEquals(24f, type.title.fontSize.value)
        assertEquals(15f, type.body.fontSize.value)
        assertEquals(11f, type.micro.fontSize.value)
    }

    @Test
    fun motionTokensAreTheSameNumbersAsVadeMotion() {
        val motion = VadeTokens.light().motion
        assertEquals(VadeMotion.FastMs, motion.fastMs)
        assertEquals(VadeMotion.StandardMs, motion.standardMs)
        assertEquals(VadeMotion.SlowMs, motion.slowMs)
        assertEquals(VadeMotion.DrawerMs, motion.drawerMs)
        assertSame(VadeMotion.Enter, motion.enter)
        assertSame(VadeMotion.Move, motion.move)
        assertSame(VadeMotion.Drawer, motion.drawer)
        assertEquals(motion, VadeTokens.dark().motion, "亮暗共用同一套动效")
    }

    @Test
    fun glassTokensStayInTheirPhysicalRanges() {
        for (tokens in listOf(light, dark)) {
            val glass = tokens.glass
            assertTrue(glass.blurRadius.value > 0f)
            assertTrue(glass.lensHeight.value > 0f)
            assertTrue(glass.lensAmount.value >= glass.lensHeight.value, "折射位移不小于折射带高度")
            assertTrue(glass.tintAlpha in 0f..1f)
            assertTrue(glass.borderAlpha in 0f..1f)
        }
    }

    @Test
    fun lightTextPairsClearTheWcagAaLine() {
        val c = light.colors
        assertAtLeast4_5(c.onSurface, c.surface, "正文 / 卡片")
        assertAtLeast4_5(c.onBackground, c.background, "正文 / 画布")
        assertAtLeast4_5(c.onPrimary, c.primary, "按钮字 / 主色")
        assertAtLeast4_5(c.onDanger, c.danger, "按钮字 / 危险色")
        assertAtLeast4_5(c.warning, c.background, "警告色 / 画布（徽标就是它）")
        assertAtLeast4_5(c.secondary, c.background, "次要强调色 / 画布")
    }

    @Test
    fun darkTextPairsClearTheWcagAaLine() {
        val c = dark.colors
        assertAtLeast4_5(c.onSurface, c.surface, "正文 / 卡片")
        assertAtLeast4_5(c.onBackground, c.background, "正文 / 画布")
        assertAtLeast4_5(c.onPrimary, c.primary, "按钮字 / 主色")
        assertAtLeast4_5(c.onDanger, c.danger, "按钮字 / 危险色")
        assertAtLeast4_5(c.warning, c.background, "警告色 / 画布")
        assertAtLeast4_5(c.secondary, c.background, "次要强调色 / 画布")
    }

    @Test
    fun lightAndDarkAreDifferentPalettesNotOneDimmed() {
        assertTrue(light.colors.background != dark.colors.background)
        assertTrue(light.colors.primary != dark.colors.primary)
        // 亮色画布必须比它的正文亮；暗色反过来。
        assertTrue(
            light.colors.background.luminance() > light.colors.onBackground.luminance(),
            "亮色主题：画布亮、字深",
        )
        assertTrue(
            dark.colors.background.luminance() < dark.colors.onBackground.luminance(),
            "暗色主题：画布深、字亮",
        )
    }

    @Test
    fun dividerIsTranslucentSoItSitsOnAnySurface() {
        assertTrue(light.colors.divider.alpha in 0f..1f)
        assertTrue(light.colors.divider.alpha < 1f)
        assertTrue(dark.colors.divider.alpha in 0f..1f)
        assertTrue(dark.colors.divider.alpha < 1f)
    }

    private fun assertAtLeast4_5(foreground: Color, background: Color, label: String) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(ratio >= 4.5, "$label 只有 ${"%.2f".format(ratio)}:1，低于 4.5:1")
    }
}
