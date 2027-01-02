// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.core.graphics.createBitmap

/**
 * Looks at the pane's own surface (PixelCopy of the app's SurfaceView, never another app's window) until a real
 * frame is there: a buffer that is not one uniform colour. A uniform picture is accepted only after a while and only when
 * [acceptUniform] says the intended app is on top (some apps do start with a plain screen). After that it looks every
 * [GUARD_MS] whether the picture went plain and dark ([onDark]) or there is something to see ([onSomething]):
 * [PictureRules]. While [waits], what is there is not the app's (Android shows its lock screen's clock on every display), and the
 * look begins only after it. Pixels are analysed in memory, 32 by 32 of them, and dropped.
 */
internal class FrameWatcher(
    private val surfaceView: SurfaceView,
    private val waits: () -> Boolean,
    private val acceptUniform: () -> Boolean,
    private val onFrame: (variance: Double) -> Unit,
    private val onDark: () -> Unit,
    private val onSomething: () -> Unit,
) {
    private val rules = PictureRules()
    private val main = Handler(Looper.getMainLooper())
    private var token = 0
    private var startedAt = 0L

    /** Variance of the last copied frame (for diagnostics). */
    var lastVariance = Double.NaN
        private set

    fun start(returning: Boolean) {
        val mine = ++token
        rules.restart(returning)
        startedAt = SystemClock.uptimeMillis()
        main.postDelayed({ attempt(mine) }, INTERVAL_MS)
    }

    fun stop() {
        token++
        rules.forgetFrame()
    }

    /** The companion said why the picture is dark: the pane need not wait for another one. */
    fun answered() = rules.answered()

    private fun attempt(mine: Int) {
        if (mine != token) return
        val holder = surfaceView.holder
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        if (!rules.started && waits()) {
            rules.forgetFrame()
            startedAt = SystemClock.uptimeMillis()
            return again(mine)
        }
        if (!rules.started && SystemClock.uptimeMillis() - startedAt > GIVE_UP_MS) return
        val bitmap = createBitmap(SIZE, SIZE)
        try {
            PixelCopy.request(surfaceView, bitmap, { result ->
                main.post { handle(mine, result, bitmap) }
            }, copyHandler)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            again(mine)
        }
    }

    private fun again(mine: Int) {
        val delay = when {
            rules.started -> GUARD_MS
            rules.comparing -> SAMPLE_MS
            else -> INTERVAL_MS
        }
        main.postDelayed({ attempt(mine) }, delay)
    }

    private fun handle(mine: Int, result: Int, bitmap: Bitmap) {
        if (mine != token) {
            bitmap.recycle()
            return
        }
        if (result == PixelCopy.SUCCESS) {
            val pixels = pixels(bitmap)
            val variance = PixelStats.lumaVariance(pixels)
            if (!rules.started) lastVariance = variance
            val now = SystemClock.uptimeMillis()
            when (rules.next(variance, PixelStats.meanLuma(pixels), now - startedAt, acceptUniform(), now, pixels)) {
                PictureRules.Next.WAIT -> Unit
                PictureRules.Next.FIRST_FRAME -> onFrame(variance)
                PictureRules.Next.SOMETHING -> onSomething()
                PictureRules.Next.ASK -> onDark()
            }
        }
        bitmap.recycle()
        // A callback may have stopped this look, or begun another.
        if (mine == token) again(mine)
    }

    companion object {
        private const val SIZE = 32
        private const val INTERVAL_MS = 100L
        private const val SAMPLE_MS = 16L
        private const val GIVE_UP_MS = 30_000L
        private const val GUARD_MS = 3_000L

        /** Luma variance above this means something is drawn; below, a uniform fill (a blank display is black). */
        const val UNIFORM_LIMIT = 1.0

        private val copyHandler: Handler by lazy {
            Handler(HandlerThread("windows-frames").apply { start() }.looper)
        }

        private fun pixels(bitmap: Bitmap): IntArray {
            val w = bitmap.width
            val h = bitmap.height
            return IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        }
    }
}

/** Pixel statistics on ARGB ints, free of Android types. */
object PixelStats {
    fun luma(argb: Int): Double {
        val r = (argb shr 16) and 0xff
        val g = (argb shr 8) and 0xff
        val b = argb and 0xff
        return (r * 299 + g * 587 + b * 114) / 1000.0
    }

    fun meanLuma(pixels: IntArray): Double = if (pixels.isEmpty()) 0.0 else pixels.sumOf(::luma) / pixels.size

    fun lumaVariance(pixels: IntArray): Double {
        if (pixels.isEmpty()) return 0.0
        var sum = 0.0
        var sumSq = 0.0
        for (p in pixels) {
            val l = luma(p)
            sum += l
            sumSq += l * l
        }
        val mean = sum / pixels.size
        return (sumSq / pixels.size - mean * mean).coerceAtLeast(0.0)
    }
}
