package vade.ui.destinations

import androidx.compose.runtime.CompositionLocalProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import vade.ui.skin.BottomBarStyle
import vade.ui.skin.LocalSkin
import vade.ui.admin.AdminClient
import vade.ui.admin.HttpAdminApi
import vade.ui.skin.material.MaterialSkin

/**
 * 0.2.0 B5 · 技能页 / 记忆页的**导航可达性**测试。
 *
 * 为什么要有这组测试：B1~B4 把三个页面的功能和测试都写完了，但组合根从来没创建过
 * `AdminApi`，`grep -rn "AdminApi" composeApp/src/ | grep -v ui/admin/` 零命中 ——
 * 结果是「代码在盘、CI 全绿、用户点不到」。这组测试钉住的就是那根线：
 *
 *  1. 入口**在**「我的」页里（不是第五个 tab，D87/FR-8.77 禁止第五个）；
 *  2. 点入口能打开子页（`SkillsScreen` / `MemoryScreen` 真的被组合）；
 *  3. 没有凭据时进去看到的是**诚实的未授权文案**，不是白屏、不是假数据；
 *  4. 返回能回到「我的」页（子页与主列不共存）。
 *
 * 本机不能跑 Gradle，这组测试由 CI 真跑（`client` job）。
 */
@OptIn(ExperimentalTestApi::class)
class ProfileAdminSubpagesTest {

    /**
     * 未授权态：`adminApi = null` 时组合根会退化成「空 token」的 `HttpAdminApi`，
     * `AdminClient.request` 对空 token 直接返回 `Unauthorized`（一个请求都不发），
     * 页面渲染 `SKILLS_UNAUTHORIZED_TEXT` / `MEMORY_UNAUTHORIZED_TEXT`。
     */
    @Test
    fun adminSubpageEntriesAreReachableFromProfile() = runComposeUiTest {
        setProfile()

        // 入口存在且在「其它」卡里。
        onNodeWithText("技能").performScrollTo().assertIsDisplayed()
        onNodeWithText("记忆").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun skillsEntryOpensTheSkillsSubpage() = runComposeUiTest {
        setProfile()

        onNodeWithText("技能").performScrollTo().performClick()

        // 子页真的被组合了：点完之后树上**同时**有入口和子页标题两个「技能」，
        // 而点之前只有一个。这个「变多」本身就是「子页打开了」的证据。
        assertEquals(
            2,
            onAllNodesWithText("技能").fetchSemanticsNodes().size,
            "点开技能子页后应有入口 + 子页标题两个「技能」",
        )
        onNodeWithTag(SKILLS_ERROR_TAG).assertIsDisplayed()
        onNodeWithText(SKILLS_UNAUTHORIZED_TEXT).assertIsDisplayed()
    }

    @Test
    fun memoryEntryOpensTheMemorySubpage() = runComposeUiTest {
        setProfile()

        onNodeWithText("记忆").performScrollTo().performClick()

        assertEquals(
            2,
            onAllNodesWithText("记忆").fetchSemanticsNodes().size,
            "点开记忆子页后应有入口 + 子页标题两个「记忆」",
        )
        onNodeWithTag(MEMORY_ERROR_TAG).assertIsDisplayed()
        onNodeWithText(MEMORY_UNAUTHORIZED_TEXT).assertIsDisplayed()
    }

    @Test
    fun backReturnsToProfileAndClosesTheSubpage() = runComposeUiTest {
        setProfile()

        onNodeWithText("技能").performScrollTo().performClick()
        onNodeWithTag(SKILLS_ERROR_TAG).assertIsDisplayed()

        onNodeWithText("返回").performClick()

        // 子页关掉后，未授权卡不在树上；「我的」页的入口还在。
        assertEquals(
            0,
            onAllNodesWithText(SKILLS_UNAUTHORIZED_TEXT).fetchSemanticsNodes().size,
            "返回后技能子页必须离开组合",
        )
        onNodeWithText("技能").performScrollTo().assertIsDisplayed()
    }

    /**
     * D87/FR-8.77 的硬契约：主目的地**恒为四个**，第五个入口是缺陷。
     *
     * 这组入口刻意做成「我的」下面的子页而不是 tab —— 这条断言防的就是后人
     * 「顺手加个 tab 更方便」。
     */
    @Test
    fun theAdminPagesAreNotAFifthPrimaryDestination() {
        assertEquals(
            listOf("sessions", "activity", "capabilities", "me"),
            Destination.entries.map { it.id },
            "主目的地必须恰好是这四个（D87/FR-8.77），技能/记忆只能是「我的」的子页",
        )
        assertTrue(
            Destination.entries.none { it.label == "技能" || it.label == "记忆" },
            "技能/记忆不得成为主目的地",
        )
    }


    /**
     * 「没有凭据 ⇒ 一个请求都不发」是这一棒在 PR 里写下的承诺，必须由测试撑着。
     *
     * 用一个**会计数**的 `MockEngine` 注入 `adminApi`：如果 `AdminClient` 真去发请求，
     * 计数会变；它是 `token ?: return Unauthorized`（`AdminClient.kt:121-122`），
     * 所以计数必须停在 0。
     *
     * 审计指出这条断言原先缺失（只断言了文案），补上。
     */
    @Test
    fun noCredentialMeansZeroNetworkRequests() = runComposeUiTest {
        var requests = 0
        val countingApi = HttpAdminApi(
            AdminClient(
                baseUrl = "http://127.0.0.1:8444",
                tokenProvider = { null },
                http = HttpClient(
                    MockEngine { _ ->
                        requests += 1
                        respond("{}", HttpStatusCode.OK)
                    },
                ),
            ),
        )

        setContent {
            CompositionLocalProvider(LocalSkin provides MaterialSkin()) {
                ProfileScreen(
                    skinId = "material",
                    barStyle = BottomBarStyle.Fixed,
                    containerLabel = "test",
                    onSkinChange = {},
                    onBarChange = {},
                    adminApi = countingApi,
                )
            }
        }
        waitForIdle()

        onNodeWithText("技能").performScrollTo().performClick()
        waitForIdle()

        onNodeWithText(SKILLS_UNAUTHORIZED_TEXT).assertIsDisplayed()
        assertEquals(0, requests, "空 token 时不得发出任何请求")
    }

    /**
     * 「我的」页需要 `LocalSkin` 与三个必填回调；测试里用 `MaterialSkin` 与空回调，
     * 与 `CoreSwitchUiTest.setProfile()` 完全同形（同一套壳，不另造一个）。
     */
    private fun ComposeUiTest.setProfile() {
        setContent {
            CompositionLocalProvider(LocalSkin provides MaterialSkin()) {
                ProfileScreen(
                    skinId = "material",
                    barStyle = BottomBarStyle.Fixed,
                    containerLabel = "test",
                    onSkinChange = {},
                    onBarChange = {},
                )
            }
        }
        waitForIdle()
    }
}
