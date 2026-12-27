// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.core.geometry.RectDp

/** How far the two jumps go in an app that takes a position. */
internal const val BACK_MS = 15_000L
internal const val AHEAD_MS = 30_000L

private const val ROW_DP = 76.0
private const val SEEK_DP = 76.0
private const val GAP_DP = 8.0

/** The least height left for the cover and the credits. */
private const val MIN_INFO_DP = 100.0
private const val SOURCE_WIDTH_DP = 240.0

/** What the player shown, and the others, can do beyond the three buttons every player has. */
internal data class MusicOffers(
    val back: Boolean = false,
    val ahead: Boolean = false,
    /** It takes a position and says where it is. */
    val seek: Boolean = false,
    /** There is another player to switch to. */
    val source: Boolean = false,
)

/** [target] is where a tap reaches it, [button] what is drawn, always inside the target. */
internal data class TouchCell(val target: RectDp, val button: RectDp)

/** What a tap in the media tile hit. */
internal sealed interface MusicTap {
    data class Control(val control: MediaControl) : MusicTap
    data object Back : MusicTap
    data object Ahead : MusicTap
    data object Source : MusicTap

    /** [fraction] of the track, from 0 to 1. */
    data class Seek(val fraction: Double) : MusicTap

    /** The cover and the credits: the player's own window. */
    data object Open : MusicTap
}

/**
 * Everything in the media tile that answers a tap, for both the renderer and the tap handler. [transport] is always
 * there; a window that is too small for the rest leaves it out, and draws the progress without a place to touch.
 *
 * @property info the cover and the credits.
 * @property seek the bar, which runs the whole width of it.
 */
internal data class MusicControls(
    val transport: TransportLayout,
    val info: RectDp,
    val back: TouchCell? = null,
    val ahead: TouchCell? = null,
    val source: TouchCell? = null,
    val seek: RectDp? = null,
) {
    fun hit(xDp: Double, yDp: Double): MusicTap? = when {
        back?.target.holds(xDp, yDp) -> MusicTap.Back
        ahead?.target.holds(xDp, yDp) -> MusicTap.Ahead
        source?.target.holds(xDp, yDp) -> MusicTap.Source
        seek != null && seek.holds(xDp, yDp) -> MusicTap.Seek(((xDp - seek.x) / seek.width).coerceIn(0.0, 1.0))
        else -> transport.cells.firstOrNull { it.target.holds(xDp, yDp) }?.let { MusicTap.Control(it.control) }
            ?: MusicTap.Open.takeIf { info.holds(xDp, yDp) }
    }
}

private fun RectDp?.holds(xDp: Double, yDp: Double): Boolean =
    this != null && xDp >= x && xDp < x + width && yDp >= y && yDp < y + height

/**
 * [transportLayout] and, in a window with a strip along the bottom, what [offers] adds: the jumps beside the three
 * buttons where the window is wide enough, else above them with the switch between them, and the bar to touch. Like the
 * transport it depends on the window's size and never on the text scale, which the tap handler does not know.
 *
 * The middle of the window, where an accessibility service taps, never jumps, seeks or skips.
 */
internal fun musicControls(widthDp: Double, heightDp: Double, offers: MusicOffers): MusicControls {
    val transport = transportLayout(widthDp, heightDp)
    val top = transport.top
    if (transport.style != TransportStyle.STRIP) {
        val inline = transport.style == TransportStyle.INLINE
        return MusicControls(transport, RectDp(0.0, 0.0, if (inline) transport.left else widthDp, if (inline) heightDp else top))
    }
    val (first, play, last) = transport.cells.map { it.button }
    val button = first.width
    val step = play.x - first.x
    // Beside the strip's buttons, in the same rhythm, but never under a grip.
    val outer = maxOf(GRIP_INSET_DP, first.x - step)
    val beside = outer + button + GAP_DP <= first.x
    val jumps = offers.back || offers.ahead
    var middle = RectDp(first.x + button + GAP_DP, 0.0, last.x - first.x - button - 2 * GAP_DP, button)
    val room = middle.width >= MIN_CONTROL_DP
    val above = jumps && !beside && (room || !offers.source)
    if (!above) {
        val width = minOf(SOURCE_WIDTH_DP, widthDp - 2 * GRIP_INSET_DP)
        middle = RectDp((widthDp - width) / 2, 0.0, width, button)
    }

    fun rowFits(bottom: Double) = bottom - ROW_DP >= MIN_INFO_DP
    val wantsRow = offers.source || above
    val seekable = offers.seek && top - SEEK_DP > heightDp / 2 &&
            (!wantsRow || !rowFits(top) || rowFits(top - SEEK_DP))
    var bottom = top
    val seek = if (seekable) {
        bottom -= SEEK_DP
        RectDp(GRIP_INSET_DP, bottom, widthDp - 2 * GRIP_INSET_DP, SEEK_DP)
    } else null
    val row = wantsRow && rowFits(bottom)
    if (row) bottom -= ROW_DP

    /** A cell of the row above: the button in the middle of its height. */
    fun inRow(button: RectDp, from: Double, to: Double) =
        TouchCell(RectDp(from, bottom, to - from, ROW_DP), button.copy(y = bottom + (ROW_DP - button.height) / 2))

    fun jump(left: Boolean): TouchCell? {
        val x = if (left) outer else widthDp - outer - button
        return when {
            beside -> {
                // The strip's targets reach the sides; the jump takes its part of the outer one.
                val edge = (outer + button + first.x) / 2
                val target = if (left) RectDp(0.0, top, edge, heightDp - top) else RectDp(widthDp - edge, top, edge, heightDp - top)
                TouchCell(target, first.copy(x = x))
            }

            above && row -> {
                val b = if (left) first else last
                if (left) inRow(b, 0.0, b.x + b.width + GAP_DP / 2) else inRow(b, b.x - GAP_DP / 2, widthDp)
            }

            else -> null
        }
    }
    return MusicControls(
        transport,
        RectDp(0.0, 0.0, widthDp, bottom),
        back = if (offers.back) jump(left = true) else null,
        ahead = if (offers.ahead) jump(left = false) else null,
        source = if (offers.source && row) inRow(middle, middle.x - GAP_DP / 2, middle.right + GAP_DP / 2) else null,
        seek = seek,
    )
}

/** Where to go in the track. */
sealed interface Seek {
    data class To(val ms: Long) : Seek

    /** Back when negative. */
    data class By(val ms: Long) : Seek
}

/** What a [Seek] comes down to for one player. */
internal sealed interface SeekMove {
    data class Position(val ms: Long) : SeekMove

    /** The player's own steps, which only it knows the length of. */
    data object Rewind : SeekMove
    data object FastForward : SeekMove
}

/** How to do [seek] in a player that is at [progress], or null when it offers no way to. */
internal fun seekMove(
    seek: Seek, progress: MediaProgress?, canSeek: Boolean, canRewind: Boolean, canFastForward: Boolean,
): SeekMove? {
    if (canSeek && progress != null) {
        val ms = when (seek) {
            is Seek.To -> seek.ms
            is Seek.By -> progress.positionMs + seek.ms
        }
        return SeekMove.Position(ms.coerceIn(0, progress.durationMs))
    }
    return when {
        seek !is Seek.By -> null
        seek.ms < 0 -> SeekMove.Rewind.takeIf { canRewind }
        else -> SeekMove.FastForward.takeIf { canFastForward }
    }
}
