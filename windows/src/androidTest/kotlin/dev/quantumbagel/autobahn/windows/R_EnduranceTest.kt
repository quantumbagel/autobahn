// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.ActivityManager
import android.app.Presentation
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The owner's acceptance row: "Repeat 100 open, resize, swap, close and restore cycles. Track leaks, memory, frame pacing
 * and failure counts. Test compact and wide screens." Each host is a Presentation on a VirtualDisplay this test makes (as
 * the car picture is): wide 1744 x 720 at 240 dpi and compact 800 x 480 at 160 dpi (800 x 480 dp). Two panes, Clock and
 * the probe. A cycle: open both, resize the probe's pane, swap the two rectangles, close Clock's pane, restore it (a new
 * generation), close both. Every 10 cycles: the companion's displays and tasks, this process's Java heap, native heap and
 * PSS, and the gaps between frames reaching the host's display while the probe is tapped at 10 per second.
 *
 * `-e cycles N` (or the older `-e enduranceCycles N`; default 10 in the ordinary suite; the endurance run uses 100).
 *
 * Per cycle one observation line with the time of each phase; every 10 cycles (and the first) the companion's counts,
 * the number of displays named `autobahn-pane-*` seen by the system, this process's PSS and the hosted apps' PSS
 * (`ActivityManager.getProcessMemoryInfo` for this process; `dumpsys meminfo <pid>` TOTAL line for the hosted apps,
 * `unknown` when it cannot be read: a diagnostic, never a failure), and the host surface's frame pacing since the last
 * checkpoint (`FrameMetrics` of the presentation's window: median, p95, p99, janky frames = total longer than one
 * frame interval of the host display) and the input accounting (taps sent, taps the view forwarded and declined, taps
 * the probe counted). At the end: the displays and hosted tasks must be back at the starting count (asserted).
 *
 * Nothing changes size during a frame-pacing window, so every tap of it is one the app must get: sent, seen and forwarded by the
 * view, received and delivered by the companion, and counted by the probe, once each and nothing declined or cancelled.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class R_EnduranceTest {
    private val name = "R_Endurance"

    private class Rect(val x: Int, val y: Int, val w: Int, val h: Int)

    /** Total frame durations (ns) of the host surface's window, from `FrameMetrics`. */
    private class FramePacing : Window.OnFrameMetricsAvailableListener {
        private val totals = CopyOnWriteArrayList<Long>()
        val size: Int get() = totals.size

        override fun onFrameMetricsAvailable(window: Window, metrics: FrameMetrics, droppedFrames: Int) {
            totals += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        }

        /** Frames [from] until now: count, median, p95, p99 (ms) and the frames longer than [intervalMs]. */
        fun summary(from: Int, intervalMs: Double): String {
            val ms = totals.drop(from).map { it / 1_000_000.0 }.sorted()
            if (ms.isEmpty()) return "frames 0 (no frame was drawn in this window: unknown)"
            fun p(q: Double) = ms[((ms.size - 1) * q).toInt()]
            return "frames ${ms.size} totalMs median ${Harness.fmt(p(0.5))} p95 ${Harness.fmt(p(0.95))} p99 ${Harness.fmt(p(0.99))} " +
                "janky(>${Harness.fmt(intervalMs)} ms) ${ms.count { it > intervalMs }}"
        }
    }

    /** A host screen: a Presentation on an app-owned display read by an ImageReader, with two pane views. */
    private class Host(val label: String, val width: Int, val height: Int, dpi: Int) : AutoCloseable {
        private val thread = HandlerThread("endurance-frames").apply { start() }
        private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)
        private val closing = AtomicBoolean(false)
        val recording = AtomicBoolean(false)
        val frameTimes = CopyOnWriteArrayList<Long>()
        val display: VirtualDisplay
        lateinit var presentation: Presentation
        lateinit var root: FrameLayout
        lateinit var clock: AppPaneView
        lateinit var probe: AppPaneView
        val events = CopyOnWriteArrayList<PaneEvent>()
        val notices = CopyOnWriteArrayList<PaneNotice>()
        val pacing = FramePacing()

        init {
            reader.setOnImageAvailableListener({ r ->
                if (closing.get()) return@setOnImageAvailableListener
                val image = try {
                    r.acquireNextImage()
                } catch (_: IllegalStateException) {
                    null
                } ?: return@setOnImageAvailableListener
                if (recording.get()) frameTimes += image.timestamp
                image.close()
            }, Handler(thread.looper))
            val dm = Harness.context.getSystemService(DisplayManager::class.java)
            display = dm.createVirtualDisplay(
                "autobahn-endurance-$label", width, height, dpi, reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            Harness.onMain {
                val p = Presentation(Harness.context, display.display)
                root = FrameLayout(p.context).apply { setBackgroundColor(Color.rgb(30, 30, 30)) }
                clock = AppPaneView(p.context)
                probe = AppPaneView(p.context)
                for (v in listOf(clock, probe)) {
                    v.interactionAllowed = true // input is denied until set
                    v.onEvent = { events += it }
                    v.onNotice = { notices += it }
                    root.addView(v, FrameLayout.LayoutParams(10, 10))
                }
                p.setContentView(root)
                p.show()
                presentation = p
                p.window!!.addOnFrameMetricsAvailableListener(pacing, Handler(thread.looper))
            }
        }

        fun place(v: AppPaneView, r: Rect) {
            v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply {
                width = r.w
                height = r.h
                leftMargin = r.x
                topMargin = r.y
            }
        }

        override fun close() {
            Harness.onMain {
                presentation.window?.removeOnFrameMetricsAvailableListener(pacing)
                clock.release()
                probe.release()
                presentation.dismiss()
            }
            closing.set(true)
            display.release()
            val done = CountDownLatch(1)
            Handler(thread.looper).post {
                reader.setOnImageAvailableListener(null, null)
                reader.close()
                done.countDown()
            }
            done.await(3, TimeUnit.SECONDS)
            thread.quitSafely()
        }
    }

    @Test
    fun t1_wide1744x720() = endurance("wide", 1744, 720, 240)

    @Test
    fun t2_compact800x480dp() = endurance("compact", 800, 480, 160)

    private fun memory(): String {
        Runtime.getRuntime().gc()
        SystemClock.sleep(200)
        val rt = Runtime.getRuntime()
        val javaKb = (rt.totalMemory() - rt.freeMemory()) / 1024
        val nativeKb = Debug.getNativeHeapAllocatedSize() / 1024
        val am = Harness.context.getSystemService(ActivityManager::class.java)
        val pss = am.getProcessMemoryInfo(intArrayOf(Process.myPid())).first().totalPss
        return "javaHeapKb=$javaKb nativeHeapKb=$nativeKb pssKb=$pss"
    }

    /** The hosted app's total PSS in KB from `dumpsys meminfo <pid>`; `unknown` when the pid or the text is missing. */
    private fun hostedPss(pid: Int?): String {
        if (pid == null || pid <= 0) return "unknown"
        return try {
            val m = Regex("""TOTAL(?: PSS:)?\s+(\d+)""").find(Harness.shell("dumpsys meminfo $pid"))
            m?.groupValues?.get(1) ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    private fun clockPid(): Int? = try {
        Harness.shell("pidof $CLOCK").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
    } catch (e: Exception) {
        null
    }

    private fun paneDisplays(): Int =
        Harness.context.getSystemService(DisplayManager::class.java).displays
            .count { it.name.startsWith("autobahn-pane-") }

    private var lastSamples = ""
    private var lastInput = ""
    private var lastAccounting = ""

    private fun percentile(sorted: List<Long>, p: Double): Long =
        if (sorted.isEmpty()) -1 else sorted[((sorted.size - 1) * p).toInt()]

    /** Taps the probe at 10 per second for 3 s through the presentation; returns the frame gaps (ms) and taps counted. */
    private fun framePacing(host: Host): String {
        val s = Harness.probeState()
        val g = Harness.geometry(host.probe)
        val (left, top) = Harness.onMain { host.probe.left to host.probe.top }
        val x = left + g.paneX(s.getInt("tapCenterX").toFloat())
        val y = top + g.paneY(s.getInt("tapCenterY").toFloat())
        val before = s.getInt("count")
        val sentBefore = Harness.taps(host.probe, PROBE_PANE)
        val main = Handler(Looper.getMainLooper())
        val taps = 30
        val done = CountDownLatch(taps)
        host.frameTimes.clear()
        host.recording.set(true)
        val settle = InstrumentationRegistry.getArguments().getString("pacingSettleMs")?.toLong() ?: 0L
        val did = Harness.onMain { host.probe.displayId }
        lastInput = Harness.shell("dumpsys input").lines().filter { it.contains("displayId=$did, inputConfig=") }
            .joinToString(" | ") { it.substringAfter("name=").substringBefore(", ownerPid").take(260) }
        val start = SystemClock.uptimeMillis() + 100 + settle
        // Both ends of a tap have their own fixed time. With the end counted from when its start ran, a main thread that was busy for
        // more than 70 ms let the next tap start before this one ended: two fingers down in one, which the companion rightly cancels.
        for (i in 0 until taps) {
            var down = 0L
            fun send(action: Int) {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                host.presentation.window!!.decorView.dispatchTouchEvent(e)
                e.recycle()
            }
            main.postAtTime({ down = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN) }, start + i * 100L)
            main.postAtTime({ send(MotionEvent.ACTION_UP); done.countDown() }, start + i * 100L + 30)
        }
        // The probe's count over time (sampled off the main thread), to tell which tap did not land.
        val samples = ArrayList<Pair<Long, Int>>()
        while (done.count > 0 && SystemClock.uptimeMillis() < start + 10_000) {
            samples += (SystemClock.uptimeMillis() - start) to (Harness.probeState().getInt("count") - before)
            SystemClock.sleep(20)
        }
        done.await(10, TimeUnit.SECONDS)
        SystemClock.sleep(300)
        lastSamples = samples.distinctBy { it.second }.joinToString(" ") { "${it.first}ms:${it.second}" }
        host.recording.set(false)
        val times = host.frameTimes.toList().sorted()
        val gaps = times.zipWithNext { a, b -> (b - a) / 1_000_000 }.sorted()
        val diag = Harness.onMain {
            "seen ${host.probe.gesturesSeen} forwarded ${host.probe.gesturesForwarded} declined ${host.probe.gesturesDeclined} " +
                "state ${host.probe.paneState} at ($x, $y) in ${host.probe.left},${host.probe.top} ${host.probe.width}x${host.probe.height}"
        }
        // The window is not widened: every tap must be counted by the probe within 3 s of the last one.
        try {
            Harness.await("taps counted ($diag; input at the start $lastInput; count over time $lastSamples; probe ${Harness.probeState().getString("lastAction")} count ${Harness.probeState().getInt("count")} from $before)", 3000) {
                Harness.probeState().getInt("count") >= before + taps
            }
        } finally {
            lastAccounting = "sent $taps, ${Harness.taps(host.probe, PROBE_PANE) - sentBefore}, probeCounted ${Harness.probeState().getInt("count") - before}"
        }
        val counted = Harness.probeState().getInt("count") - before
        val went = Harness.taps(host.probe, PROBE_PANE) - sentBefore
        assertTrue("accounting: $lastAccounting", went.companion.isConsistent)
        assertEquals(
            "seen, forwarded, received, delivered and counted, each tap once: $lastAccounting",
            List(5) { taps }, listOf(went.seen, went.forwarded, went.companion.forwarded, went.companion.delivered, counted),
        )
        return "frames ${times.size} gapMs median ${percentile(gaps, 0.5)} p95 ${
            percentile(
                gaps,
                0.95
            )
        } max ${gaps.lastOrNull() ?: -1}; taps $taps counted $counted"
    }

    private fun endurance(label: String, width: Int, height: Int, dpi: Int) {
        val cycles = InstrumentationRegistry.getArguments().getString("cycles")?.toInt()
            ?: InstrumentationRegistry.getArguments().getString("enduranceCycles")?.toInt() ?: 10
        Harness.awaitOn()
        // The panes' displays follow the phone screen's power state: keep it on (the test activity holds it on).
        val keepAwake = Harness.launch()
        val displaysAtStart = paneDisplays()
        val host = Host(label, width, height, dpi)
        // Two rectangles side by side, and a shorter one for the resize.
        val margin = width / 40
        val w = (width - 3 * margin) / 2
        val h = height - 2 * margin
        val a = Rect(margin, margin, w, h)
        val b = Rect(2 * margin + w, margin, w, h)
        val shorter = Rect(b.x, b.y, w, h * 3 / 4)
        val clockTarget = PaneTarget(CLOCK)
        val probeTarget = PaneTarget(PROBE, PROBE_EMBEDDABLE)
        val start = Harness.counts()
        val frameIntervalMs = 1000.0 / Harness.onMain { host.display.display.refreshRate.coerceAtLeast(30f) }
        observe(
            name, "$label start",
            "host ${width}x$height @ $dpi dpi, panes ${w}x$h; counts $start; paneDisplays $displaysAtStart; " +
                "ownPssKb ${ownPss()}; clock $CLOCK; frameIntervalMs ${Harness.fmt(frameIntervalMs)}; ${memory()}"
        )
        val t0 = SystemClock.uptimeMillis()
        var pacingFrom = 0
        val cycleMs = ArrayList<Long>()
        try {
            for (cycle in 1..cycles) {
                val c0 = SystemClock.uptimeMillis()
                val gen = cycle * 2
                // Open both.
                Harness.onMain {
                    host.place(host.clock, a)
                    host.place(host.probe, b)
                    host.clock.bind(CLOCK_PANE, gen, clockTarget)
                    host.probe.bind(PROBE_PANE, gen, probeTarget)
                }
                Harness.awaitInteractive({ host.clock }, "$label $cycle Clock", 45_000)
                Harness.awaitInteractive({ host.probe }, "$label $cycle probe", 45_000)
                val openMs = SystemClock.uptimeMillis() - c0
                // Resize the probe's pane. (Its state is identified only now: the probe's store keeps the last write,
                // and the previous cycle's activity, being destroyed, can write after the new one has; a size change
                // makes the new one write again.)
                val r0 = SystemClock.uptimeMillis()
                val probeDisplay = Harness.onMain { host.probe.displayId }
                Harness.onMain { host.place(host.probe, shorter) }
                Harness.await("$label $cycle resize") {
                    val p = Harness.probeState()
                    p.getInt("displayId") == probeDisplay && p.getInt("boundsHeightPx") == shorter.h
                }
                val resizeMs = SystemClock.uptimeMillis() - r0
                // Swap the two rectangles.
                val s0 = SystemClock.uptimeMillis()
                Harness.onMain {
                    host.place(host.clock, b)
                    host.place(host.probe, a)
                }
                Harness.await("$label $cycle swap") {
                    val p = Harness.probeState()
                    p.getInt("boundsHeightPx") == a.h && p.getInt("boundsWidthPx") == a.w
                }
                Harness.awaitInteractive({ host.probe }, "$label $cycle probe after the swap", 20_000)
                val swapMs = SystemClock.uptimeMillis() - s0
                val checkpoint = cycle % 10 == 0 || cycle == 1
                if (checkpoint) {
                    val hostedProbePss = hostedPss(Harness.probeState().getInt("pid", -1))
                    val hostedClockPss = hostedPss(clockPid())
                    var accounting = ""
                    try {
                        observe(name, "$label $cycle framePacing", framePacing(host))
                    } finally {
                        accounting = lastAccounting
                        observe(name, "$label $cycle inputAccounting", accounting)
                    }
                    observe(
                        name, "$label $cycle hostedPssKb",
                        "probe $hostedProbePss clock $hostedClockPss own ${ownPss()}"
                    )
                    observe(
                        name, "$label $cycle hostSurfacePacing",
                        host.pacing.summary(pacingFrom, frameIntervalMs)
                    )
                    pacingFrom = host.pacing.size
                }
                // Close Clock's pane, then restore it as a new generation.
                val k0 = SystemClock.uptimeMillis()
                Harness.onMain { host.clock.release() }
                Harness.await("$label $cycle Clock closed", 8000) { Harness.counts().displays == 1 }
                val closeMs = SystemClock.uptimeMillis() - k0
                val q0 = SystemClock.uptimeMillis()
                Harness.onMain { host.clock.bind(CLOCK_PANE, gen + 1, clockTarget) }
                Harness.awaitInteractive({ host.clock }, "$label $cycle Clock restored", 45_000)
                val restoreMs = SystemClock.uptimeMillis() - q0
                // Close both.
                val z0 = SystemClock.uptimeMillis()
                Harness.onMain {
                    host.clock.release()
                    host.probe.release()
                }
                Harness.await("$label $cycle closed", 8000) { Harness.counts().displays == 0 }
                val closeAllMs = SystemClock.uptimeMillis() - z0
                cycleMs += SystemClock.uptimeMillis() - c0
                observe(
                    name, "$label $cycle cycle",
                    "openMs $openMs resizeMs $resizeMs swapMs $swapMs closeClockMs $closeMs restoreMs $restoreMs " +
                        "closeAllMs $closeAllMs totalMs ${cycleMs.last()}"
                )
                if (checkpoint) {
                    Harness.await("$label $cycle no task left", 5000) {
                        val c = Harness.counts()
                        c.tasksOnDisplays == 0 && c.launchedTasksAlive == 0
                    }
                    val c = Harness.counts()
                    observe(
                        name, "$label $cycle",
                        "displays ${c.displays} panes ${c.panes} tasksOnDisplays ${c.tasksOnDisplays} launchedTasksAlive ${c.launchedTasksAlive} " +
                                "eventsDropped ${c.eventsDropped} staleEventsIgnored ${Harness.onMain { Harness.host.staleEventsIgnored }} " +
                                "paneDisplaysInSystem ${paneDisplays()} ${memory()} elapsedMs ${SystemClock.uptimeMillis() - t0}"
                    )
                }
            }
        } finally {
            host.close()
            Harness.await("$label closed", 8000) { Harness.counts().displays == 0 }
            keepAwake.close()
        }
        val failures =
            host.events.filterIsInstance<PaneEvent.StateChanged>().mapNotNull { it.state as? PaneState.Failed }
        val retries = host.notices.filterIsInstance<PaneNotice.Retrying>()
        val end = Harness.counts()
        val sorted = cycleMs.sorted()
        observe(
            name, "$label summary",
            "cycles $cycles in ${SystemClock.uptimeMillis() - t0} ms (cycle median ${percentile(sorted, 0.5)} p95 ${percentile(sorted, 0.95)} max ${sorted.lastOrNull() ?: -1}); " +
                    "failures ${failures.size} by type ${failures.groupingBy { it.failure }.eachCount()}; " +
                    "automatic retries ${retries.size} by type ${retries.groupingBy { it.failure }.eachCount()}; end counts $end; " +
                    "paneDisplays start $displaysAtStart end ${paneDisplays()}; ownPssKb ${ownPss()}; " +
                    "hostSurfacePacing overall ${host.pacing.summary(0, frameIntervalMs)}"
        )
        assertEquals("$label failures: $failures", 0, failures.size)
        assertEquals("$label displays", 0, end.displays)
        assertEquals("$label panes", 0, end.panes)
        assertEquals("$label tasks on displays", 0, end.tasksOnDisplays)
        assertEquals("$label tasks launched into panes that still exist", 0, end.launchedTasksAlive)
        // They go one at a time, and only while no display changes (`DisplayPace`).
        Harness.await("$label autobahn-pane-* displays back to the starting count", 10_000) { paneDisplays() == displaysAtStart }
    }

    private fun ownPss(): Int =
        Harness.context.getSystemService(ActivityManager::class.java)
            .getProcessMemoryInfo(intArrayOf(Process.myPid())).first().totalPss

    private companion object {
        const val CLOCK_PANE = 70
        const val PROBE_PANE = 71
    }
}
