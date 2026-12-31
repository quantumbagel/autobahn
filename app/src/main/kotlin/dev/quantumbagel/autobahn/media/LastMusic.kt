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
    fun note(now: List<Pair<String, Playback>>) {
        val playing = now.firstOrNull { it.second == Playback.PLAYING }?.first
        val last = packageName()
        val best = playing ?: last ?: now.firstOrNull { it.second == Playback.PAUSED }?.first ?: return
        if (best == last) return
        kept = best
        store.write(best)
    }
}

/** The last player and the one choice about music. Its file is opened on first use, on a worker. */
class MusicPreferences(open: () -> SharedPreferences) : LastPlayerStore {
    private val prefs by lazy(open)
    override fun read(): String? = prefs.getString("last-player", null)
    override fun write(packageName: String) = prefs.edit { putString("last-player", packageName) }

    /** Resume music when the car connects. Off until the person turns it on. */
    var onConnect: Boolean
        get() = prefs.getBoolean("resume-on-connect", false)
        set(value) = prefs.edit { putBoolean("resume-on-connect", value) }

    companion object {
        const val FILE: String = "music"
    }
}
