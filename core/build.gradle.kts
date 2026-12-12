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

        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:3.6.1")
            implementation("dev.whyoleg.cryptography:cryptography-provider-jdk-bc:0.6.0")
            // `BackHandler.android.kt` actual = androidx.activity.compose.BackHandler.
            implementation("androidx.activity:activity-compose:1.9.3")
            // `BackdropSupport.android.kt` actual reads com.kyant0.backdrop.
            implementation("io.github.kyant0:backdrop:2.0.2")
        }

        val desktopMain by getting
        desktopMain.dependencies {
            implementation("io.ktor:ktor-client-cio:3.6.1")
            implementation("io.ktor:ktor-client-okhttp:3.6.1")
            // `BackdropSupport.desktop.kt` actual reads com.kyant0.backdrop.
            implementation("io.github.kyant0:backdrop:2.0.2")
        }

        wasmJsMain.dependencies {
            implementation("io.ktor:ktor-client-js:3.6.1")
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
}
