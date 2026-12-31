// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // Places and the display settings are kept as JSON.
    alias(libs.plugins.kotlin.serialization)
}

// tools/release.py passes both for a release; any other build is a development build with these.
val releaseVersionCode = providers.gradleProperty("autobahn.versionCode").map { it.toInt() }.getOrElse(1)
val releaseVersionName = providers.gradleProperty("autobahn.versionName").getOrElse("dev")

android {
    namespace = "dev.quantumbagel.autobahn"
    compileSdk = 37
    // Pin to the installed build-tools so AGP does not try to download its default.
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "dev.quantumbagel.autobahn"
        minSdk = 33
        targetSdk = 37
        versionCode = releaseVersionCode
        versionName = releaseVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // R8 drops what nothing uses. What it can't see for itself is in the rules.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // No signing config: tools/release.py signs the finished APK, so neither Gradle nor this repository ever sees
            // the key or its passwords.
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        // For kotlin-reflect and a coroutine debugger, which aren't here, and licenses that assets/licenses has already.
        resources.excludes += listOf("kotlin/**", "DebugProbesKt.bin", "META-INF/androidx/**/LICENSE.txt")
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        error += "UnusedResources"
    }
}

composeCompiler {
    // Compose's own map for obfuscated names, which needs a tool that isn't in the offline cache. Names stay readable here.
    includeComposeMappingFile = false
}

dependencies {
    implementation(project(":core"))
    implementation(project(":vehicle"))
    implementation(project(":link"))
    // Projection onto the car screen (identity vault, USB, encoder, input, audio, service).
    implementation(project(":car"))
    // The assistant's Android ports and its Talk and settings UI; it brings :assistant.
    implementation(project(":assistant-android"))
    // Required for the dashboard: the owner starts the companion through Shizuku or adb.
    implementation(project(":windows"))

    // The simulated head unit must never ship in a release build.
    debugImplementation(project(":headunit-sim"))
    // Nor may the simulated drive.
    debugImplementation(testFixtures(project(":vehicle")))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    testImplementation(testFixtures(project(":core")))
    testImplementation(testFixtures(project(":vehicle")))
    testImplementation(testFixtures(project(":assistant")))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // The instrumented suite drives the real activity through real touches and Home's state holder; no Compose UI
    // test artifacts are in the catalog, so none are used.
    androidTestImplementation(project(":headunit-sim"))
    // The scripted model.
    androidTestImplementation(testFixtures(project(":assistant")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
