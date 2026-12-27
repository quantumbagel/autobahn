// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.GenerationGate
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneMachine
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneMachineTest {
    private val clock = "com.android.deskclock/com.android.deskclock.DeskClock"

    private fun states(events: List<PaneEvent>) =
        events.filterIsInstance<PaneEvent.StateChanged>().map { it.state::class.simpleName }

    @Test
    fun statesComeInOrderWhenFactsArriveInOrder() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        val out = m.start() + m.attached(5) + m.frameSeen() + m.topReported(clock, true)
        assertEquals(listOf("Requested", "Attached", "FrameSeen", "AppConfirmed", "Interactive"), states(out))
        assertTrue(m.forwardsTouch)
    }

    @Test
    fun statesComeInOrderWhenTheAppIsConfirmedBeforeTheFrame() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        val out = m.start() + m.topReported(clock, true) + m.attached(5) + m.frameSeen()
        assertEquals(listOf("Requested", "Attached", "FrameSeen", "AppConfirmed", "Interactive"), states(out))
    }

    @Test
    fun noTouchBeforeARealFrameOrTheIntendedApp() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        m.attached(5)
        m.topReported(clock, true)
        assertFalse("app on top but no frame", m.forwardsTouch)
        val n = PaneMachine(2, 1, "com.android.deskclock")
        n.attached(6)
        n.frameSeen()
        n.topReported("com.other/.Main", true)
        assertFalse("frame but the wrong app", n.forwardsTouch)
        assertEquals(PaneState.FrameSeen(6), n.state)
        n.topReported(clock, false)
        assertFalse("intended app but not visible", n.forwardsTouch)
    }

    @Test
    fun anotherAppOnTopEndsInteractiveAndSaysSo() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        m.attached(5)
        m.frameSeen()
        m.topReported(clock, true)
        val out = m.topReported("com.android.settings/.Settings", true)
        assertTrue(out.any { it is PaneEvent.AppLeft && it.nowOnTop == "com.android.settings/.Settings" })
        assertEquals(PaneState.FrameSeen(5), m.state)
        assertFalse(m.forwardsTouch)
        m.topReported(clock, true)
        assertTrue(m.forwardsTouch)
    }

    @Test
    fun suspendNeedsANewFrameOnResume() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        m.attached(5)
        m.frameSeen()
        m.topReported(clock, true)
        assertEquals(listOf("Suspended"), states(m.suspended()))
        assertFalse(m.forwardsTouch)
        assertEquals("frames are ignored while suspended", emptyList<PaneEvent>(), m.frameSeen())
        assertEquals(listOf("Attached"), states(m.resumed()))
        assertEquals(listOf("FrameSeen", "AppConfirmed", "Interactive"), states(m.frameSeen()))
    }

    @Test
    fun failedAndClosedAreFinal() {
        val m = PaneMachine(1, 1, "a.b")
        m.attached(5)
        assertEquals(listOf("Failed"), states(m.failed("boom")))
        assertEquals(emptyList<PaneEvent>(), m.frameSeen())
        assertEquals(emptyList<PaneEvent>(), m.topReported("a.b/.X", true))
        assertEquals(emptyList<PaneEvent>(), m.failed("again"))
        assertEquals(listOf("Closed"), states(m.closed()))
        assertEquals(emptyList<PaneEvent>(), m.closed())
    }

    @Test
    fun retargetAfterATaskMovedHere() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        m.attached(5)
        m.frameSeen()
        m.topReported(clock, true)
        m.topReported("dev.probe/.Main", true)
        assertFalse(m.forwardsTouch)
        m.retarget("dev.probe")
        assertTrue(m.forwardsTouch)
        assertEquals("dev.probe", m.intendedPackage)
    }

    @Test
    fun everyEventNamesItsPaneAndGeneration() {
        val m = PaneMachine(7, 3, "a.b")
        val out = m.start() + m.attached(1) + m.frameSeen() + m.topReported("a.b/.X", true) + m.closed()
        assertTrue(out.all { it.paneId == 7 && it.generation == 3 })
    }

    @Test
    fun generationGateDropsLateEvents() {
        val gate = GenerationGate()
        gate.open(1, 1)
        assertTrue(gate.admit(1, 1))
        gate.open(1, 2)
        assertFalse("generation 1 was replaced", gate.admit(1, 1))
        assertTrue(gate.admit(1, 2))
        assertFalse("unknown pane", gate.admit(9, 1))
        gate.close(1, 1)
        assertEquals("closing an old generation keeps the new one", 2, gate.currentOf(1))
        gate.close(1, 2)
        assertFalse(gate.admit(1, 2))
        assertEquals(3, gate.staleDropped)
    }

    @Test
    fun noInteractiveWhileTheAppsWindowDoesNotTakeTouchesYet() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        m.attached(5)
        m.frameSeen()
        val out = m.topReported(clock, true, inputReady = false, notReadyReason = "a starting window is on the display")
        assertEquals("on top and visible, but the splash covers it", PaneState.FrameSeen(5), m.state)
        assertFalse(m.forwardsTouch)
        assertFalse(m.wasEverConfirmed)
        assertEquals(listOf<String?>(), states(out))
        assertEquals("a starting window is on the display", m.inputNotReadyReason)
        assertEquals(listOf("AppConfirmed", "Interactive"), states(m.topReported(clock, true, inputReady = true)))
        assertTrue(m.forwardsTouch)
        assertEquals(null, m.inputNotReadyReason)
    }

    // ------------------------------------------------------------------------------------------------ settling

    private fun interactive(): PaneMachine = PaneMachine(1, 1, "com.android.deskclock").also {
        it.attached(5); it.frameSeen(); it.topReported(clock, true)
    }

    @Test
    fun item1_aResizeLeavesInteractiveForSettlingNotAppLeftAndComesBackByItself() {
        val m = interactive()
        val out = m.resizing()
        assertEquals(listOf("Settling"), states(out))
        assertFalse("touches are declined while settling", m.forwardsTouch)
        assertTrue(m.isSettling)
        // The companion's look while the window still settles: not ready, settling.
        val still = m.topReported(clock, true, inputReady = false, notReadyReason = "transition snapshot covers the display", settling = true)
        assertTrue("a resize is not the app leaving: $still", still.none { it is PaneEvent.AppLeft })
        assertTrue(m.isSettling)
        val back = m.topReported(clock, true, inputReady = true)
        assertEquals("straight back, without walking the start states again", listOf("Interactive"), states(back))
        assertTrue(m.forwardsTouch)
        assertFalse(m.appHasLeft)
    }

    @Test
    fun aResizeBeforeTheAppWasEverConfirmedIsNotSettling() {
        val m = PaneMachine(1, 1, "com.android.deskclock")
        m.attached(5); m.frameSeen()
        m.resizing()
        assertEquals(PaneState.FrameSeen(5), m.state)
        m.topReported(clock, true, inputReady = true)
        assertTrue(m.state is PaneState.Interactive)
    }

    @Test
    fun notReadyWithoutSettlingIsStillTheAppBeingCovered() {
        val m = interactive()
        val out = m.topReported(clock, true, inputReady = false, notReadyReason = "a starting window is on the display")
        assertTrue(out.any { it is PaneEvent.AppLeft })
    }
}
