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
        versionCode = 10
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
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc06")
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
    implementation("io.ktor:ktor-client-core:3.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
}

// Generated with tools/build-android-noise.sh from the matching Core checkout.
// A clean checkout without native artifacts can still build the browser variant.
// Set -PrequireNoise=true on distributable builds to disallow that fallback.
val noiseDir = file(".noise")
val noiseAbis = setOf("arm64-v8a", "x86_64", "armeabi-v7a", "x86")
val noiseEnabled = noiseDir.resolve("status").let { it.isFile && it.readText() == "ready" } &&
    noiseDir.resolve("kotlin/uniffi/vade_protocol/vade_protocol.kt").isFile &&
    noiseAbis.all {
        noiseDir.resolve("jniLibs/$it/libvade_protocol.so").isFile
    }
check(noiseEnabled || !providers.gradleProperty("requireNoise").orNull.toBoolean()) {
    "Missing Android Noise artifacts. Run tools/build-android-noise.sh first."
}
val nativeClient = rootProject.file("native-client/src")
android.sourceSets.getByName("main").kotlin.srcDir(nativeClient.resolve("jvmMain/kotlin"))
android.sourceSets.getByName("main").kotlin.srcDir(
    nativeClient.resolve(if (noiseEnabled) "withNoise/kotlin" else "withoutNoise/kotlin"),
)
if (noiseEnabled) {
    // JNA's AAR also carries armeabi/mips/mips64. Every packaged ABI must have
    // both JNA and our protocol library, rather than advertising partial support.
    android.defaultConfig.ndk.abiFilters += noiseAbis
    android.sourceSets.getByName("main").jniLibs.srcDir(noiseDir.resolve("jniLibs"))
    android.sourceSets.getByName("main").kotlin.srcDir(noiseDir.resolve("kotlin"))
    android.sourceSets.getByName("test").kotlin.srcDir("src/testNoise/kotlin")
    dependencies {
        implementation("net.java.dev.jna:jna:5.18.1@aar")
        implementation("io.ktor:ktor-client-websockets:3.6.1")
        testImplementation("io.ktor:ktor-client-okhttp:3.6.1")
        testRuntimeOnly("net.java.dev.jna:jna:5.18.1@jar")
    }
    tasks.withType<Test>().configureEach {
        systemProperty("jna.library.path", noiseDir.resolve("host").absolutePath)
    }
}
