// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.Presentation
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Two views for one pane id, as when the car picture takes over a pane the phone showed: a handover for the same
 * generation (the app moves, keeps its state, and comes back), a replacement for a newer one, and an older generation
 * ignored. Nothing may throw. The "car" is a Presentation on a VirtualDisplay this test creates, read by an ImageReader.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class N_HandoverTest {
    private val name = "N_Handover"

    /** A stand-in for the car's picture: an app-owned virtual display with a Presentation holding one pane view. */
    private class Car(width: Int = 1280, height: Int = 720, dpi: Int = 160) : AutoCloseable {
        val paneLeft = 100
        val paneTop = 60
        val paneW = 600
        val paneH = 560
        private val thread = HandlerThread("car-frames").apply { start() }
        private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        private val closing = AtomicBoolean(false)

        /** Frames whose pane rectangle shows the probe's tap-region colour (more than 10 % of sampled pixels). */
        val probeFrames = AtomicInteger()
        val display: VirtualDisplay
        lateinit var presentation: Presentation
        lateinit var view: AppPaneView

        init {
            reader.setOnImageAvailableListener({ r ->
                if (closing.get()) return@setOnImageAvailableListener
                val image = try {
                    r.acquireLatestImage()
                } catch (_: IllegalStateException) {
                    null
                } ?: return@setOnImageAvailableListener
                try {
                    val plane = image.planes[0]
                    val buf = plane.buffer
                    var inside = 0
                    var match = 0
                    var y = paneTop
                    while (y < paneTop + paneH) {
                        var x = paneLeft
                        while (x < paneLeft + paneW) {
                            val o = y * plane.rowStride + x * plane.pixelStride
                            val red = buf.get(o).toInt() and 0xff
                            val green = buf.get(o + 1).toInt() and 0xff
                            val blue = buf.get(o + 2).toInt() and 0xff
                            inside++
                            if (abs(red - 200) < 12 && abs(green - 225) < 12 && abs(blue - 255) < 12) match++
                            x += 8
                        }
                        y += 8
                    }
                    if (match.toDouble() / inside > 0.10) probeFrames.incrementAndGet()
                } catch (_: IllegalStateException) {
                    // Closing.
                } finally {
                    image.close()
                }
            }, Handler(thread.looper))
            val dm = Harness.context.getSystemService(DisplayManager::class.java)
            display = dm.createVirtualDisplay(
                "autobahn-car-test", width, height, dpi, reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            Harness.onMain {
                val p = Presentation(Harness.context, display.display)
                val root = FrameLayout(p.context).apply { setBackgroundColor(Color.rgb(30, 30, 30)) }
                val v = AppPaneView(p.context).apply { interactionAllowed = true } // input is denied until set
                root.addView(v, FrameLayout.LayoutParams(paneW, paneH).apply {
                    leftMargin = paneLeft
                    topMargin = paneTop
                })
                p.setContentView(root)
                p.show()
                presentation = p
                view = v
            }
        }

        override fun close() {
            Harness.onMain {
                view.release()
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

    private fun probe() = Harness.probeState()

    /** Frames in the phone's pane: a PixelCopy of its own surface that is not one uniform colour, or null if none. */
    private fun phoneFrameVariance(view: AppPaneView): Double? =
        Harness.copyPane(view)?.let { Harness.variance(it) }?.takeIf { it > 1.0 }

    @Test
    fun t1_handoverToAPresentationAndBackKeepsTheAppItsStateAndItsCount() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val crashes = CopyOnWriteArrayList<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> crashes += e; previous?.uncaughtException(t, e) }
        var car: Car? = null
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            val phone = { activity.paneView(PANE)!! }
            Harness.awaitInteractive({ activity.paneView(PANE) }, "the probe on the phone", 20_000)
            val paneDisplay = Harness.onMain { phone().displayId }
            Harness.await("the probe on the pane's display") { probe().getInt("displayId") == paneDisplay }
            val start = probe()
            observe(name, "start", "count ${start.getInt("count")} pid ${start.getInt("pid")} display $paneDisplay")

            // Tap to count 3, on the phone.
            repeat(3) {
                val before = probe().getInt("count")
                val s = probe()
                Harness.tapDisplayPoint(phone(), s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
                Harness.await("tap ${it + 1}") { probe().getInt("count") == before + 1 }
            }
            assertEquals(3, probe().getInt("count"))
            val pid = probe().getInt("pid")
            Harness.await("frames on the phone before the handover") { phoneFrameVariance(phone()) != null }
            val handoversBefore = Harness.onMain { Harness.host.handovers }

            // The car's picture takes the pane over: same pane id, same generation, another view in another window.
            val c = Car().also { car = it }
            val carNotices = CopyOnWriteArrayList<PaneNotice>()
            Harness.onMain {
                c.view.onNotice = { carNotices += it }
                c.view.bind(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE))
            }
            Harness.awaitInteractive({ c.view }, "the probe in the car's presentation", 20_000)
            Harness.await("the probe's pixels in the car's picture", 8000) { c.probeFrames.get() > 0 }
            val phoneDuring = Harness.onMain {
                "shownElsewhere=${phone().isShownElsewhere} state=${phone().paneState} placeholder=${phone().placeholderMessage}"
            }
            val atCar = probe()
            observe(name, "phoneWhileOnTheCar", phoneDuring)
            observe(
                name,
                "probeOnTheCar",
                "count ${atCar.getInt("count")} pid ${atCar.getInt("pid")} display ${atCar.getInt("displayId")} restored ${
                    atCar.getBoolean(
                        "restored"
                    )
                } bounds ${atCar.getInt("boundsWidthPx")}x${atCar.getInt("boundsHeightPx")}"
            )
            observe(name, "carProbeFrames", c.probeFrames.get())
            observe(name, "notices", activity.notices.toList() + carNotices)
            assertTrue("the phone's view shows 'shown on another screen'", Harness.onMain { phone().isShownElsewhere })
            assertEquals(
                Harness.context.getString(R.string.windows_pane_shown_elsewhere_returns),
                Harness.onMain { phone().placeholderMessage }?.toString()
            )
            assertNull("no state on the phone's view while the car shows it", Harness.onMain { phone().paneState })
            assertNull("no frame on the phone meanwhile", phoneFrameVariance(phone()))
            assertEquals("the same app process: not started again", pid, atCar.getInt("pid"))
            assertEquals("the same display: the surface moved, not the app", paneDisplay, atCar.getInt("displayId"))
            assertEquals("its state kept", 3, atCar.getInt("count"))
            assertFalse("not recreated from saved state", atCar.getBoolean("restored"))
            assertEquals(handoversBefore + 1, Harness.onMain { Harness.host.handovers })
            assertTrue(activity.notices.any { it is PaneNotice.HandedOver })

            // And back: the car's view lets go; the phone's view (still composed, still bound) gets the pane back.
            val carFramesAtHandback = c.probeFrames.get()
            Harness.onMain { c.view.release() }
            Harness.awaitInteractive({ activity.paneView(PANE) }, "the probe back on the phone", 20_000)
            Harness.await("frames on the phone again") { phoneFrameVariance(phone()) != null }
            val carFramesWhenBack = c.probeFrames.get()
            SystemClock.sleep(1500)
            val carFramesAfter = c.probeFrames.get()
            val back = probe()
            observe(
                name,
                "probeBackOnThePhone",
                "count ${back.getInt("count")} pid ${back.getInt("pid")} display ${back.getInt("displayId")} restored ${
                    back.getBoolean(
                        "restored"
                    )
                } phoneFrameVariance ${phoneFrameVariance(phone())?.let { Harness.fmt(it) }}"
            )
            observe(
                name,
                "carProbeFrames",
                "at the handback $carFramesAtHandback, when the phone had frames again $carFramesWhenBack, 1.5 s later $carFramesAfter"
            )
            assertEquals(
                "no probe frame reaches the car once the phone shows it again",
                carFramesWhenBack,
                carFramesAfter
            )
            assertEquals(3, back.getInt("count"))
            assertEquals(pid, back.getInt("pid"))
            assertEquals(paneDisplay, back.getInt("displayId"))
            assertTrue(activity.notices.any { it is PaneNotice.HandedBack })
            assertFalse(Harness.onMain { phone().isShownElsewhere })

            // Still the same app, operable from the phone.
            val s = probe()
            Harness.tapDisplayPoint(phone(), s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
            Harness.await("a tap on the phone after the handback") { probe().getInt("count") == 4 }
            assertEquals("nothing thrown on any thread", emptyList<Throwable>(), crashes.toList())
            assertEquals(1, Harness.counts().displays)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
            car?.close()
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 5000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    @Test
    fun t2_aNewerGenerationInAnotherViewReplacesTheOlderOne() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        var car: Car? = null
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            Harness.awaitInteractive({ activity.paneView(PANE) }, "generation 1 on the phone", 20_000)
            val firstDisplay = Harness.onMain { activity.paneView(PANE)!!.displayId }
            val c = Car().also { car = it }
            Harness.onMain { c.view.bind(PANE, 2, PaneTarget(PROBE, PROBE_EMBEDDABLE)) }
            Harness.awaitInteractive({ c.view }, "generation 2 in the car", 20_000)
            val phone = Harness.onMain { activity.paneView(PANE)!! }
            val gen1 = activity.events.filter { it.generation == 1 }
                .filterIsInstance<dev.quantumbagel.autobahn.windows.pane.PaneEvent.StateChanged>().map { it.state }
            observe(
                name,
                "replaced",
                "generation 1 states ${gen1.map { it::class.simpleName }}; phone shownElsewhere ${Harness.onMain { phone.isShownElsewhere }}; display $firstDisplay -> ${Harness.onMain { c.view.displayId }}"
            )
            assertTrue("generation 1 closed", gen1.last() == PaneState.Closed)
            assertTrue(Harness.onMain { phone.isShownElsewhere })
            assertTrue(activity.notices.any { it is PaneNotice.Replaced && it.newerGeneration == 2 })
            assertTrue("a new display for the newer generation", Harness.onMain { c.view.displayId } != firstDisplay)
            Harness.await("one display", 5000) { Harness.counts().displays == 1 }
        } finally {
            car?.close()
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 5000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    @Test
    fun t3_anOlderGenerationBoundLateIsIgnoredAndCounted() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        var car: Car? = null
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 5, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            Harness.awaitInteractive({ activity.paneView(PANE) }, "generation 5 on the phone", 20_000)
            val ignoredBefore = Harness.onMain { Harness.host.olderGenerationsIgnored }
            val c = Car().also { car = it }
            val carNotices = CopyOnWriteArrayList<PaneNotice>()
            Harness.onMain {
                c.view.onNotice = { carNotices += it }
                c.view.bind(PANE, 4, PaneTarget(PROBE, PROBE_EMBEDDABLE))
            }
            SystemClock.sleep(1500)
            val phoneState = Harness.onMain { activity.paneView(PANE)!!.paneState }
            observe(
                name,
                "olderIgnored",
                "count ${Harness.onMain { Harness.host.olderGenerationsIgnored } - ignoredBefore}; notices $carNotices; phone $phoneState; car shownElsewhere ${Harness.onMain { c.view.isShownElsewhere }}"
            )
            assertEquals(ignoredBefore + 1, Harness.onMain { Harness.host.olderGenerationsIgnored })
            assertTrue(carNotices.single() is PaneNotice.OlderGenerationIgnored)
            assertTrue("the newer one is untouched", phoneState is PaneState.Interactive)
            assertNull("nothing opened for the older one", Harness.onMain { c.view.paneState })
            assertEquals(1, Harness.counts().displays)
        } finally {
            car?.close()
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 5000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 30
    }
}
