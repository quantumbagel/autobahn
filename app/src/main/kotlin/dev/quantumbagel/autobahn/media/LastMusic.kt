// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.SharedPreferences
import androidx.core.content.edit

interface LastPlayerStore {
    fun read(): String?
    fun write(packageName: String)
}

/** Remembers which app played last: its package name, and nothing about what it played. */
class LastMusic(private val store: LastPlayerStore) {
    private var loaded = false
    private var kept: String? = null

    /** Reads a file the first time: call it on a worker. */
    @Synchronized
    fun packageName(): String? {
        if (!loaded) kept = store.read()
        loaded = true
        return kept
    }

    /** The same as far as it was read already, for whoever can't wait for a file. */
    @Synchronized
    fun known(): String? = kept

    /** A player that plays now, or for want of any the first one that is paused. */
    @Synchronized
    fun note(now: MediaSnapshot) {
        val playing = now.current?.takeIf { it.playback == Playback.PLAYING }
            ?: now.sessions.firstOrNull { it.playback == Playback.PLAYING }
        val last = packageName()
        val best = playing?.packageName ?: last ?: now.sessions.firstOrNull { it.playback == Playback.PAUSED }?.packageName ?: return
        if (best == last) return
        kept = best
        store.write(best)
    }
}

/** The last player. Its file is opened on first use, on a worker. */
class MusicPreferences(open: () -> SharedPreferences) : LastPlayerStore {
    private val prefs by lazy(open)
    override fun read(): String? = prefs.getString("last-player", null)
    override fun write(packageName: String) = prefs.edit { putString("last-player", packageName) }

    companion object {
        const val FILE: String = "music"
    }
}
