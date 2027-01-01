# A0b · 修 A0 拆分遗留的 CI / release 缺口

分支 `tmp/a0-arch`。代码提交 `291aa0a`（早于本报告，见文末 git log）。

## 结论

三个缺陷全部修复，本地真跑验证通过：

| 判据 | 状态 | 证据 |
|---|---|---|
| 1 · `:core:desktopTest` 进 CI | ✅ | `grep -c` = **1**，参数与 composeApp 逐字相同 |
| 2 · ci.yml android job 指向 `:androidApp` | ✅ | 构建命令 + 上传路径都改了 |
| 3 · release.yml 指向 `:androidApp` | ✅ | 构建命令 + `Test-Path` 那一行都改了 |
| 4 · core Test 块补 `vade.src.root` + `inputs.dir` | ✅ | init-script 读出实际生效值 |
| 5 · `:androidApp:assembleDebug` 真跑 | ✅ | `BUILD SUCCESSFUL`，27,120,939 字节 |
| 6 · `:core:desktopTest` 真跑 | ✅ | `1045 tests completed, 12 failed, 1 skipped` |
| 7 · 已 commit 到 `tmp/a0-arch` | ✅ | `291aa0a` |

## 改动文件清单

```
$ git diff --name-status HEAD~1 HEAD
M	.github/workflows/ci.yml
M	.github/workflows/release.yml
M	core/build.gradle.kts
```

零业务源码改动，零删除文件，零依赖版本改动。

## 1 · CI 丢掉 1045 条测试

原来 `.github/workflows/ci.yml:61` 只跑 `:composeApp:desktopTest`。改为**同一个 gradle 调用**里跑两个任务：

```yaml
run: xvfb-run -a gradle :core:desktopTest :composeApp:desktopTest --continue --rerun --no-daemon --console=plain -Pvade.excludeModulePageE2E=true
```

- 参数 `--rerun --no-daemon --console=plain -Pvade.excludeModulePageE2E=true` 与原来逐字一致（要求 1）。
- 同一个 `xvfb-run` + 同一份 `env`（`VADE_PYTHON` / `VADE_CORE_PKG_DIR` / `VADE_PROTOCOL_PY_DIR`），`:core` 的 RealCore E2E 与 `:composeApp` 的 UI 测试共用一套真 core 环境。
- **额外加了 `--continue`**：不加的话 `:core` 那 12 条环境性失败会让 Gradle 立刻中止，`:composeApp` 的 330 条直接不跑 —— 等于把丢掉的测试从 1045 条换成 330 条。这是「不删既有测试」在失败路径上的必要条件。

顺带修了同一 job 的 `Test report summary` 步：它原来只 `glob("composeApp/build/test-results/desktopTest/TEST-*.xml")`，即使测试跑了，摘要也会把 1045 条当成不存在。改成两个模块都收集。

### 验证（要求 5 的等价检查）

`--dry-run` 确认两个任务都在任务图里，且参数被接受：

```
$ gradle :core:desktopTest :composeApp:desktopTest --continue --rerun --no-daemon --console=plain -Pvade.excludeModulePageE2E=true --dry-run
:core:desktopTest SKIPPED
:composeApp:desktopTest SKIPPED
BUILD SUCCESSFUL in 42s
```

`grep -c ':core:desktopTest' .github/workflows/ci.yml` → **1**

## 2 / 3 · APK 路径指向真实产物

`composeApp` 拆分后只是 KMP library，`assembleDebug` 不产 APK；旧路径 `composeApp/build/outputs/apk/debug/` 里那个 `composeApp-debug.apk`（mtime `Dec 12 21:53`，27,170,091 字节）是拆分前（提交 `22:56`）的残留 —— CI 上传它会得到一个**过期包**，release 的 `Test-Path` 则会在干净 checkout 上直接 `throw`。

改了 4 处：

