// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

/**
 * Which size a pane's display is given next: one at a time. Android makes a window transition of every change, and those that overtake
 * each other wait for its timeouts one after another. So while a size settles only the latest one asked for is remembered. Pure.
 */
internal class PaneSizes {
    data class Size(val width: Int, val height: Int, val dpi: Int)

    /** The size the display has or is getting. */
    private var given: Size? = null
    private var settling = false
    private var begun = false
    private var wanted: Size? = null

    sealed interface Answer {
        /** Give the display this size now. */
        data class Give(val size: Size) : Answer

        /** The display has this size already. */
        data object HasIt : Answer

        /** Another size is settling. [settled] says what comes after it. */
        data object Later : Answer
    }

    fun ask(size: Size): Answer {
        if (settling) {
            wanted = size
            return Answer.Later
        }
        if (size == given) return Answer.HasIt
        give(size)
        return Answer.Give(size)
    }

    /** The display got [size] with its surface, whatever was on its way. */
    fun give(size: Size) {
        settling = given != null && size != given
        begun = false
        given = size
        wanted = null
    }

    /** The companion has changed the display. What it said about the app before that is about the size before. */
    fun begun() {
        begun = true
    }

    /** The display was not changed. */
    fun failed() {
        given = null
        settling = false
    }

    /** The app has settled, or there is no app to wait for. What was asked for last meanwhile, or null. */
    fun settled(): Size? {
        if (!settling || !begun) return null
        settling = false
        return wanted.also { wanted = null }
    }
}
