// U1-a: three targets (android / desktop JVM / wasmJs), one common UI tree.
// The dependency set is the spike's verified set — nothing new is introduced
// here, so U2/U3 only write code and never touch this file.
// A5 adds compose.uiTest (desktopTest render test for the 关于 page) — an
// @ExperimentalComposeLibrary, which the build-script compiler requires opting into.
@file:OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJsCompile
import org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpackConfig
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    kotlin("multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    // AGP 9 KMP library plugin — `com.android.application` moved to :androidApp.
    id("com.android.kotlin.multiplatform.library")
}

// CI runs against the public repos only; the module-page E2E needs the
// private `vade-module-echo` checkout, so it is opt-out there (never silently
// skipped locally: the property is set only by the CI workflow).
//
// B10 · `vade.src.root` 被读的那一个目录。见下面 `inputs.dir(...)`：它必须进任务输入。
// 重构后未授权文案从 destinations/ 搬到了 pages/ 下（旧目录已删）。
// 这里声明的是**被那条测试真读的**两个页面所在目录：
//   pages/skills/SkillsPage.kt · pages/memory/MemoryPage.kt
// 声明到 pages/ 一级而不是各自子目录，是因为两者分属两个目录、且这一层文件数不多，
// 换两个 dir 声明换不来多少缓存命中，反而多两处要跟着搬家。
val vadeUnauthorizedTextSources =
    layout.projectDirectory.dir("src/commonMain/kotlin/vade/ui/pages")

