// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Lets our displays go one at a time, and only while nothing else happens to any display. Android 17's SystemUI misses that a display went away if
 * another comes, goes or changes in the same few milliseconds, and never forgets it then. When the phone locks it makes a lock screen for every
 * display it knows. One for a display that is gone lands on the phone's own screen, over the real one, and takes every touch: no swipe
 * opens the PIN screen until the phone restarts. It also crashes over a display that is gone before it has heard of it.
 */
internal class DisplayPace(
    private val now: () -> Long,
    private val sleep: (ms: Long) -> Unit,
    private val later: (ms: Long, then: () -> Unit) -> Unit,
) {
    private var madeAt = LONG_AGO
    private var goneAt = LONG_AGO
    private var waiting = 0

    @Volatile
    private var stirredAt = LONG_AGO

    /** Android announced a change to a display, whoever made it. */
    fun stirred() {
        stirredAt = now()
    }

    /** Makes a display, or changes one: a moment later if another has only just gone. Taking a picture away can't wait and needs no asking. */
    @Synchronized
    fun <T> change(new: Boolean = false, change: () -> T): T {
        val left = goneAt + STILL_MS - now()
        if (left > 0) sleep(left)
        try {
            return change()
        } finally {
            stirredAt = now()
            if (new) madeAt = stirredAt
        }
    }

    /**
     * Runs [release] by itself, once it has been still for [STILL_MS] and no display was made for [QUIET_MS], as several often change one after the other.
     * After [PATIENCE_MS] it only keeps apart from what we do ourselves: else the old ones could pile up until Android makes no new one.
     */
    @Synchronized
    fun end(release: () -> Unit) {
        waiting++
        val patientUntil = now() + PATIENCE_MS
        later(STILL_MS) { endOnceStill(patientUntil, release) }
    }

    /** Before the companion ends, which would take all of them with it in one moment. False if it takes longer than [maxMs]. */
    fun awaitAllGone(maxMs: Long): Boolean {
        val until = now() + maxMs
        while (synchronized(this) { waiting } > 0) if (now() < until) sleep(LOOK_MS) else return false
        return true
    }

    @Synchronized
    private fun endOnceStill(patientUntil: Long, release: () -> Unit) {
        val still = maxOf(stirredAt + STILL_MS, madeAt + QUIET_MS).coerceAtMost(patientUntil)
        val left = maxOf(still, madeAt + STILL_MS, goneAt + STILL_MS) - now()
        if (left > 0) return later(left) { endOnceStill(patientUntil, release) }
        try {
            release()
        } finally {
            waiting--
            goneAt = now()
        }
    }

    companion object {
        /** On the emulator SystemUI took up to 0.13 s to take in a new display. */
        const val QUIET_MS = 1_000L

        /** 40 of 476 displays that went four at a time were never forgotten there, and none of 524 with 20 to 100 ms of nothing in between. A phone may be busier. */
        const val STILL_MS = 150L
        const val PATIENCE_MS = 10_000L
        private const val LOOK_MS = 20L
        private const val LONG_AGO = Long.MIN_VALUE / 2
    }
}
