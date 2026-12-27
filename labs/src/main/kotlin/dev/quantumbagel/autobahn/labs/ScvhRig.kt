// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.annotation.TargetApi
import android.app.Presentation
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Our own virtual display with a [Presentation] on it that hosts a [ScvhPane]: the cooperating route as it would sit in
 * the encoded car surface. [start] reports whether the probe's content attached; frames land in [harness]'s ImageReader.
 */
@TargetApi(Build.VERSION_CODES.R)
class ScvhRig(
    private val context: Context,
    widthPx: Int = 1280,
    heightPx: Int = 720,
    densityDpi: Int = 240,
) : AutoCloseable {
    val harness =
        DisplayHarness(context, publicDisplay = false, widthPx = widthPx, heightPx = heightPx, densityDpi = densityDpi)
    private val main = Handler(Looper.getMainLooper())
    var pane: ScvhPane? = null
        private set
    private var presentation: Presentation? = null

    /** The exception that stopped the presentation or pane from being set up, if any. */
    var error: Throwable? = null
        private set

    /** Shows the Presentation, binds the probe and waits for the SurfacePackage to be parented. */
    fun start(attachTimeoutMs: Long = 8000): Boolean {
        val shown = CountDownLatch(1)
        main.post {
            try {
                val p = Presentation(context, harness.virtualDisplay.display)
                val scvh = ScvhPane(p.context) { harness.displayId }
                p.setContentView(
                    FrameLayout(p.context).apply {
                        addView(
                            scvh.surfaceView,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    },
                )
                p.show()
                scvh.bind()
                pane = scvh
                presentation = p
            } catch (t: Throwable) {
                error = t
            }
            shown.countDown()
        }
        shown.await(5, TimeUnit.SECONDS)
        val scvh = pane ?: return false
        val deadline = SystemClock.uptimeMillis() + attachTimeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (scvh.status == "attached") return true
            if (scvh.status.endsWith("failed")) return false
            SystemClock.sleep(50)
        }
        return scvh.status == "attached"
    }

    /** Waits until a non-uniform frame reached the ImageReader. */
    fun awaitPixels(timeoutMs: Long = 6000): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline && harness.sink.nonUniformFrames == 0) SystemClock.sleep(100)
        SystemClock.sleep(300)
        return harness.sink.nonUniformFrames > 0
    }

    override fun close() {
        main.post {
            pane?.release()
            presentation?.dismiss()
        }
        SystemClock.sleep(200)
        harness.close()
    }
}
