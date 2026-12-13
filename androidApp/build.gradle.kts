// androidApp — the Android application module.
//
// AGP 9 refuses `org.jetbrains.kotlin.multiplatform` + `com.android.application`
// on the same module, so the application plugin lives here and the KMP modules
// (`core`, `composeApp`) are plain libraries it depends on.
//
// AGP 9 ships **built-in Kotlin support**: applying `org.jetbrains.kotlin.android`
// here is an error ("no longer required for Kotlin support since AGP 9.0"), so
// only the Compose compiler plugin is applied on top of `com.android.application`.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A5 · version single source — same `vadeVersion` the KMP modules read.
val vadeVersion = (project.findProperty("vadeVersion") as? String)?.trim().orEmpty().also {
    require(it.isNotEmpty()) { "gradle.properties must define vadeVersion (A5 single version source)" }
}

android {
    namespace = "vade.ui"
    // 37.2, not 37: miuix-ui 0.9.5-rc06's AARs declare minCompileSdk=37.2.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.lshub2010.vade"
        minSdk = 24
        targetSdk = 36
        versionCode = 8
        versionName = vadeVersion
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    // The UI tree (KMP library) and the pure logic (KMP library) underneath it.
    implementation(project(":composeApp"))
    implementation(project(":core"))
    // `MainActivity` is a ComponentActivity + setContent; activity-compose carries
    // both. `enableEdgeToEdge` / `SystemBarStyle` come from the same artifact.
    implementation("androidx.activity:activity-compose:1.9.3")

    // A1 · Android 专属设计系统底座（`vade.android.design.*`）。
    // 这三条是设计系统**唯一**的第三方依赖，坐标与版本由 UI 重写线技术栈定稿：
    //  · miuix-ui  —— 只提供**非玻璃**组件骨架（Text / Switch / 图标容器），
    //                  配色与字体由 VadeTheme 投影进去；
    //  · backdrop  —— 液态玻璃**唯一**管线（真折射透镜），只在 `glass/VadeGlass.kt` 里被调用；
    //  · shapes    —— backdrop 的 `lens` 只认带 SDF 的形状（`Capsule` 等），
    //                  圆角阶梯仍走 Compose 的 `RoundedCornerShape`。
    // composeApp 把它们声明为 `implementation`（不外泄），所以这里必须自己再声明一遍，
    // 否则 `:androidApp` 的编译类路径上没有它们。
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc06")
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
}
