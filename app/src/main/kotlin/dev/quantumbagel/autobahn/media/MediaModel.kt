// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

/** Whether Android lets Autobahn list media sessions (`:assistant-android`'s `MediaAccess`). */
enum class MediaConsent { NEEDS_ANDROID_SWITCH, GRANTED }

enum class Playback { PLAYING, PAUSED, STOPPED, OTHER }

/** One active media session as the edge and the playback keys need it. [title] is null when the app published none. */
data class MediaSession(
    val packageName: String,
    val appLabel: String,
    val title: String?,
    val playback: Playback,
    val canPlayPause: Boolean = true,
    val canNext: Boolean = true,
    val canPrevious: Boolean = true,
    val artwork: MediaArtwork? = null,
    val artist: String? = null,
    val album: String? = null,
    val lengthMs: Long? = null,
    val played: PlayedTo? = null,
) {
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
data class MediaSnapshot(val consent: MediaConsent, val sessions: List<MediaSession> = emptyList()) {
    /** The session the edge shows and the keys act on: the first one playing, else the most recently active one. */
    val current: MediaSession? get() = sessions.getOrNull(currentIndex(sessions, MediaSession::playback))

    override fun toString(): String = "MediaSnapshot(consent=$consent, sessions=$sessions)"
}

internal fun <T> currentIndex(items: List<T>, playback: (T) -> Playback): Int =
    items.indexOfFirst { playback(it) == Playback.PLAYING }.coerceAtLeast(0)

enum class Transport { PLAY, PAUSE, NEXT, PREVIOUS }

/** Android's side of media. */
interface MediaSessionsPort {
    fun read(): MediaSnapshot

    /** True when the session's app was sent the command. */
    fun send(packageName: String, transport: Transport): Boolean
}
