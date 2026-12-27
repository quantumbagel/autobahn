// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import dev.quantumbagel.autobahn.app.CrashRecord
import dev.quantumbagel.autobahn.app.ExitKind
import dev.quantumbagel.autobahn.app.ProcessExit
import org.junit.Assert.assertEquals
import org.junit.Test

/** Health lists what went wrong once, newest first, and keeps ordinary endings apart. */
class HealthEventsTest {
    private fun failure(at: Long, ended: Boolean = true) =
        CrashRecord(at, "0.1.0 (1)", ended, listOf("java.lang.IllegalStateException"), emptyList())

    private fun exit(at: Long, kind: ExitKind) = ProcessExit(at, 7, kind)

    @Test
    fun aCrashBothSawIsToldOnce() {
        val crash = failure(100_000)
        val events = healthEvents(listOf(crash), listOf(exit(100_400, ExitKind.CRASH)))
        assertEquals(listOf(HealthEvent.Failed(crash)), events)
    }

    @Test
    fun aCrashOnlyAndroidSawIsKept() {
        val crash = exit(500_000, ExitKind.CRASH)
        // Autobahn went on after the one beside it, and the other is long before.
        val noted = listOf(failure(500_100, ended = false), failure(100_000))
        assertEquals(
            listOf(HealthEvent.Failed(noted[0]), HealthEvent.Closed(crash), HealthEvent.Failed(noted[1])),
            healthEvents(noted, listOf(crash)),
        )
    }

    @Test
    fun everyEndingIsInExactlyOneList() {
        val exits = ExitKind.entries.mapIndexed { i, kind -> exit(i * 100_000L, kind) }
        val problems = healthEvents(emptyList(), exits).map { (it as HealthEvent.Closed).exit }
        val usual = usualEnds(exits)
        assertEquals(exits.toSet(), (problems + usual).toSet())
        assertEquals(exits.size, problems.size + usual.size)
        assertEquals(
            setOf(
                ExitKind.CRASH, ExitKind.NATIVE_CRASH, ExitKind.NOT_RESPONDING, ExitKind.COULD_NOT_START,
                ExitKind.LOW_MEMORY, ExitKind.TOO_MUCH_POWER,
            ),
            problems.map { it.kind }.toSet(),
        )
    }
}
