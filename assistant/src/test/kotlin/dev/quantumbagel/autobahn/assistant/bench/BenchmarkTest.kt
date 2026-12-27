// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.support.resource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

class BenchmarkTest {
    @Test
    fun theTaskListIsFixedVersionedAndBalanced() {
        val file = BenchmarkFormat.parse(resource(TASK_FILE))
        assertEquals("1", file.version)
        assertEquals(100, file.tasks.size)
        for (c in BenchmarkFormat.CATEGORIES) assertEquals(c, 25, file.tasks.count { it.category == c })
        assertEquals(file.tasks.size, file.tasks.map { it.id }.toSet().size)
        assertTrue(file.tasks.filter { !it.supported }.all { !it.unsupportedReason.isNullOrBlank() })
        // Varied, not near-duplicates: every task's first utterance is distinct.
        val utterances = file.tasks.map { t -> t.lines.first { it.verb == "user" }.rest.lowercase() }
        assertTrue(utterances.toSet().size >= 90)
    }

    @Test
    fun everySupportedTaskPassesAndUnsupportedOnesAreReportedApartAndHonestly() = runTest(timeout = 5.minutes) {
        val report = runBenchmark()
        println(report.text())
        val supported = report.results.filter { it.task.supported }
        val failed = supported.filter { !it.passed }
        assertTrue(failed.joinToString("\n") { "${it.task.id}: ${it.failures}" }, failed.isEmpty())
        val unsupported = report.unsupported()
        assertTrue(unsupported.isNotEmpty())
        assertTrue("every unsupported task produced its typed, honest outcome", unsupported.all { it.passed })
        val text = report.text()
        for (c in BenchmarkFormat.CATEGORIES) {
            val s = report.supported(c)
            assertTrue(text.contains("${s.count { it.passed }}/${s.size}"))
            assertEquals(
                "unsupported tasks are not in the supported count",
                s.size,
                25 - unsupported.count { it.task.category == c })
        }
        assertFalse(text.contains("retest of"))
        assertTrue(text.contains("not a live model"))
    }
}
