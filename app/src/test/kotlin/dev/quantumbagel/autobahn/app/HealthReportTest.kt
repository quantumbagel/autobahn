// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import android.app.ApplicationExitInfo
import dev.quantumbagel.autobahn.car.history.CarName
import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.LoadFact
import dev.quantumbagel.autobahn.car.history.Reached
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.output.LoadReason
import dev.quantumbagel.autobahn.car.output.LoadStep
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.settings.exitWords
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One report about Autobahn and its connections, with nothing in it that is not meant to be. */
class HealthReportTest {
    private val well = HealthFacts(
        safeStart = false, stoppedTiles = emptySet(), failures = emptyList(), exits = emptyList(),
        windows = ModeState.Off, car = CarLinkPhase.NONE,
    )
    private val connection = ConnectionRecord(
        startedAt = 0, transport = Transport.USB, reached = Reached.entries.first(), durationMs = 1_200,
        code = DiagnosisCode.DETACHED, car = CarName("Acme", "Roadster", "2026"),
    )

    private fun text(facts: HealthFacts, connections: List<ConnectionRecord> = emptyList(), car: Boolean = false) =
        HealthReport.lines(facts, connections, car, "0.1.0", 36, ZoneOffset.UTC).joinToString("\n")

    @Test
    fun itSaysHowAutobahnIsAndThenTheConnections() {
        val facts = well.copy(
            safeStart = true, stoppedTiles = setOf("trip"), car = CarLinkPhase.CONNECTED,
            exits = listOf(ProcessExit(1_000, 7, ExitKind.LOW_MEMORY)),
            failures = listOf(
                CrashRecord(2_000, "0.1.0 (1)", true, listOf("java.lang.IllegalStateException"), listOf("app.Foo\$bar\$1.invoke:12"), "trip"),
            ),
        )
        assertEquals(
            """
            Autobahn report
            App 0.1.0, Android API 36
            Safe start: yes
            Stopped tiles: trip
            App windows: OFF
            Car: CONNECTED

            Previous exits:
              1970-01-01 00:00:01 LOW_MEMORY

            Problems:
              1970-01-01 00:00:02 closed Autobahn, version 0.1.0 (1), tile trip
                java.lang.IllegalStateException
                at app.Foo${'$'}bar${'$'}1.invoke:12

            Connections:

            #1 1970-01-01 00:00:00, USB
            """.trimIndent(),
            text(facts, listOf(connection)).lineSequence().takeWhile { !it.startsWith("Ended") }.joinToString("\n"),
        )
    }

    @Test
    fun onlyWhatHasTheRightFormGetsOutAndTheCarOnlyWhenAsked() {
        val secret = "12 Elm Street"
        val facts = well.copy(
            stoppedTiles = setOf(secret),
            windows = ModeState.Lost(LostReason.HandshakeFailed(secret)),
            failures = listOf(CrashRecord(0, "1", false, listOf(secret, "a.B"), listOf(secret, "a.B.c:3", "a.B.c: $secret:4"), secret)),
        )
        val out = text(facts, listOf(connection))
        assertFalse(out, out.contains("Elm"))
        assertTrue(out, out.contains("at a.B.c:3") && out.contains("NEEDS_RESTART, helper not accepted"))
        assertFalse(out, out.contains("Acme"))
        assertTrue(text(facts, listOf(connection), car = true).contains("Acme"))
        val unsupported = text(well.copy(windows = ModeState.Unsupported(secret)))
        assertFalse(unsupported, unsupported.contains("Elm"))
    }

    @Test
    fun whatAWarmPhoneOrOneShortOfMemoryHoldsBackIsSaidOnlyWhileItIs() {
        val warm = well.copy(load = Load(step = LoadStep.FEWER_APPS, memoryLow = true))
        assertTrue(text(warm), text(warm).contains("\nCurrent limits: FEWER_APPS, low memory\n"))
        assertFalse(text(well), text(well).contains("Current limits:"))
        val record = connection.copy(load = listOf(LoadFact(5_000, LoadReason.HEAT, LoadStep.PICTURE_SLOWER, memoryLow = false)))
        assertTrue("what a connection held back stays with it", text(well, listOf(record)).contains("Held back, ms: "))
    }

    @Test
    fun whatIsNotKnownIsSaid() {
        val out = text(well.copy(exits = null))
        assertTrue(out, out.contains("unavailable before Android 11"))
        assertTrue(out, out.contains("Problems: none recorded") && out.contains("Connections: none recorded"))
    }

    @Test
    fun everyReasonOfAndroidsHasWordsOfItsOwnAndAHangCountsAsAFailedStart() {
        val words = ExitKind.entries.map(::exitWords)
        assertEquals(words.size, words.toSet().size)
        assertTrue(ExitReasons.kind(ApplicationExitInfo.REASON_ANR).bad)
        assertTrue(ExitReasons.kind(ApplicationExitInfo.REASON_CRASH_NATIVE).bad)
        assertEquals(ExitKind.STOPPED_BY_PERSON, ExitReasons.kind(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals(ExitKind.OTHER, ExitReasons.kind(9_999))
        assertFalse(ExitReasons.kind(ApplicationExitInfo.REASON_LOW_MEMORY).bad)
    }
}
