// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneMachine
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Attach
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Park
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Release
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val APP = "dev.example.app"

/**
 * A pane parked for a recreated activity (`WindowHost.park`): its grace timer, what ends it, and that its close reaches
 * the companion. [PaneOwnership] owns the park's identity and the expiry decision; the small host below applies it the
 * way `WindowHost` does (attach, detach, park, expire, discard, finished, forget), with a fake companion that counts
 * displays and closes and a virtual clock. Simulated: no Android, no real time.
 */
class ParkedPaneTest {
    private class View(val name: String) {
        override fun toString() = name
    }

    /** Virtual time: tasks run in order of due time when the clock is advanced. */
    private class Clock {
        var now = 0L
            private set
        private var seq = 0
        private val tasks = ArrayList<Task>()

        private class Task(val due: Long, val seq: Int, val run: () -> Unit)

        val pending: Int get() = tasks.size

        fun schedule(ms: Long, run: () -> Unit): PaneOwnership.Cancel {
            val t = Task(now + ms, seq++, run)
            tasks += t
            return PaneOwnership.Cancel { tasks.remove(t) }
        }

        fun advanceTo(t: Long) {
            while (true) {
                val next = tasks.filter { it.due <= t }.minWithOrNull(compareBy({ it.due }, { it.seq })) ?: break
                tasks.remove(next)
                now = next.due
                next.run()
            }
            now = t
        }
    }

    /** The companion's side: one display per pane id, at a wire generation; the hosted app's task on it. */
    private class FakeCompanion(private val clock: Clock) {
        val displays = HashMap<Int, Int>()
        val tasks = HashMap<Int, Int>()
        var closes = 0
        val closedAt = ArrayList<Long>()
        var suspends = 0

        fun open(paneId: Int, wire: Int) {
            displays[paneId] = wire
            tasks[paneId] = 1
        }

        fun suspend(paneId: Int, wire: Int) {
            if (displays[paneId] == wire) suspends++
        }

        fun close(paneId: Int, wire: Int) {
            if (displays[paneId] != wire) return
            displays.remove(paneId)
            tasks.remove(paneId)
            closes++
            closedAt += clock.now
        }
    }

    private val grace = 5_000L
    private val clock = Clock()
    private var companion: FakeCompanion? = FakeCompanion(clock)
    private var on = true
    private val ownership = PaneOwnership<View>()
    private val sessions = HashMap<Int, Session>()
    private var expired = 0

    /** As `PaneSession`: the state machine, and the companion calls it makes only while the mode is on. */
    private inner class Session(val paneId: Int, val generation: Int, var owner: View) {
        val machine = PaneMachine(paneId, generation, APP)
        val wire = generation * 2
        val isFinished: Boolean get() = machine.state.isTerminal
        val state: PaneState get() = machine.state

        fun open() {
            companion!!.open(paneId, wire)
            machine.attached(7)
            machine.frameSeen()
            machine.topReported("$APP/.Main", true)
        }

        fun suspend() {
            if (isFinished) return
            if (on) companion?.suspend(paneId, wire)
            machine.suspended()
        }

        fun close() {
            if (!isFinished && on) companion?.close(paneId, wire)
            emit(machine.closed())
            forget(this)
        }

        fun replaced() {
            if (!isFinished && on) companion?.close(paneId, wire)
            emit(machine.closed())
        }

        fun companionGone() = emit(machine.failed("the companion stopped", PaneFailure.COMPANION_GONE))

        private fun emit(events: List<*>) {
            if (events.isNotEmpty() && isFinished) finished(this)
        }
    }

    // ---------------------------------------------------------------------------- the host, as WindowHost applies it

    private fun attach(view: View, paneId: Int, generation: Int): Pair<Attach<View>, Session?> {
        val existing = sessions[paneId]?.takeIf { !it.isFinished && it.generation == generation }
        val a = ownership.attach(paneId, generation, view)
        val s = when (a) {
            is Attach.Open -> {
                sessions[paneId]?.takeIf { !it.isFinished }?.replaced()
                Session(paneId, generation, view).also {
                    sessions[paneId] = it
                    it.open()
                }
            }

            is Attach.Resume, is Attach.HandOver -> existing?.also {
                it.owner = view
                it.machine.resumed()
            }

            else -> existing
        }
        return a to s
    }

    private fun detach(view: View, s: Session) {
        when (ownership.release(s.paneId, s.generation, view)) {
            is Release.HandBack -> Unit
            Release.Close -> s.close()
            Release.StopWaiting -> Unit
            Release.Unknown -> if (s.owner === view && sessions[s.paneId] === s) s.close()
        }
    }

