// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The one startup log line to read with logcat: every phase, in ms, from injected uptime readings. */
class StartupTimingsTest {
    private var now = 0L
    private fun timings() = StartupTimings(processStartMs = 1_000) { now }

    @Test
    fun theLineHasEveryPhaseOnce() {
        val t = timings()
        now = 1_120; t.applicationCreateStarted()
        now = 1_150; t.containerBuilt(startedAtMs = 1_125)
        now = 1_170; t.applicationCreateFinished()
        now = 1_400; t.homePublished()
        now = 1_480
        assertEquals(
            "startup: process to application onCreate 120 ms; application onCreate 50 ms (container 25 ms); " +
                    "saved Home published 400 ms; first Home frame 480 ms (from process start, route home)",
            t.firstHomeFrame("home"),
        )
        now = 9_000
        assertNull("reported once", t.firstHomeFrame("home"))
    }

    @Test
    fun aPhaseNotSeenIsSaidSoNotInvented() {
        val t = timings()
        now = 1_100; t.applicationCreateStarted()
        now = 1_900
        assertEquals(
            "startup: process to application onCreate 100 ms; application onCreate unknown (container unknown); " +
                    "saved Home published unknown; first Home frame 900 ms (from process start, route choose)",
            t.firstHomeFrame("choose"),
        )
    }
}
