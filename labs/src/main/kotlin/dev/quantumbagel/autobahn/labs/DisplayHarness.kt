// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.app.Presentation
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An app-owned VirtualDisplay backed by an ImageReader surface, created with the flags an ordinary app may
 * use (`OWN_CONTENT_ONLY`, optionally `PUBLIC`). The ImageReader plays the role of Autobahn's encoder input.
 */
class DisplayHarness(
    private val context: Context,
    val publicDisplay: Boolean,
    widthPx: Int = 1280,
    heightPx: Int = 720,
    densityDpi: Int = 240,
) : AutoCloseable {
    private val thread = HandlerThread("lab-frames").also { it.start() }
    private val handler = Handler(thread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var presentation: Presentation? = null

    var sink = FrameSink(widthPx, heightPx, handler)
        private set

    var widthPx = widthPx
        private set
    var heightPx = heightPx
        private set
    var densityDpi = densityDpi
        private set

    val flags: Int = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            (if (publicDisplay) DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC else 0)

    val virtualDisplay: VirtualDisplay = try {
        context.getSystemService(DisplayManager::class.java)
            .createVirtualDisplay("autobahn-lab", widthPx, heightPx, densityDpi, sink.reader.surface, flags)
    } catch (t: Throwable) {
        sink.close()
        thread.quitSafely()
        throw t
    }

    val displayId: Int get() = virtualDisplay.display.displayId

    /** The exception thrown when starting the anchor activity, if any (for the record). */
    var anchorError: Throwable? = null
        private set

    /** Starts [intent] on this display. Returns the exception the call threw, or null if it returned normally. */
    fun launch(intent: Intent): Throwable? = try {
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        context.startActivity(
            Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            options.toBundle()
        )
        null
    } catch (t: Throwable) {
        t
    }

    /**
     * Puts a window of our own on the display first, because the platform lets another app's opted-in activity join an
     * untrusted display only when the caller is already "present" there. A `startActivity` of our own opted-in activity is
     * refused for lack of that presence (recorded by [OwnDisplayPresenceExperiment]), so the anchor is a [Presentation]:
     * a non-activity window on our own display, which needs no permission.
     */
    fun launchAnchor(timeoutMs: Long = 6000): Boolean {
        val shown = CountDownLatch(1)
        anchorError = null
        mainHandler.post {
            try {
                val p = Presentation(context, virtualDisplay.display)
                p.setContentView(View(p.context).apply { setBackgroundColor(Color.rgb(16, 16, 16)) })
                p.show()
                presentation = p
            } catch (t: Throwable) {
                anchorError = t
            }
            shown.countDown()
        }
        if (!shown.await(timeoutMs, TimeUnit.MILLISECONDS)) return false
        return anchorError == null
    }

    /** Waits until our own activity is resumed on this display (for a launched [AnchorActivity]). */
    fun awaitAnchorActivity(timeoutMs: Long = 6000): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (AnchorSignal.resumedDisplayId == displayId) return true
            Thread.sleep(50)
        }
        return false
    }

    /** Resizes the display and gives it a matching ImageReader (an ImageReader's buffer size is fixed). */
    fun resize(newWidthPx: Int, newHeightPx: Int, newDensityDpi: Int) {
        val oldSink = sink
        val newSink = FrameSink(newWidthPx, newHeightPx, handler)
        virtualDisplay.resize(newWidthPx, newHeightPx, newDensityDpi)
        virtualDisplay.surface = newSink.reader.surface
        sink = newSink
        oldSink.close()
        widthPx = newWidthPx
        heightPx = newHeightPx
        densityDpi = newDensityDpi
    }

    /** Waits until at least [minFrames] frames arrived since the last counter reset, or the timeout passes. */
    fun awaitFrames(minFrames: Int = 1, timeoutMs: Long = 4000): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (sink.frames >= minFrames) return true
            Thread.sleep(50)
        }
        return sink.frames >= minFrames
    }

    fun frameFacts(b: ResultBuilder, prefix: String = "") {
        b.observe("${prefix}frames", sink.frames)
        b.observe("${prefix}nonUniformFrames", sink.nonUniformFrames)
        b.observe("${prefix}maxLumaVariance", "%.2f".format(java.util.Locale.ROOT, sink.maxVariance))
    }

    override fun close() {
        try {
            presentation?.let { p -> mainHandler.post { p.dismiss() } }
            virtualDisplay.release()
        } finally {
            sink.close()
            thread.quitSafely()
        }
    }
}