    private fun park(view: View, s: Session): Park? {
        if (s.isFinished || !on) {
            detach(view, s)
            return null
        }
        val kept = ownership.park(s.paneId, s.generation, view) { token -> clock.schedule(grace) { expire(s, token) } }
        when (kept) {
            is Park.Kept -> s.suspend()
            Park.AlreadyKept -> Unit
            Park.NotKept -> detach(view, s)
        }
        return kept
    }

    private fun expire(s: Session, token: Int) {
        if (!ownership.expireParked(s.paneId, s.generation, token)) return
        expired++
        s.close()
    }

    private fun discard(s: Session) {
        ownership.discard(s.paneId, s.generation)
        s.close()
    }

    private fun finished(s: Session) {
        val parked = ownership.isParked(s.paneId, s.generation)
        if (parked && sessions[s.paneId] !== s) return
        ownership.finished(s.paneId, s.generation)
        if (parked) forget(s)
    }

    private fun forget(s: Session) {
        if (sessions[s.paneId] === s) sessions.remove(s.paneId)
    }

    private val first = View("first activity")
    private val second = View("second activity")
    private val third = View("third activity")

    private fun openInteractive(view: View, paneId: Int = 93, generation: Int = 1): Session {
        val s = attach(view, paneId, generation).second!!
        assertTrue(s.state is PaneState.Interactive)
        return s
    }

    // ---------------------------------------------------------------------------- tests

    @Test
    fun aStaleTimerOfAnEarlierParkDoesNotCloseALaterPark() {
        val s = openInteractive(first)
        park(first, s)
        clock.advanceTo(100)
        assertTrue(attach(second, 93, 1).first is Attach.Resume)
        clock.advanceTo(2_000)
        park(second, s) // a second rotation within the grace
        clock.advanceTo(5_000) // when the first park's timer was due
        assertTrue("still parked: the second park has its own grace", ownership.isParked(93, 1))
        assertEquals("the display and the app's task are kept", 1, companion!!.displays.size)
        assertEquals(0, companion!!.closes)
        clock.advanceTo(7_000)
        assertEquals("closed once, at the second park's own deadline", listOf(7_000L), companion!!.closedAt)
        assertEquals(1, expired)
    }

    @Test
    fun aParkNobodyTakesBackIsClosedOnTheCompanionOnceAndForgotten() {
        val s = openInteractive(first)
        park(first, s)
        assertEquals("suspended, not closed", 1, companion!!.suspends)
        clock.advanceTo(4_999)
        assertEquals(1, companion!!.displays.size)
        clock.advanceTo(60_000)
        assertEquals(1, companion!!.closes)
        assertTrue("display released", companion!!.displays.isEmpty())
        assertTrue("the hosted app's task removed", companion!!.tasks.isEmpty())
        assertEquals(1, expired)
        assertEquals(PaneState.Closed, s.state)
        assertNull("the session is forgotten", sessions[93])
        assertNull("ownership forgets it", ownership.holderOf(93, 1))
        assertEquals(0, clock.pending)
    }

    @Test
    fun aParkTakenBackLeavesItsTimerNothingToDo() {
        val s = openInteractive(first)
        park(first, s)
        clock.advanceTo(46)
        val (a, back) = attach(second, 93, 1)
        assertEquals(Attach.Resume(first), a)
        assertEquals("the same session: the app keeps its task", s, back)
        assertEquals("the timer is cancelled", 0, clock.pending)
        clock.advanceTo(60_000)
        assertEquals(0, companion!!.closes)
        assertEquals(0, expired)
        assertEquals(second, ownership.holderOf(93, 1))
    }

    @Test
    fun afterAnExpiryTheSameIdAndGenerationOpensANewPane() {
        val s = openInteractive(first)
        park(first, s)
        clock.advanceTo(5_000)
        assertEquals(1, companion!!.closes)
        val (a, fresh) = attach(second, 93, 1)
        assertEquals("a fresh pane, not the closed one resumed", Attach.Open<View>(null, emptyList()), a)
        assertNotSame(s, fresh)
        assertTrue(fresh!!.state is PaneState.Interactive)
        assertEquals("a new display for it", 1, companion!!.displays.size)
        assertEquals(PaneState.Closed, s.state)
    }

