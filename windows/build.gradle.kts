// SPDX-License-Identifier: GPL-3.0-or-later
// :windows is the optional "App windows" mode: other installed apps shown inside Autobahn's panes through a small
// companion that runs as the shell user (`app_process`). The owner starts it on the phone through Shizuku (a one-shot
// UserService runs the launcher; dev.rikka.shizuku api + provider, MIT), or from a computer over adb. The companion's
// code ships inside the app's own APK, so nothing is pushed. Its only third-party additions are AndroidX, Compose,
// coroutines and Shizuku's client; it never depends on :app, :core, :vehicle, :car, :link or :assistant.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.quantumbagel.autobahn.windows"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    resourcePrefix = "windows_"

    defaultConfig {
        minSdk = 33
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Keeps the companion's entry point and wire classes in an app that minifies.
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // The companion and the app talk over two small AIDL interfaces (src/main/aidl).
        aidl = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    // The public API has @Composable building blocks (AppPane, the chip and the turn-on page).
    api(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // Shizuku (MIT): starts the companion on the phone itself, as the identity Shizuku runs as, once the owner grants
    // it in Shizuku's own dialog and taps Turn on. The provider is how Shizuku hands its binder to the app.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    constraints {
        implementation(libs.kotlinx.serialization.core) {
            because("savedstate asks for 1.7.3, which is not in the offline Gradle cache; the catalog's version is")
        }
        // Not used directly: Compose UI and Material 3 ask for older androidx.activity versions that are not cached.
        implementation(libs.androidx.activity.ktx) {
            because("compose ui asks for 1.7.0, which is not in the offline Gradle cache; the catalog's version is")
        }
        implementation(libs.androidx.activity.compose) {
            because("material3 asks for 1.8.2, which is not in the offline Gradle cache; the catalog's version is")
        }
        // Not used directly: AndroidX already resolves it to this version; pinned so the graph never needs 1.3.0.
        implementation(libs.androidx.annotation) {
            because("shizuku api and provider ask for 1.3.0, which is not in the offline Gradle cache; this version is")
        }
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
    // ComponentActivity.setContent for the test activity that hosts the composable pane.
    androidTestImplementation(libs.androidx.activity.compose)
}
