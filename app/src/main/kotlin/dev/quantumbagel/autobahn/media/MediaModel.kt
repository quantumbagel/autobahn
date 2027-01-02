// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.assistant.android.ports.chosenPlayer

/** Whether Android lets Autobahn list media sessions (`:assistant-android`'s `MediaAccess`). */
enum class MediaConsent { NEEDS_ANDROID_SWITCH, GRANTED }

enum class Playback { PLAYING, PAUSED, STOPPED, OTHER }

/** One active media session as the edge and the playback keys need it. [title] is null when the app published none. */
data class MediaSession(
    val packageName: String,
    val appLabel: String,
    val title: String?,
    val playback: Playback,
    val canPlay: Boolean = true,
    val canPause: Boolean = true,
    val canNext: Boolean = true,
    val canPrevious: Boolean = true,
    val artwork: MediaArtwork? = null,
    val artist: String? = null,
    val album: String? = null,
    val lengthMs: Long? = null,
    val played: PlayedTo? = null,
    /** Opaque and only valid for this session. Never log or persist it. */
    val token: Any = Any(),
) {
    fun supports(transport: Transport): Boolean = when (transport) {
        Transport.PLAY -> canPlay
        Transport.PAUSE -> canPause
        Transport.NEXT -> canNext
        Transport.PREVIOUS -> canPrevious
    }

    // Snapshots can be stringified too. Keep listening history out of diagnostics.
    override fun toString(): String = "MediaSession(playback=$playback)"
}

/** How far the player was at [measuredAtMs] of Android's clock since the start, and how fast it goes on. */
data class PlayedTo(val positionMs: Long, val measuredAtMs: Long, val speed: Float) {
    fun at(nowMs: Long, playing: Boolean, lengthMs: Long?): Long {
        val gone = if (playing) ((nowMs - measuredAtMs).coerceAtLeast(0) * speed).toLong() else 0
        return (positionMs + gone).coerceIn(0, lengthMs?.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

/** One look at media: the consent and, only when granted, the active sessions (most recently active first). */
data class MediaSnapshot(val consent: MediaConsent, val sessions: List<MediaSession> = emptyList(), val selected: Any? = null) {
    /** Keep an explicit choice for as long as its session lives. Otherwise prefer a playing session. */
    val current: MediaSession? get() = sessions.chosenPlayer(selected, MediaSession::token) { it.playback == Playback.PLAYING }

    fun find(session: MediaSession): MediaSession? =
        sessions.firstOrNull { it.packageName == session.packageName && it.token == session.token }

    override fun toString(): String = "MediaSnapshot(consent=$consent, sessions=$sessions)"
}

enum class Transport { PLAY, PAUSE, NEXT, PREVIOUS }

/** Android's side of media. */
interface MediaSessionsPort {
    fun read(withArtwork: Boolean = false): MediaSnapshot

    fun select(session: MediaSession)

    /** Recheck [current] after looking up the exact controller and before sending the command. */
    fun send(session: MediaSession, transport: Transport, current: () -> Boolean): Boolean
}
