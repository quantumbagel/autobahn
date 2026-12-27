// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.core.geometry.RectDp

/**
 * How far a divider's 76 dp grip reaches into a window past its half of the 8 dp gap. A tile is not told which of its
 * edges have a divider, and a divider beside a stack of windows has its grip at any height, so the drawn buttons keep
 * this distance from the sides and the bottom everywhere.
 */
internal const val GRIP_INSET_DP = 34.0

/** The least width and height of a button's target in any window the media tile fits. */
internal const val MIN_CONTROL_DP = 56.0

private const val MAX_CONTROL_DP = 76.0

/** From this height the strip along the bottom has room for [MIN_CONTROL_DP] above a grip. */
private const val STRIP_FROM_DP = 200.0

/** From this width three 64 dp targets fit in the right half of a short window. */
private const val INLINE_FROM_DP = 468.0
private const val INLINE_CONTROL_DP = 64.0

/** Between the middle of a short window and the first target. */
private const val CENTER_GAP_DP = 8.0

/** The line of credits above the buttons in the smallest window. */
private const val CREDITS_DP = 38.0

/** The widest the buttons of the strip spread. */
private const val STRIP_WIDTH_DP = 352.0

internal enum class TransportStyle {
    /** Along the bottom of the window. */
    STRIP,

    /** A short, narrow window: under one line of credits, above the bottom grip. */
    BELOW,

    /** A short, wide window: at the right end of the one row. */
    INLINE,
}

/** One control: [target] is where a tap reaches it, [button] what is drawn, always inside the target. */
internal data class TransportCell(val control: MediaControl, val target: RectDp, val button: RectDp)

internal data class TransportLayout(val style: TransportStyle, val cells: List<TransportCell>) {
    /** The top of the row of targets. */
    val top: Double get() = cells.first().target.y

    /** The left end of the row of targets. */
    val left: Double get() = cells.first().target.x
}

/**
 * Where the transport is in a window, for both the renderer and [MediaTileModel.controlAt]. It depends on nothing but
 * the window's size: the tap handler knows neither the text scale nor what is playing.
 *
 * An accessibility service activates a window with a tap at its centre, so that point is outside the controls or on
 * play and pause, never on a skip.
 */
internal fun transportLayout(widthDp: Double, heightDp: Double): TransportLayout = when {
    heightDp >= STRIP_FROM_DP -> strip(widthDp, heightDp)
    widthDp >= INLINE_FROM_DP -> {
        val width = ((widthDp / 2 - GRIP_INSET_DP - CENTER_GAP_DP) / 3).coerceIn(INLINE_CONTROL_DP, MAX_CONTROL_DP)
        // Clear of a grip above or below too: the row can reach the middle of the window.
        val height = (heightDp - 2 * GRIP_INSET_DP).coerceIn(0.0, MAX_CONTROL_DP)
        row(TransportStyle.INLINE, widthDp - GRIP_INSET_DP - 3 * width, (heightDp - height) / 2, width, height)
    }

    else -> {
        val width = ((widthDp - 2 * GRIP_INSET_DP) / 3).coerceAtLeast(0.0)
        val height = (heightDp - GRIP_INSET_DP - CREDITS_DP).coerceIn(0.0, MAX_CONTROL_DP)
        row(TransportStyle.BELOW, GRIP_INSET_DP, heightDp - GRIP_INSET_DP - height, width, height)
    }
}

private fun row(style: TransportStyle, left: Double, top: Double, width: Double, height: Double): TransportLayout {
    val button = minOf(width, height)
    return TransportLayout(style, MediaControl.entries.mapIndexed { i, control ->
        val target = RectDp(left + i * width, top, width, height)
        TransportCell(
            control, target,
            RectDp(target.x + (width - button) / 2, top + (height - button) / 2, button, button),
        )
    })
}

/** Targets share the whole strip, down to the edge and out to the sides; the buttons are drawn clear of the grips. */
private fun strip(widthDp: Double, heightDp: Double): TransportLayout {
    val height = MediaTileModel.controlsHeight(heightDp)
    val top = heightDp - height
    // Thirds, except that a narrow window's outer thirds need room for a button beside the grip.
    val outer = maxOf(widthDp / 3, minOf(GRIP_INSET_DP + MIN_CONTROL_DP, (widthDp - MIN_CONTROL_DP) / 2))
    val clear = height - GRIP_INSET_DP
    val button = minOf(clear, outer - GRIP_INSET_DP, widthDp - 2 * outer).coerceIn(0.0, MAX_CONTROL_DP)
    val first = maxOf(GRIP_INSET_DP + button / 2, outer / 2, (widthDp - STRIP_WIDTH_DP + button) / 2)
        .coerceAtMost(outer - button / 2)
    val edges = listOf(0.0, outer, widthDp - outer, widthDp)
    val centers = listOf(first, widthDp / 2, widthDp - first)
    return TransportLayout(TransportStyle.STRIP, MediaControl.entries.mapIndexed { i, control ->
        TransportCell(
            control,
            RectDp(edges[i], top, edges[i + 1] - edges[i], height),
            RectDp(centers[i] - button / 2, top + (clear - button) / 2, button, button),
        )
    })
}
