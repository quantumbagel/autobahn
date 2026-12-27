// SPDX-License-Identifier: GPL-3.0-or-later
// :labs holds the window-hosting feasibility experiments as plain code. They run from instrumented tests
// today and from a debug screen in the main app later. The library plugin comes from the AGP already on the
// root build's classpath, so it needs no version here.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.quantumbagel.autobahn.labs"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    api(libs.kotlinx.serialization.json)
    // MediaBrowserCompat: the only public client API with search(), used by the E3 media experiment.
    implementation(libs.androidx.media)
    // Pins androidx.core to the cached version instead of the older one androidx.media asks for.
    implementation(libs.androidx.core.ktx)
    constraints {
        implementation(libs.androidx.collection) {
            because("Use the cached collection version for offline builds")
        }
    }

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
