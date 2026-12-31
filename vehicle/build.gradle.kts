// SPDX-License-Identifier: GPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :vehicle is a plain Kotlin/JVM library (vehicle signals, driving policy, automations).
// android.*, androidx.* and Compose are not on its classpath, so importing them is a compile error.
// It depends on nothing but coroutines and kotlinx-serialization-json; in particular not on :core.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // The replay of drives lives in `src/testFixtures`: tests and debug builds use it, and a release build never contains it.
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        // Compile against Java 17's API, not the running JDK's, as the apps' Java 17 target does.
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
