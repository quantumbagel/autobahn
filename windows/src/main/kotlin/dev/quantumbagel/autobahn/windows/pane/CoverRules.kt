// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import kotlin.math.abs

/**
 * When an app has drawn itself at its new size, so that [ResizeCover] can go: one small copy of it at a time, [WIDE] by [HIGH]. Pure: the
 * caller passes the time.
 *
 * Until it has, Android shows its old picture in the new window, with black beside, above or under it: in the room a window gained, and
 * around a picture that was made smaller to fit a window that lost some. So a side that is black now and was not [before] is not the app's
 * yet. Without a picture from before, any black side may be such room.
 */
internal class CoverRules(before: IntArray?) {
    private val was = before?.let(::lit)
    private val wasEmpty = before != null && before.none { it > DARK }
    private var previous: IntArray? = null
    private var matches = 0
    private var drawnSince: Long? = null

    /** [now] holds the brightness of each pixel, 0 to 255. */
    fun ready(now: IntArray, time: Long): Boolean {
        val old = previous
        previous = now
        val lit = lit(now)
        val empty = !wasEmpty && now.none { it > DARK }
        val room = if (was == null) !lit.all else
            (was.start && !lit.start) || (was.top && !lit.top) || (was.end && !lit.end) || (was.foot && !lit.foot)
        if (empty || room) {
            matches = 0
            drawnSince = null
            return false
        }
        val since = drawnSince ?: time.also { drawnSince = it }
        matches = if (lit.all && old != null && now.indices.count { abs(now[it] - old[it]) > 10 } < 16) matches + 1 else 0
        // A dark app's sides say nothing, and a game or a film never stands still. Neither gets any surer after this.
        return matches >= 2 || time - since >= SURE_MS
    }

    private class Lit(val start: Boolean, val top: Boolean, val end: Boolean, val foot: Boolean) {
        val all get() = start && top && end && foot
    }

    private fun lit(p: IntArray) = Lit(
        start = (0 until HIGH).any { p[it * WIDE] > DARK },
        top = (0 until WIDE).any { p[it] > DARK },
        end = (0 until HIGH).any { p[it * WIDE + WIDE - 1] > DARK },
        foot = (0 until WIDE).any { p[p.lastIndex - it] > DARK },
    )

    companion object {
        const val WIDE = 64
        const val HIGH = 40

        /**
         * The pane has settled at its new size before anything is looked at. Android lets go of a window only once its app has drawn
         * itself at the new size: what still changed after that did so within 20 ms (measured on a tablet).
         */
        const val SURE_MS = 32L
        private const val DARK = 12

        /** So little between the darkest and the brightest of a picture, of 255, and it shows nothing. */
        private const val PLAIN = 12

        /** One plain color shows nothing anybody would know the app by. An app is black, too, while the phone goes to sleep. */
        fun plain(brightness: IntArray): Boolean = brightness.max() - brightness.min() < PLAIN

        /** The brightness of ARGB [pixels], in place. */
        fun brightness(pixels: IntArray): IntArray {
            for (i in pixels.indices) {
                val c = pixels[i]
                pixels[i] = ((c shr 16 and 255) + (c shr 8 and 255) * 2 + (c and 255)) / 4
            }
            return pixels
        }
    }
}
