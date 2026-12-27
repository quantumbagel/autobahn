// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.lane.SerialLane
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.GestureRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The companion's per-pane touch input with a fake input dispatcher and app (who holds a pointer down, what it counted)
 * and virtual time. Item numbers refer to the stabilization task: 1 settling, 2 per-pane ordered delivery, 3 gesture
 * integrity, 6 accounting.
 */
class PaneInputTest {
    private var now = 0L

    /** The input dispatcher and the app behind it. */
    private inner class FakeApp(val takes: (Long) -> Boolean = { true }, val upTaken: (Long) -> Boolean = { true }) :
        InputPort {
        val injected = ArrayList<String>()
        val downsAt = ArrayList<Pair<Long, Long>>() // (when the app got it, its eventTime)
        val tapsAt = ArrayList<Long>()
        var pointerDown = false
        var lastAction = -1

        override fun inject(displayId: Int, event: TouchIn, confirm: Boolean): Boolean {
            injected += "${name(event.masked)}${if (confirm) "!" else ""}@${event.downTime}"
            if (!takes(now)) return !confirm
            if (event.masked == TouchIn.UP && !upTaken(now)) return false
            lastAction = event.masked
            when (event.masked) {
                TouchIn.DOWN -> {
                    pointerDown = true
                    downsAt += now to event.eventTime
                }

                TouchIn.UP -> if (pointerDown) {
                    pointerDown = false
                    tapsAt += now
                }

                TouchIn.CANCEL -> pointerDown = false
            }
            return true
        }

        private fun name(a: Int) = when (a) {
            TouchIn.DOWN -> "DOWN"; TouchIn.UP -> "UP"; TouchIn.CANCEL -> "CANCEL"; else -> "MOVE"
        }
    }

    private val direct = Executor { it.run() }
    private val reported = ArrayList<Pair<DeclineReason, String>>()

    private fun input(
        app: InputPort,
        lane: SerialLane = SerialLane(direct, 64) { throw it },
        settling: () -> String? = { null },
        unavailable: () -> String? = { null },
        refusal: () -> String? = { null },
    ) = PaneInput(
        paneId = 7, generation = 2, lane = lane, port = app, now = { now }, displayId = { 333 },
        unavailable = unavailable, settling = settling, refusal = refusal,
        declined = { r, why -> reported += r to why },
    )

    private fun ev(action: Int, down: Long, at: Long = down) =
        TouchIn(action, down, at, intArrayOf(0), floatArrayOf(403f, 226f, 1f, 1f))

    private fun tap(i: PaneInput, down: Long, upAfter: Long = 30) {
        now = down
        i.offer(ev(TouchIn.DOWN, down))
        now = down + upAfter
        i.offer(ev(TouchIn.UP, down, down + upAfter))
    }

    private fun assertAccounted(i: PaneInput, forwarded: Int) {
        val s = i.ledger.snapshot()
        assertEquals("forwarded", forwarded, s.forwarded)
        assertEquals(
            "delivered + declined + abandoned + in flight == forwarded: $s",
            s.forwarded,
            s.delivered + s.declined.values.sum() + s.abandoned + s.inFlight
        )
    }

    // ------------------------------------------------------------------------------------------------ the regression

    /**
     * The 15-of-30 endurance signature (8 taps on time, a ~1.5 s stall, a burst with stale timestamps): a resize, then
     * a display transition in which no window takes input from 950 to 2450 ms. Before the fix the companion held and
     * re-sent the touch-down on the binder thread and injected the backlog at once with its old timestamps. Now a
     * touch-down while settling or with no target is declined and reported, and nothing is delivered late.
     */
    @Test
    fun noStaleTimestampBurstAfterAResize() {
        val app = FakeApp(takes = { it !in 950 until 2450 })
        val i = input(app, settling = { if (now < 60) "the display is being resized" else null })
        for (k in 0 until 30) tap(i, 100L + k * 100)
        val late = app.downsAt.filter { (at, made) -> at - made > 100 }
        val burst = app.tapsAt.windowed(5).firstOrNull { it.last() - it.first() <= 30 }
        assertTrue("touch-downs reached the app late: $late", late.isEmpty())
        assertTrue("a burst of taps within 30 ms: $burst", burst == null)
        assertAccounted(i, 30)
        val s = i.ledger.snapshot()
        assertEquals("taps the app counted are the delivered ones", app.tapsAt.size, s.delivered)
        assertEquals(
            "15 taps fell in the transition, each declined once",
            mapOf(DeclineReason.NO_TARGET to 15),
            s.declined
        )
        assertEquals(15, reported.size)
        assertFalse("no pointer left down", app.pointerDown)
    }

    // ------------------------------------------------------------------------------------------------ 1. settling

