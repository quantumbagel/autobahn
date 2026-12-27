// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/** One touch event as the app sent it, in the display's pixels: x, y, pressure, size per pointer in [coords]. */
internal class TouchIn(
    val action: Int,
    val downTime: Long,
    val eventTime: Long,
    val ids: IntArray,
    val coords: FloatArray,
) {
    val masked: Int get() = action and 0xff

    companion object {
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val CANCEL = 3
    }
}

/** Where touches go: the input dispatcher. [confirm] waits for its verdict (true: a window took it). */
internal interface InputPort {
    fun inject(displayId: Int, event: TouchIn, confirm: Boolean): Boolean
}
