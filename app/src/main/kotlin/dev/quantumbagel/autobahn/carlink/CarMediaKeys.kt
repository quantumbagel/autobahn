// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.res.Resources
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.ports.PlaybackRequests
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.media.ConnectMusic
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSessionsPort
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.PhoneSound
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.ResumeResult
import dev.quantumbagel.autobahn.media.Transport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a press of a playback key did. */
sealed interface MediaKeyResult {
    data object Sent : MediaKeyResult
    data object NeedsAccess : MediaKeyResult
    data object NothingPlaying : MediaKeyResult

    /** The app does not offer this, or did not take it. */
    data class Declined(val app: String) : MediaKeyResult

    /** The last player was asked to go on and was not heard. */
    data object Silent : MediaKeyResult

    /** What to tell the person; null when the music itself is the answer. */
    fun message(resources: Resources): String? = when (this) {
        Sent -> null
        NeedsAccess -> resources.getString(R.string.car_key_media_access)
        NothingPlaying -> resources.getString(R.string.media_nothing)
        is Declined -> resources.getString(R.string.car_key_media_declined, app)
        Silent -> resources.getString(R.string.music_silent)
    }
}

/**
 * The wheel, edge and assistant use one target. Resolve its token again on [worker] to get fresh
 * state. A slow player mustn't block the next press, especially Pause during a delayed start.
 */