    /** The tablet's sequence (Y_RecreationKeepsAppTest t1 then t2, 2026-12-19), with its times relative to t1's park. */
    @Test
    fun aPaneReopenedAfterATakeBackAndParkedAgainIsClosedAtItsOwnGrace() {
        val s1 = openInteractive(first) // t1
        park(first, s1)
        clock.advanceTo(46)
        attach(second, 93, 1) // taken back
        clock.advanceTo(455)
        detach(second, s1) // t1 ends: closed normally
        assertEquals(1, companion!!.closes)
        clock.advanceTo(1_734)
        val s2 = openInteractive(third) // t2: the same pane id and generation again
        clock.advanceTo(2_115)
        park(third, s2)
        clock.advanceTo(5_000) // when t1's timer was due
        assertTrue("t2's pane is still kept", ownership.isParked(93, 1))
        assertEquals(1, companion!!.displays.size)
        clock.advanceTo(7_115)
        assertEquals("t2's display released at its own grace", 0, companion!!.displays.size)
        assertEquals(listOf(455L, 7_115L), companion!!.closedAt)
        assertEquals(PaneState.Closed, s2.state)
        assertNull(sessions[93])
        assertEquals(1, expired)
    }

    @Test
    fun theHostedAppEndingWhileParkedStillHasItsPaneClosedAtTheGrace() {
        val s = openInteractive(first)
        park(first, s)
        clock.advanceTo(1_000)
        companion!!.tasks.remove(93) // the hosted app's process ended; its task went with it
        clock.advanceTo(5_000)
        assertTrue("the display is released all the same", companion!!.displays.isEmpty())
        assertEquals(1, companion!!.closes)
        assertEquals(PaneState.Closed, s.state)
        assertNull(sessions[93])
    }

    @Test
    fun aParkedPaneWhoseCompanionWentAwayEndsLostAndItsTimerNeverReachesTheNextCompanion() {
        val s = openInteractive(first)
        park(first, s)
        clock.advanceTo(1_000)
        companion = null
        on = false
        s.companionGone()
        assertEquals(PaneFailure.COMPANION_GONE, (s.state as PaneState.Failed).failure)
        assertEquals("the timer is cancelled", 0, clock.pending)
        assertNull("forgotten: its view went away", sessions[93])
        val next = FakeCompanion(clock)
        companion = next // a new connection
        on = true
        clock.advanceTo(60_000)
        assertEquals(
            "still lost, not turned into Closed",
            PaneFailure.COMPANION_GONE,
            (s.state as PaneState.Failed).failure
        )
        assertEquals(0, expired)
        assertEquals(0, next.closes)
        assertEquals(
            "a view binding it again opens it anew",
            Attach.Open<View>(null, emptyList()),
            attach(second, 93, 1).first
        )
    }

    @Test
    fun aParkedPaneDiscardedBeforeItsTimerIsClosedOnceAndTheTimerDoesNothing() {
        val s = openInteractive(first)
        park(first, s)
        clock.advanceTo(1_000)
        discard(s)
        assertEquals(1, companion!!.closes)
        assertEquals(0, clock.pending)
        val s2 = openInteractive(second) // the same id and generation, opened and parked again
        park(second, s2)
        clock.advanceTo(5_000)
        assertTrue(ownership.isParked(93, 1))
        assertEquals(1, companion!!.closes)
        clock.advanceTo(6_000)
        assertEquals(listOf(1_000L, 6_000L), companion!!.closedAt)
        assertEquals(1, expired)
    }

    @Test
    fun aParkedPaneReplacedByANewerGenerationIsClosedOnceAndTheTimerDoesNothing() {
        val s1 = openInteractive(first, generation = 1)
        park(first, s1)
        clock.advanceTo(1_000)
        val (a, s2) = attach(second, 93, 2)
        assertEquals(Attach.Open(1, listOf(first)), a)
        assertEquals("generation 1 closed by the replacement", 1, companion!!.closes)
        assertEquals(0, clock.pending)
        park(second, s2!!)
        clock.advanceTo(5_000)
        assertTrue("generation 2 keeps its own grace", ownership.isParked(93, 2))
        assertEquals(1, companion!!.closes)
        clock.advanceTo(6_000)
        assertEquals(listOf(1_000L, 6_000L), companion!!.closedAt)
    }

    @Test
    fun parkingTwiceKeepsTheFirstDeadlineAndClosesOnce() {
        val s = openInteractive(first)
        assertTrue(park(first, s) is Park.Kept)
        clock.advanceTo(2_000)
        assertEquals(Park.AlreadyKept, park(first, s))
        assertEquals("one suspend, one timer", 1, companion!!.suspends)
        assertEquals(1, clock.pending)
        clock.advanceTo(10_000)
        assertEquals(listOf(5_000L), companion!!.closedAt)
        assertEquals(1, expired)
    }

    @Test
    fun aParkWhileTheModeIsOffLetsGoAtOnce() {
        val s = openInteractive(first)
        on = false
        assertNull(park(first, s))
        assertEquals("nothing armed", 0, clock.pending)
        assertEquals(PaneState.Closed, s.state)
        assertNull(sessions[93])
        assertFalse(ownership.isParked(93, 1))
        assertEquals(0, companion!!.suspends)
    }
}