    @Test
    fun item1_aTouchWhileSettlingIsDeclinedAndReportedNeverDeliveredLater() {
        val app = FakeApp()
        var settling: String? = "the display is being resized"
        val i = input(app, settling = { settling })
        tap(i, 100)
        tap(i, 200)
        settling = null
        tap(i, 300)
        assertEquals(listOf("DOWN!@300", "UP!@300"), app.injected)
        assertEquals(listOf(DeclineReason.SETTLING, DeclineReason.SETTLING), reported.map { it.first })
        assertEquals(1, i.ledger.snapshot().delivered)
        assertAccounted(i, 3)
    }

    @Test
    fun aSuspendedPaneDeclinesAsNotInteractive() {
        val app = FakeApp()
        val i = input(app, unavailable = { "suspended" })
        tap(i, 100)
        assertTrue(app.injected.isEmpty())
        assertEquals(DeclineReason.NOT_INTERACTIVE, reported.single().first)
        assertAccounted(i, 1)
    }

    @Test
    fun aDeniedSurfaceOnTopIsRefusedPerGesture() {
        val app = FakeApp()
        val i = input(app, refusal = { "settings is on top" })
        tap(i, 100)
        assertTrue(app.injected.isEmpty())
        assertEquals(DeclineReason.DENIED_SURFACE, reported.single().first)
        assertAccounted(i, 1)
    }

    // ------------------------------------------------------------------------------------------------ 2. ordering

