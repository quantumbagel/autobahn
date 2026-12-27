// SPDX-License-Identifier: GPL-3.0-or-later
// :assistant-android implements :assistant's ports on stock Android (credentials, HTTP, speech, package/media/
// navigation/accessibility adapters) and provides the Compose building blocks for Talk and assistant settings.
// It depends on :assistant (and through it :core and :vehicle); never on :app, :car, :link or :labs.
// The library plugin comes from the AGP already on the root build's classpath, as in :labs.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.quantumbagel.autobahn.assistant.android"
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

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    api(project(":assistant"))

    // Back inside the settings pages.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // MediaBrowserCompat / MediaControllerCompat: the only public client API with search().
    implementation(libs.androidx.media)
    // Android has no public WebSocket client; Gemini Live needs a full-duplex TLS upgrade with custom headers.
    implementation(libs.okhttp)
    constraints {
        implementation(libs.androidx.collection) {
            because("Use the cached collection version for offline builds")
        }
        // Compose pulls older androidx.activity versions onto the runtime classpath; the app pins 1.13.0 (cached).
        implementation(libs.androidx.activity.ktx) {
            because("ui asks for activity-ktx 1.7.0, which is not in the offline Gradle cache")
        }
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // :assistant's fakes and rig (its test fixtures; never in a release build).
    testImplementation(testFixtures(project(":assistant")))

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
