// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * E2a: the baseline that does work for an ordinary app. Our own UI is shown in a [Presentation] on our own virtual
 * display; frames reach the ImageReader (the encoder stand-in) and a tap delivered in our own process, by calling
 * `dispatchTouchEvent` on our own window, increments our own counter. This is Autobahn-owned content, not a third-party
 * app: it says what the projected mode can render itself, nothing about hosting other apps.
 */
class OwnUiExperiment : BaseExperiment("E2a", "Own UI on our own virtual display: frames and in-process touch") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.targetPackage = context.packageName
        b.api =
            "new Presentation(context, virtualDisplay.display).show() ; ImageReader frames ; decorView.dispatchTouchEvent(MotionEvent) in our own process"
        val main = Handler(Looper.getMainLooper())
        DisplayHarness(context, publicDisplay = false).use { h ->
            var taps = 0
            lateinit var presentation: Presentation
            lateinit var counter: TextView
            val shown = CountDownLatch(1)
            var showError: Throwable? = null
            main.post {
                try {
                    presentation = Presentation(context, h.virtualDisplay.display)
                    counter = TextView(presentation.context).apply {
                        text = "0"
                        textSize = 96f
                        gravity = Gravity.CENTER
                        setTextColor(Color.BLACK)
                        setBackgroundColor(Color.rgb(200, 225, 255))
                        setOnTouchListener { _, event ->
                            if (event.actionMasked == MotionEvent.ACTION_UP) {
                                taps++
                                text = taps.toString()
                            }
                            true
                        }
                    }
                    presentation.setContentView(counter)
                    presentation.show()
                } catch (t: Throwable) {
                    showError = t
                }
                shown.countDown()
            }
            shown.await(5, TimeUnit.SECONDS)
            showError?.let {
                b.exception(it)
                b.outcome = if (it is SecurityException) Outcome.BLOCKED else Outcome.INCONCLUSIVE
                return
            }
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline && h.sink.nonUniformFrames == 0) SystemClock.sleep(100)
            h.frameFacts(b, "beforeTap.")
            val hashBefore = h.sink.lastHash

            main.post {
                val now = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, h.widthPx / 2f, h.heightPx / 2f, 0)
                val up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, h.widthPx / 2f, h.heightPx / 2f, 0)
                presentation.window?.decorView?.dispatchTouchEvent(down)
                presentation.window?.decorView?.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
            }
            SystemClock.sleep(1000)
            h.frameFacts(b, "afterTap.")
            b.observe("ourCounterAfterTap", taps)
            b.observe("frameChangedAfterTap", h.sink.lastHash != hashBefore)
            b.observe("frameSizePx", "${h.sink.width}x${h.sink.height}")
            main.post { presentation.dismiss() }
            b.outcome = if (h.sink.nonUniformFrames > 0 && taps == 1) Outcome.SUPPORTED else Outcome.INCONCLUSIVE
        }
    }
}
