// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
    private val onFace: () -> Unit,
) : View(host.context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var picture: Bitmap? = null

    /** How many of the view's pixels one of [picture]'s stands for, and where its corner is. */
    private var scale = 1f
    private var left = 0f
    private var top = 0f

    /** Nobody announced this size. The picture fills the window then: it has another shape, and there is no edit to follow. */
    private var unannounced = false

    /** The set preview can keep drawing until the new surface is ready. Never use it after redaction. */
    var allowPreview by mutableStateOf(false)
        private set

    /** The app is covered and there is no picture of it to show, so the host shows its icon and name. */
    var faceless = false
        private set(value) {
            if (field == value) return
            field = value
            onFace()
        }
    private var armed = false
    private var epoch = 0

    /** The app as it was before, small. */
    private var before: IntArray? = null
    private var oldWidth = 0
    private var oldHeight = 0

    /** A resize nobody announced waits for the app's picture as it was. Late ones belong to no cover. */
    private var looking: Any? = null
    private val expire = Runnable { clear() }
    var showing = false
        private set

    private var preparing: Int? = null

    // The set thumbnail and the resize cover can be copied together. Arming a cover doesn't
    // invalidate that thumbnail, but a different size, a new binding or redaction does.
    private var sourceRevision = 0

    /**
     * Whether no new touch may reach the app: from the moment a resize is prepared until the cover starts to go. One that got in just
     * before the resize would give the app the focus, and the next one, on the cover, would take it back while Android changes the size.
     * Android 17 then waits 2 s before it finishes the change (seen on a tablet).
     */
    val holdsTouches get() = preparing != null || showing

    /** Finish the copy before the editor can cause a measure. Reuse a still covering an earlier resize,
     * never copy the intermediate buffers underneath it. Late callbacks own only their private bitmap. */
    suspend fun prepare() {
        if (!isAttachedToWindow || !source.isShown || host.cover != null) return
        if (showing) {
            // A new gesture may reuse the cover before the previous finish runs. Leave
            // the probe for a resize already in progress alone.
            if (armed) epoch++
            return
        }
        val mine = ++epoch
        preparing = mine
        try {
            cover(mine)
        } finally {
            if (preparing == mine) preparing = null
        }
    }

    private suspend fun cover(mine: Int) {
        looking = null
        unannounced = false
        picture = null
        left = 0f
        top = 0f
        before = null
        if (!protected() && host.settledState is PaneState.Interactive) {
            val factor = minOf(1.0, LONGEST / maxOf(source.width, source.height, 1))
            val copy = withTimeoutOrNull(160) {
                suspendCancellableCoroutine { continuation ->
                    copy((source.width * factor).roundToInt(), (source.height * factor).roundToInt()) {
                        if (continuation.isActive) continuation.resume(it) else it?.recycle()
                    }
                }
            }
            if (epoch != mine) {
                copy?.recycle()
                return
            }
            if (protected()) copy?.recycle() else {
                picture = copy
                before = copy?.let(::small)
            }
            scale = (1 / factor).toFloat()
        }
        armed = true
        // On a Presentation, the new surface transaction can beat the AndroidView's size callback.
        // Publish the opaque cover in the OLD geometry first, through the same live crop and scale.
        epoch++
        opaque()
        if (picture == null) noPicture(Any())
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

    /** The layout was applied or cancelled. Only release a preparation that never became a resize. */
    fun finishPlacement() {
        // Back can arrive before PixelCopy. Don't let its late result cover the live app.
        if (!showing && preparing != null) return clear()
        if (!armed) return
        val mine = epoch
        // AndroidView can lay out during draw. Its size callback invalidates this request before the next frame.
        postOnAnimation {
            if (mine == epoch && armed) reveal(mine)
        }
    }

    private fun deadline() {
        removeCallbacks(expire)
        postDelayed(expire, 1800)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        sourceRevision++
        val comes = !showing
        if (comes && !comes(w, h, oldw, oldh)) return
        epoch++
        armed = false
        opaque()
        if (comes) lookBack() else if (unannounced && picture == null && looking == null) noPicture(Any())
    }

    /**
     * The window got another size without [prepare]: the phone was turned, or the display changed. It is covered in the same frame, so
     * there is no black at the app's end or foot until it has drawn itself again, and [lookBack] says with what.
     */
    private fun comes(w: Int, h: Int, oldw: Int, oldh: Int): Boolean {
        val state = host.settledState
        if (oldw <= 0 || oldh <= 0 || w <= 0 || h <= 0 || host.cover != null || !source.isShown) return false
        if (state !is PaneState.Interactive && state !is PaneState.Settling) return false
        picture = null
        before = null
        left = 0f
        top = 0f
        // The app's surface has its new size already. What lies around it is as wide as it was.
        oldWidth = oldw - (w - source.width)
        oldHeight = oldh - (h - source.height)
        unannounced = true
        return true
    }

    /**
     * What the app last drew is still what its surface has, until the companion has changed its display. Copied in the shape it had then.
     * One plain color shows nothing anybody would know the app by, so that is no picture.
     */
    private fun lookBack() {
        val mine = Any()
        looking = mine
        if (protected()) return noPicture(mine)
        allowPreview = true
        // Turned by a quarter, the picture would be much enlarged and cut off. Only how bright the app was is of use then.
        if (turned()) {
            noPicture(mine)
            return copy(CoverRules.WIDE, CoverRules.HIGH) { sample ->
                if (sample != null && looking === mine && !protected()) before = brightness(sample)
                sample?.recycle()
            }
        }
        val factor = minOf(1.0, LONGEST / maxOf(oldWidth, oldHeight, 1))
        copy((oldWidth * factor).roundToInt(), (oldHeight * factor).roundToInt()) { image ->
            if (looking !== mine) {
                image?.recycle()
                return@copy
            }
            val sample = image?.takeUnless { protected() }?.let(::small)
            before = sample
            if (sample == null || CoverRules.plain(sample)) {
                image?.recycle()
                noPicture(mine)
            } else {
                picture = image
                scale = (1 / factor).toFloat()
                invalidate()
            }
        }
    }

    private fun turned(): Boolean {
        val was = oldWidth / oldHeight.coerceAtLeast(1).toFloat()
        val now = width / height.coerceAtLeast(1).toFloat()
        return maxOf(was / now, now / was.coerceAtLeast(0.01f)) > TURNED
    }

    /** The host lays its icon out for this, which has to wait when the size is only just being given. */
    private fun noPicture(mine: Any) {
        looking = mine
        post { if (showing && looking === mine) faceless = true }
    }

    private fun opaque() {
        showing = true
        deadline()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!showing) return
        // Room the window has gained is empty paper, as it was while the window grew.
        canvas.drawColor(host.look.background)
        val image = picture ?: return
        if (unannounced) {
            val fill = maxOf(scale, width.toFloat() / image.width, height.toFloat() / image.height)
            canvas.drawBitmap(image, null, RectF(0f, 0f, image.width * fill, image.height * fill), paint)
        } else {
            canvas.drawBitmap(image, null, RectF(left, top, left + image.width * scale, top + image.height * scale), paint)
        }
    }

    /** The corner of the picture, in this view's pixels. */
    fun place(x: Float, y: Float) {
        if (x == left && y == top) return
        left = x
        top = y
        invalidate()
    }

    fun resized(event: PaneEvent.Resized) {
        if (!showing || source.width != event.width || source.height != event.height) return
        armed = false
        val mine = ++epoch
        val rules = CoverRules(before)
        fun probe() {
            if (mine != epoch) return
            if (host.settledState !is PaneState.Interactive || source.holder.surfaceFrame.width() != event.width ||
                source.holder.surfaceFrame.height() != event.height) {
                postOnAnimation { probe() }
                return
            }
            if (protected()) return reveal(mine)
            copy(CoverRules.WIDE, CoverRules.HIGH) { sample ->
                if (mine == epoch) {
                    val ready = sample != null && rules.ready(brightness(sample), SystemClock.uptimeMillis())
                    if (ready && host.settledState is PaneState.Interactive) reveal(mine)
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

    // The two layouts put text in different places. Blending them makes both illegible.
    private fun reveal(mine: Int) {
        if (mine == epoch) clear()
    }

    fun redact() {
        sourceRevision++
        if (!showing && preparing != null) {
            preparing = null
            epoch++
        }
        allowPreview = false
        picture = null
        looking = null
        if (showing) faceless = true
        invalidate()
    }

    fun clear() {
        epoch++
        preparing = null
        removeCallbacks(expire)
        armed = false
        showing = false
        unannounced = false
        before = null
        // The render thread may still reference a drawn bitmap. Drop ownership rather than recycling it under HWUI.
        redact()
        faceless = false
        invalidate()
    }

    /** What the app shows now, no wider or higher than [longest], or null when it may not or cannot be copied, or shows nothing. */
    suspend fun picture(longest: Int): Bitmap? {
        // The companion can already report Interactive while the covered surface still has
        // stretched or partly black frames. Keep the last good set picture in that case.
        if (showing || protected() || host.settledState !is PaneState.Interactive || host.cover != null) return null
        val revision = sourceRevision
        val factor = minOf(1.0, longest.toDouble() / maxOf(source.width, source.height, 1))
        val image = withTimeoutOrNull<Bitmap?>(160) {
            suspendCancellableCoroutine { continuation ->
                copy((source.width * factor).roundToInt(), (source.height * factor).roundToInt()) {
                    if (continuation.isActive) continuation.resume(it) else it?.recycle()
                }
            }
        } ?: return null
        if (revision != sourceRevision || protected() || host.cover != null || host.settledState !is PaneState.Interactive ||
            CoverRules.plain(small(image))) {
            image.recycle()
            return null
        }
        return image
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

    private companion object {
        /** The longest side of a picture, in pixels. */
        const val LONGEST = 1536.0

        /** So much between the shapes of the old and the new size, and the picture is of no use in the new one. */
        const val TURNED = 1.6f
    }
}
