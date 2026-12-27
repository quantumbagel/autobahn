// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Many resizes, each followed at once by taps on the probe (the view route: the touch handed to the pane view on the
 * main thread, as the car link delivers one), so taps arrive while the pane settles on its new size. Per cycle window:
 *
 * - the companion's accounting holds: `delivered + declined + abandoned == forwarded`, nothing left in flight;
 * - every gesture the pane view forwarded reached the companion (or was dropped on the app's side and counted);
 * - the probe counted exactly the delivered taps, and its count does not move once the window is over (no tap is
 *   delivered late, no burst);
 * - the pane is `Interactive` again by itself.
 *
 * Probe app only; no account, no network, no setting changed. Arguments (`-e name value`): `resizeCycles` (10),
 * `tapsPerCycle` (5), `tapIntervalMs` (80), `quietMs` (1000).
 */
@RunWith(AndroidJUnit4::class)
class Y_ResizeInputIntegrityTest {
    private val name = "Y_ResizeInputIntegrity"
    private val args = InstrumentationRegistry.getArguments()
    private fun arg(key: String, default: Long) = args.getString(key)?.toLongOrNull() ?: default

    @Test
    fun resizesWithTapsAreAccountedForAndNeverLate() {
        val cycles = arg("resizeCycles", 10).toInt()
        val taps = arg("tapsPerCycle", 5).toInt()
        val interval = arg("tapIntervalMs", 80)
        val quiet = arg("quietMs", 1000)
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val paneId = 92
        val tall = Harness.rect(40, 40, 800, 700)
        val short = Harness.rect(40, 40, 800, 560)
        val spec = PaneSpec(paneId, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), tall)
        Harness.onMain { activity.specs += spec }
        try {
            Harness.awaitInteractive({ activity.paneView(paneId) }, "probe", 45_000)
            Harness.await("the probe reports its tap region") { Harness.probeState().getInt("tapCenterY") > 0 }
            val view = Harness.onMain { activity.paneView(paneId)!! }
            val s = Harness.probeState()
            // A point inside the probe's tap region at both sizes (the region shrinks from the bottom).
            val dx = s.getInt("tapCenterX").toFloat()
            val dy = s.getInt("tapCenterY").toFloat() * 0.8f
            val main = Handler(Looper.getMainLooper())
            var totalForwarded = 0
            var totalDelivered = 0
            val declined = HashMap<String, Int>()
            for (cycle in 1..cycles) {
                val before = Harness.host.inputCounts(paneId) ?: error("not connected")
                val viewBefore = Harness.onMain { view.gesturesForwarded }
                val droppedBefore = Harness.onMain { Harness.host.gesturesDroppedHere }
                val countBefore = Harness.probeState().getInt("count")
                val rect = if (cycle % 2 == 1) short else tall
                val done = CountDownLatch(taps)
                Harness.onMain {
                    activity.specs[0] = spec.copy(rect = rect)
                    val loc = IntArray(2)
                    view.getLocationInWindow(loc)
                    val start = SystemClock.uptimeMillis() + 16
                    for (i in 0 until taps) main.postAtTime({
                        val g = view.geometry
                        val x = loc[0] + g.paneX(dx)
                        val y = loc[1] + g.paneY(dy)
                        val down = SystemClock.uptimeMillis()
                        fun send(action: Int) {
                            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                            e.source = InputDevice.SOURCE_TOUCHSCREEN
                            activity.window.decorView.dispatchTouchEvent(e)
                            e.recycle()
                        }
                        send(MotionEvent.ACTION_DOWN)
                        main.postDelayed({ send(MotionEvent.ACTION_UP); done.countDown() }, 30)
                    }, start + i * interval)
                }
                assertTrue("taps sent", done.await(30, TimeUnit.SECONDS))
                Harness.awaitInteractive({ activity.paneView(paneId) }, "cycle $cycle settled", 15_000)
                Harness.await(
                    "cycle $cycle: nothing in flight",
                    5_000
                ) { Harness.host.inputCounts(paneId)?.inFlight == 0 }
                SystemClock.sleep(quiet)
                val window = Harness.host.inputCounts(paneId)!! - before
                val count = Harness.probeState().getInt("count") - countBefore
                SystemClock.sleep(quiet)
                val countLater = Harness.probeState().getInt("count") - countBefore
                val forwarded = Harness.onMain { view.gesturesForwarded } - viewBefore
                val dropped = Harness.onMain { Harness.host.gesturesDroppedHere } - droppedBefore
                val state = Harness.onMain { view.paneState }
                observe(
                    name,
                    "cycle $cycle ${rect.height()} px",
                    "view forwarded $forwarded, dropped here $dropped; companion $window; probe counted $count then $countLater; $state"
                )
                assertTrue("cycle $cycle: accounting $window", window.isConsistent)
                assertEquals("cycle $cycle: in flight", 0, window.inFlight)
                assertEquals(
                    "cycle $cycle: forwarded by the view == received by the companion + dropped on the way",
                    forwarded,
                    window.forwarded + dropped
                )
                assertEquals("cycle $cycle: the probe counted exactly the delivered taps", window.delivered, count)
                assertEquals("cycle $cycle: no tap arrived late (the count moved after the window)", count, countLater)
                assertTrue("cycle $cycle: $state", state is PaneState.Interactive)
                totalForwarded += window.forwarded
                totalDelivered += window.delivered
                for ((r, n) in window.declined) if (n > 0) declined[r.name] = (declined[r.name] ?: 0) + n
            }
            observe(
                name,
                "summary",
                "cycles $cycles taps $taps forwarded $totalForwarded delivered $totalDelivered declined $declined counts ${Harness.counts()}"
            )
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 8_000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }
}
