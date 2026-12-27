// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.Presentation
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Autobahn makes the car's picture on a VirtualDisplay of its own (an ordinary, private display) with a Presentation.
 * Here an ImageReader stands in for the encoder: the probe's pixels must be in it, and a touch given in that display's
 * coordinates (as the car sends them) must reach the probe.
 */
@RunWith(AndroidJUnit4::class)
class E_PresentationTest {
    private val name = "E_Presentation"

    @Test
    fun paneInsideAPresentationOnAnAppOwnedVirtualDisplay() {
        Harness.awaitOn()
        val width = 1280
        val height = 720
        val dpi = 160
        val thread = HandlerThread("car-frames").apply { start() }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val paneLeft = 100
        val paneTop = 60
        val paneW = 600
        val paneH = 560
        // Fraction of pixels inside the pane's rectangle that have the probe's tap-region colour, best frame so far.
        val bestMatch = AtomicReference(0.0)
        val outsideBlue = AtomicReference(0.0)
        val closing = java.util.concurrent.atomic.AtomicBoolean(false)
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
                var outside = 0
                var outsideMatch = 0
                var y = 0
                while (y < height) {
                    var x = 0
                    while (x < width) {
                        val o = y * plane.rowStride + x * plane.pixelStride
                        val red = buf.get(o).toInt() and 0xff
                        val green = buf.get(o + 1).toInt() and 0xff
                        val blue = buf.get(o + 2).toInt() and 0xff
                        val isProbeBlue = abs(red - 200) < 12 && abs(green - 225) < 12 && abs(blue - 255) < 12
                        if (x in paneLeft until paneLeft + paneW && y in paneTop until paneTop + paneH) {
                            inside++
                            if (isProbeBlue) match++
                        } else {
                            outside++
                            if (isProbeBlue) outsideMatch++
                        }
                        x += 8
                    }
                    y += 8
                }
                val f = match.toDouble() / inside
                if (f > bestMatch.get()) {
                    bestMatch.set(f)
                    outsideBlue.set(outsideMatch.toDouble() / outside)
                }
            } catch (_: IllegalStateException) {
                // The reader is being closed.
            } finally {
                image.close()
            }
        }, Handler(thread.looper))
        val dm = Harness.context.getSystemService(DisplayManager::class.java)
        val display = dm.createVirtualDisplay(
            "autobahn-car-test", width, height, dpi, reader.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        )
        var presentation: Presentation? = null
        var pane: AppPaneView? = null
        try {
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
                v.bind(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE))
                presentation = p
                pane = v
            }
            Harness.awaitInteractive({ pane }, "probe in the presentation", 20_000)
            val paneDisplay = Harness.onMain { pane!!.displayId }
            Harness.await("probe on the pane's display") { Harness.probeState().getInt("displayId") == paneDisplay }
            Harness.await("probe's pixels in the captured image", 8000) { bestMatch.get() > 0.10 }
            observe(name, "probeColourInPaneRect", Harness.fmt(bestMatch.get()))
            observe(name, "probeColourOutsidePaneRect", Harness.fmt(outsideBlue.get()))
            observe(
                name,
                "probeBounds",
                "${Harness.probeState().getInt("boundsWidthPx")}x${
                    Harness.probeState().getInt("boundsHeightPx")
                } at ${Harness.probeState().getInt("densityDpi")} dpi"
            )
            assertTrue("no probe colour outside the pane", outsideBlue.get() < 0.01)

            // A touch in the car display's coordinates, dispatched to the presentation as the car link does.
            val s = Harness.probeState()
            val g = Harness.geometry(pane!!)
            val carX = paneLeft + g.paneX(s.getInt("tapCenterX").toFloat())
            val carY = paneTop + g.paneY(s.getInt("tapCenterY").toFloat())
            val before = s.getInt("count")
            Harness.onMain {
                val decor = presentation!!.window!!.decorView
                val down = SystemClock.uptimeMillis()
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, carX, carY, 0)
                    e.source = InputDevice.SOURCE_TOUCHSCREEN
                    decor.dispatchTouchEvent(e)
                    e.recycle()
                }
            }
            Harness.await("probe +1 from a car-coordinate touch") { Harness.probeState().getInt("count") == before + 1 }
            val after = Harness.probeState()
            observe(
                name,
                "carTouch",
                "car=($carX, $carY) probeRaw=(${after.getFloat("lastRawX")}, ${after.getFloat("lastRawY")}) count $before->${
                    after.getInt("count")
                }"
            )
            assertEquals(before + 1, after.getInt("count"))
            Harness.assertNear("x", s.getInt("tapCenterX").toFloat(), after.getFloat("lastRawX"), 1.5f)
            Harness.assertNear("y", s.getInt("tapCenterY").toFloat(), after.getFloat("lastRawY"), 1.5f)
        } finally {
            Harness.onMain {
                pane?.release()
                presentation?.dismiss()
            }
            Harness.await("pane closed", 5000) { Harness.counts().displays == 0 }
            closing.set(true)
            display.release()
            // Close the reader on its own thread, so no frame is being read while it goes.
            val done = java.util.concurrent.CountDownLatch(1)
            Handler(thread.looper).post {
                reader.setOnImageAvailableListener(null, null)
                reader.close()
                done.countDown()
            }
            done.await(3, java.util.concurrent.TimeUnit.SECONDS)
            thread.quitSafely()
        }
    }

    private companion object {
        const val PANE = 10
    }
}
