package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * [bindWithFreshFlow] 的 stage 标注验收 —— 特别是**设备密钥生成失败**那一条。
 *
 * ## 要钉住的缺陷
 *
 * [AdminBindCrypto.generateDeviceKeyPair] 跑在 `flow.bind(...)` 的参数求值阶段，早于任何一个
 * 请求。它以前直接写在那张实参表里，抛错时异常从 [bindWithFreshFlow] 穿出去，落到页面的泛用
 * `catch (Throwable)`（`AdminBindPage.submit`），被标成
 * [BindError.Network.Stage.AfterBindSent]：用户看到「结果未知 / 请求已经发出去了 / 别直接重试，
 * 先去管理面确认」，还拿到一条中断回执 —— 而实际上**一个请求都没发**。
 *
 * 所以这里断言三件事，缺一不可：
 *  1. `stage == BeforeBind`（重试安全）；
 *  2. mock core **一次都没被调用**（光看 stage 证明不了这一点）；
 *  3. 文案说得清「是本机密钥的问题」，并保留底层 `require(...)` 的原因。
 *
 * ## 为什么不测 `AdminBindPage` 本身
 *
 * 那个文件是 Compose 组合，在 JVM 单测里跑不起来。`bindWithFreshFlow` 因此挪进了
 * `admin/AdminBindFlow.kt`（它本来就不依赖 Compose），页面只留一行默认值引用 —— 缺陷所在
 * 的代码现在真的能被执行到。
 */
class AdminBindAttemptTest {

    /** 表单校验通过后的计划；字段值只要形态合法，本文件的用例都不会真的走到 core。 */
    private val plan = AdminBindPlan.Ready(
        host = "127.0.0.1:8444",
        ticket = "ABCD2345EFGH6789JKLM2345PQ",
        password = "correct-horse-battery-staple",
        expectedFp8 = null,
        scheme = "http",
    )

    /**
     * 一个「只要被敲门就炸」的假 core。
     *
     * 不返回任何响应：这些用例要么不该发请求（密钥生成失败），要么发出去就算数（第一跳可达）。
     * 用 AssertionError 而不是 IOException 是为了让「不该发生的请求」在日志里显眼 —— 它会被
     * [AdminBindFlow] 当成传输失败收下，所以断言落在 [requests] 上。
     */
    private class CountingCore {
        var requests = 0

        fun flow(): AdminBindFlow {
            val engine = MockEngine { request ->
                requests++
                throw AssertionError("这一跳不该被调用：${request.url.encodedPath}")
            }
            return AdminBindFlow(http = HttpClient(engine))
        }
    }

    // ---------------------------------------------------- P2-4：密钥生成失败

    /**
     * `require(...)` 抛 `IllegalArgumentException` 的真实形态：**一个字节都没发**。
     *
     * 这条是 P2-4 的回归钉子。把 `generateDeviceKeyPair()` 挪回 `flow.bind(...)` 的实参里，
     * [requests] 会变成 1、`stage` 会变成 `AfterBindSent`、文案里也没有「无法生成本机密钥」——
     * 三处断言同时红。
     */
    @Test
    fun aKeyGenerationFailureIsBeforeBindAndSendsNoRequest() = runBlocking {
        val core = CountingCore()
        val result = bindWithFreshFlow(
            plan = plan,
            generateDeviceKeyPair = {
                // `generateDeviceKeyPair` 里 `require(publicKeyRaw.size == 65)` 的原话。
                throw IllegalArgumentException(
                    "P-256 public key must be a 65-byte uncompressed point, got 42B",
                )
            },
            openFlow = { core.flow() },
        )

        val failure = assertIs<BindResult.Failure>(result, "密钥生成失败也得给出 BindResult")
        val network = assertIs<BindError.Network>(failure.error)

        assertEquals(
            BindError.Network.Stage.BeforeBind,
            network.stage,
            "密钥在第一个请求之前生成：标 AfterBindSent 会让用户拿到「结果未知」的回执，去管理面" +
                "删一台根本不存在的设备",
        )
        assertEquals(0, core.requests, "一个请求都不该发出去")

        // 文案：说清是本机的密钥，并且留住底层原因（否则排障只能靠猜）。
        assertTrue(
            network.message.startsWith("无法生成本机密钥"),
            "要说清这是本机密钥的问题，与网络 / core 无关：${network.message}",
        )
        assertTrue(
            network.message.contains("65-byte uncompressed point"),
            "底层 require 的原因要留着：${network.message}",
        )

        // 页面上的三段话：不是「已发出」，也不是「没收到回复」；下一步必须允许重试。
        assertEquals("绑定没有成功", adminBindErrorSectionLabel(network))
        val headline = adminBindErrorHeadline(network)
        assertFalse(headline.contains("没收到回复"), "没有请求发出去，不许说「没收到回复」：$headline")
        val nextStep = adminBindErrorNextStep(network)
        assertTrue(nextStep.contains("重试"), "这一跳重试是安全的：$nextStep")
    }

    /** 底层异常没有 message（`require` 之外的来源）时也得是一句人话，不能把 `null` 拼进去。 */
    @Test
    fun aKeyGenerationFailureWithoutAReasonStillReadsLikeASentence() {
        assertEquals("无法生成本机密钥", deviceKeyFailureMessage(RuntimeException()))
        assertEquals("无法生成本机密钥", deviceKeyFailureMessage(RuntimeException("   ")))
        assertEquals(
            "无法生成本机密钥：provider 不可用",
            deviceKeyFailureMessage(IllegalStateException("  provider 不可用  ")),
        )
    }

    /** 密钥生成成功时照常走第一跳 —— 保证上面那条不是靠「什么都不做」通过的。 */
    @Test
    fun aSuccessfulKeyGenerationStillReachesTheFirstHop() = runBlocking {
        val core = CountingCore()
        bindWithFreshFlow(plan = plan, openFlow = { core.flow() })

        assertEquals(1, core.requests, "密钥生成成功就该照常发 `/admin/bind/info`")
    }
}
