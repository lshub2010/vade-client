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
}
