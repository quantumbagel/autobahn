// SPDX-License-Identifier: GPL-3.0-or-later
// :probe is a tiny controlled test application for later window-hosting experiments. Plain Android views.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.quantumbagel.autobahn.probe"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "dev.quantumbagel.autobahn.probe"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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
