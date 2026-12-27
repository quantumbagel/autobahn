// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse

/**
 * Media sessions through `:assistant-android`'s notification-access consent: its [MediaAccess] says whether access is
 * on, sends the transport commands and names the listener the session list is asked for with ([MediaAccess.listener]).
 * Nothing here reads, stores or forwards a notification.
 *
 * `MediaAccess` has no public way to list sessions with their metadata, so the list (title, artist, app, state) is
 * read here with the same component.
 */
class AndroidMediaSessions(
    private val context: Context,
    private val sources: MediaSources,
    private val last: LastMusic,
) : MediaSessionsPort {
    private val access = MediaAccess(context)

    override fun read(): MediaSnapshot {
        if (!access.componentEnabled()) return MediaSnapshot(MediaConsent.NOT_OPTED_IN)
        val listener = access.listener() ?: return MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH)
        val manager = context.getSystemService(MediaSessionManager::class.java)
            ?: return MediaSnapshot(MediaConsent.GRANTED)
        val controllers = try {
            manager.getActiveSessions(listener)
        } catch (e: SecurityException) {
            return MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH)
        }
        // Use the same playback sample for selection and display. Only the visible session needs a cover and progress.
        val states = controllers.map { it.playbackState }
        val now = controllers.mapIndexed { i, c -> c.packageName to playback(states[i]) }
        val chosen = sources.follow(now)
        last.note(now)
        val selected = controllers.indexOfFirst { it.packageName == chosen }.takeIf { it >= 0 }
            ?: MediaTileModel.preferredIndex(states, ::playback)
        val sessions = controllers.mapIndexed { index, controller ->
            session(controller, states[index], shown = index == selected)
        }
        return MediaSnapshot(MediaConsent.GRANTED, sessions, chosen, if (sessions.isEmpty()) last.look(::installedLabel) else null)
    }

    private fun playback(state: PlaybackState?): Playback = when (state?.state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING -> Playback.PLAYING
        PlaybackState.STATE_PAUSED -> Playback.PAUSED
        PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE -> Playback.STOPPED
        else -> Playback.OTHER
    }

    private fun session(c: MediaController, state: PlaybackState?, shown: Boolean): MediaSession {
        val m = c.metadata
        val actions = state?.actions ?: 0L
        fun has(flag: Long) = actions and flag != 0L
        return MediaSession(
            packageName = c.packageName,
            appLabel = label(c.packageName),
            title = m?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
                ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() },
            artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
                ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
                ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() },
            playback = playback(state),
            artwork = if (shown && m != null) MediaArtwork.read(m) else null,
            progress = if (shown && m != null && state != null) progress(m, state) else null,
            // An app that publishes no actions at all is given the benefit of the doubt for play/pause.
            canPlayPause = state == null || actions == 0L ||
                    has(PlaybackState.ACTION_PLAY_PAUSE) || has(PlaybackState.ACTION_PLAY) || has(PlaybackState.ACTION_PAUSE),
            canNext = has(PlaybackState.ACTION_SKIP_TO_NEXT),
            canPrevious = has(PlaybackState.ACTION_SKIP_TO_PREVIOUS),
            canSeek = has(PlaybackState.ACTION_SEEK_TO),
            canRewind = has(PlaybackState.ACTION_REWIND),
            canFastForward = has(PlaybackState.ACTION_FAST_FORWARD),
        )
    }

    private fun progress(m: MediaMetadata, state: PlaybackState): MediaProgress? {
        // Buffering holds the position; any other state (stopped, skipping, seeking, failed) has none worth showing.
        val advancing = when (state.state) {
            PlaybackState.STATE_PLAYING -> true
            PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING -> false
            else -> return null
        }
        return MediaProgress.of(
            positionMs = state.position,
            durationMs = m.getLong(MediaMetadata.METADATA_KEY_DURATION),
            updatedMs = state.lastPositionUpdateTime,
            speed = state.playbackSpeed,
            advancing = advancing,
            nowMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun label(packageName: String): String = installedLabel(packageName) ?: packageName

    /** Null when the app is not on this phone any more. */
    fun installedLabel(packageName: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    override fun send(packageName: String, transport: Transport): Boolean {
        val action = when (transport) {
            Transport.PLAY -> MediaAction.PLAY
            Transport.PAUSE -> MediaAction.PAUSE
            Transport.NEXT -> MediaAction.NEXT
            Transport.PREVIOUS -> MediaAction.PREVIOUS
        }
        return access.control(packageName, action, null) == MediaControlResponse.Sent
    }

    /** The position is read again for it: the one on the tile can be a second old. */
    override fun seek(packageName: String, to: Seek): Boolean {
        val listener = (if (access.componentEnabled()) access.listener() else null) ?: return false
        return try {
            val controller = context.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(listener)
                ?.firstOrNull { it.packageName == packageName } ?: return false
            val state = controller.playbackState ?: return false
            fun has(flag: Long) = state.actions and flag != 0L
            val move = seekMove(
                to, controller.metadata?.let { progress(it, state) }, has(PlaybackState.ACTION_SEEK_TO),
                has(PlaybackState.ACTION_REWIND), has(PlaybackState.ACTION_FAST_FORWARD),
            ) ?: return false
            val controls = controller.transportControls
            when (move) {
                is SeekMove.Position -> controls.seekTo(move.ms)
                SeekMove.Rewind -> controls.rewind()
                SeekMove.FastForward -> controls.fastForward()
            }
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}
