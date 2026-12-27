// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The interaction gate is asked at every forwarded event: flipped false mid-drag, the probe gets ACTION_CANCEL and no
 * further move; taps, Back and key focus while it denies never reach the app; flipped back, taps count again, with no
 * recomposition in between (the provider is live). Needs the companion and :probe installed.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S_InteractionGateTest {
    private val name = "S_InteractionGate"
    private lateinit var scenario: androidx.test.core.app.ActivityScenario<PaneTestActivity>
    private lateinit var activity: PaneTestActivity
    private val view: () -> AppPaneView? = { activity.paneView(PANE) }
    private val allowed = AtomicBoolean(true)

    @Before
    fun open() {
        Harness.awaitOn()
        scenario = Harness.launch()
        activity = Harness.activity(scenario)
        val side = Harness.dpToPx(480f)
        Harness.onMain {
            activity.specs += PaneSpec(
                PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), Harness.rect(0, 0, side, side),
                gate = { allowed.get() },
            )
        }
        Harness.awaitInteractive(view, "probe pane", 20_000)
        Harness.await("probe published its state on the pane's display") {
            Harness.probeState().getInt("displayId", -1) == Harness.onMain { view()!!.displayId }
        }
    }

    @After
    fun close() {
        allowed.set(true)
        Harness.onMain { activity.specs.clear() }
        Harness.await("pane closed", 5000) { Harness.counts().displays == 0 }
        scenario.close()
    }

    private fun state() = Harness.probeState()
    private fun lastAction() = state().getString("lastAction")

    private fun centre(): Pair<Float, Float> {
        val s = state()
        return Harness.screenPoint(view()!!, s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
    }

    private fun drag(sx: Float, sy: Float, flip: () -> Unit, afterFlip: Boolean) {
        val down = SystemClock.uptimeMillis()
        Harness.inject(MotionEvent.ACTION_DOWN, down, sx, sy)
        for (i in 1..3) {
            SystemClock.sleep(30)
            Harness.inject(MotionEvent.ACTION_MOVE, down, sx + 6f * i, sy)
        }
        Harness.await("probe sees the drag") { lastAction() == "ACTION_MOVE" }
        SystemClock.sleep(300) // all three moves delivered: the last forwarded position
        val movedX = state().getFloat("lastRawX")
        val flippedAt = SystemClock.uptimeMillis()
        flip()
        if (afterFlip) Harness.inject(MotionEvent.ACTION_MOVE, down, sx + 30f, sy)
        Harness.await("probe gets ACTION_CANCEL", 2_000) { lastAction() == "ACTION_CANCEL" }
        val latency = SystemClock.uptimeMillis() - flippedAt
        // Further moves and the lift of the same gesture must not arrive.
        for (i in 1..5) {
            SystemClock.sleep(30)
            Harness.inject(MotionEvent.ACTION_MOVE, down, sx + 60f + 10f * i, sy)
        }
        Harness.inject(MotionEvent.ACTION_UP, down, sx + 120f, sy)
        SystemClock.sleep(500)
        val after = state()
        observe(
            name, "flip${if (afterFlip) "ThenMove" else "Still"}",
            "cancel seen after ${latency} ms (poll granularity included); lastAction=${after.getString("lastAction")} " +
                    "lastRawX ${after.getFloat("lastRawX")} (moved to $movedX before the flip)",
        )
        assertEquals("nothing after the cancel", "ACTION_CANCEL", after.getString("lastAction"))
        assertTrue("no move after the cancel", after.getFloat("lastRawX") <= movedX + 1f)
    }

    @Test
    fun t1_gateFlippedMidDragWithTheNextMoveCancelsAndStopsMoves() {
        val count = state().getInt("count")
        val (sx, sy) = centre()
        drag(sx, sy, { allowed.set(false) }, afterFlip = true)
        assertEquals("a cancelled gesture is not a tap", count, state().getInt("count"))
    }

    @Test
    fun t2_gateFlippedWhileTheFingerIsStillCancelsWithinAFrameOrTwo() {
        val (sx, sy) = centre()
        drag(sx, sy, { allowed.set(false) }, afterFlip = false)
    }

    @Test
    fun t3_tapsBackAndFocusWhileDeniedNeverArriveAndALiveGateLetsThemThroughAgain() {
        val before = state()
        val count = before.getInt("count")
        val action = before.getString("lastAction")
        val (sx, sy) = centre()
        allowed.set(false)
        val declined = Harness.onMain { view()!!.gesturesDeclined }
        repeat(5) {
            Harness.tapScreen(sx, sy)
            SystemClock.sleep(150)
        }
        Harness.onMain {
            view()!!.back()
            view()!!.focusApp()
        }
        SystemClock.sleep(1_800) // past the one-second window: the folded declines arrive in a trailing notice
        val denied = state()
        val v = view()!!
        val declinedNotices = activity.notices.filterIsInstance<PaneNotice.InputDeclined>()
        val notices = declinedNotices.map { "${it.input}+${it.suppressed}" }
        observe(
            name, "denied",
            "count $count -> ${denied.getInt("count")}, lastAction $action -> ${denied.getString("lastAction")}, " +
                    "declined gestures +${Harness.onMain { v.gesturesDeclined } - declined}, inputs declined $notices, " +
                    "pane ${Harness.onMain { v.paneState }}",
        )
        assertEquals("no tap arrived", count, denied.getInt("count"))
        assertEquals("no event arrived", action, denied.getString("lastAction"))
        assertEquals(5, Harness.onMain { v.gesturesDeclined } - declined)
        // 5 taps, Back and focus: each counted exactly once over the rate-limited notices, all for the gate.
        assertEquals(7, declinedNotices.sumOf { 1 + it.suppressed })
        assertTrue(declinedNotices.all { it.reason == DeclineReason.INTERACTION_GATE && it.paneId == PANE })
        assertEquals("the latest decline is the one reported last", "focus", declinedNotices.last().input)
        assertTrue("Back did not reach the app", Harness.onMain { v.paneState } is PaneState.Interactive)

        allowed.set(true) // no recomposition: the provider is asked at the next event
        Harness.tapScreen(sx, sy)
        Harness.await("tap counts again") { state().getInt("count") == count + 1 }
    }

    private companion object {
        const val PANE = 41
    }
}