    @Test
    fun item2_oneStuckPaneDoesNotDelayAnother() {
        val release = CountDownLatch(1)
        val bGot = CountDownLatch(2)
        val a = object : InputPort {
            override fun inject(displayId: Int, event: TouchIn, confirm: Boolean): Boolean {
                release.await(5, TimeUnit.SECONDS) // a dispatcher call that does not come back
                return true
            }
        }
        val b = object : InputPort {
            override fun inject(displayId: Int, event: TouchIn, confirm: Boolean): Boolean {
                bGot.countDown()
                return true
            }
        }
        val pool = Executors.newCachedThreadPool()
        val binder = Executors.newSingleThreadExecutor() // one-way calls on one node: one after another
        try {
            val ia = input(a, SerialLane(pool, 64) { throw it })
            val ib = input(b, SerialLane(pool, 64) { throw it })
            binder.execute { ia.offer(ev(TouchIn.DOWN, 0)) }
            binder.execute { ib.offer(ev(TouchIn.DOWN, 0)) }
            binder.execute { ib.offer(ev(TouchIn.UP, 0, 30)) }
            assertTrue("pane B's tap waited for pane A's stuck touch-down", bGot.await(2, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            binder.shutdown()
            pool.shutdown()
        }
    }

    /** A lane whose tasks run only when the test says so. */
    private class ManualExecutor : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    @Test
    fun item2_aTouchCannotOvertakeTheResizeBeforeIt() {
        val app = FakeApp()
        val exec = ManualExecutor()
        val lane = SerialLane(exec, 64) { throw it }
        var settling: String? = null
        val i = input(app, lane, settling = { settling })
        now = 100
        i.offer(ev(TouchIn.DOWN, 100))
        i.offer(ev(TouchIn.UP, 100, 130))
        // The resize is queued on the same lane after that tap, and before the next one (CompanionServer.applySize).
        lane.force { settling = "the display is being resized" }
        i.cancelGesture("the display is being resized")
        i.offer(ev(TouchIn.DOWN, 200))
        i.offer(ev(TouchIn.UP, 200, 230))
        now = 230
        exec.runAll()
        assertEquals(
            "the first tap was made before the resize and went in whole",
            listOf("DOWN!@100", "UP!@100"),
            app.injected
        )
        assertEquals(listOf(DeclineReason.SETTLING), reported.map { it.first })
        assertAccounted(i, 2)
    }

    @Test
    fun item2_aFullQueueDropsWholeGesturesAndReportsThemOnce() {
        val app = FakeApp()
        val exec = ManualExecutor()
        val i = input(app, SerialLane(exec, 3) { throw it })
        now = 100
        i.offer(ev(TouchIn.DOWN, 100))
        i.offer(ev(TouchIn.MOVE, 100, 110))
        i.offer(ev(TouchIn.MOVE, 100, 120))
        i.offer(ev(TouchIn.MOVE, 100, 125)) // full: this gesture goes, with a cancel after its queued down
        i.offer(ev(TouchIn.UP, 100, 130)) // the rest of it is dropped at the door
        i.offer(ev(TouchIn.DOWN, 200)) // a new gesture after the lane drained... not yet: still full
        exec.runAll()
        assertEquals(listOf("DOWN!@100", "MOVE@100", "MOVE@100", "CANCEL!@100"), app.injected)
        assertFalse(app.pointerDown)
        assertEquals(listOf(DeclineReason.BACKLOG, DeclineReason.BACKLOG), reported.map { it.first })
        val s = i.ledger.snapshot()
        assertEquals(1, s.abandoned)
        assertEquals(mapOf(DeclineReason.BACKLOG to 1), s.declined)
        assertAccounted(i, 2)
        // Room again: the next gesture goes in whole.
        tap(i, 300)
        exec.runAll()
        assertEquals(1, i.ledger.snapshot().delivered)
    }

    @Test
    fun aTouchDownThatWaitedInAQueueIsDeclinedNotDeliveredLate() {
        val app = FakeApp()
        val i = input(app)
        now = 100 + GestureRules.MAX_DOWN_LAG_MS + 1
        i.offer(ev(TouchIn.DOWN, 100))
        i.offer(ev(TouchIn.UP, 100, 130))
        assertTrue(app.injected.isEmpty())
        assertEquals(DeclineReason.BACKLOG, reported.single().first)
        assertAccounted(i, 1)
    }

    // ------------------------------------------------------------------------------------------------ 3. gestures

    @Test
    fun item3_aGestureIsDeliveredWholeOrNotAtAll() {
        var takes = false
        val app = FakeApp(takes = { takes })
        val i = input(app)
        now = 100
        i.offer(ev(TouchIn.DOWN, 100))
        takes = true // the window comes back mid-gesture: the rest of this gesture must not go in alone
        i.offer(ev(TouchIn.MOVE, 100, 110))
        i.offer(ev(TouchIn.UP, 100, 130))
        assertEquals(
            "one touch-down, never re-sent, and nothing else of that gesture",
            listOf("DOWN!@100"),
            app.injected
        )
        assertEquals(listOf(DeclineReason.NO_TARGET), reported.map { it.first })
        assertAccounted(i, 1)
        tap(i, 200)
        assertEquals(listOf("DOWN!@100", "DOWN!@200", "UP!@200"), app.injected)
        assertEquals(1, i.ledger.snapshot().delivered)
    }

    @Test
    fun item3_aLostUpIsCancelledCountedAndReported() {
        val app = FakeApp(upTaken = { false })
        val i = input(app)
        tap(i, 100)
        assertEquals(listOf("DOWN!@100", "UP!@100", "CANCEL!@100"), app.injected)
        assertFalse("the app is not left with a pointer down", app.pointerDown)
        assertEquals(1, i.ledger.snapshot().abandoned)
        assertEquals(DeclineReason.NO_TARGET, reported.single().first)
        assertAccounted(i, 1)
    }

    /** `AppPaneView` sends ACTION_CANCEL when its interaction gate closes between down and up (car starts moving). */
    @Test
    fun item3_theGateClosingMidGestureCancelsInTheApp() {
        val app = FakeApp()
        val i = input(app)
        now = 100
        i.offer(ev(TouchIn.DOWN, 100))
        i.offer(ev(TouchIn.MOVE, 100, 120))
        assertTrue(app.pointerDown)
        now = 140
        i.offer(ev(TouchIn.CANCEL, 100, 140))
        i.offer(ev(TouchIn.UP, 100, 150)) // anything after the cancel is not the app's
        assertEquals(listOf("DOWN!@100", "MOVE@100", "CANCEL!@100"), app.injected)
        assertFalse(app.pointerDown)
        val s = i.ledger.snapshot()
        assertEquals(1, s.abandoned)
        assertEquals(0, s.inFlight)
        assertAccounted(i, 1)
    }

    @Test
    fun item3_aResizeOrCloseMidGestureCancelsAndDropsTheRest() {
        val app = FakeApp()
        val i = input(app)
        now = 100
        i.offer(ev(TouchIn.DOWN, 100))
        i.cancelGesture("the display is being resized")
        i.offer(ev(TouchIn.MOVE, 100, 120))
        i.offer(ev(TouchIn.UP, 100, 130))
        assertEquals(listOf("DOWN!@100", "CANCEL!@100"), app.injected)
        assertFalse(app.pointerDown)
        assertEquals(1, i.ledger.snapshot().abandoned)
        assertAccounted(i, 1)
    }

    @Test
    fun item3_aNewDownBeforeTheUpEndsTheOldGestureFirst() {
        val app = FakeApp()
        val i = input(app)
        now = 100
        i.offer(ev(TouchIn.DOWN, 100)) // its up never came
        now = 200
        i.offer(ev(TouchIn.DOWN, 200))
        i.offer(ev(TouchIn.UP, 200, 230))
        assertEquals(listOf("DOWN!@100", "CANCEL!@100", "DOWN!@200", "UP!@200"), app.injected)
        val s = i.ledger.snapshot()
        assertEquals(1, s.abandoned)
        assertEquals(1, s.delivered)
        assertAccounted(i, 2)
    }

    @Test
    fun anInjectionThatThrowsIsADeclineNotACrash() {
        val app = object : InputPort {
            override fun inject(displayId: Int, event: TouchIn, confirm: Boolean): Boolean =
                throw PlatformMismatch("injectInputEvent differs", NoSuchMethodError())
        }
        val i = input(app)
        tap(i, 100)
        assertEquals(DeclineReason.NO_TARGET, reported.single().first)
        assertAccounted(i, 1)
    }
}
