# A0 契约覆盖守卫（VadeContractCoverageGuardTest）审查

分支 `tmp/a0-arch` @ `cf8a181`，基线 `bdad681`。审查方式：只读（读源码、读已生成 XML 报告、读 `/tmp/*.log`），未跑 Gradle。

## 结论（先给答案）

**这 3 条不是 A0 拆分引入的缺陷，是纯环境性失败，且它们在基线就已经是红的。**
守卫既没有「瞎」（它没有静默通过——缺文件时 loud-fail 在 `VadeContractCoverageGuardTest.kt:46-49`），也没有因为拆分而改变读取路径（测试文件 100% rename，字节相同）。**守卫本身不需要为这 3 条红做任何调整。**

但审查过程中发现 **A0 真正引入的问题不是守卫变红，而是守卫（连同 1045 条测试）在拆分后彻底退出了 CI** —— 见 `blocking_issues` 第 1、2 条。

---

passed: false

blocking_issues:
  - `.github/workflows/ci.yml:61` + `core/build.gradle.kts`（全文件）—— 触发条件：任何 PR / push 到 main。CI 只跑 `gradle :composeApp:desktopTest`，拆分后 `:composeApp` 只剩 330 条测试（实测 `composeApp/src/desktopTest` 行首 `@Test` = 330，`core/src/desktopTest` = 1045），CI 里没有任何 `:core:desktopTest` 步骤（`grep -n "gradle " .github/workflows/*.yml` 只出 `:composeApp:desktopTest` / `:composeApp:compileKotlinWasmJs` / `:composeApp:assembleDebug` / release 的 4 条 `:composeApp:*`）。用户可见后果：**76% 的测试（1045/1375）在合并后不再被任何 CI 执行**，其中就包含本次审查的 3 条契约覆盖守卫本身——它们从此永远不会在 CI 里跑，契约漂移（「33 vs 34」那类回归）重新变成无人防守。这不是「守卫变红」，是「守卫被移出防线」，比红更危险。
  - `.github/workflows/ci.yml:123`（`gradle :composeApp:assembleDebug`）、`.github/workflows/ci.yml:132`（`path: composeApp/build/outputs/apk/debug/*.apk`）、`.github/workflows/release.yml:95`、`.github/workflows/release.yml:123`（`$apk = "composeApp/build/outputs/apk/debug/composeApp-debug.apk"`）—— 触发条件：CI 的 android job 或 release 流水线。`composeApp` 现在只应用 `id("com.android.kotlin.multiplatform.library")`（`composeApp/build.gradle.kts:22`），`com.android.application` 已移到 `:androidApp`（`androidApp/build.gradle.kts:11`），KMP library 不可能产出 APK。证据：`composeApp/build/outputs/apk/debug/composeApp-debug.apk` 的 mtime 是 `2026-12-12 21:53:18`（27,170,091 字节），早于拆分提交 `0b07e1f`（`2026-12-12 22:56:45`），是拆分前的残留；真正的产物是 `androidApp/build/outputs/apk/debug/androidApp-debug.apk`（`23:18:43`，27,120,939 字节）。`grep -n "composeApp:assembleDebug" /tmp/build1.log /tmp/build2.log /tmp/build3.log /tmp/coretest3.log` → 0 命中，说明拆分后从未验证过这条 CI 命令。用户可见后果：CI android job 失败，或 `if-no-files-found: error` 直接报错；release 流水线打包一个不存在的路径。**这条不在守卫范围内，是追查过程中顺手核到的，但它会挡合并。**

