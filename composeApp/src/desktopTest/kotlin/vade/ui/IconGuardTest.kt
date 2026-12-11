package vade.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import vade.ui.icon.GlyphLiteralScan

/**
 * w2-icons 防回退守卫（docs/visual-language.md §3：图标必须是矢量 —— 不许字符字形、
 * 不许汉字当图标、不许 emoji）。
 *
 * 这条守卫**两次失效，两次都还是绿的**，所以现在的写法刻意做了两件事：
 *  - **扫描域**：整个 `commonMain/kotlin`（当前只有 `vade/ui` 一棵子树），不排除任何子目录。
 *    第一次失效就是把 `icon|shell|skin` 排除掉了 —— 被排除的目录等于没有保护。
 *  - **匹配形态**：不再手写「一条正则匹配 `Text("X")`」。字面量由
 *    [GlyphLiteralScan] 词法扫描摘出（剔注释、按行号定位），再由运行期拼出来的
 *    `^[<词表>]{1,4}$` 判类，于是 `skin.Button("×")`、
 *    `glyph = if (..) "▸" else "◂"`、`text = item.glyph ?: "•"`、跨行 `Text(\n "←"\n)`
 *    一视同仁。匹配器自身有独立自测（`GlyphLiteralScanTest`），把它改弱必红。
 *
 * 白名单（[allowed]）只在「本棒无权改、且另一棒正在改该文件」时使用，**必须写理由**；
 * 条目若对不上任何 offender 会被报成 stale，强制删除（白名单不许永久静默）。
 */
class IconGuardTest {

    /** 扫描域根：全部 commonMain 源码。 */
    private fun commonMainDir() = File("src/commonMain/kotlin")

    /** Module dir: Gradle runs desktopTest with the composeApp module as working dir. */
    private fun uiDir() = File(commonMainDir(), "vade/ui")

    /**
     * 行内白名单。
     *
     * g-glyph-clear：4 处符号存量（`AppShell` 的 `▸`/`◂`/`×`、`FloatingBottomBar` 的 `•`）
     * 与 4 处汉字图标（`Destination.glyph` 的 `话`/`活`/`能`/`我`）**都已从源码删除**，
     * 所以符号那条清单是空的。
     *
     * 剩下的 6 条全是**单汉字字面量但确实不是图标**的展示页/探针文案：每条写清它渲在
     * 哪里、为什么不是图标、以及什么时候该复查。删掉文案或行号漂移 → 报 stale → 强制清理。
     */
    private val allowed: List<GlyphLiteralScan.Allow> = listOf(
        // 第 7 棒删掉了旧 UI（skin/ demo/ shell/ destinations/），白名单里原本登记的五条
        // 全部指向已删文件，一并清空。新 UI 的字符图标违规应当**零容忍**——
        // 有新增 offender 就改源码换矢量图标，而不是往这里加一行。
    )

    @Test
    fun noCharacterIconTextLiterals() {
        val root = commonMainDir()
        assertTrue(root.isDirectory, "commonMain 不在预期位置：${root.absolutePath}")
        val result = GlyphLiteralScan.scan(root, allowed)
        assertTrue(
            result.staleAllows.isEmpty(),
            "白名单已失效（字面量改掉或行号漂移），必须删掉这些条目：${result.staleAllows}",
        )
        assertTrue(
            result.offenders.isEmpty(),
            buildString {
                appendLine("字符/汉字当图标回退（图标必须用 vade.ui.icon.VadeIcons + VadeIcon，docs/visual-language.md §3）：")
                result.offenders.forEach { appendLine("  " + it.render()) }
                appendLine("共 ${result.offenders.size} 处。")
                appendLine("若确是文字标签（展示页说明、按钮文案），在 IconGuardTest.allowed 追加并写理由：")
                result.offenders.forEach {
                    appendLine("    GlyphLiteralScan.Allow(\"${it.path}\", ${it.line}, \"${it.glyph}\", \"为什么它不是图标\"),")
                }
            },
        )
    }

    @Test
    fun businessCodeDoesNotImportTablerDirectly() {
        // The Tabler namespace may only appear inside vade/ui/icon (VadeIcons is the seam).
        // 扫描域同上面一样是整个 commonMain；这里排除 icon/ 是有意的落点，不是漏扫。
        val root = commonMainDir()
        val iconDir = File(uiDir(), "icon")
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.startsWith(iconDir) }
            .filter { it.readText().contains("com.composables.icons.tabler") }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .sorted()
            .toList()
        assertTrue(
            offenders.isEmpty(),
            "业务代码不得直接 import Tabler：$offenders（必须经 vade.ui.icon.VadeIcons）",
        )
    }

    @Test
    fun navigationTabsCarryVectorIcons() {
        // 第 7 棒删掉了 destinations/Destinations.kt，导航定义搬到 app/AppNavigation.kt。
        // 断言不变：四个 tab 的图标必须是 ImageVector，不能退回汉字/字符。
        val file = File(uiDir(), "app/AppNavigation.kt")
        assertTrue(file.isFile, "AppNavigation.kt 不在预期位置：${file.path}")
        val text = file.readText()

        assertTrue(
            text.contains("VadeIcons."),
            "VadeAppTabs 必须用 VadeIcons 的矢量图标（不能退回汉字/字符）",
        )
        assertTrue(
            !text.contains(Regex("""\bval glyph\b""")),
            "AppNavigation 不得出现 glyph 字段——导航图标只走 ImageVector + VadeIcon",
        )
        // 四个 tab 一个不能少：会话 / 活动 / 能力 / 我的
        for (title in listOf("会话", "活动", "能力", "我的")) {
            assertTrue(text.contains("\"$title\""), "VadeAppTabs 缺少「$title」这个 tab")
        }
    }

    @Test
    fun vadeIconsExposesAtLeast20Vectors() {
        val file = File(uiDir(), "icon/VadeIcons.kt")
        assertTrue(file.isFile, "VadeIcons.kt 不在预期位置：${file.path}")
        val count = Regex("""val \w+: ImageVector""").findAll(file.readText()).count()
        assertTrue(
            count >= 20,
            "VadeIcons 公开矢量不足 20（当前 $count）——图标词表被删减了",
        )
    }

    /**
     * 白名单本体，供 `GlyphClearTest.wholeTreeScanFindsOnlyTheAllowlistedDemoLabels` 复核
     * 「全仓 offender 恰好等于白名单那 6 条」时复用同一份——两份清单一定会漂，守卫就又有缝了。
     */
    internal fun allowList(): List<GlyphLiteralScan.Allow> = allowed
}
