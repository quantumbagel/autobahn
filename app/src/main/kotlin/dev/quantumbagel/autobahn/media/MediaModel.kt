// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

/**
 * Where notification access stands. Autobahn uses it only to list media sessions (`:assistant-android`'s
 * `MediaAccess`): [NOT_OPTED_IN] Autobahn's own switch is off, [NEEDS_ANDROID_SWITCH] it is on but
 * Android's switch is not, [GRANTED] both.
 */
enum class MediaConsent { NOT_OPTED_IN, NEEDS_ANDROID_SWITCH, GRANTED }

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
) {
    // Snapshots can be stringified too. Keep listening history out of diagnostics.
    override fun toString(): String = "MediaSession(playback=$playback)"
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
