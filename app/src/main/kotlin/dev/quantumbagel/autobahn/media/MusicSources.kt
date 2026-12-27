// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The player chosen on the media tile, instead of the one that would show by itself. It stays while its player is there
 * and until another one starts by itself: the tile then follows what is heard.
 */
class MediaSources {
    private var chosen: String? = null
    private var playing: Set<String>? = null

    @Synchronized
    fun choose(packageName: String) {
        chosen = packageName
    }

    /** Takes in what every player does now, and returns the choice that still holds. */
    @Synchronized
    fun follow(now: List<Pair<String, Playback>>): String? {
        val heard = now.filter { it.second == Playback.PLAYING }.map { it.first }.toSet()
        val started = heard - (playing ?: heard)
        playing = heard
        val kept = chosen?.takeIf { c -> now.any { it.first == c } && (c in heard || started.isEmpty()) }
        chosen = kept
        return kept
    }
}

/** How resuming the last player stands. */
enum class ResumeStage { READY, ASKING, FAILED }

/** The app that played last, while no player is active. */
data class LastPlayer(val packageName: String, val appLabel: String, val stage: ResumeStage = ResumeStage.READY) {
    override fun toString(): String = "LastPlayer(stage=$stage)"
}

interface LastPlayerStore {
    fun read(): String?
    fun write(packageName: String)
}

/** Remembers which app played last: its package name, and nothing about what it played. */
class LastMusic(private val store: LastPlayerStore) {
    private var loaded = false
    private var kept: String? = null

    @Volatile
    var stage: ResumeStage = ResumeStage.READY

    /** Reads a file the first time: call it on a worker. */
    @Synchronized
    fun packageName(): String? {
        if (!loaded) kept = store.read()
        loaded = true
        return kept
    }

    /** A player that plays now, or for want of any the first one that is paused. */
    @Synchronized
    fun note(now: List<Pair<String, Playback>>) {
        val playing = now.firstOrNull { it.second == Playback.PLAYING }?.first
        if (playing != null) stage = ResumeStage.READY
        val last = packageName()
        val best = playing ?: last ?: now.firstOrNull { it.second == Playback.PAUSED }?.first ?: return
        if (best == last) return
        kept = best
        store.write(best)
    }

    /** Null when nothing ever played, or its app is gone ([label] knows no name). */
    fun look(label: (String) -> String?): LastPlayer? {
        val pkg = packageName() ?: return null
        return label(pkg)?.let { LastPlayer(pkg, it, stage) }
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