- `ci.yml` 构建：`gradle :composeApp:assembleDebug` → `gradle :androidApp:assembleDebug`
- `ci.yml` 上传：`composeApp/build/outputs/apk/debug/*.apk` → `androidApp/build/outputs/apk/debug/*.apk`
- `release.yml` 构建：`gradle :composeApp:assembleDebug` → `gradle :androidApp:assembleDebug`
- `release.yml` 收集：`$apk = "composeApp/.../composeApp-debug.apk"` → `$apk = "androidApp/.../androidApp-debug.apk"`（紧随其后的 `if (-not (Test-Path $apk)) { throw "APK 未生成：$apk" }` 因此指向真产物）

残留引用检查：

```
$ grep -n 'composeApp:assembleDebug\|composeApp/build/outputs/apk\|composeApp-debug.apk' .github/workflows/*.yml
(none)
```

改完后：

```
$ grep -n 'androidApp' .github/workflows/ci.yml .github/workflows/release.yml
.github/workflows/ci.yml:132:      # APK 由 `:androidApp`（com.android.application）产出，不是 `:composeApp`
.github/workflows/ci.yml:135:        run: gradle :androidApp:assembleDebug --no-daemon --console=plain
.github/workflows/ci.yml:144:          path: androidApp/build/outputs/apk/debug/*.apk
.github/workflows/release.yml:94:      # APK 由 `:androidApp`（com.android.application）产出。A0 拆分后 `:composeApp`
.github/workflows/release.yml:97:        run: gradle :androidApp:assembleDebug --console=plain --stacktrace
.github/workflows/release.yml:125:          $apk = "androidApp/build/outputs/apk/debug/androidApp-debug.apk"
```

两个 workflow 都能被 YAML 正常解析（`yaml.safe_load` → `ci: ['client','android']`，`release: ['build']`）。

### 本地真跑（要求 5）

先删掉旧 APK 确保不是复用残留：

```
$ rm -f androidApp/build/outputs/apk/debug/*.apk
$ export ANDROID_HOME=/opt/android-sdk
$ /opt/gradle/gradle-9.6.1/bin/gradle :androidApp:assembleDebug --no-daemon --console=plain
...
> Task :androidApp:packageDebug
> Task :androidApp:assembleDebug

BUILD SUCCESSFUL in 1m 19s
57 actionable tasks: 3 executed, 54 up-to-date
```

产物：

```
$ stat -c '%n  %s bytes  %y' androidApp/build/outputs/apk/debug/androidApp-debug.apk
androidApp/build/outputs/apk/debug/androidApp-debug.apk  27120939 bytes  2026-12-13 06:45:08.051188424 +0800
```

**27,120,939 字节，2026-12-13 06:45:08 +0800** —— 与父代理 A0 验证的字节数完全一致，且是本次新产出（不是 21:53 的残留）。

## 4 · core 模块的 Test 块

先读了两个文件确认实际内容：`core/build.gradle.kts:97` 的 `tasks.withType<Test>` 里只有 `excludeTestsMatching` 和 `testLogging`，确实没有 `vade.src.root` 与 `inputs.dir`；`composeApp/build.gradle.kts:38-65` 有那两条。

补的时候**没有照搬 composeApp 的 `vadeUnauthorizedTextSources`**，因为 core 的读法不一样。实测 core desktopTest 里读源码的三处：

```
core/src/desktopTest/kotlin/vade/ui/data/SessionSourceOverrideGuardTest.kt:32:  val root = File("src")   →  root.walkTopDown() 全树扫描
core/src/desktopTest/kotlin/vade/ui/protocol/VadeWireStrictTest.kt:351:       File("src/commonMain/kotlin/vade/ui/protocol")
core/src/desktopTest/kotlin/vade/ui/data/VadeAdaptersTest.kt:393:             File("src/commonMain/kotlin/vade/ui/data/RealSessionSource.kt")
```

`SessionSourceOverrideGuardTest` 扫的是整棵 `src`，所以声明子目录会留下「改子目录外的文件不重跑」的缓存空转窗口 —— 而 composeApp 只挑一个子目录是因为那边只有一条测试、只读两个文件。core 这边声明的是整个 `src`，property 名 `vadeSrcTree`（不沿用 `vadeUnauthorizedTextSources`，那个名字在这里是错的）。

