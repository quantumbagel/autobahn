// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.KeyguardManager
import android.app.Presentation
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Security review, design question 4: with a lock-screen PIN set (by the driver, `locksettings set-pin`), does an app
 * in a pane stay visible and usable while the phone is locked, in an Activity window (the phone's screen) and in a
 * Presentation on an app-made virtual display (standing in for the car picture)? Observation only: it records and
 * asserts nothing. `-e lockHost window|presentation` runs one host, from unlocked through screen off to the keyguard,
 * ending locked; `-e lockHost unlock` (after the driver cleared the PIN) wakes and dismisses the keyguard.
 * Skipped without `lockHost`. Taps are handed to the pane view directly (the route the car's touches take); the
 * phone screen's keyguard is not what is being tested for the presentation host.
 *
 * On a device with a secure keyguard (the owner's tablet) it additionally needs `-e allowScreenOff true`, because it
 * turns the screen off and leaves the device locked (no PIN is ever entered, no lock setting is ever changed): run it
 * alone and last. `-e lockHost unlock` only wakes the screen and tries `wm dismiss-keyguard`, which cannot clear a PIN.
 */
@RunWith(AndroidJUnit4::class)
class V_LockScreenObservationTest {
    private val name = "V_LockScreen"
    private val keyguard = Harness.context.getSystemService(KeyguardManager::class.java)
    private val power = Harness.context.getSystemService(PowerManager::class.java)

    private interface Host : AutoCloseable {
        val probe: AppPaneView?
        val clock: AppPaneView?
        fun reopenClock(generation: Int)
        val outputFrames: Int
    }

    private class WindowHost(val scenario: ActivityScenario<PaneTestActivity>, val activity: PaneTestActivity) : Host {
        private val side = Harness.dpToPx(360f)

        init {
            Harness.onMain {
                activity.specs += PaneSpec(
                    PROBE_PANE,
                    1,
                    PaneTarget(PROBE, PROBE_EMBEDDABLE),
                    Harness.rect(0, 0, side, side)
                )
                activity.specs += PaneSpec(CLOCK_PANE, 1, PaneTarget(CLOCK), Harness.rect(side + 20, 0, side, side))
            }
        }

        override val probe get() = activity.paneView(PROBE_PANE)
        override val clock get() = activity.paneView(CLOCK_PANE)
        override val outputFrames = -1

        override fun reopenClock(generation: Int) = Harness.onMain<Unit> {
            activity.specs.removeAll { it.paneId == CLOCK_PANE }
            activity.specs += PaneSpec(
                CLOCK_PANE,
                generation,
                PaneTarget(CLOCK),
                Harness.rect(side + 20, 0, side, side)
            )
        }

        override fun close() {
            Harness.onMain { activity.specs.clear() }
            scenario.close()
        }
    }

    private class PresentationHost : Host {
        private val thread = HandlerThread("lock-frames").apply { start() }
        private val reader = ImageReader.newInstance(1744, 720, PixelFormat.RGBA_8888, 4)
        private val frames = java.util.concurrent.atomic.AtomicInteger()
        private val closing = AtomicBoolean(false)
        private val display: VirtualDisplay
        private lateinit var presentation: Presentation
        private lateinit var root: FrameLayout
        override var probe: AppPaneView? = null
        override var clock: AppPaneView? = null
        val events = CopyOnWriteArrayList<PaneEvent>()

        init {
            reader.setOnImageAvailableListener({ r ->
                if (closing.get()) return@setOnImageAvailableListener
                (try {
                    r.acquireNextImage()
                } catch (_: IllegalStateException) {
                    null
                })?.let {
                    frames.incrementAndGet()
                    it.close()
                }
            }, Handler(thread.looper))
            display = Harness.context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "autobahn-lock-car",
                1744,
                720,
                240,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            Harness.onMain {
                val p = Presentation(Harness.context, display.display)
                root = FrameLayout(p.context).apply { setBackgroundColor(Color.rgb(30, 30, 30)) }
                p.setContentView(root)
                p.show()
                presentation = p
                probe = view(PROBE_PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), 0)
                clock = view(CLOCK_PANE, 1, PaneTarget(CLOCK), 880)
            }
        }

        private fun view(id: Int, gen: Int, target: PaneTarget, left: Int): AppPaneView {
            val v = AppPaneView(presentation.context).apply {
                interactionAllowed = true
                onEvent = { events += it }
            }
            root.addView(v, FrameLayout.LayoutParams(860, 720).apply { leftMargin = left })
            v.bind(id, gen, target)
            return v
        }

        override val outputFrames: Int get() = frames.get()

        override fun reopenClock(generation: Int) = Harness.onMain<Unit> {
            clock?.release()
            clock?.bind(CLOCK_PANE, generation, PaneTarget(CLOCK))
        }

        override fun close() {
            Harness.onMain {
                probe?.release()
                clock?.release()
                presentation.dismiss()
            }
            closing.set(true)
            display.release()
            thread.quitSafely()
        }
    }

    private fun deviceState() =
        "keyguardLocked=${keyguard.isKeyguardLocked} deviceLocked=${keyguard.isDeviceLocked} interactive=${power.isInteractive}"

    /** A tap handed to the pane view itself, at display pixel (dx, dy). */
    private fun tapView(v: AppPaneView, dx: Float, dy: Float) {
        val (x, y) = Harness.onMain { v.geometry.paneX(dx) to v.geometry.paneY(dy) }
        val down = SystemClock.uptimeMillis()
        for ((action, delay) in listOf(MotionEvent.ACTION_DOWN to 40L, MotionEvent.ACTION_UP to 0L)) {
            Harness.onMain {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                v.dispatchTouchEvent(e)
                e.recycle()
            }
            SystemClock.sleep(delay)
        }
    }

    private var editAt: Pair<Float, Float>? = null

    /** What one phase looks like: states, frames over 2 s while tapping the probe 4 times, taps counted, keyboard. */
    private fun look(phase: String, host: Host) {
        val probe = host.probe
        val clock = host.clock
        observe(name, "$phase device", deviceState())
        observe(name, "$phase states", Harness.onMain {
            "probe ${probe?.paneState} top ${probe?.topComponent} | clock ${clock?.paneState} top ${clock?.topComponent}"
        })
        val ps = Harness.probeState()
        observe(
            name,
            "$phase probe lifecycle",
            "${ps.getString("x.lifecycle")} topResumed=${ps.getString("x.topResumed")}"
        )
        if (probe == null) return
        val before = ps.getInt("count")
        val framesBefore = host.outputFrames
        val seenProbe = HashSet<Long>()
        val seenClock = HashSet<Long>()
        val declinedBefore = Harness.onMain { probe.gesturesDeclined }
        repeat(8) { i ->
            if (i % 2 == 0) tapView(probe, ps.getInt("tapCenterX").toFloat(), ps.getInt("tapCenterY").toFloat())
            Harness.copyPane(probe)?.let { seenProbe += Harness.hash(it) }
            clock?.let { c -> Harness.copyPane(c)?.let { seenClock += Harness.hash(it) } }
            SystemClock.sleep(250)
        }
        SystemClock.sleep(500)
        val after = Harness.probeState().getInt("count")
        observe(
            name, "$phase frames and taps",
            "probe pane images distinct ${seenProbe.size}/8, clock pane images distinct ${seenClock.size}/8, " +
                    "host output frames +${if (framesBefore < 0) "n/a" else host.outputFrames - framesBefore}, " +
                    "taps 4 counted ${after - before}, declined by the pane view ${Harness.onMain { probe.gesturesDeclined } - declinedBefore}",
        )
        editAt?.let { (ex, ey) ->
            tapView(probe, ex, ey)
            SystemClock.sleep(2_500)
            val st = Harness.probeState()
            observe(
                name, "$phase keyboard",
                "imeFocus=${st.getBoolean("imeFocus")} imeActive=${st.getBoolean("imeActive")} imeVisible=${
                    st.getBoolean(
                        "imeVisible"
                    )
                }",
            )
            if (st.getBoolean("imeVisible")) {
                Harness.onMain { probe.back() }
                SystemClock.sleep(800)
            }
        }
    }

    @Test
    fun lockScreenWithPanes() {
        val which = InstrumentationRegistry.getArguments().getString("lockHost")
        assumeTrue("run with -e lockHost window|presentation|unlock", which != null)
        DeviceLock.assumeScreenOffAllowed()
        if (which == "unlock") {
            Harness.shell("input keyevent KEYCODE_WAKEUP")
            SystemClock.sleep(500)
            Harness.shell("wm dismiss-keyguard")
            Harness.await("unlocked", 10_000) { !keyguard.isKeyguardLocked }
            observe(name, "unlock device", deviceState())
            return
        }
        observe(name, "$which start device", deviceState())
        Harness.awaitOn()
        val host: Host = if (which == "presentation") PresentationHost() else Harness.launch().let {
            WindowHost(it, Harness.activity(it))
        }
        host.use { h ->
            Harness.awaitInteractive({ h.probe }, "$which probe", 20_000)
            Harness.awaitInteractive({ h.clock }, "$which clock", 20_000)
            val displayId = Harness.onMain { h.probe!!.displayId }
            editAt =
                A11y.find(displayId, "android.widget.EditText")?.first?.let { it.exactCenterX() to it.exactCenterY() }
            look("$which unlocked", h)

            Harness.shell("input keyevent KEYCODE_SLEEP")
            SystemClock.sleep(3_000)
            look("$which screenOff", h)
            Harness.shell("input keyevent KEYCODE_WAKEUP")
            SystemClock.sleep(3_000)
            look("$which keyguard", h)

            // A fresh launch requested while locked: Clock's pane again, as a new generation.
            val since = SystemClock.uptimeMillis()
            h.reopenClock(2)
            val states = ArrayList<String>()
            while (SystemClock.uptimeMillis() - since < 12_000) {
                val s = Harness.onMain { h.clock?.paneState?.javaClass?.simpleName }
                if (states.lastOrNull()
                        ?.substringAfter(' ') != s
                ) states += "${SystemClock.uptimeMillis() - since}ms $s"
                SystemClock.sleep(100)
            }
            observe(
                name,
                "$which freshLaunchWhileLocked",
                "$states final ${Harness.onMain { h.clock?.paneState }} device ${deviceState()}"
            )
            observe(name, "$which countsAtEnd", Harness.counts())
        }
    }

    private companion object {
        const val PROBE_PANE = 71
        const val CLOCK_PANE = 72
    }
}
