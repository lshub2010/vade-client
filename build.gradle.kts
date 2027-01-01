// Plugin versions are pinned to the matrix verified in spike/miuix (C0c), then
// bumped for Liquid Glass (2026-12-08): io.github.kyant0:backdrop 2.0.2 publishes
// against Kotlin 2.4.21 + Compose Multiplatform 1.13.0; miuix-ui 0.9.5-rc05 (the only
// miuix line that targets CMP 1.13) declares kotlin-stdlib 2.5.0, so Kotlin goes to
// 2.5.0 — it satisfies both floors. AGP stays 9.5.1 (the first plugin that can consume compileSdk 37);
// backdrop's own build uses 9.5.3, which is newer than required, not required.
//
// Do not bump one line of this block in isolation — see ui/README.md §矩阵约束
// and spike/miuix/versions.lock.md §四 (checklist before touching the matrix).
plugins {
    // 2026-12-08 · 升到 io.github.kyant0:backdrop 2.0.2 要求的矩阵
    // （Kotlin 2.4.21 + Compose 1.13.0）。Liquid Glass 是本次 UI 重构的视觉基底，
    // 该库发布物声明依赖 compose 1.13.0 / kotlin-stdlib 2.4.21，低版本会因
    // KMP 元数据版本不匹配而无法解析。
    kotlin("multiplatform") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.compose") version "1.13.0" apply false
    id("com.android.application") version "9.5.1" apply false
    // AGP 9's KMP library plugin — the replacement for `com.android.library` +
    // `androidTarget()`, which KGP 2.5 reports as deprecated. `core` and
    // `composeApp` use it so no module pairs KMP with a legacy AGP plugin.
    id("com.android.kotlin.multiplatform.library") version "9.5.1" apply false
}
