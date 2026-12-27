// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.MonotonicClock

/**
 * How long the car takes to confirm pictures. Written by the sender and the session's reader, read by whoever sets the
 * bitrate; thread-safe.
 */
internal class AckDelays(private val clock: MonotonicClock) {
    /** When each picture under way was handed to the link, oldest first. */
    private val sentAt = ArrayDeque<Long>()
    private var worst = -1L

    @Synchronized
    fun sent() {
        sentAt.addLast(clock.nowMillis())
        // The car's window bounds this; a car that never confirms anything must not make it grow.
        if (sentAt.size > MOST) sentAt.removeFirst()
    }

    @Synchronized
    fun confirmed(pictures: Int) {
        val now = clock.nowMillis()
        repeat(minOf(pictures, sentAt.size)) { worst = maxOf(worst, now - sentAt.removeFirst()) }
    }

    /** What was under way will not be confirmed any more (the car took its screen back, or starts over). */
    @Synchronized
    fun forget() = sentAt.clear()

    /** The longest delay since the last call, with a picture that is still waiting counted as it stands; null for none. */
    @Synchronized
    fun take(): Long? {
        val waiting = sentAt.firstOrNull()?.let { clock.nowMillis() - it } ?: -1L
        return maxOf(worst, waiting).takeIf { it >= 0 }.also { worst = -1L }
    }

    private companion object {
        const val MOST = 256
    }
}