nonblocking_issues:
  - `core/build.gradle.kts:97-106` 对比 `composeApp/build.gradle.kts:38-63` —— 触发条件：本地在没有 `contracts/vade` 的 checkout 上跑 `:core:desktopTest`。`tasks.withType<Test>` 块在 `core` 里只剩 `vade.excludeModulePageE2E` 过滤和 `testLogging`，**没有** `systemProperty("vade.src.root", …)`，也**没有** `inputs.dir(...)`；`composeApp` 侧保留了这两项（`composeApp/build.gradle.kts:54`、`:62`）。后果：`vade.src.root` 现在只对 `composeApp` 的测试生效（唯一消费者是 `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminUnauthorizedTextTest.kt:58`，它留在了 composeApp，所以功能没坏），但 `core` 缺 `inputs.dir` 意味着 `core` 的 Test 任务没有任何源码文本输入声明。当前 `core` 里没有读源码文本的测试，所以不是活缺陷；一旦有人把 `EntrySourceRememberPinTest` 那类源码扫描测试搬进 `core`，就会踩到「只改注释 → build cache 复用 PASS → 守卫空转」的坑（`composeApp/build.gradle.kts:55-60` 的注释正好在讲这个事故形态）。
  - `core/src/desktopTest/kotlin/vade/ui/protocol/VadeContractCoverageGuardTest.kt:39-50` —— 触发条件：契约文件变更但源码不变，且 `org.gradle.caching=true`（`gradle.properties:12`）。守卫在**运行期**用 `user.dir` 向上走 8 层找 `contracts/vade/schema/<name>`，但 `contracts/` 从未被声明为任何 Test 任务的输入（`grep -rn "contracts" --include="*.gradle.kts" .` 只命中两处注释）。后果：CI 上（submodule 存在、守卫真跑并 PASS）产出的 cache entry，key 里不含 `contracts/` 的字节，本地在 submodule 未 checkout 的 checkout 上可能直接复用那个 PASS——守卫静默空转。**这是基线就有的老问题，不是 A0 引入的**，但既然拆模块已经把测试搬了家，建议顺手一起修。
  - `batch-results/a0-arch.md:171-176` —— A0 报告自认还有 2 条拆分结构性失败未处理：`CommonMainPlatformGuardTest` 的 `assertTrue(scanned > 100)`（`composeApp/src/desktopTest/kotlin/vade/ui/CommonMainPlatformGuardTest.kt:52`，拆分后 `composeApp/src/commonMain` 只剩 66 个 .kt，`core/src/commonMain` 有 90 个，阈值必然红）和 `EntrySourceRememberPinTest.platformEntriesDelegateToVadeAppWithoutBuildingTheirOwnSource`（`composeApp/src/desktopTest/kotlin/vade/ui/EntrySourceRememberPinTest.kt:50` 读 `androidMain/kotlin/vade/ui/MainActivity.kt`，该文件现在在 `androidApp/src/main/kotlin/vade/ui/MainActivity.kt`）。后果：本轮 `:composeApp:desktopTest` 没跑，这两条红的实际状态未经证实；A0 报告已如实披露，但它意味着「测试总数守恒 1376」这个判据只在**文件/注解层面**守恒，**可执行性**没有守恒。

