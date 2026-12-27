// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The first tap at the earliest instant a pane forwards touch: the probe is opened in a new pane (a new display and a
 * new activity each time), and the moment the pane reports Interactive a tap goes to the probe's tap region. Per tap:
 * the time from Interactive to the touch-down, whether the probe counted it, and what the platform showed right after
 * (read-only, through the instrumentation's shell: the input dispatcher's focused window and the pane display's
 * windows, and whether a starting window was on it; the probe's own lifecycle), and the library's own report of the
 * moment the touch-down was injected ([dev.quantumbagel.autobahn.windows.pane.TouchReport]).
 *
 * `-e firstTapCount N` (default 20 in the ordinary suite), `-e firstTapDelayMaxMs D` (a random 0..D ms wait after
 * Interactive, default 0) and `-e firstTapRoute screen|view`: `view` (the default) dispatches the touch into the pane
 * view as the main thread's next task after the Interactive event, as the car link delivers a car touch; `screen` is a
 * finger on the phone screen injected from the test thread, which arrives one input round trip later. Before the fix
 * of 2026-12-19 the view route lost 200 of 200 first taps.
 */
@RunWith(AndroidJUnit4::class)
class Q_FirstTapStressTest {
    private val name = "Q_FirstTap"

    /** What the platform said about the pane's display, as text fields for the record. */
    private fun platformState(displayId: Int): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val input = Harness.shell("dumpsys input")
        val lines = input.lines()
        fun section(title: String): List<String> {
            val i = lines.indexOfFirst { it.trim().startsWith(title) }
            if (i < 0) return emptyList()
            val head = lines[i].trim().removePrefix(title).trim()
            if (head.isNotEmpty()) return listOf(head)
            return lines.drop(i + 1).takeWhile { it.startsWith("    ") && !it.startsWith("      ") }.map { it.trim() }
        }
        out["inputFocused"] = section("FocusedWindows:").firstOrNull { it.startsWith("displayId=$displayId,") }
            ?.substringAfter("name=")?.trim('\'')?.substringAfter(' ') ?: "none"
        out["focusRequest"] = section("FocusRequests:").firstOrNull { it.startsWith("displayId=$displayId,") }
            ?.substringAfter("result=")?.trim('\'') ?: "none"
        // The dispatcher's window list for the display, in z order: "name … inputConfig=…, …, touchableRegion=…".
        val windows = lines.filter { it.contains("displayId=$displayId, inputConfig=") }.map { l ->
            val n = l.substringAfter("name=").substringBefore(", id=").substringAfter(' ')
            val cfg = l.substringAfter("inputConfig=").substringBefore(", alpha=")
            val frame = l.substringAfter("frame=").substringBefore(", globalScale")
            "$n{$cfg $frame}"
        }.filter { !it.startsWith("PointerEventDispatcherOverlay") }
        out["inputWindows"] = windows.joinToString(" | ")
        out["activityInput"] =
            windows.firstOrNull { it.contains(PROBE_EMBEDDABLE) }?.substringAfter('{')?.substringBefore('}')
                ?: "absent"
        val wm = Harness.shell("dumpsys window windows")
        val blocks = wm.split("\n  Window #").drop(1)
        out["splashOnDisplay"] = blocks.any { b ->
            b.lineSequence().first().contains("Splash Screen $PROBE") && b.contains("mDisplayId=$displayId ")
        }.toString()
        val probe = Harness.probeState()
        out["probeDisplay"] = probe.getInt("displayId", -1).toString()
        out["probeLifecycle"] = probe.getString("x.lifecycle") ?: "?"
        out["probeTopResumed"] = probe.getString("x.topResumed") ?: "?"
        return out
    }

    /** A touch into the pane view itself (its own coordinates), on the main thread, as its window delivers one. */
    private fun dispatch(view: android.view.View, action: Int, down: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    /** A finger on the phone screen (through our window), from the test thread. */
    private fun inject(action: Int, down: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        check(Harness.ui.injectInputEvent(e, true)) { "injection into our own window failed" }
        e.recycle()
    }

    @Test
    fun firstTapAtTheEarliestInstantLands() {
        val args = InstrumentationRegistry.getArguments()
        val count = args.getString("firstTapCount")?.toInt() ?: 20
        val delayMax = args.getString("firstTapDelayMaxMs")?.toInt() ?: 0
        val viewRoute = args.getString("firstTapRoute") != "screen"
        val random = Random(1219L + delayMax)
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
        val view = { activity.paneView(PANE) }
        try {
            // Where the probe's tap region is (the same for every launch: same pane size, same layout).
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            // Generous: a probe process that a previous test killed while it was starting holds the next start for
            // Android's 10 s attach timeout ("failed to attach", seen after P_DeadlineTest); the deadlines retry once.
            Harness.awaitInteractive(view, "warm-up", 45_000)
            val d0 = Harness.onMain { view()!!.displayId }
            Harness.await("probe state") { Harness.probeState().getInt("displayId") == d0 }
            val s0 = Harness.probeState()
            val (sx, sy) = Harness.onMain {
                val loc = IntArray(2)
                view()!!.getLocationOnScreen(loc)
                val g = view()!!.geometry
                (loc[0] + g.paneX(s0.getInt("tapCenterX").toFloat())) to (loc[1] + g.paneY(s0.getInt("tapCenterY").toFloat()))
            }
            // The same point in the pane view's own coordinates, for the "view" route.
            val (vx, vy) = Harness.onMain {
                val g = view()!!.geometry
                g.paneX(s0.getInt("tapCenterX").toFloat()) to g.paneY(s0.getInt("tapCenterY").toFloat())
            }
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            Harness.onMain { activity.specs.clear() }
            Harness.await("warm-up closed", 8000) { Harness.counts().displays == 0 }

            val missed = ArrayList<Int>()
            val gaps = ArrayList<Long>()
            for (n in 1..count) {
                val generation = 10 + n
                val interactiveAt = AtomicLong(-1)
                val downAt = AtomicLong(-1)
                val latch = CountDownLatch(1)
                val wait = if (delayMax > 0) random.nextInt(delayMax + 1).toLong() else 0L
                activity.eventHook = { e ->
                    if (e is PaneEvent.StateChanged && e.generation == generation && e.state is PaneState.Interactive &&
                        interactiveAt.compareAndSet(-1, SystemClock.uptimeMillis())
                    ) {
                        if (viewRoute) {
                            // The earliest instant: the next thing the main thread does after this event (or [wait] later).
                            val tap = Runnable {
                                val v = view()!!
                                val down = SystemClock.uptimeMillis()
                                downAt.set(down)
                                dispatch(v, MotionEvent.ACTION_DOWN, down, vx, vy)
                                main.postDelayed({ dispatch(v, MotionEvent.ACTION_UP, down, vx, vy); latch.countDown() }, 40)
                            }
                            if (wait == 0L) main.postAtFrontOfQueue(tap) else main.postDelayed(tap, wait)
                        } else {
                            latch.countDown()
                        }
                    }
                }
                Harness.onMain { activity.specs += PaneSpec(PANE, generation, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
                check(latch.await(30, TimeUnit.SECONDS)) { "launch $n never interactive: ${Harness.onMain { view()?.paneState }}" }
                if (!viewRoute) {
                    if (wait > 0) SystemClock.sleep(wait)
                    val down = SystemClock.uptimeMillis()
                    downAt.set(down)
                    inject(MotionEvent.ACTION_DOWN, down, sx, sy)
                    SystemClock.sleep(40)
                    inject(MotionEvent.ACTION_UP, down, sx, sy)
                }
                val gap = downAt.get() - interactiveAt.get()
                gaps += gap
                val displayId = Harness.onMain { view()!!.displayId }
                val after = platformState(displayId)
                var counted = false
                val deadline = SystemClock.uptimeMillis() + 1500
                while (SystemClock.uptimeMillis() < deadline) {
                    val p = Harness.probeState()
                    if (p.getInt("displayId") == displayId && p.getInt("count") >= 1) {
                        counted = true
                        break
                    }
                    SystemClock.sleep(50)
                }
                val p = Harness.probeState()
                val v = Harness.onMain { view()!! }
                Harness.await("launch $n first-touch report", 5000) { Harness.onMain { v.firstTouch } != null }
                val report = Harness.onMain { v.firstTouch }!!
                val record = linkedMapOf(
                    "n" to n,
                    "msInteractiveToDown" to gap,
                    "counted" to counted,
                    "probeCount" to if (p.getInt("displayId") == displayId) p.getInt("count") else "stale",
                    "probeLastAction" to p.getString("lastAction"),
                    "forwarded" to Harness.onMain { v.gesturesForwarded },
                    "top" to Harness.onMain { v.topComponent },
                    "frameVariance" to Harness.fmt(Harness.onMain { v.firstFrameVariance }),
                    "lib.delivered" to report.delivered,
                    "lib.msAfterInteractive" to report.msAfterInteractive,
                    "lib.taskFocused" to report.taskFocused,
                    "lib.inputFocus" to report.inputFocus,
                    "lib.focusRequest" to report.focusRequest,
                    "lib.appWindow" to report.appWindow?.replace(' ', '_'),
                    "lib.startingWindow" to report.startingWindow?.replace(' ', '_'),
                    "lib.problem" to report.problem(PROBE)?.replace(' ', '_'),
                ) + after
                observe(name, "tap", record.entries.joinToString(" ") { "${it.key}=${it.value}" })
                if (!counted) {
                    missed += n
                    observe(name, "miss $n later", platformState(displayId))
                }
                Harness.onMain { activity.specs.clear() }
                Harness.await("launch $n closed", 8000) { Harness.counts().displays == 0 }
            }
            val sorted = gaps.sorted()
            observe(
                name, "summary",
                "route ${if (viewRoute) "view" else "screen"} delayMax ${delayMax}ms taps $count counted ${count - missed.size} missed ${missed.size} $missed; " +
                        "ms Interactive->down median ${sorted[sorted.size / 2]} max ${sorted.last()}"
            )
            assertEquals("taps that did not land: $missed", emptyList<Int>(), missed)
        } finally {
            activity.eventHook = null
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 8000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 61
    }
}
