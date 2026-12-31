// SPDX-License-Identifier: GPL-3.0-or-later
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :assistant is a plain Kotlin/JVM library: one conversation for speech and typed text, the tool registry, the
// deterministic gate, the microphone state machine and the provider port. android.*, androidx.* and any HTTP client
// are not on its classpath; everything Android-specific or networked is a port the app implements.
// It depends on :core (layout edits) and :vehicle (driving policy, signals, automations), coroutines and
// kotlinx-serialization-json only.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // The fakes, the rig and the benchmark runner live in `src/testFixtures`: other modules' tests use them, and a
    // release build never contains them (security review N7).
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
    api(project(":core"))
    api(project(":vehicle"))
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)

    // Replayed drives, for the rig and the benchmark.
    testFixturesApi(testFixtures(project(":vehicle")))
    // Windows that need no app, for the rig.
    testFixturesImplementation(testFixtures(project(":core")))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// The Autobahn assistant benchmark (scripted model moves; measures the execution layer, not a live model).
// `./gradlew --offline :assistant:benchmark` prints success by category and the unsupported cases separately.
tasks.register<JavaExec>("benchmark") {
    group = "verification"
    description = "Runs the Autobahn assistant benchmark task list through the real session."
    val test = sourceSets["test"]
    dependsOn(tasks.named("testClasses"))
    classpath = test.runtimeClasspath
    mainClass.set("dev.quantumbagel.autobahn.assistant.bench.BenchmarkMainKt")
}

// The live tasks (`bench/live-v2.tasks`) against a real model, on a real clock. Opt-in and outside every other task: it reads
// the endpoint, model and key from the environment, does nothing without them, sends requests that can cost money, stops at a
// spending limit, and writes its scorecards under build/reports/live-benchmark.
tasks.register<JavaExec>("liveBenchmark") {
    group = "verification"
    description = "Runs the live tasks against the model named by AUTOBAHN_BENCH_* and scores what happened (costs money)."
    val test = sourceSets["test"]
    dependsOn(tasks.named("testClasses"))
    classpath = test.runtimeClasspath
    mainClass.set("dev.quantumbagel.autobahn.assistant.bench.LiveBenchmarkMainKt")
    args(layout.buildDirectory.dir("reports/live-benchmark").get().asFile.path)
}
