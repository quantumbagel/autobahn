// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.tool.PermissionView
import kotlinx.coroutines.delay

/**
 * Keeps "without playing" for one turn: what each app was playing is remembered before a step and looked at after it. An
 * app that began to play is paused again, and the result says so. An app is seen and paused through [media] where the person
 * allows that, else as the [player] their own playback keys are for, while it is that.
 */
internal class PlaybackWatch(
    private val media: MediaCatalogPort,
    private val permissions: PermissionView,
    private val player: PlayerPort? = null,
) {
    private val known = HashMap<String, PlaybackState>()
    private var blind = false

    private suspend fun state(app: String): PlaybackState {
        val seen = media.playback(app)
        if (seen.status != PlaybackStatus.UNKNOWN) return seen
        val own = player?.current()?.takeIf { it.packageName == app } ?: return seen
        return PlaybackState(if (own.playing) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED)
    }

    /** Before a step: what [apps] play now, where that was not known yet. */
    suspend fun before(apps: Set<String>) = apps.forEach { if (it !in known) known[it] = state(it) }

    /**
     * After a step: a sentence when one of [apps] began to play, or when nothing can be seen of what [operated] plays
     * (said once). [operated] is the app the step worked in; another song there counts as beginning to play.
     */
    suspend fun after(apps: Set<String>, operated: String?): Note? {
        for (app in apps) {
            val was = known[app] ?: PlaybackState(PlaybackStatus.UNKNOWN)
            val now = state(app)
            known[app] = now
            val began = now.status == PlaybackStatus.PLAYING && was.status != PlaybackStatus.PLAYING
            val switched = app == operated && now.status == PlaybackStatus.PLAYING && was.status == PlaybackStatus.PLAYING &&
                    was.itemId != null && now.itemId != null && was.itemId != now.itemId
            // Not seen before is not the same as not playing before: only what was seen to change is undone.
            if ((!began || was.status == PlaybackStatus.UNKNOWN) && !switched) continue
            return when (pause(app)) {
                null -> Note("It started playing, and I'm not allowed to pause it.", started = true, paused = false)
                true -> Note("It started playing, so I paused it.", started = true, paused = true)
                false -> Note("It started playing, and I couldn't pause it.", started = true, paused = false)
            }
        }
        if (operated != null && !blind && known[operated]?.status == PlaybackStatus.UNKNOWN) {
            blind = true
            return Note("I can't see whether it's playing.", started = false, paused = false)
        }
        return null
    }

    /** Whether [app] is seen to have stopped; null when nobody may stop it. */
    private suspend fun pause(app: String): Boolean? {
        val allowed = permissions.controlGranted(app)
        if (allowed && media.control(app, MediaAction.PAUSE, null) == MediaControlResponse.Sent && stopped(app)) return true
        // Their own key, for the app it is for: the person said that nothing may play.
        if (player?.current()?.packageName != app) return if (allowed) false else null
        player.perform(MediaAction.PAUSE)
        return stopped(app)
    }

    /** A player says a moment later that it did. */
    private suspend fun stopped(app: String): Boolean {
        repeat(LOOKS) {
            known[app] = state(app)
            if (known[app]?.status != PlaybackStatus.PLAYING) return true
            delay(LOOK_MS)
        }
        return false
    }

    class Note(val sentence: String, val started: Boolean, val paused: Boolean)

    private companion object {
        const val LOOKS = 5
        const val LOOK_MS = 200L
    }
}
