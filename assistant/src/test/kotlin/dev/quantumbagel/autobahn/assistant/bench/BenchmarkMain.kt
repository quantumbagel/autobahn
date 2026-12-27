// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.support.TIMELINES
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.resource
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes

const val TASK_FILE: String = "/bench/autobahn-bench-v1.tasks"

/** Runs the task list on the test scheduler's virtual time: deterministic, and nothing sleeps. */
suspend fun TestScope.runBenchmark(): BenchReport {
    val file = BenchmarkFormat.parse(resource(TASK_FILE))
    val runner = BenchmarkRunner(
        corpus = corpus(),
        timelines = TIMELINES,
        now = { 1_000_000L + testScheduler.currentTime },
        scope = backgroundScope,
        settle = { testScheduler.runCurrent() },
    )
    return runner.run(file)
}

/** `./gradlew --offline :assistant:benchmark` */
fun main() = runTest(timeout = 5.minutes) {
    println(runBenchmark().text())
}