class CarMediaKeys(
    private val port: MediaSessionsPort,
    private val shown: () -> MediaSnapshot?,
    private val refreshed: () -> Unit,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val carAccess: () -> Int?,
    private val resume: (suspend (() -> Boolean) -> ResumeResult?)? = null,
    private val answer: (MediaKeyResult) -> Unit,
) {
    /** A disconnect or loss of permission also ends a request waiting for speakers or a library. */
    fun interrupt() = PlaybackRequests.interrupt()

    fun press(key: MediaKey) = press(key, shown()?.current, onCar = true, answer)

    fun press(session: MediaSession, transport: Transport, onCar: Boolean, reply: (MediaKeyResult) -> Unit) {
        val key = when (transport) {
            Transport.PLAY -> MediaKey.PLAY
            Transport.PAUSE -> MediaKey.PAUSE
            Transport.NEXT -> MediaKey.NEXT
            Transport.PREVIOUS -> MediaKey.PREVIOUS
        }
        press(key, session, onCar, reply)
    }

    private fun press(key: MediaKey, target: MediaSession?, onCar: Boolean, reply: (MediaKeyResult) -> Unit) {
        val generation = if (onCar) carAccess() ?: return else null
        val latest = PlaybackRequests.begin()
        fun current() = latest() && (!onCar || carAccess() == generation)
        scope.launch {
            val result = perform(key, target, valid = ::current)
            if (current()) reply(result)
        }
    }

    /** The assistant's playback keys. The assistant itself can run on either display. */
    suspend fun perform(key: MediaKey, request: PlaybackRequest = PlaybackRequest(PlaybackRequests.begin())): MediaKeyResult =
        perform(key, shown()?.current, request, request.current)

    /** The player a press is for now. A removed session never redirects a press to its replacement. */
    suspend fun current(): MediaSession? = withContext(worker) {
        val target = shown()?.current
        val now = port.read()
        if (now.consent != MediaConsent.GRANTED) null else if (target != null) now.find(target) else now.current
    }

    /** For automation Undo. With several players there's no way to attribute the start safely. */
    fun playingSession(): Any? = port.read().takeIf { it.consent == MediaConsent.GRANTED }
        ?.sessions?.singleOrNull { it.playback == Playback.PLAYING }?.token

    suspend fun pauseSession(token: Any): Boolean = withContext(worker) {
        val now = port.read()
        val target = now.sessions.singleOrNull { it.playback == Playback.PLAYING } ?: return@withContext false
        if (now.consent != MediaConsent.GRANTED || target.token != token) return@withContext false
        perform(MediaKey.PAUSE, target, valid = PlaybackRequests.begin()) == MediaKeyResult.Sent
    }

    /** A car start waits for this connection's audio route. Phone-only rules pass no [carReady]. */
    suspend fun automate(
        key: MediaKey, current: () -> Boolean, sound: PhoneSound, carReady: (() -> Boolean)?, late: (ConnectMusic?) -> Unit,
    ): MediaKeyResult? {
        if (!current()) return MediaKeyResult.Silent
        val latest = PlaybackRequests.begin()
        val generation = if (carReady != null) carAccess() else null
        fun valid() = latest() && current() && (generation == null || generation == carAccess())
        if (carReady == null) return perform(key, shown()?.current, valid = ::valid)
        fun ready() = carAccess() != null && carReady()
        if (key != MediaKey.PLAY || ready()) {
            return perform(key, shown()?.current) { valid() && carAccess() != null && (key != MediaKey.PLAY || carReady()) }
        }
        val target = shown()?.current ?: withContext(worker) { port.read().current }
        scope.launch(worker) {
            val routed = withTimeoutOrNull(ROUTE_MS) {
                while (valid() && !ready()) delay(ROUTE_POLL_MS)
                valid()
            }
            val failure = when {
                !valid() -> ConnectMusic.SILENT
                routed != true -> ConnectMusic.NO_SPEAKER
                sound.busy() || target == null && port.read().current != null -> ConnectMusic.SILENT
                else -> ConnectMusic.SILENT.takeUnless {
                    perform(key, target) { valid() && ready() } == MediaKeyResult.Sent
                }
            }
            late(failure)
        }
        return null
    }

    private suspend fun perform(
        key: MediaKey, target: MediaSession?, request: PlaybackRequest? = null, valid: () -> Boolean,
    ): MediaKeyResult = withContext(worker) {
        val job = currentCoroutineContext().job
        fun current() = job.isActive && valid()
        if (!current()) return@withContext MediaKeyResult.Silent
        val now = port.read()
        if (now.consent != MediaConsent.GRANTED) return@withContext MediaKeyResult.NeedsAccess
        val session = if (target == null) now.current else now.find(target)
        if (session == null) {
            if (target != null) {
                refreshed()
                return@withContext MediaKeyResult.Declined(target.appLabel)
            }
            if (request?.bound == true || resume == null || key != MediaKey.PLAY && key != MediaKey.PLAY_PAUSE) {
                return@withContext MediaKeyResult.NothingPlaying
            }
            val result = resume(::current)
            refreshed()
            return@withContext if (result is ResumeResult.Playing) MediaKeyResult.Sent else MediaKeyResult.Silent
        }
        val transport = when (key) {
            MediaKey.PLAY -> Transport.PLAY
            MediaKey.PAUSE -> Transport.PAUSE
            MediaKey.PLAY_PAUSE -> if (session.playback == Playback.PLAYING) Transport.PAUSE else Transport.PLAY
            MediaKey.NEXT -> Transport.NEXT
            MediaKey.PREVIOUS -> Transport.PREVIOUS
        }
        val sent = session.supports(transport) && current() && request?.bind(session.token) != false && port.send(session, transport, ::current)
        refreshed()
        if (!sent) return@withContext MediaKeyResult.Declined(session.appLabel)
        if (transport == Transport.NEXT || transport == Transport.PREVIOUS) return@withContext MediaKeyResult.Sent
        // A successful Binder call alone doesn't mean a player honoured the key.
        repeat(CHECKS) {
            delay(CHECK_MS)
            if (!current()) return@withContext MediaKeyResult.Silent
            val after = port.read()
            if (after.consent != MediaConsent.GRANTED) return@withContext MediaKeyResult.NeedsAccess
            val state = after.find(session)?.playback
            val done = if (transport == Transport.PLAY) state == Playback.PLAYING
                else state == null || state == Playback.PAUSED || state == Playback.STOPPED
            if (done) {
                refreshed()
                return@withContext MediaKeyResult.Sent
            }
        }
        MediaKeyResult.Declined(session.appLabel)
    }

    private companion object {
        const val CHECKS = 6
        const val CHECK_MS = 250L
        const val ROUTE_MS = 60_000L
        const val ROUTE_POLL_MS = 1_000L
    }
}