evidence:
  - **这 3 条在基线就是红的（决定性证据）**。`/tmp/baseline-test.log` 是基线 `:composeApp:desktopTest` 的完整日志，第 502 行 `1375 tests completed, 13 failed, 1 skipped`，13 条失败清单里包含全部 3 条：
    ```
    484:VadeContractCoverageGuardTest[desktop] > everyEventsJsonTopicIsHandledByTheClient[desktop] FAILED
    485:    java.lang.IllegalStateException: contracts/vade/schema/events.json not found walking up from
          /root/HermesWorkspace/vade-client-wt/a0-arch/composeApp — the contracts/vade submodule is not
          checked out (bash tools/setup-contracts.sh)
    486:        at …VadeContractCoverageGuardTest.contractSchemaFile(VadeContractCoverageGuardTest.kt:47)
    490:VadeContractCoverageGuardTest[desktop] > everyUiToCoreContractMethodHasAClientCodec[desktop] FAILED
    491:    java.lang.IllegalStateException: contracts/vade/schema/rpc.json not found walking up from …/composeApp
    496:VadeContractCoverageGuardTest[desktop] > coverageGuardDiffFlagsExactlyTheMissingMethod[desktop] FAILED
    497:    java.lang.IllegalStateException: contracts/vade/schema/rpc.json not found walking up from …/composeApp
    ```
    对比 HEAD 侧 `/tmp/verify-coretest.log:259-275` 与 `core/build/test-results/desktopTest/TEST-vade.ui.protocol.VadeContractCoverageGuardTest.xml`：**同一个异常类、同一句消息、同样 3 个栈帧行号（47 / 54 / 71）、同一批调用点（84 / 112 / 129）**，唯一差异是 `user.dir` 从 `…/composeApp` 变成 `…/core`。这不是新失败，是同一失败换了目录。
  - **基线 13 → 本轮 12 的差 1 已对上**。13 条里 `ComposerInsetsTest > desktopWindowActualsReadZeroAndComposerPaddingStays16dp` 属于「headless AWT」类，该文件拆分后仍在 `composeApp/src/desktopTest/kotlin/vade/ui/chat/ComposerInsetsTest.kt`，本轮没跑 `:composeApp:desktopTest`，所以没进 core 的 12 条。其余 12 条（5×RealCoreE2E + 1×RealCoreRestartSnapshot + 2×CoreBootDiagnostics + 1×SessionSummaryMetaFields + 3×ContractCoverageGuard）与本轮 core 的 12 条逐一对应。`grep -c "FAILED$" /tmp/verify-coretest.log` = 13（12 条用例 + 1 条 `> Task :core:desktopTest FAILED`）。
  - **守卫源码零改动，是 100% rename**。`git diff -M --summary bdad681..HEAD -- '*VadeContractCoverageGuardTest.kt'` → `rename {composeApp => core}/src/desktopTest/kotlin/vade/ui/protocol/VadeContractCoverageGuardTest.kt (100%)`。`git show bdad681:composeApp/src/…/VadeContractCoverageGuardTest.kt` 与 HEAD 版本 `diff -u` → 无差异（`IDENTICAL`）。**拆分没碰守卫一个字节**，因此不可能「改坏守卫的读取逻辑」。
  - **守卫读什么（逐行）**：`VadeContractCoverageGuardTest.kt:39-50` `contractSchemaFile(name)` —— 从 `System.getProperty("user.dir")` 起向上最多 8 层拼 `contracts/vade/schema/<name>`，`isFile` 即返回；找不到就 `error(...)`（`:46-49`）。不读 classpath、不读 `vade.src.root`、不扫源码目录。契约侧：`:53-62` 读 `rpc.json` 的 `directions.ui_to_core` 的 keys；`:70-78` 读 `events.json` 的 `events` 的 keys 并剔除带 `enum` 的行（`turn.state`）。客户端侧：`:92` `VadeMethod.entries.map { it.wire }`（定义在 `core/src/commonMain/kotlin/vade/ui/protocol/VadeClient.kt:156`）、`:133` `VADE_EVENT_TYPES`（定义在 `core/src/commonMain/kotlin/vade/ui/protocol/VadeEvents.kt:1211`）。两个符号都随协议层搬进了 `core`，与守卫同模块，**没有跨模块可见性问题**。
  - **失败的真实原因：submodule 未 checkout**。`git submodule status` → `-83c227ac687de98ed5d6b37622975e42f1bdefce contracts/vade`（前缀 `-` = 未初始化）。`ls -la contracts/vade/` → 空目录（只有 `.` 和 `..`）。`ls contracts/vade/schema/` → `No such file or directory`。`find . -name "rpc.json" -o -name "events.json"` → 0 命中。`.gitmodules` 声明 `[submodule "contracts/vade"] path = contracts/vade`，`git ls-tree bdad681 contracts/` 与 `git ls-tree HEAD contracts/` 都是同一 gitlink `83c227a`，**拆分没动 submodule 指针**。主仓 `/root/HermesWorkspace/vade-client` 的 `contracts/vade/schema/` 同样不存在，即这台机器上任何 worktree 都没有契约文件。
  - **向上走 8 层足够，路径深度不是原因**。从 `/root/HermesWorkspace/vade-client-wt/a0-arch/core` 逐层检查 `contracts/vade/schema/rpc.json` 是否存在：第 0 层 core、第 1 层 `a0-arch`（真正的 repo 根）——只要 submodule 检出，第 1 层就命中。基线时从 `…/a0-arch/composeApp` 出发同样在第 1 层命中。**拆分前后深度都是 1，等价**。
  - **拆分是否动了守卫依赖的东西：没动**。`git diff --stat bdad681..HEAD -- '*.gradle.kts' '*.gradle' 'gradle.properties' 'settings.gradle.kts'` → 只涉及 `androidApp/build.gradle.kts`(+54) / `build.gradle.kts`(+4) / `composeApp/build.gradle.kts`(100) / `core/build.gradle.kts`(+106) / `gradle.properties`(13) / `settings.gradle.kts`(+2)。`composeApp/build.gradle.kts` 里 `systemProperty("vade.src.root", …)` 与 `inputs.dir(vadeUnauthorizedTextSources)` 在基线与 HEAD 位置一致（基线 `:53`/`:61`，HEAD `:54`/`:62`，中间只插了一行注释）；**两版都没有任何 `contracts` 的输入声明**（基线 `git show bdad681:composeApp/build.gradle.kts | grep -n contracts` 只命中 `:190` 一句注释）。`git diff --stat bdad681..HEAD -- .github/` → 空，**CI 文件一行没改**。
  - **守卫没有「瞎」**。`core/build/test-results/desktopTest/TEST-vade.ui.protocol.VadeContractCoverageGuardTest.xml` 的 3 个 `<testcase>` 全部是 `<failure>`，`tests="3" skipped="0" failures="3" errors="0"`，异常消息就是 `contracts/vade/schema/{rpc,events}.json not found walking up from …/core — the contracts/vade submodule is not checked out`。守卫在缺契约时**大声失败**而不是静默通过，`VadeContractCoverageGuardTest.kt:36-37` 的注释也明确这是设计意图。它的保护能力在源码层面完好。
  - **`shots/` 里的绿报告是 2026-11-14 的 Windows 快照，不能当基线证据**。`git show bdad681:shots/g-e2e-budget2/xml/load-full/TEST-vade.ui.protocol.VadeContractCoverageGuardTest.xml` 与 HEAD 版本 md5 完全相同（`f970dec85b7f4c81bb44ed8a2444e42a`），`timestamp="2026-11-14T22:07:38"`、`hostname="WIN-SOHFNBA79AT"`、`failures="0"` —— 那是另一台 Windows 机器、submodule 已检出的历史快照，`git ls-tree HEAD` 里仍然保留着，与本次 Linux 容器的失败无关。若拿它当「基线是绿的」依据会得出相反的错误结论。
  - **测试总数守恒的真实口径**。`grep -rho "^\s*@Test" core/src/desktopTest` = 1045，`composeApp/src/desktopTest` = 330，合计 1375 = 基线 1375；core 的 XML 汇总 `tests=1045`（85 个 XML 文件），composeApp 的 XML 汇总 `tests=1375`（123 个 XML 文件，内部 timestamp `2026-12-12T14:14:28`–`14:15:00`，是基线 `21:53` 那次跑的残留，不是拆分后重跑）。父代理报的「core 1046」来自 `grep -c "@Test"` 的宽匹配——多出的 1 条是 `core/src/desktopTest/kotlin/vade/ui/testutil/IsolatedPreferencesTest.kt:17` 的一行 KDoc 注释（`… 在每个 @Test 前换一份新的 [InMemoryPreferenceStore] …`），不是真测试。**真实口径是 1045 + 330 = 1375。**
  - **`core` 的 Test 任务配置**（`core/build.gradle.kts:97-106`，全文 106 行）：
    ```kotlin
    tasks.withType<Test>().configureEach {
        if (providers.gradleProperty("vade.excludeModulePageE2E").orNull == "true") {
            filter { excludeTestsMatching("*RealCoreModulePageE2ETest*") }
        }
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            showStandardStreams = true
        }
    }
    ```
    没有 `systemProperty`、没有 `inputs.dir`、没有 `workingDir`。
  - **CI 里 `:core` 一次都没出现**。`grep -rn "gradle " .github/workflows/*.yml`：
    ```
    ci.yml:61   xvfb-run -a gradle :composeApp:desktopTest --rerun --no-daemon --console=plain -Pvade.excludeModulePageE2E=true
    ci.yml:64   gradle :composeApp:compileKotlinWasmJs --no-daemon --console=plain
    ci.yml:123  gradle :composeApp:assembleDebug --no-daemon --console=plain
    release.yml:95   gradle :composeApp:assembleDebug --console=plain --stacktrace
    release.yml:98   gradle :composeApp:createDistributable --console=plain --stacktrace
    release.yml:111  gradle :composeApp:packageMsi --console=plain --stacktrace
    release.yml:114  gradle :composeApp:wasmJsBrowserDistribution --console=plain --stacktrace
    ```
    CI 的 `Test report summary` 步也只 glob `composeApp/build/test-results/desktopTest/TEST-*.xml`（`ci.yml:71`），所以即使 core 跑了，汇总也读不到。

