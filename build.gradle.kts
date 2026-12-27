// SPDX-License-Identifier: GPL-3.0-or-later
// Top-level build file. Versions live in gradle/libs.versions.toml.
// AGP 9 compiles Kotlin itself (built-in Kotlin); declaring the Kotlin plugins here
// aligns the Kotlin Gradle plugin to the catalog's Kotlin version.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
