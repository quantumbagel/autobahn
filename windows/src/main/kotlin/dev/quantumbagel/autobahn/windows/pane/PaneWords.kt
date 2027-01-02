// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.graphics.Color
import android.graphics.Typeface

/**
 * What the host says over a pane instead of showing its app, and up to three things to do about it there. It covers the
 * app and takes its touches; the pane underneath is not touched, so taking the cover away shows the app as it was.
 * The buttons call `AppPaneView.onCoverAction`, `onCoverSecondAction` and `onCoverThirdAction`.
 */
data class PaneCover(
    val message: CharSequence,
    val detail: CharSequence? = null,
    val action: CharSequence? = null,
    val secondAction: CharSequence? = null,
    val thirdAction: CharSequence? = null,
)

/**
 * The colours (ARGB) and sizes (px of the view) of what a pane says itself, so it looks like the rest of the host on
 * a phone and on a car display alike. [targetPx] is the least height of a button.
 */
data class PaneLook(
    val background: Int,
    val text: Int,
    val mutedText: Int,
    val button: Int,
    val buttonText: Int,
    val secondButton: Int,
    val secondButtonText: Int,
    val titlePx: Float,
    val textPx: Float,
    val buttonTextPx: Float,
    val targetPx: Int,
    val iconPx: Int,
    val spacePx: Int,
    val cornerPx: Float,
    /** The host's letters, or Android's own where it gives none. */
    val titleFont: Typeface? = null,
    val textFont: Typeface? = null,
    val buttonFont: Typeface? = null,
) {
    companion object {
        /** For a host that gives none: dark, at phone sizes. */
        fun plain(density: Float): PaneLook = PaneLook(
            background = Color.rgb(0x20, 0x22, 0x26),
            text = Color.WHITE,
            mutedText = Color.rgb(0xd0, 0xd0, 0xd0),
            button = Color.WHITE,
            buttonText = Color.BLACK,
            secondButton = Color.rgb(0x3a, 0x3d, 0x42),
            secondButtonText = Color.WHITE,
            titlePx = 18 * density,
            textPx = 16 * density,
            buttonTextPx = 16 * density,
            targetPx = (56 * density).toInt(),
            iconPx = (48 * density).toInt(),
            spacePx = (8 * density).toInt(),
            cornerPx = 14 * density,
        )
    }
}

/** Whose words a pane shows, if any. */
internal enum class PaneSays {
    /** Nothing: the app is on screen. */
    NOTHING,

    /** Another view shows the pane. */
    ELSEWHERE,

    /** The host's [PaneCover]. */
    COVER,

    /** App windows is not on: off, starting, needs a restart, not supported. */
    MODE,

    /** The attempt failed and the host said nothing about it (yet). */
    FAILED,

    /** The app was asked for and has not drawn anything yet. */
    STARTING,

    /** The app was here before and has not drawn itself again: what it is, without a word about it. */
    RETURNING;

    companion object {
        /**
         * [state] is the pane's own, null while it has none. A pane whose app was [everConfirmed] is only getting its
         * picture back (another view, a new surface), which is not a start. Until it has, its surface is black.
         */
        fun of(
            elsewhere: Boolean,
            covered: Boolean,
            on: Boolean,
            failed: Boolean,
            state: PaneState?,
            everConfirmed: Boolean,
        ): PaneSays = when {
            elsewhere -> ELSEWHERE
            covered -> COVER
            !on -> MODE
            failed -> FAILED
            state == null -> STARTING
            // A nonblank frame can still be Android's splash. On first launch the companion
            // confirms the app's own window before we take away the starting cover.
            state is PaneState.FrameSeen && !everConfirmed -> STARTING
            state is PaneState.Requested || state is PaneState.Attached || state is PaneState.Suspended -> if (everConfirmed) RETURNING else STARTING
            else -> NOTHING
        }
    }
}
