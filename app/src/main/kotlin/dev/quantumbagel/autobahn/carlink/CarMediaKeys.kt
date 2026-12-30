// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.res.Resources
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSessionsPort
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.ResumeResult
import dev.quantumbagel.autobahn.media.Transport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a press of a playback key did. */
sealed interface MediaKeyResult {
    data object Sent : MediaKeyResult
    data object NeedsAccess : MediaKeyResult
    data object NothingPlaying : MediaKeyResult

    /** The app does not offer this, or did not take it. */
    data class Declined(val app: String) : MediaKeyResult

    /** The last player was asked to go on and was not heard. */
    data object Silent : MediaKeyResult

    /** What to tell the person; null when the music itself is the answer. With the [assistant] on, one page has what is missing. */
    fun message(resources: Resources, assistant: Boolean): String? = when (this) {
        Sent -> null
        NeedsAccess -> resources.getString(if (assistant) R.string.car_key_media_ready else R.string.car_key_media_access)
        NothingPlaying -> resources.getString(R.string.media_nothing)
        is Declined -> resources.getString(R.string.car_key_media_declined, app)
        Silent -> resources.getString(R.string.music_silent)
    }
}

/**
 * The steering wheel's playback keys on the media session the edge shows. The session's state is read again for each press, so
 * play/pause turns what is true now, not up to a second ago. With no player active, play goes to [resume] and waits for
 * what came of it. [worker] must run one press at a time, in order; a press during that wait goes ahead.
 */
class CarMediaKeys(
    private val port: MediaSessionsPort,
    private val shown: () -> MediaSnapshot?,
    private val refreshed: () -> Unit,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val resume: (suspend () -> ResumeResult?)? = null,
    private val answer: (MediaKeyResult) -> Unit,
) {
    fun press(key: MediaKey) {
        scope.launch { answer(perform(key)) }
    }

    /** The same as a press, for a caller that waits for what became of it. */
    suspend fun perform(key: MediaKey): MediaKeyResult = withContext(worker) { act(key) }

    /** The player a press is for now. Null with none active, or without media access. */
    suspend fun current(): MediaSession? = withContext(worker) {
        port.read().takeIf { it.consent == MediaConsent.GRANTED }?.let(::choose)
    }

    private fun choose(now: MediaSnapshot): MediaSession? {
        val onEdge = shown()?.current?.packageName
        return now.sessions.firstOrNull { it.packageName == onEdge } ?: now.current
    }

    internal suspend fun act(key: MediaKey): MediaKeyResult {
        val now = port.read()
        if (now.consent != MediaConsent.GRANTED) return MediaKeyResult.NeedsAccess
        val session = choose(now)
        if (session == null) {
            if (resume == null || (key != MediaKey.PLAY && key != MediaKey.PLAY_PAUSE)) return MediaKeyResult.NothingPlaying
            val silent = (resume() as? ResumeResult.Silent)?.canSee == true
            return if (silent) MediaKeyResult.Silent else MediaKeyResult.Sent
        }
        val transport = when (key) {
            MediaKey.PLAY -> Transport.PLAY.takeIf { session.canPlayPause }
            MediaKey.PAUSE -> Transport.PAUSE.takeIf { session.canPlayPause }
            MediaKey.PLAY_PAUSE -> (if (session.playback == Playback.PLAYING) Transport.PAUSE else Transport.PLAY).takeIf { session.canPlayPause }
            MediaKey.NEXT -> Transport.NEXT.takeIf { session.canNext }
            MediaKey.PREVIOUS -> Transport.PREVIOUS.takeIf { session.canPrevious }
        }
        if (transport == null || !port.send(session.packageName, transport)) return MediaKeyResult.Declined(session.appLabel)
        refreshed()
        return MediaKeyResult.Sent
    }
}
