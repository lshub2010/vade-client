package vade.ui.ds.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 玻璃能力探测的降级开关。
 *
 * `isBackdropSupported()` 的契约是「探测失败收敛到 false，绝不把异常冒进组合」。
 * 这里通过 `internal` 的测试缝把两条分支都走一遍（不支持 → 纯色降级路径可被执行），
 * 并用 `try/finally` 还原，避免污染同一 JVM 里的其它测试。
 */
class BackdropSupportTest {

    @Test
    fun overrideForcesTheDegradedPath() {
        withOverride(false) {
            assertFalse(isBackdropSupported(), "override=false 时必须走纯色 + 边框降级")
        }
    }

    @Test
    fun overrideForcesTheGlassPath() {
        withOverride(true) {
            assertTrue(isBackdropSupported())
        }
    }

    @Test
    fun clearingTheOverrideRestoresPlatformDetection() {
        withOverride(null) {
            // Desktop actual 走 Skiko 的 isRenderEffectSupported()；具体值随宿主环境变，
            // 这里只要求调用不抛、且结果与平台探测一致。
            val detected = runCatching { platformBackdropSupported() }.getOrDefault(false)
            assertTrue(isBackdropSupported() == detected)
        }
    }

    private inline fun withOverride(value: Boolean?, body: () -> Unit) {
        val previous = backdropSupportOverride
        backdropSupportOverride = value
        try {
            body()
        } finally {
            backdropSupportOverride = previous
        }
    }
}
