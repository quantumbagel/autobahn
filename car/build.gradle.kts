// SPDX-License-Identifier: GPL-3.0-or-later
// :car turns a car link (:link) into a projected, interactive picture of the app's own UI on stock Android:
// identity vault, USB accessory acquisition, H.264 output from an app-owned display, input, audio and the service.
// It never depends on :app, :core, :vehicle or :assistant; the app hands it the UI to show.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.quantumbagel.autobahn.car"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    resourcePrefix = "car_"

    defaultConfig {
        minSdk = 33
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
    api(project(":link"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // OnBackPressedDispatcher (+ its view-tree owner) so a car Back reaches the app's ordinary BackHandler.
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    // The public API takes @Composable content.
    api(libs.androidx.compose.ui)
    constraints {
        implementation(libs.kotlinx.serialization.core) {
            because("savedstate asks for 1.7.3, which is not in the offline Gradle cache; the catalog's version is")
        }
    }

    // The in-process bench lives in src/debug, so release builds contain no simulator.
    debugImplementation(project(":headunit-sim"))

    testImplementation(libs.junit)
    testImplementation(libs.bouncycastle.provider)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(project(":headunit-sim"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
