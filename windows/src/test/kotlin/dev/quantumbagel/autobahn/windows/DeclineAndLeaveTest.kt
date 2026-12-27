// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.DeclineLimiter
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneMachine
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Declined input is reported at most once a second per pane, and nothing is lost; AppLeft says covered or gone. */
class DeclineAndLeaveTest {
    private fun d(pane: Int, input: String = "touch", reason: DeclineReason = DeclineReason.INTERACTION_GATE) =
        PaneNotice.InputDeclined(pane, 1, input, reason)

    @Test
    fun aBurstIsOneNoticeThenATrailingOneCarryingTheRest() {
        val l = DeclineLimiter()
        assertEquals(d(1), l.offer(d(1), 0))
        for (t in 100L..900L step 100) assertNull(l.offer(d(1, reason = DeclineReason.APP_LEFT), t))
        assertEquals(1_000L, l.flushDueAt(1))
        assertNull("not before its window", l.flush(1, 999))
        val trailing = l.flush(1, 1_000)!!
        assertEquals(DeclineReason.APP_LEFT, trailing.reason)
        assertEquals("the latest of 9, carrying the other 8", 8, trailing.suppressed)
        assertNull("nothing left", l.flush(1, 5_000))
        assertNull(l.flushDueAt(1))
    }

    @Test
    fun atMostOnePerPanePerSecondAndEveryDeclineCountedOnce() {
        val l = DeclineLimiter()
        val emitted = ArrayList<Pair<Long, PaneNotice.InputDeclined>>()
        var offered = 0
        // A tap every 70 ms for 10 s on pane 1, every 450 ms on pane 2, flushing when due.
        for (t in 0L..10_000L step 10) {
            for (pane in listOf(1, 2)) {
                l.flushDueAt(pane)?.let { due -> if (t >= due) l.flush(pane, t)?.let { emitted += t to it } }
            }
            if (t % 70 == 0L) { offered++; l.offer(d(1), t)?.let { emitted += t to it } }
            if (t % 450 == 0L) { offered++; l.offer(d(2), t)?.let { emitted += t to it } }
        }
        l.flush(1, 20_000)?.let { emitted += 20_000L to it }
        l.flush(2, 20_000)?.let { emitted += 20_000L to it }
        for (pane in listOf(1, 2)) {
            val times = emitted.filter { it.second.paneId == pane }.map { it.first }
            assertTrue("pane $pane: $times", times.zipWithNext().all { (a, b) -> b - a >= 1_000 })
        }
        assertEquals("every decline counted once", offered, emitted.sumOf { 1 + it.second.suppressed })
    }

    @Test
    fun anotherPaneIsNotHeldBack() {
        val l = DeclineLimiter()
        assertEquals(d(1), l.offer(d(1), 0))
        assertEquals(d(2), l.offer(d(2), 10))
        assertNull(l.offer(d(1), 20))
    }

    private fun interactiveClock(): PaneMachine = PaneMachine(1, 1, "com.android.deskclock").also {
        it.attached(5)
        it.frameSeen()
        it.topReported("com.android.deskclock/.DeskClock", true)
        assertTrue(it.state is PaneState.Interactive)
    }

    private fun left(out: List<PaneEvent>) = out.filterIsInstance<PaneEvent.AppLeft>().single()

    @Test
    fun aDeniedSurfaceOverTheAppIsReportedAsSuchNotAsClosed() {
        val m = interactiveClock()
        val out = m.topReported(
            "com.android.settings/.Settings\$AppNotificationSettingsActivity", true,
            intendedTaskPresent = true, topDenied = true,
        )
        assertEquals(AppLeftReason.DENIED_SURFACE, left(out).reason)
        assertTrue(m.appHasLeft)
        assertFalse(m.forwardsTouch)
        // Back returns to Clock: interactive again in the same generation, nothing relaunched.
        val back = m.topReported("com.android.deskclock/.DeskClock", true)
        assertTrue(back.any { it is PaneEvent.StateChanged && it.state is PaneState.Interactive })
        assertFalse(m.appHasLeft)
    }

    @Test
    fun anotherScreenOverTheAppIsCoveredAndNothingLeftIsClosed() {
        val m = interactiveClock()
        assertEquals(AppLeftReason.COVERED, left(m.topReported("com.other/.Share", true, intendedTaskPresent = true)).reason)
        m.topReported("com.android.deskclock/.DeskClock", true)
        assertEquals(AppLeftReason.CLOSED, left(m.topReported(null, false, intendedTaskPresent = false)).reason)
        val n = interactiveClock()
        assertEquals(
            "the app's task gone, another app's left on top",
            AppLeftReason.CLOSED, left(n.topReported("com.other/.Main", true, intendedTaskPresent = false)).reason,
        )
    }
}
