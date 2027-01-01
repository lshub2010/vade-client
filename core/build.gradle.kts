// core — KMP library holding the pure logic (protocol / data / admin / module /
// search / usage / subagent / the non-UI parts of chat·pages·app·ds).
//
// Split out of the single `composeApp` module so that `com.android.application`
// can live in its own subproject (`androidApp`): AGP 9 refuses KMP +
// `com.android.application` on the same module.
//
// This module applies the AGP 9 KMP library plugin
// (`com.android.kotlin.multiplatform.library`) instead of `com.android.library`
// + `androidTarget()`: the latter is the deprecated pairing that emits the
// `deprecated compatibility with Android Gradle plugin` warning.
//
// Nothing here imports `androidx.compose.{ui,foundation,material,animation}` —
// only `androidx.compose.runtime` (state holders). The UI tree stays in
// `composeApp`, which depends on this module.
import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "vade.ui.core"
        // 37.2, not 37: miuix-ui 0.9.5-rc06's AARs declare minCompileSdk=37.2 and
        // checkDebugAarMetadata rejects anything lower.
        compileSdk {
            version = release(37) {
                minorApiLevel = 2
            }
        }
        minSdk = 24
    }

    // JVM 17, not "whatever JDK Gradle runs on" (see the old composeApp build).
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "core"
        // The application depends on this library at link time, not only when
        // compiling. Register its JS package for :kotlinWasmNpmInstall as well.
        browser()
    }

    sourceSets {
        commonMain.dependencies {
            // runtime ONLY — no foundation/ui/material3: this module must stay free of
            // `androidx.compose.{ui,foundation,material,animation}` imports.
            implementation(compose.runtime)
            implementation("io.ktor:ktor-client-core:3.6.1")
            implementation("io.ktor:ktor-client-websockets:3.6.1")
            implementation("io.ktor:ktor-client-content-negotiation:3.6.1")
            implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.1")
            implementation("dev.whyoleg.cryptography:cryptography-core:0.6.0")
            implementation("dev.whyoleg.cryptography:cryptography-provider-optimal:0.6.0")
        }

        // Shared JVM-only identity checks, signed device challenges and refresh.
        // No native private-key or refresh-token code is included in Wasm.
        androidMain { kotlin.srcDir("src/nativeJvmMain/kotlin") }
        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:3.6.1")
            implementation("dev.whyoleg.cryptography:cryptography-provider-jdk-bc:0.6.0")
            // `BackHandler.android.kt` actual = androidx.activity.compose.BackHandler.
            implementation("androidx.activity:activity-compose:1.9.3")
            // `BackdropSupport.android.kt` actual reads com.kyant0.backdrop.
            implementation("io.github.kyant0:backdrop:2.0.2")
        }

        val desktopMain by getting
        desktopMain.kotlin.srcDir("src/nativeJvmMain/kotlin")
        desktopMain.dependencies {
            implementation("io.ktor:ktor-client-cio:3.6.1")
            implementation("io.ktor:ktor-client-okhttp:3.6.1")
            // `BackdropSupport.desktop.kt` actual reads com.kyant0.backdrop.
            implementation("io.github.kyant0:backdrop:2.0.2")
        }

        wasmJsMain.dependencies {
            implementation("io.ktor:ktor-client-js:3.6.1")
            // Browser APIs used by preferences, source selection and touch detection.
            // This library no longer receives the Compose UI transitive dependency after A0.
            implementation("org.jetbrains.kotlinx:kotlinx-browser:0.5.0")
        }

        val desktopTest by getting
        desktopTest.dependencies {
            implementation(kotlin("test"))
            // MockEngine is test-only (CoreSwitchTest & friends); never a main variant.
            implementation("io.ktor:ktor-client-mock:3.6.1")
            // `ModulePageStateLoaderTest` uses StandardTestDispatcher / TestCoroutineScheduler.
            // It used to arrive transitively through :composeApp's desktop classpath; declared
            // here at the version Ktor 3.6.1 already resolves (kotlinx-coroutines 1.11.0).
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

tasks.withType<Test>().configureEach {
    if (providers.gradleProperty("vade.excludeModulePageE2E").orNull == "true") {
        filter { excludeTestsMatching("*RealCoreModulePageE2ETest*") }
    }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
    // A0 · 与 `composeApp` 的 Test 块对称：这个模块的源码文本守卫测试（A0 拆分时从
    // composeApp 搬过来的 `VadeAdaptersTest` / `SessionSourceOverrideGuardTest` /
    // `VadeWireStrictTest`）读的是 `<projectDir>/src` 下的 .kt 文本，靠相对路径 `File("src")`
    // —— 那依赖 Test 任务的 workingDir 恰好是 projectDir。把绝对路径显式传进去，
    // 换一个 workingDir（IDE 直接跑、Gradle 改了默认值）时测试仍然定位得到源码树，
    // 不会退化成「找不到 src 就跳过」的假绿。
    systemProperty("vade.src.root", layout.projectDirectory.dir("src").asFile.absolutePath)
    // 那些测试**真的读文件**，所以源码树是任务的真实输入，必须声明出来，否则 build cache
    // 会复用上一次的 PASS 而根本不跑断言（只改注释 → 字节码不变 → 输入集合不变）。
    //
    // 这里声明整个 `src`，而不是像 composeApp 那样只挑一个子目录：
    // `SessionSourceOverrideGuardTest` 做的是 `File("src").walkTopDown()` 全树扫描，
    // 读的文件集合**就是**整个 src。声明成子集等于给这条守卫留一个「改子目录外的文件
    // 不重跑」的空转窗口。RELATIVE 让路径相对化，换机器/换 checkout 路径仍能命中缓存。
    inputs.dir(layout.projectDirectory.dir("src"))
        .withPropertyName("vadeSrcTree")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
