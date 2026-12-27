// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.formatDp
import kotlin.math.floor

/**
 * A display Autobahn draws on: its size in physical pixels and its density. Everything else (dp size, size class)
 * follows from these three numbers; there are no device names or orientation flags in the geometry.
 *
 * [driverOnRight] is a car whose driver sits to the right of the display. It only decides where a rail goes that nobody
 * has placed ([dev.quantumbagel.autobahn.core.screen.RailConfig.dockFor]).
 */
data class DisplayProfile(
    val name: String,
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val driverOnRight: Boolean = false,
) {
    init {
        require(widthPx > 0 && heightPx > 0) { "a display needs a size: ${widthPx}x$heightPx" }
        require(densityDpi > 0) { "density must be positive: $densityDpi" }
    }

    /** Pixels per dp. */
    val density: Double get() = densityDpi / 160.0
    val widthDp: Double get() = widthPx / density
    val heightDp: Double get() = heightPx / density

    fun dpToPx(dp: Double): Double = dp * density

    fun pxToDp(px: Double): Double = px / density

    /** [SizeClass.WIDE] from [WIDE_MIN_WIDTH_DP] up, so the 800 dp compact car and portrait phones are compact. */
    val sizeClass: SizeClass get() = if (widthDp >= WIDE_MIN_WIDTH_DP) SizeClass.WIDE else SizeClass.COMPACT

    /** True when taller than wide. */
    val isPortrait: Boolean get() = heightPx > widthPx

    /**
     * The shape that picks this display's arrangement and default rail position: [DisplayShape.PORTRAIT] when taller
     * than wide; otherwise [DisplayShape.WIDE] from [WIDE_MIN_WIDTH_DP] up and [DisplayShape.COMPACT_LANDSCAPE] below.
     * [sizeClass] is unchanged and still looks only at width.
     */
    val shape: DisplayShape
        get() = when {
            isPortrait -> DisplayShape.PORTRAIT
            widthDp >= WIDE_MIN_WIDTH_DP -> DisplayShape.WIDE
            else -> DisplayShape.COMPACT_LANDSCAPE
        }

    /**
     * A tablet or a car display of that size: no side shorter than [LARGE_SHORT_DP] and one of at least
     * [WIDE_MIN_WIDTH_DP]. Phones and the usual low, wide car display are not.
     */
    val isLarge: Boolean
        get() = minOf(widthDp, heightDp) >= LARGE_SHORT_DP && maxOf(widthDp, heightDp) >= WIDE_MIN_WIDTH_DP

    /** How many windows a layout may have here: as many apps as fit at their minimum size on a large display, else four. */
    val maxWindows: Int
        get() {
            if (!isLarge) return USUAL_WINDOWS
            fun along(length: Double, least: Double) = floor((length + LayoutSolver.GAP_DP) / (least + LayoutSolver.GAP_DP)).toInt()
            val columns = along(widthDp - LayoutSolver.HOSTED_SIDE_DP, PaneMinimums.APP.width)
            val rows = along(heightDp - LayoutSolver.HOSTED_BAR_DP, PaneMinimums.APP.height)
            return (columns * rows).coerceIn(USUAL_WINDOWS, ScreenLimits.MAX_PANES)
        }

    /** How people name it: "Wide car (1162.7 × 480 dp)". */
    val label: String get() = "$name (${formatDp(widthDp)} × ${formatDp(heightDp)} dp)"

    companion object {
        const val WIDE_MIN_WIDTH_DP: Double = 960.0
        const val LARGE_SHORT_DP: Double = 600.0

        /** The windows, and the pins, of a display that is not large. */
        const val USUAL_WINDOWS: Int = 4
        const val USUAL_PINS: Int = 4
    }
}

/** The reference displays every layout is designed and tested against. */
object DisplayProfiles {
    /** The wide factory car display: 1744 × 720 px at 240 dpi, 1162.7 × 480 dp. */
    val WIDE_CAR: DisplayProfile = DisplayProfile("Wide car", 1744, 720, 240)

    /** The compact car layout: 800 × 480 dp (at 160 dpi, 1 px per dp). */
    val COMPACT: DisplayProfile = DisplayProfile("Compact car", 800, 480, 160)

    /** A landscape 10–11 inch tablet: 2560 × 1600 px at 320 dpi, 1280 × 800 dp. */
    val TABLET: DisplayProfile = DisplayProfile("Tablet", 2560, 1600, 320)

    /** A portrait phone: 1080 × 2400 px at 420 dpi, about 411 × 914 dp. */
    val PORTRAIT_PHONE: DisplayProfile = DisplayProfile("Portrait phone", 1080, 2400, 420)

    val ALL: List<DisplayProfile> = listOf(WIDE_CAR, COMPACT, TABLET, PORTRAIT_PHONE)
}

/** A rectangle in dp, x from the start edge. Arithmetic is in doubles; px conversion happens once, in [toPx]. */
data class RectDp(val x: Double, val y: Double, val width: Double, val height: Double) {
    val right: Double get() = x + width
    val bottom: Double get() = y + height
    val size: DpSize get() = DpSize(width, height)

    /** A box of [w] × [h] centred in this one. */
    fun centred(w: Double, h: Double): RectDp = RectDp(x + (width - w) / 2, y + (height - h) / 2, w, h)

    fun inset(start: Double = 0.0, top: Double = 0.0, end: Double = 0.0, bottom: Double = 0.0): RectDp =
        RectDp(x + start, y + top, maxOf(0.0, width - start - end), maxOf(0.0, height - top - bottom))

    fun approximately(other: RectDp, tolerance: Double = 0.01): Boolean =
        Math.abs(x - other.x) <= tolerance && Math.abs(y - other.y) <= tolerance &&
                Math.abs(width - other.width) <= tolerance && Math.abs(height - other.height) <= tolerance

    /**
     * Pixels by rounding each edge (half up), not the size: two rectangles that share an edge in dp share it in px, so
     * neighbours never overlap or leave a hairline, and the result is the same on every run.
     */
    fun toPx(density: Double): RectPx =
        RectPx(roundPx(x * density), roundPx(y * density), roundPx(right * density), roundPx(bottom * density))

    private fun roundPx(v: Double): Int = floor(v + 0.5 + 1e-9).toInt()
}

/** A rectangle in whole pixels, half-open: [left] and [top] are inside, [right] and [bottom] are not. */
data class RectPx(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
}
