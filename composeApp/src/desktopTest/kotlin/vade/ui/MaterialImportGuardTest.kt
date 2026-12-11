package vade.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The two C-09 guard rails from the task book §T2, in a form that actually fails:
 *
 * 1. business pages (`destinations/`, `shell/`) never import a concrete toolkit — they
 *    only talk to `Skin`, so a `miuix`/`glass` skin can replace `material` without
 *    touching them;
 * 2. `Skin.kt` keeps exactly twelve components — eleven frozen by AMEND-22 / D93 plus
 *    the twelfth (`SendOrb`) added by RFC-0011; a thirteenth one breaks the parallel
 *    boundary again and must go through its own RFC first.
 */
class MaterialImportGuardTest {

    private fun moduleDir() = File(".").absoluteFile

    @Test
    fun businessPagesDoNotImportMaterial3() {
        // 重构后旧 destinations/shell 已删，业务页面全在 ds/ app/ pages/ 下。
        // 新架构**允许**直接用 miuix（皮肤抽象层已拆掉），所以这条只禁 material3。
        val root = File(moduleDir(), "src/commonMain/kotlin/vade/ui")
        val offenders = mutableListOf<String>()
        for (dir in listOf("app", "pages")) {
            val packageDir = File(root, dir)
            assertTrue(packageDir.isDirectory, "missing ${packageDir.path} — test must run from ui/composeApp")
            packageDir.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
                val text = file.readText()
                // 只匹配 import 行：`pages/chat/ChatText.kt` 在 KDoc 里点名了这个包
                // （说明「不许 import 它」），裸 contains 会把它当违规 —— 实测踩过一次。
                if (Regex("""(?m)^\s*import\s+androidx\.compose\.material3\b""").containsMatchIn(text)) {
                    offenders += "${file.name} imports androidx.compose.material3"
                }
            }
        }
        assertTrue(offenders.isEmpty(), "pages must use VadeDesign + miuix, never material3: $offenders")
    }

    // skinContractHasExactlyTwelveComponents 已删除：第 7 棒拆掉了 Skin 抽象层，
    // ui/skin/Skin.kt 不复存在，十二组件契约随之作废。新 UI 直接组合 miuix + VadeDesign，
    // 不再有「组件数量上限」这个概念 —— 保留这条断言只会测一个不存在的文件。

    /**
     * The new UI (`ds/` + `app/` + `pages/`) is built on the design-system tokens
     * (`VadeDesign`) and miuix primitives — never on `material3`. The old guard above
     * only watches the legacy `destinations/` / `shell/` packages, so a fresh
     * `import androidx.compose.material3.*` in the new tree would have slipped through.
     *
     * Matches import statements only (not comments): `pages/chat/ChatText.kt` documents
     * the rule by naming the package in prose, and a raw `contains` would flag it.
     */
    @Test
    fun newUiPackagesDoNotImportMaterial3() {
        val root = File(moduleDir(), "src/commonMain/kotlin/vade/ui")
        val material3Import = Regex("""(?m)^\s*import\s+androidx\.compose\.material3\b""")
        val offenders = mutableListOf<String>()
        for (dir in listOf("ds", "app", "pages")) {
            val packageDir = File(root, dir)
            assertTrue(packageDir.isDirectory, "missing ${packageDir.path} — run from ui/composeApp")
            packageDir.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
                if (material3Import.containsMatchIn(file.readText())) {
                    offenders += "${file.relativeTo(root).path} imports androidx.compose.material3"
                }
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "new UI must use VadeDesign tokens + miuix primitives, never material3: $offenders",
        )
    }
}
