// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.SharedPreferences
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

/**
 * Mints the session id the driving monitor and the automation ledger know a car session by. `:link`'s generation
 * starts again at 1 with every attach (a new controller) and every process, so it alone repeats: "once per trip" would
 * then find the first trip's run under the same id on every later trip and hold the rule back with "already ran this
 * trip". An id here is unique across attaches and process restarts: a counter that survives the
 * process (in production) plus a random tag (in case the counter's last write was lost with the process), plus the
 * generation for reading logs.
 */
fun interface SessionIds {
    fun mint(generation: Int, simulated: Boolean): String

    companion object {
        /** `car-<n>-<tag>-g<generation>` (`bench-…` for the debug bench), [next] giving n. */
        fun of(next: () -> Long, tag: () -> String = ::randomTag): SessionIds = SessionIds { generation, simulated ->
            "${if (simulated) "bench" else "car"}-${next()}-${tag()}-g$generation"
        }

        /** A counter for this process only, with the random tag: unique per process, and across them by the tag. */
        fun inProcess(): SessionIds {
            val n = AtomicLong()
            return of({ n.incrementAndGet() })
        }

        private val random = SecureRandom()

        /** 48 random bits as 12 hex digits. */
        fun randomTag(): String {
            val b = ByteArray(6)
            random.nextBytes(b)
            return b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}

/** The session counter, kept in a small private preferences file. Called on the car link's worker, never the main thread. */
class SharedPreferencesSessionCounter(private val prefs: SharedPreferences) {
    @Synchronized
    fun next(): Long {
        val n = prefs.getLong(KEY, 0L) + 1
        // commit, not apply: the number must be on disk before the session it names can record a run.
        prefs.edit().putLong(KEY, n).commit()
        return n
    }

    companion object {
        const val FILE: String = "autobahn-car-sessions"
        private const val KEY = "last"
    }
}
