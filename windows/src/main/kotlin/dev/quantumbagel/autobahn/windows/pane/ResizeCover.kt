// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Drawn above this pane's hole, below any lock, failure or recovery message. Never shared between views. */
internal class ResizeCover(
    private val host: AppPaneView,
    private val source: SurfaceView,
    private val protected: () -> Boolean,
) : View(host.context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var picture: Bitmap? = null
    private var cropX = 0.5f
    private var cropY = 0.5f

    /** How many of the view's pixels one of [picture]'s stands for, while it stays exactly where it was; null: it fills the window. */
    private var still: Float? = null
    private var field: Int? = null
    private var animator: ValueAnimator? = null
    private var armed = false
    private var fade = false
    private var epoch = 0

    /** The app as it was before, small, and how large its surface was then. */
    private var before: IntArray? = null
    private var oldWidth = 0
    private var oldHeight = 0
    private val expire = Runnable { if (showing) reveal(++epoch) else clear() }
    var showing = false
        private set

    /** Finish the copy before the editor can cause a measure. Reuse a still covering an earlier resize,
     * never copy the intermediate buffers underneath it. Late callbacks own only their private bitmap. */
    suspend fun prepare(animate: Boolean, pivotX: Float, pivotY: Float, inPlace: Boolean = false) {
        if (!isAttachedToWindow || !source.isShown || host.cover != null) return
        val mine = if (showing) epoch else ++epoch
        fade = animate
        cropX = pivotX
        cropY = pivotY
        if (!showing) {
            picture = null
            before = null
            oldWidth = source.width
            oldHeight = source.height
            if (!protected() && host.paneState is PaneState.Interactive) {
                val factor = minOf(1.0, 1536.0 / maxOf(source.width, source.height, 1))
                val copy = withTimeoutOrNull(160) {
                    suspendCancellableCoroutine { continuation ->
                        copy((source.width * factor).roundToInt(), (source.height * factor).roundToInt()) {
                            if (continuation.isActive) continuation.resume(it) else it?.recycle()
                        }
                    }
                }
                if (epoch != mine || protected()) copy?.recycle() else {
                    picture = copy
                    before = copy?.let(::small)
                }
                still = (1 / factor).toFloat().takeIf { inPlace }
            }
        }
        if (epoch != mine) return
        armed = !showing
        // On a Presentation, the new surface transaction can beat the AndroidView's size callback.
        // Publish the opaque cover in the OLD geometry first, through the same live crop and scale.
        epoch++
        opaque()
        val committed = CompletableDeferred<Unit>()
        val observer = viewTreeObserver
        val callback = Runnable { committed.complete(Unit) }
        if (isHardwareAccelerated) observer.registerFrameCommitCallback(callback)
        else postOnAnimation(callback)
        try {
            withTimeoutOrNull(160) { committed.await() }
        } finally {
            if (observer.isAlive) observer.unregisterFrameCommitCallback(callback)
            removeCallbacks(callback)
        }
    }

    fun discardPrepared() {
        if (armed) clear()
    }

    private fun deadline() {
        removeCallbacks(expire)
        postDelayed(expire, 1800)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (!showing) return
        epoch++
        armed = false
        opaque()
    }

    private fun opaque() {
        showing = true
        animator?.cancel()
        animator = null
        paint.alpha = 255
        alpha = 1f
        // Fade through the pane's own field colour: never superimpose two clocks or two maps.
        field = picture?.let { image ->
            val colors = List(9) { image.getPixel(image.width * (it + 1) / 10, image.height * 3 / 4) }
            colors.sorted()[4] or 0xff000000.toInt()
        }
        deadline()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!showing) return
        canvas.drawColor(field ?: host.look.background)
        val image = picture ?: return
        val scale = still ?: maxOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val w = image.width * scale
        val h = image.height * scale
        val x = (width - w) * cropX
        val y = (height - h) * cropY
        canvas.drawBitmap(image, null, RectF(x, y, x + w, y + h), paint)
    }

    fun resized(event: PaneEvent.Resized) {
        if (!showing || source.width != event.width || source.height != event.height) return
        val mine = ++epoch
        val rules = CoverRules(before, wider = event.width > oldWidth, higher = event.height > oldHeight)
        fun probe() {
            if (mine != epoch) return
            if (host.paneState !is PaneState.Interactive || source.holder.surfaceFrame.width() != event.width ||
                source.holder.surfaceFrame.height() != event.height) {
                postOnAnimation { probe() }
                return
            }
            if (protected()) return reveal(mine)
            copy(CoverRules.WIDE, CoverRules.HIGH) { sample ->
                if (mine == epoch) {
                    val ready = sample != null && rules.ready(brightness(sample), SystemClock.uptimeMillis())
                    if (ready && host.paneState is PaneState.Interactive) reveal(mine)
                    else postOnAnimation { probe() }
                }
                sample?.recycle()
            }
        }
        postOnAnimation { probe() }
    }

    // PixelCopy alone can return an old frame stretched into a new surface, a black band, or a WM
    // transition. CoverRules looks for the app's own frames after the companion confirms the new window.
    private fun brightness(sample: Bitmap): IntArray {
        val pixels = IntArray(CoverRules.WIDE * CoverRules.HIGH)
        sample.getPixels(pixels, 0, CoverRules.WIDE, 0, 0, CoverRules.WIDE, CoverRules.HIGH)
        return CoverRules.brightness(pixels)
    }

    private fun small(image: Bitmap): IntArray {
        val scaled = Bitmap.createScaledBitmap(image, CoverRules.WIDE, CoverRules.HIGH, true)
        return brightness(scaled).also { if (scaled !== image) scaled.recycle() }
    }

    private fun reveal(mine: Int) {
        removeCallbacks(expire)
        if (!fade) return clear()
        // A picture in its place mostly covers the same thing, so it only has to let that through.
        val through = still != null
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (through) 120 else 96
            addUpdateListener {
                if (mine != epoch) return@addUpdateListener
                if (through) {
                    alpha = 1 - it.animatedFraction
                    if (it.animatedFraction >= 1f) clear()
                    return@addUpdateListener
                }
                val phase = it.animatedFraction * 2
                paint.alpha = ((1 - phase).coerceAtLeast(0f) * 255).roundToInt()
                alpha = (2 - phase).coerceIn(0f, 1f)
                invalidate()
                if (phase >= 2f) clear()
            }
            start()
        }
    }

    fun redact() {
        field = null
        picture = null
        invalidate()
    }

    fun clear() {
        epoch++
        removeCallbacks(expire)
        animator?.cancel()
        animator = null
        armed = false
        showing = false
        before = null
        // The render thread may still reference a drawn bitmap. Drop ownership rather than recycling it under HWUI.
        redact()
    }

    /** What the app shows now, no wider or higher than [longest], or null when it may not or cannot be copied. */
    suspend fun picture(longest: Int): Bitmap? {
        if (protected() || host.paneState !is PaneState.Interactive || host.cover != null) return null
        val factor = minOf(1.0, longest.toDouble() / maxOf(source.width, source.height, 1))
        return withTimeoutOrNull(160) {
            suspendCancellableCoroutine { continuation ->
                copy((source.width * factor).roundToInt(), (source.height * factor).roundToInt()) {
                    if (continuation.isActive) continuation.resume(it) else it?.recycle()
                }
            }
        }?.takeUnless { protected() }
    }

    private fun copy(w: Int, h: Int, result: (Bitmap?) -> Unit) {
        if (w <= 0 || h <= 0 || !source.holder.surface.isValid) return result(null)
        val bitmap = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return result(null)
        }
        try {
            PixelCopy.request(source, bitmap, { status ->
                if (status == PixelCopy.SUCCESS) result(bitmap) else {
                    bitmap.recycle()
                    result(null)
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            result(null)
        }
    }
}
