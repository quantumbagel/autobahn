// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneGeometry
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.PixelStats
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Shared helpers. Every observation is also written to `observations.txt` (pulled into the evidence folder). */
object Harness {
    /** The Clock app of this device (`ACTION_SHOW_ALARMS`, override `-e clockPackage`); AOSP DeskClock as the fallback. */
    val CLOCK: String by lazy { ClockApp.resolve(context) }
    val clockIsAosp: Boolean get() = CLOCK == ClockApp.AOSP
    const val PROBE = "dev.quantumbagel.autobahn.probe"
    const val PROBE_EMBEDDABLE = "dev.quantumbagel.autobahn.probe.EmbeddableActivity"
    const val PROBE_PLAIN = "dev.quantumbagel.autobahn.probe.PlainActivity"
    private const val TAG = "AutobahnWindowsTest"
    private val probeUri: Uri = Uri.parse("content://dev.quantumbagel.autobahn.probe.state")

    val instrumentation: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context: Context get() = instrumentation.targetContext
    val host: WindowHost get() = WindowHost.get(context)
    val ui: UiAutomation by lazy { instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }

    private val frameThread by lazy { HandlerThread("test-frames").apply { start() } }

    // ------------------------------------------------------------------------------------------------ records

    fun observe(test: String, key: String, value: Any?) {
        val line = "$test\t$key\t$value"
        Log.i(TAG, line)
        try {
            val dir = File(context.getExternalFilesDir(null), "windows").apply { mkdirs() }
            File(dir, "observations.txt").appendText(line + "\n")
        } catch (_: Exception) {
            // Logcat still has it.
        }
        val status = Bundle().apply { putString("observation", line) }
        instrumentation.sendStatus(2, status)
    }

    // ------------------------------------------------------------------------------------------------ waiting

    fun await(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        if (!condition()) fail("timed out after $timeoutMs ms waiting for: $what")
    }

    fun <T> onMain(block: () -> T): T {
        val out = AtomicReference<T>()
        instrumentation.runOnMainSync { out.set(block()) }
        return out.get()
    }

    fun awaitOn(timeoutMs: Long = 15_000) {
        try {
            await("App windows mode On (companion connected)", timeoutMs) { host.mode.value is ModeState.On }
        } catch (e: AssertionError) {
            // The companion must be started with THIS test APK's path (the :windows suite is its own app).
            throw AssertionError(
                "${e.message}; mode is ${host.mode.value}. Start the companion with: ${host.guide.command}",
                e,
            )
        }
    }

    fun launch(): ActivityScenario<PaneTestActivity> {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        DeviceLock.requireUnlocked()
        val scenario = ActivityScenario.launch(PaneTestActivity::class.java)
        // Taps injected before the window has focus (its launch transition still running) can land elsewhere.
        val a = activity(scenario)
        await("test window focused", 10_000) { onMain { a.hasWindowFocus() } }
        SystemClock.sleep(300)
        return scenario
    }

    fun activity(scenario: ActivityScenario<PaneTestActivity>): PaneTestActivity {
        val ref = AtomicReference<PaneTestActivity>()
        scenario.onActivity { ref.set(it) }
        return ref.get()
    }

    fun awaitState(view: () -> AppPaneView?, what: String, timeoutMs: Long = 15_000, ok: (PaneState?) -> Boolean) {
        await(what, timeoutMs) { onMain { ok(view()?.paneState) } }
    }

    fun awaitInteractive(view: () -> AppPaneView?, what: String, timeoutMs: Long = 15_000) =
        awaitState(view, "$what interactive", timeoutMs) { it is PaneState.Interactive }

    // ------------------------------------------------------------------------------------------------ input

    /** A real touch on the phone screen (display 0), as a finger would give it: into our own window. */
    fun tapScreen(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, down, x, y)
        SystemClock.sleep(40)
        inject(MotionEvent.ACTION_UP, down, x, y)
    }

    /** Where display pixel ([dx], [dy]) of [view]'s pane is on the phone screen. */
    fun screenPoint(view: AppPaneView, dx: Float, dy: Float): Pair<Float, Float> = onMain {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val g = view.geometry
        (loc[0] + g.paneX(dx)) to (loc[1] + g.paneY(dy))
    }

    /** One touch event on the phone screen (display 0), into our own window. */
    fun inject(action: Int, down: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        check(ui.injectInputEvent(e, true)) { "injection into our own window failed" }
        e.recycle()
    }

    /** Taps the point the app shows at display pixel ([dx], [dy]) in [view]'s pane. Returns the screen point. */
    fun tapDisplayPoint(view: AppPaneView, dx: Float, dy: Float): Pair<Float, Float> {
        val (sx, sy) = onMain {
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val g = view.geometry
            (loc[0] + g.paneX(dx)) to (loc[1] + g.paneY(dy))
        }
        tapScreen(sx, sy)
        return sx to sy
    }

    fun geometry(view: AppPaneView): PaneGeometry = onMain { view.geometry }

    // ------------------------------------------------------------------------------------------------ the probe

    fun probe(method: String, arg: String? = "embeddable"): Bundle =
        context.contentResolver.call(probeUri, method, arg, null) ?: Bundle()

    fun probeState(variant: String = "embeddable"): Bundle = probe("state", variant)

    // ------------------------------------------------------------------------------------------------ frames

    /** Copies the pane's own surface (our SurfaceView) into a small bitmap; null if no frame. */
    fun copyPane(view: AppPaneView, size: Int = 64): Bitmap? {
        val surfaceView = onMain { findSurfaceView(view) } ?: return null
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = -1
        onMain {
            try {
                PixelCopy.request(
                    surfaceView,
                    bitmap,
                    { r -> result = r; latch.countDown() },
                    Handler(frameThread.looper)
                )
            } catch (_: IllegalArgumentException) {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        return bitmap.takeIf { result == PixelCopy.SUCCESS }
    }

    fun variance(bitmap: Bitmap): Double {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return PixelStats.lumaVariance(px)
    }

    fun hash(bitmap: Bitmap): Long {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var h = -0x340d631b7bdddcdbL
        for (p in px) h = (h xor (p.toLong() and 0xffffff)) * 0x100000001b3L
        return h
    }

    private fun findSurfaceView(v: View): SurfaceView? {
        if (v is SurfaceView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findSurfaceView(v.getChildAt(i))?.let { return it }
        return null
    }

    // ------------------------------------------------------------------------------------------------ shell

    /** A shell command through the instrumentation (the shell user). Used for waking the screen and observations. */
    fun shell(command: String): String {
        val pfd = ui.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    fun counts(): LiveCounts = host.liveCounts() ?: error("companion not connected")

    fun rect(left: Int, top: Int, width: Int, height: Int) = Rect(left, top, left + width, top + height)

    fun dpToPx(dp: Float): Int = PaneGeometry.dpToPx(dp, context.resources.displayMetrics.densityDpi)

    fun fmt(v: Double): String = String.format(Locale.ROOT, "%.2f", v)

    fun assertNear(what: String, expected: Float, actual: Float, tolerance: Float) {
        assertTrue(
            "$what: expected $expected ± $tolerance, got $actual",
            kotlin.math.abs(expected - actual) <= tolerance
        )
    }
}