## recommended_rework_stage

**不返工 A0 的拆分本身，守卫不需要任何代码改动。** 但 A0 需要补一个收尾棒，把 CI 与新模块结构对齐——否则 A0 一合并就把 76% 的测试和整个 Android 打包从 CI 里弄丢。

建议派 **A0b（CI 与新模块结构对齐，小棒，只改 CI + 两处 build 文件）**：

1. `.github/workflows/ci.yml:61`：`gradle :composeApp:desktopTest` → `gradle :core:desktopTest :composeApp:desktopTest`（或 `gradle desktopTest` 跑全部）。**这是让这 3 条守卫重新进入防线的唯一动作。**
2. `.github/workflows/ci.yml:71` 的 glob 与汇总脚本：`composeApp/build/test-results/desktopTest/TEST-*.xml` → 同时收 `core/build/test-results/desktopTest/TEST-*.xml`（两个模块的 tests/failures 要分别打印，否则「core 12 红」会被 composeApp 的数字淹没）。
3. `.github/workflows/ci.yml:123` / `:132`、`.github/workflows/release.yml:95` / `:123`：`:composeApp:assembleDebug` → `:androidApp:assembleDebug`，APK 路径 → `androidApp/build/outputs/apk/debug/androidApp-debug.apk`。顺手删掉 `composeApp/build/outputs/apk/` 下的基线残留（27,170,091 字节的 `composeApp-debug.apk`），它会让「APK 存在」这类判据假绿。
4. `core/build.gradle.kts:97` 的 `tasks.withType<Test>` 块：补 `systemProperty("vade.src.root", layout.projectDirectory.dir("src").asFile.absolutePath)` 与对应的 `inputs.dir(...)`，把 `composeApp/build.gradle.kts:54-63` 那套「读源码文本必须声明为任务输入」的约定对称地搬过来（当前 `core` 没有这类测试，属预防性对齐；不补也不会红，但下一个搬进来的源码扫描测试会踩坑）。
5. 可选、独立于 A0b：给 `core` 与 `composeApp` 的 Test 任务声明 `inputs.dir(rootProject.layout.projectDirectory.dir("contracts/vade/schema"))`（或 `inputs.files`），让契约文件的字节进入 cache key。**这是修「守卫可能被 build cache 假绿」的老问题**，与拆分无关，可以单独开一棒。

不建议返工 A0 的拆分设计：契约守卫与 `VadeMethod` / `VADE_EVENT_TYPES` 同处 `core`，模块边界是对的（协议编解码本就该在 `core`），守卫搬过去后 classpath 更紧、没有跨模块可见性问题。它这轮红的原因只有一个——**这台机器没有 `contracts/vade` 子模块**（`git submodule status` 前缀 `-`，`contracts/vade/` 是空目录）。任何人跑 `bash tools/setup-contracts.sh`（先 `git submodule update --init`）之后这 3 条就会正常执行。这一点应该写进 A0 的验收说明，而不是当成缺陷去改代码。
