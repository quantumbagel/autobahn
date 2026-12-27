// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import kotlin.math.roundToInt

/** Per-app display parameters the caller chooses for a pane. */
data class PaneDisplayParams(
    /** Space in px between the pane's rectangle and the app's picture, on each side. */
    val insetLeft: Int = 0,
    val insetTop: Int = 0,
    val insetRight: Int = 0,
    val insetBottom: Int = 0,
    /** The density the app sees; null uses the density of the window that shows the pane. */
    val densityDpi: Int? = null,
    /** Optional compositor vote for the local Surface, not the remote encoder or virtual display. */
    val preferredFps: Int? = null,
) {
    init {
        require(insetLeft >= 0 && insetTop >= 0 && insetRight >= 0 && insetBottom >= 0) { "insets must not be negative" }
        require(densityDpi == null || densityDpi in 72..960) { "densityDpi must be in 72..960" }
    }

    companion object {
        fun uniformInset(px: Int, densityDpi: Int? = null) = PaneDisplayParams(px, px, px, px, densityDpi)
    }
}

/**
 * Maps a point in the pane's own coordinates (the view or composable the caller laid out) to the pixels of the
 * pane's virtual display. The app's picture fills the pane minus its insets; the display has [displayWidth] x
 * [displayHeight] px (normally the same as the picture, so the scale is 1).
 */
data class PaneGeometry(
    val paneWidth: Int,
    val paneHeight: Int,
    val params: PaneDisplayParams,
    val displayWidth: Int = paneWidth - params.insetLeft - params.insetRight,
    val displayHeight: Int = paneHeight - params.insetTop - params.insetBottom,
) {
    val contentWidth: Int get() = paneWidth - params.insetLeft - params.insetRight
    val contentHeight: Int get() = paneHeight - params.insetTop - params.insetBottom
    val isUsable: Boolean get() = contentWidth > 0 && contentHeight > 0 && displayWidth > 0 && displayHeight > 0

    /** Whether ([x], [y]) in pane coordinates falls on the app's picture. */
    fun contains(x: Float, y: Float): Boolean {
        val cx = x - params.insetLeft
        val cy = y - params.insetTop
        return isUsable && cx >= 0f && cy >= 0f && cx < contentWidth && cy < contentHeight
    }

    /** Display x for pane x, clamped into the display (a finger that slides out of the pane stays on its edge). */
    fun displayX(x: Float): Float = clamp((x - params.insetLeft) * displayWidth / contentWidth, displayWidth)

    fun displayY(y: Float): Float = clamp((y - params.insetTop) * displayHeight / contentHeight, displayHeight)

    /** Pane x for a display x (the inverse, used to aim at something the app shows). */
    fun paneX(displayX: Float): Float = displayX * contentWidth / displayWidth + params.insetLeft

    fun paneY(displayY: Float): Float = displayY * contentHeight / displayHeight + params.insetTop

    private fun clamp(v: Float, size: Int): Float = when {
        v.isNaN() || v < 0f -> 0f
        v > size - 1f -> size - 1f
        else -> v
    }

    companion object {
        fun dpToPx(dp: Float, densityDpi: Int): Int = (dp * densityDpi / 160f).roundToInt()
    }
}

/**
 * Maps one multi-touch event, given as parallel arrays of pointer ids and pane coordinates, to the companion's wire
 * format (x, y, pressure, size per pointer in display pixels).
 */
object TouchMapping {
    fun map(
        geometry: PaneGeometry,
        xs: FloatArray,
        ys: FloatArray,
        pressures: FloatArray,
        sizes: FloatArray,
    ): FloatArray {
        require(xs.size == ys.size && xs.size == pressures.size && xs.size == sizes.size)
        val out = FloatArray(xs.size * 4)
        for (i in xs.indices) {
            out[i * 4] = geometry.displayX(xs[i])
            out[i * 4 + 1] = geometry.displayY(ys[i])
            out[i * 4 + 2] = pressures[i].coerceIn(0f, 1f)
            out[i * 4 + 3] = sizes[i].coerceIn(0f, 1f)
        }
        return out
    }
}