```kotlin
systemProperty("vade.src.root", layout.projectDirectory.dir("src").asFile.absolutePath)
inputs.dir(layout.projectDirectory.dir("src"))
    .withPropertyName("vadeSrcTree")
    .withPathSensitivity(PathSensitivity.RELATIVE)
```

（文件顶部补了 `import org.gradle.api.tasks.PathSensitivity`。）

### 验证：配置真的生效（不是只写进文件）

用 init script 在 `projectsEvaluated` 阶段读任务的**实际配置值**：

```
VERIFY :core:desktopTest srcRoot=/root/HermesWorkspace/vade-client-wt/a0-arch/core/src
```

路径指向 core 自己的 `src`（要求 4 的「注意路径要指向 core 自己的 src」）。文件输入里能看到整棵树都在（`core/src/{commonMain,androidMain,desktopMain,wasmJsMain,desktopTest}/...` 全部条目），例如：

```
VERIFY :core fileInput=/root/HermesWorkspace/vade-client-wt/a0-arch/core/src/commonMain/kotlin/vade/ui/protocol/VadeJsonWire.kt
VERIFY :core fileInput=/root/HermesWorkspace/vade-client-wt/a0-arch/core/src/desktopTest/kotlin/vade/ui/data/SessionSourceOverrideGuardTest.kt
```

## 6 · `:core:desktopTest` 真跑

```
$ export ANDROID_HOME=/opt/android-sdk
$ /opt/gradle/gradle-9.6.1/bin/gradle :core:desktopTest --rerun --no-daemon --console=plain -Pvade.excludeModulePageE2E=true
...
1045 tests completed, 12 failed, 1 skipped
BUILD FAILED in 1m 17s
```

XML 汇总与之一致（`core/build/test-results/desktopTest/`，85 个文件）：

```
core files= 85 tests= 1045 failures= 12 errors= 0 skipped= 1
```

**12 条失败全部是已知环境性失败，未做任何修改**（要求红线 5）。逐条：

| 类 | 条数 | 已知根因 |
|---|---|---|
| `VadeContractCoverageGuardTest` | 3 | `contracts/vade` submodule 未 checkout，读不到 `contracts/vade/schema/rpc.json`（拆分前基线即红） |
| `RealCoreE2ETest` | 5 | 缺真 core 二进制（`VADE_PYTHON` 未设） |
| `CoreBootDiagnosticsTest` | 2 | 同上 / headless |
| `RealCoreRestartSnapshotE2ETest` | 1 | 同上 |
| `SessionSummaryMetaFieldsTest` | 1 | 同上（读 `contracts/vade/schema`） |

`BUILD FAILED` 是这 12 条导致的，不是构建配置错 —— 同一份配置下 `:androidApp:assembleDebug` 是 `BUILD SUCCESSFUL`。

## 未完成项 / 需要知道的事

- **没有在 GitHub 上跑过 CI**：红线禁止 push/开 PR，所以 `xvfb-run` 那一步的远端行为只是本地 `--dry-run` + 单模块真跑验证的推断，不是 CI 实证。
- **`:core` 的 12 条失败在 CI 上会让 client job 变红**。这与 `:composeApp` 的 13 条同性质（拆分前基线就是红的），但值得父代理决定：CI 的 `client` job 在 main 上现在是否本来就允许红？如果本来允许，`--continue` 保证两模块都跑完；如果要求全绿，那 12 条要先修环境（真 core 二进制 / submodule checkout），不在本棒范围内。
- **`composeApp/build/outputs/apk/debug/composeApp-debug.apk`（21:53，残留）没有删**：它在 `build/` 下、被 gitignore，删不删都不影响 CI（路径已不指向它），且红线禁止改业务范围外的文件。本机残留会让「本地看到旧 APK」这件事继续存在，CI 上干净 checkout 不会有。

## git log

```
$ git log --oneline -2
291aa0a A0b: CI/release point at :androidApp, :core tests back in CI, core Test inputs
cf8a181 docs(batch-results): a0-arch 拆分报告
```
