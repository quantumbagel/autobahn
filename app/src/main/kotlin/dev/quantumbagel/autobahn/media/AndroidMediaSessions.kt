// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerReach
import dev.quantumbagel.autobahn.banners.Shade
import dev.quantumbagel.autobahn.display.DisplayPreferences

/**
 * Media sessions through `:assistant-android`'s notification-access consent: its [MediaAccess] says whether access is
 * on, sends the transport commands and names the listener the session list is asked for with ([MediaAccess.listener]).
 * For missing artwork only, check the matching media notification while notification access is on.
 *
 * `MediaAccess` has no public way to list sessions with their metadata, so the list (title, app, state) is
 * read here with the same component.
 */
class AndroidMediaSessions(
    private val context: Context,
    private val last: LastMusic,
) : MediaSessionsPort {
    private val access = MediaAccess(context)
    private val banners = BannerAccess(context)
    private val preferences by lazy { DisplayPreferences.get(context) }

    override fun read(): MediaSnapshot {
        val listener = access.listener() ?: return MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH)
        val manager = context.getSystemService(MediaSessionManager::class.java)
            ?: return MediaSnapshot(MediaConsent.GRANTED)
        val controllers = try {
            // Android keeps one of its own during a call, for the button of a headset. That is no music.
            manager.getActiveSessions(listener).filter { it.packageName != TELECOM }
        } catch (e: SecurityException) {
            return MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH)
        }
        // Use the same playback sample for selection and display. Only the session that is shown needs a cover.
        val states = controllers.map { it.playbackState }
        last.note(controllers.mapIndexed { i, c -> c.packageName to playback(states[i]) })
        val shown = currentIndex(states, ::playback)
        val sessions = controllers.mapIndexed { index, controller ->
            session(controller, states[index], shown = index == shown)
        }
        return MediaSnapshot(MediaConsent.GRANTED, sessions)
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
            playback = playback(state),
            artwork = if (shown) m?.let(MediaArtwork::read) ?: notificationArt(c) else null,
            artist = m?.words(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.words(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            album = m?.words(MediaMetadata.METADATA_KEY_ALBUM),
            lengthMs = m?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 },
            played = state?.takeIf { it.position >= 0 && it.lastPositionUpdateTime > 0 }
                ?.let { PlayedTo(it.position, it.lastPositionUpdateTime, it.playbackSpeed) },
            // An app that publishes no actions at all is given the benefit of the doubt for play/pause.
            canPlayPause = state == null || actions == 0L ||
                    has(PlaybackState.ACTION_PLAY_PAUSE) || has(PlaybackState.ACTION_PLAY) || has(PlaybackState.ACTION_PAUSE),
            canNext = has(PlaybackState.ACTION_SKIP_TO_NEXT),
            canPrevious = has(PlaybackState.ACTION_SKIP_TO_PREVIOUS),
        )
    }

    private fun notificationArt(controller: MediaController): MediaArtwork? = runCatching {
        val look = Shade.look ?: return null
        if (banners.reach() != BannerReach.OPEN || preferences.profile(controller.packageName).muted) return null
        look().firstNotNullOfOrNull { item ->
            if (item.packageName != controller.packageName) null
            else runCatching { MediaArtwork.read(context, item.notification, controller.sessionToken) }.getOrNull()
        }
    }.getOrNull()

    private fun MediaMetadata.words(key: String): String? = getString(key)?.takeIf { it.isNotBlank() }?.take(200)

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

    private companion object {
        const val TELECOM = "com.android.server.telecom"
    }
}
