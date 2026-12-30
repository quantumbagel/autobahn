// SPDX-License-Identifier: GPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :headunit-sim is a deterministic simulated head unit. Plain Kotlin/JVM; :app uses it from debug builds only.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
}

dependencies {
    api(project(":link"))
    api(libs.kotlinx.coroutines.core)

    testImplementation(project(":core"))
    // Windows to press that need no app.
    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Loopback TCP runner: ./gradlew --offline :headunit-sim:runSimulator --args="--port 5277"
tasks.register<JavaExec>("runSimulator") {
    group = "application"
    description = "Runs the simulated head unit on 127.0.0.1 and prints PASS/FAIL."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "dev.quantumbagel.autobahn.headunit.TcpRunnerKt"
}