tasks.withType<Test>().configureEach {
    if (providers.gradleProperty("vade.excludeModulePageE2E").orNull == "true") {
        filter { excludeTestsMatching("*RealCoreModulePageE2ETest*") }
    }
    // 像素测试的断言消息里带着实测值（均值/能量/坐标）。默认 console=plain 只留
    // "AssertionError at …"，CI 上无法判断是几何漂了还是容差问题；把失败用例的
    // 完整异常和 stdout 打进日志，失败一次就能读到全部数字。
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
    // B10 · 有一条测试要读 `commonMain` 的源码文本（钉住「技能页/记忆页的未授权文案
    // 是引用而不是各抄一份字面量」）。那两个文件 import 了 Compose，本机 kotlinc 编不了，
    // 所以不能用 `import` 的方式断言。传绝对路径进去，让测试能定位源码树。
    // 用 `projectDir` 而不是 `rootProject`：composeApp 是唯一有这层测试的模块。
    systemProperty("vade.src.root", layout.projectDirectory.dir("src").asFile.absolutePath)
    // 上面那条测试**真的读文件**（`<root>/commonMain/kotlin/vade/ui/destinations/*.kt`），
    // 所以那个目录是这条测试的真实输入，必须声明出来。不声明的话：只改这两个文件里的注释
    // （字节码不变 → Test 的输入集合不变）时，build cache 会直接复用上一次的 PASS ——
    // 断言根本没跑，护栏空转。改注释和改常量在同一个提交里时，这个假绿就是不设防的。
    //
    // 只声明被读的那一个目录，不是整个 `src`：声明 `src` 会让任何源码改动都让全部 desktop
    // 测试失效重跑，CI 时间白涨。RELATIVE 让路径相对化，换机器/换 checkout 路径仍能命中缓存。
    inputs.dir(vadeUnauthorizedTextSources)
        .withPropertyName("vadeUnauthorizedTextSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // CommonMainPlatformGuardTest follows the shared layer across the A0 split.
    inputs.dir(layout.projectDirectory.dir("src/commonMain/kotlin"))
        .withPropertyName("vadeUiCommonSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.layout.projectDirectory.dir("core/src/commonMain/kotlin"))
        .withPropertyName("vadeCoreCommonSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // EntrySourceRememberPinTest also checks launcher source across the A0
    // module boundary. Even a source-only change must invalidate the guard.
    inputs.files(
        layout.projectDirectory.file("src/desktopMain/kotlin/vade/ui/Main.kt"),
        layout.projectDirectory.file("src/wasmJsMain/kotlin/vade/ui/main.kt"),
        rootProject.layout.projectDirectory.file("androidApp/src/main/kotlin/vade/ui/MainActivity.kt"),
        rootProject.layout.projectDirectory.file("androidApp/src/main/kotlin/vade/android/AndroidRewriteActivity.kt"),
        rootProject.layout.projectDirectory.file("androidApp/src/main/kotlin/vade/android/integration/VadeConnection.kt"),
    ).withPropertyName("vadeEntrySourceFiles")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}


// --- A5 · version single source ------------------------------------------------
// `vadeVersion` in the repo-root gradle.properties is the ONLY place the version is
// written. Everything else derives from it:
//   - generateVadeBuildConfig stamps it into the generated VadeBuildConfig (关于 page),
//   - the Android versionName and the jpackage packageVersion come from the same val.
// Fail fast at configuration time: a silently-empty version would ship a lying 关于 page.
val vadeVersion = (project.findProperty("vadeVersion") as? String)?.trim().orEmpty().also {
    require(it.isNotEmpty()) { "gradle.properties must define vadeVersion (A5 single version source)" }
}

// Stamps `vadeVersion` (plus the UTC build time) into a generated commonMain source so
// all three targets and the tests read the same constant. The output is regenerated on
// every build — never edit it by hand, and never introduce a second version literal.
val generateVadeBuildConfig = tasks.register("generateVadeBuildConfig") {
    val outDir = layout.buildDirectory.dir("generated/vadeBuildConfig")
    val version = vadeVersion
    inputs.property("vadeVersion", version) // A version bump must invalidate a previously generated about page.
    outputs.dir(outDir)
    doLast {
        val buildTime = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC)
            .format(Instant.now())
        val dir = outDir.get().asFile.resolve("vade/ui/buildconfig")
        dir.mkdirs()
        File(dir, "VadeBuildConfig.kt").writeText(
            """
            // GENERATED by `generateVadeBuildConfig` (composeApp/build.gradle.kts) — DO NOT EDIT.
            // Source of truth: `vadeVersion` in the repo-root gradle.properties.
            package vade.ui.buildconfig

            /** Version facts injected at build time (A5 single source). */
            object VadeBuildConfig {
                const val VERSION: String = "$version"
                const val BUILD_TIME: String = "$buildTime"
            }
            """.trimIndent(),
        )
    }
}

// The A0 module split put the in-memory protocol fixtures in :core. Its test
// output is intentionally not part of the production API. Compile just these
// three helpers in desktopTest too; no second copy to maintain or tests to rerun.
val syncDesktopTestFixtures = tasks.register<Sync>("syncDesktopTestFixtures") {
    from(rootProject.layout.projectDirectory.dir("core/src/desktopTest/kotlin")) {
        include("vade/ui/protocol/FakeTransport.kt", "vade/ui/data/RealSessionTestSupport.kt",
            "vade/ui/admin/SignedAdminFixture.kt")
    }
    into(layout.buildDirectory.dir("generated/desktopTestFixtures"))
}

// Native builds use the same Rust library, frame decoder and IK transport as Android.
// A browser-only checkout remains buildable. A release cannot silently downgrade.
val desktopNoiseDir = file(".noise")
val desktopNoiseArch = when (System.getProperty("os.arch").lowercase()) {
    "amd64", "x86_64" -> "x86-64"
    "aarch64", "arm64" -> "aarch64"
    else -> "unsupported"
}
val desktopNoiseLibrary = when {
    System.getProperty("os.name").startsWith("Windows") -> "win32-$desktopNoiseArch/vade_protocol.dll"
    System.getProperty("os.name").startsWith("Mac") -> "darwin-$desktopNoiseArch/libvade_protocol.dylib"
    else -> "linux-$desktopNoiseArch/libvade_protocol.so"
}
val desktopNoiseResources = desktopNoiseDir.resolve("jna/${desktopNoiseLibrary.substringBefore('/')}/resources")
val desktopNoiseEnabled = desktopNoiseDir.resolve("host").let { it.isFile && it.readText() == desktopNoiseLibrary } &&
    desktopNoiseResources.resolve(desktopNoiseLibrary).isFile &&
    desktopNoiseDir.resolve("kotlin/uniffi/vade_protocol/vade_protocol.kt").isFile
check(desktopNoiseEnabled || !providers.gradleProperty("requireDesktopNoise").orNull.toBoolean()) {
    "Missing native desktop bindings for $desktopNoiseLibrary. Run python tools/build-desktop-noise.py first."
}

kotlin {
    // `com.android.kotlin.multiplatform.library` provides `android {}` — `androidTarget()`
    // is NOT compatible with it (KGP: "Enabled `androidTarget()` target is not compatible
    // with 'com.android.kotlin.multiplatform.library' plugin").
    android {
        namespace = "vade.ui.compose"
        // 37.2, not 37: miuix-ui 0.9.5-rc06's AARs declare minCompileSdk=37.2.
        compileSdk {
            version = release(37) {
                minorApiLevel = 2
            }
        }
        minSdk = 24
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    // JVM 17, not "whatever JDK Gradle runs on": the daemon here is JDK 26, and without
    // an explicit target the desktop classes come out as class-file 70, which the JDK 21
    // used to launch/screenshot the app cannot load. Task book T1 asks for Desktop JVM 17.
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        // `moduleName` was renamed to `outputModuleName` in KGP 1.9; 2.4.20 has no
        // `moduleName` accessor at all (the build script would not compile).
        outputModuleName = "composeApp"
        browser {
            commonWebpackConfig {
                outputFileName = "composeApp.js"
            }
            webpackTask {
                // KGP adds SourceMapDevToolPlugin even with devtool=false.
                if (mode == KotlinWebpackConfig.Mode.PRODUCTION) sourceMaps = false
            }
        }
        binaries.executable()
    }

    sourceSets {
        val desktopMain by getting
        val wasmJsMain by getting

        // A5 · the generated VadeBuildConfig joins commonMain so all three targets (and
        // the tests) see the same constant; srcDir(TaskProvider) wires the task as an
        // input dependency of every compilation that consumes the source set.
        commonMain {
            kotlin.srcDir(generateVadeBuildConfig)
        }

        commonMain.dependencies {
            // The pure logic module (protocol/data/admin/module/search/usage/subagent).
            // `api`, not `implementation`: UI state types from core appear in this
            // module's own public signatures (page sources, VadeApp parameters).
            api(project(":core"))
            // `api`, not `implementation`: :androidApp's `MainActivity` composes the shell
            // directly (`Modifier` / `Box` / `isSystemInDarkTheme` / `remember`), so these
            // artifacts must be on the application module's compile classpath.
            api(compose.runtime)
            api(compose.foundation)
            api(compose.ui)
            api(compose.material3)
            // U2 · miuix skin. Version + matrix come straight from spike/miuix/versions.lock.md:
            // 0.9.4 is the newest stable, compiled against Kotlin 2.4.20 / CMP 1.12.0 (both
            // already pinned in the root build), and its four Android AARs declare
            // minCompileSdk=37 (this module is already on 37). No AGP/Gradle/compileSdk change.
            // 2026-12-08 · 随 Compose 1.12→1.13 升到 0.9.5-rc05。0.9.4 的发布物声明
            // compose.foundation 1.12.0，与升级后的 1.13.0 二进制不兼容（Compose 在
            // 小版本间偶有 ABI 变动）；0.9.5-rc05 是唯一声明 1.13.0 的版本。
            // rc 是当前可获得的最新；0.9.5 正式版出来后应替换并复跑全量。
            implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc06")
            // w2-bottombar 的 miuix-blur（`rememberLayerBackdrop` / `Modifier.layerBackdrop` /
            // `drawBackdrop`）**已删除**：它的像素来源是挂在整窗内容 Row 上的捕获节点，
            // `LayerBackdropNode.draw` 每帧无条件 `DrawScope.record` 一次全屏 —— 空转帧、
            // 滚动帧、IME 帧都在付费，而它只服务一个 64dp 的浮动胶囊。浮动胶囊与固定底栏现在
            // 走 haze（`skin/glass/GlassPaint.kt` 的 `glassPaint`），与顶栏 / composer 同一条
            // 门禁、同一次采样，能力不足时降级成 tint + hairline。D22/T3 本来就不做折射，
            // `lens` / `vibrancy` / BloomStroke 因此没有留下第二条管线可以漂移。
            // v2 Wave 0 · real backdrop blur (docs/visual-language.md §5). 2.1.0 is the
            // probe-verified version (shots of tmp/haze-probe: three targets compile, desktop
            // really blurs); its `androidApiElements` / `jvmApiElements` / `wasmJsApiElements`
            // variants cover all three targets of this module. The tint MUST go through
            // `colorEffects(...)` — `backgroundColor` paints behind the opaque blurred layer
            // and is a no-op (probe RESULT.md §坑1).
            implementation("dev.chrisbanes.haze:haze:2.1.0")
            implementation("dev.chrisbanes.haze:haze-blur:2.1.0")
            // 2026-12-08 · Liquid Glass（UI 重构的视觉基底）。io.github.kyant0:backdrop
            // 2.0.2 是唯一成熟的 KMP 液态玻璃实现（真折射 + 色散，非纯模糊），
            // 发布物声明 compose 1.13.0 / kotlin-stdlib 2.4.21，故本文件顶部矩阵同步升版。
            // 与 haze 并存是**临时**状态：haze 提供低成本背景模糊（现有 glass 皮肤在用），
            // backdrop 提供折射透镜。谁留谁走由 UI 重构的分批落地决定，不在本批删除任何一方。
            implementation("io.github.kyant0:backdrop:2.0.2")
            // backdrop 的 Capsule / RoundedPolygon 等形状来自同作者的 shapes 库。
            implementation("io.github.kyant0:shapes:1.2.1")
            // v2 Wave 0 · SessionSource transport seam. Ktor 3.6.1 = newest stable line on
            // Maven Central (metadata lastUpdated 2026-10-29); its Gradle module metadata
            // declares kotlin-stdlib 2.3.21, which the 2.4.20 compiler of this repo reads
            // (metadata is read one minor ahead), and the wasmJsApiElements variant exists
            // for every artifact below — verified against repo1.maven.org, not from memory.
            // Engines are per-target below; only the core/websockets/content-negotiation/
            // serialization contracts live in commonMain so `data/` stays engine-free.
            implementation("io.ktor:ktor-client-core:3.6.1")
            implementation("io.ktor:ktor-client-websockets:3.6.1")
            implementation("io.ktor:ktor-client-content-negotiation:3.6.1")
            implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.1")
            // w2-icons · Tabler Icons as vector ImageVectors (docs/visual-language.md §3:
            // icons are vectors, never glyphs/CJK chars). Three coordinates, verified against
            // the 2.2.1 artifacts on Maven Central (jar listings, not from memory):
            //  - icons-tabler-cmp         = the `Tabler` namespace object only (2.4 KB stub);
            //                               also the license umbrella (MIT).
            //  - icons-tabler-outline-cmp = `Tabler.Outline.*` extension properties (4 985 icons).
            //  - icons-tabler-filled-cmp  = `Tabler.Filled.*` (the one fill icon: PlayerStop).
            // All three publish jvm / wasm-js / android variants. Business code must not
            // import `com.composables.icons.tabler.*` — it goes through `vade.ui.icon.VadeIcons`.
            implementation("com.composables:icons-tabler-cmp:2.2.1")
            implementation("com.composables:icons-tabler-outline-cmp:2.2.1")
            implementation("com.composables:icons-tabler-filled-cmp:2.2.1")
            // B7 · /admin/bind 的封包与签名（AdminBindCrypto.kt）。0.6.0 是当前稳定线，
            // 三处事实都对着发布物核过（不是"听说"）：
            //  - `cryptography-core` 的 metadataApiElements/jvmApiElements 把
            //    `cryptography-bigint` / `cryptography-random` / `kotlinx-io-core` 声明为 **api**
            //    依赖，所以 `CryptographyRandom.Default.nextBytes()` 在 commonMain 直接可用
            //    （桌面 = SecureRandom，wasm = crypto.getRandomValues）；
            //  - `cryptography-provider-optimal` 有 jvm / wasmJs 两个变体（wasm 走 WebCrypto），
            //    jvm 变体的 runtime 依赖是 `cryptography-provider-jdk`，即桌面用 JDK 后端；
            //  - 所有操作都是 suspend，三个目标都能编译同一份代码。
            implementation("dev.whyoleg.cryptography:cryptography-core:0.6.0")
            implementation("dev.whyoleg.cryptography:cryptography-provider-optimal:0.6.0")
        }

        // The opt-in transcript renderer is a non-mobile dependency. Android and
        // the common legacy UI do not link or initialize it.
        listOf(desktopMain, wasmJsMain).forEach { target ->
            target.kotlin.srcDir("src/workspaceDocumentMain/kotlin")
            target.dependencies { implementation("io.github.huarangmeng:latex-renderer:1.9.1") }
        }

        val nativeClient = rootProject.file("native-client/src")
        desktopMain.kotlin.srcDir(nativeClient.resolve("jvmMain/kotlin"))
        desktopMain.kotlin.srcDir(nativeClient.resolve(if (desktopNoiseEnabled) "withNoise/kotlin" else "withoutNoise/kotlin"))
        if (desktopNoiseEnabled) {
            desktopMain.kotlin.srcDir(desktopNoiseDir.resolve("kotlin"))
            desktopMain.resources.srcDir(desktopNoiseResources)
        }
        desktopMain.dependencies {
            // Stock Miuix window/caption and native Desktop Acrylic. Keep UI/window versions aligned.
            implementation("top.yukonga.miuix.kmp:miuix-window:0.9.5-rc06")
            // Desktop reads the Windows animation preference even without optional Noise bindings.
            implementation("net.java.dev.jna:jna:5.18.1")
            implementation(compose.desktop.currentOs)
            // Compose's native UI thread is Swing; the console and desktop pickers use Dispatchers.Main.
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
            // CIO / OkHttp engines moved to :core (that is where `platformHttpClient()`
            // lives now); they reach this module transitively via `api(project(":core"))`.
        }

        androidMain.dependencies {
            // Same version the spike used; no bump.
            implementation("androidx.activity:activity-compose:1.9.3")
            // OkHttp engine + cryptography-provider-jdk-bc moved to :core (that is where
            // `platformHttpClient()` / `AdminBindCrypto` live now). They still reach this
            // module transitively through `api(project(":core"))`.
            // B7 · XDH 是 API 33 才进的 JCA（X25519 KeyAgreement），而本模块 minSdk = 24。
            // 这个 artifact 的 jvm 变体只做一件事：用 ServiceLoader 把
            // `providers.jdk.DefaultJdkSecurityProvider` 换成一个 BouncyCastle 实例
            // （`BcDefaultJdkSecurityProvider`，运行时依赖 bcprov-jdk18on），于是 JDK 后端在
            // 旧系统上也能协商 X25519。
        }

        wasmJsMain.dependencies {
            // Browser engine moved to :core (where `platformHttpClient()` lives).
        }

        // Guards the C-09 rule "business pages only talk to Skin": fails the build
        // if any file under core/ or destinations/ imports material3 directly.
        val desktopTest by getting
        desktopTest.kotlin.srcDir(syncDesktopTestFixtures)
        if (desktopNoiseEnabled) desktopTest.kotlin.srcDir("src/desktopNoiseTest/kotlin")
        desktopTest.dependencies {
            implementation(kotlin("test"))
            // A5 · render test for the 关于 subpage: runComposeUiTest on the JVM target.
            implementation(compose.uiTest)
            // 缺陷⑩ · 换 core 的线上顺序（新 core 的 `POST /ui/session` 先拿到 cookie，成功
            // 之后才向旧 core 发 `DELETE /ui/session`）由 `CoreSwitchTest` 用 MockEngine 直接
            // 断言 —— 不起 socket，也不依赖 e2e 夹具。MockEngine 只在这个测试源集里用，
            // 不进任何 main 变体。
            implementation("io.ktor:ktor-client-mock:3.6.1")
        }
    }
}

// A5 · belt and braces on top of the srcDir wiring: nothing compiles before the version
// constant exists.
tasks.withType<KotlinCompilationTask<*>>().configureEach {
    dependsOn(generateVadeBuildConfig)
}

// The Wasm linker independently emits a sourceMappingURL custom section.
// Leave shared KLIBs and development/test executables alone.
tasks.withType<KotlinJsCompile>().configureEach {
    if (name == "compileProductionExecutableKotlinWasmJs") {
        compilerOptions.sourceMap.set(false)
    }
}

// The legacy `android { }` block is gone: this module is a library now, so
// `namespace` / `compileSdk` / `minSdk` live in `kotlin { android { } }` above and
// `applicationId` / `versionCode` / `versionName` / `packaging` moved to :androidApp.

compose.desktop {
    application {
        mainClass = "vade.ui.MainKt"
        // Required by the official Miuix Linux cursor/touch integrations. Scope these
        // AWT module opens to the packaged/run Desktop JVM, never Gradle or the Web/Android targets.
        if (System.getProperty("os.name").startsWith("Linux")) {
            jvmArgs += listOf(
                "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
                "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED",
                "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
            )
        }
        nativeDistributions {
            // jpackage on Windows can only emit Msi/Exe, and BOTH need the WiX 3.x
            // toolset. A5 ships the toolset-free path: `createDistributable` produces the
            // self-contained app-image (bundled jlink runtime — starts on a clean
            // machine). Msi preconditions are documented in deploy/desktop/README.md.
            targetFormats(TargetFormat.Msi)
            // Authentication, TLS and JNA must also work in the trimmed jpackage runtime.
            modules("jdk.crypto.ec", "jdk.unsupported", "java.naming", "java.security.jgss")
            // Compose's Windows screen-reader integration uses Java Access Bridge.
            if (System.getProperty("os.name").startsWith("Windows")) modules("jdk.accessibility")
            packageName = "vade-ui"
            // jpackage product version must be numeric x.y.z — the `-alpha.N` pre-release
            // suffix is not representable, so it is DERIVED from the single source below,
            // never a second hardcoded version.
            packageVersion = vadeVersion.substringBefore('-')
            vendor = "Vade"
            // Application images and installers use the same RoundD2 artwork as the window.
            windows {
                iconFile.set(rootProject.file("deploy/desktop/icons/vade.ico"))
                menu = true
                menuGroup = "Vade"
            }
            macOS { iconFile.set(rootProject.file("deploy/desktop/icons/vade.icns")) }
            linux { iconFile.set(project.file("src/desktopMain/resources/vade/brand/launcher.png")) }
        }
    }
}

// --- helpers for the real-window screenshot loop (ui/tools/capture-window.ps1) ---
val desktopMainCompilation = kotlin.targets.getByName("desktop").compilations.getByName("main")

// Prints the runtime classpath so the PowerShell capture script can `java -cp` the
// app without paying Gradle configuration for every shot.
tasks.register("printRuntimeClasspath") {
    doLast {
        println(
            files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles).asPath,
        )
    }
}
