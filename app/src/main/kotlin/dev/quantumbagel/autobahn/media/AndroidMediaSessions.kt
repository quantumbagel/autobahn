// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession.Token
import android.media.session.PlaybackState
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.android.ports.PlaybackStates
import dev.quantumbagel.autobahn.assistant.android.ports.chosenPlayer
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerReach
import dev.quantumbagel.autobahn.banners.Shade
import dev.quantumbagel.autobahn.display.DisplayPreferences

/**
 * Reads only the sessions [MediaAccess] can see. For missing artwork only, check the matching media
 * notification while notification access is on.
 */
class AndroidMediaSessions(
    private val context: Context,
    private val last: LastMusic,
) : MediaSessionsPort {
    private val access = MediaAccess(context)
    private val banners = BannerAccess(context)
    private val preferences by lazy { DisplayPreferences.get(context) }

    override fun read(withArtwork: Boolean): MediaSnapshot {
        // Android keeps a session of its own for headset controls during calls.
        val controllers = access.active()?.filter { it.packageName != TELECOM }
            ?: return MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH)
        val choice = access.selection
        // Sample the state once. Only the session that is shown needs a cover.
        val states = controllers.map { it to it.playbackState }
        val shown = if (withArtwork) states.chosenPlayer(choice, { it.first.sessionToken }) { playback(it.second) == Playback.PLAYING } else null
        val sessions = states.map { sample ->
            val (controller, state) = sample
            session(controller, state, if (withArtwork) controller.metadata else null, sample === shown)
        }
        return MediaSnapshot(MediaConsent.GRANTED, sessions, choice).also(last::note)
    }

    override fun select(session: MediaSession) = access.select(session.token as Token)

    private fun playback(state: PlaybackState?): Playback = when (PlaybackStates.of(state?.state)) {
        PlaybackStatus.PLAYING -> Playback.PLAYING
        PlaybackStatus.PAUSED -> Playback.PAUSED
        PlaybackStatus.STOPPED, PlaybackStatus.NONE -> Playback.STOPPED
        PlaybackStatus.UNKNOWN -> Playback.OTHER
    }

    private fun session(c: MediaController, state: PlaybackState?, m: MediaMetadata?, shown: Boolean): MediaSession {
        val actions = state?.actions ?: 0L
        return MediaSession(
            packageName = c.packageName,
            appLabel = label(c.packageName),
            title = m?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
                ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() },
            playback = playback(state),
            token = c.sessionToken,
            artwork = if (shown) m?.let(MediaArtwork::read) ?: notificationArt(c) else null,
            artist = m?.words(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.words(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            album = m?.words(MediaMetadata.METADATA_KEY_ALBUM),
            lengthMs = m?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 },
            played = state?.takeIf { it.position >= 0 && it.lastPositionUpdateTime > 0 }
                ?.let { PlayedTo(it.position, it.lastPositionUpdateTime, it.playbackSpeed) },
            canPlay = MediaAccess.supports(actions, MediaAction.PLAY),
            canPause = MediaAccess.supports(actions, MediaAction.PAUSE),
            canNext = MediaAccess.supports(actions, MediaAction.NEXT),
            canPrevious = MediaAccess.supports(actions, MediaAction.PREVIOUS),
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

    fun pauseAll(packageName: String) = access.pauseAll(packageName)

    override fun send(session: MediaSession, transport: Transport, current: () -> Boolean): Boolean {
        val action = when (transport) {
            Transport.PLAY -> MediaAction.PLAY
            Transport.PAUSE -> MediaAction.PAUSE
            Transport.NEXT -> MediaAction.NEXT
            Transport.PREVIOUS -> MediaAction.PREVIOUS
        }
        return access.controlSession(session.packageName, session.token as Token, action, current) == MediaControlResponse.Sent
    }

    private companion object {
        const val TELECOM = "com.android.server.telecom"
    }
}
