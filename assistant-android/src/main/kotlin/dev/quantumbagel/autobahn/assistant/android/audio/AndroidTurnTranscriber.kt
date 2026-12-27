// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import dev.quantumbagel.autobahn.assistant.android.live.TurnTranscriber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** How a turn's recognition ended. [code] is what the on-device check reports. */
internal enum class TurnStatus(val code: Int) {
    RECOGNIZED(0),
    NO_SPEECH(1),

    /** The recognizer reported [TurnRecognition.errorCode]. */
    RECOGNIZER_ERROR(2),
    TIMED_OUT(3),

    /** Android 12 or older, or no on-device recognizer. */
    UNSUPPORTED(4),

    /** The recognizer heard something without reading the supplied audio. */
    SOURCE_IGNORED(5),
    INVALID_AUDIO(6),

    /** The platform refused the audio or the start. */
    FAILED(7),

    /**
     * Not certainly all of the words: audio was left unread, [TurnWords] misses some, or the session was not segmented.
     */
    INCOMPLETE(8),
}

/** Not a data class: its `toString` must not carry what was said. */
internal class TurnRecognition(
    val status: TurnStatus,
    val text: String? = null,
    /** A `SpeechRecognizer.ERROR_*` value. */
    val errorCode: Int? = null,
)

/** What one recognizer says about one turn. The first ending counts. */
internal interface TurnEvents {
    fun speechBegan()

    fun speechEnded()

    /** What it takes the current stretch of speech for so far. */
    fun partial(text: String)

    /** The final words of one stretch of speech. More can follow. */
    fun segment(text: String)

    /** All segments were delivered. */
    fun sessionEnded()

    /** The single result of a recognizer that does not segment, which may have stopped at the first pause. */
    fun unsegmentedResult(text: String)

    fun error(code: Int)
}

/** One recognizer for one turn. Owner (main) thread only. */
internal interface TurnRecognizer {
    fun start(events: TurnEvents)

    /** Whether it has read any of the supplied audio. */
    fun audioRead(): Boolean

    /** Whether it has read all of it. */
    fun audioFinished(): Boolean

    /** Also after a [start] that threw. Returns once the platform no longer uses the audio. */
    suspend fun release()
}

/**
 * The final words of a segmented session, and whether any may be missing. A recognizer that falls behind the audio drops
 * whole stretches of speech without an error, and can deliver an empty segment in their place, so counting segments is
 * not enough. Every loss seen on a device had a second stretch end before the first one's segment came.
 */
internal class TurnWords(private val now: () -> Long) {
    private val segments = ArrayList<String>()
    private var ended = 0
    private var endedAt = 0L
    private var delivered = 0
    private var speaking = false
    private var guessed = 0

    /** Some may be missing, whatever follows. */
    var lost = false
        private set

    /** Can come twice for one stretch of speech: when it follows a short pause, also before the last one's segment. */
    fun began() {
        speaking = true
    }

    fun ended() {
        if (ended > delivered) lost = true
        ended++
        endedAt = now()
        speaking = false
    }

    fun partial(text: String) {
        guessed = count(text)
    }

    fun segment(text: String) {
        if (ended > delivered && now() - endedAt > MAX_LAG_MS) lost = true
        delivered++
        if (count(text) < guessed) lost = true
        guessed = 0
        if (text.isNotBlank()) segments += text.trim()
    }

    /** Once the session ended: all words, none if nothing was said, or null if some may be missing. */
    fun all(): String? =
        if (lost || speaking || guessed > 0 || ended != delivered) null else segments.joinToString(" ")

    private fun count(text: String) = text.split(' ').count { it.isNotBlank() }

    private companion object {
        /** From the end of speech to its segment. Up to about 125 ms on an idle device, seconds on an overloaded one. */
        const val MAX_LAG_MS = 300L
    }
}

/** Always releases [recognizer] before it returns or is cancelled. */
internal suspend fun recognizeTurn(
    recognizer: TurnRecognizer,
    main: CoroutineDispatcher,
    timeoutMs: Long,
    now: () -> Long = SystemClock::elapsedRealtime,
): TurnRecognition = withContext(main) {
    val ended = CompletableDeferred<TurnRecognition>()
    val words = TurnWords(now)
    val events = object : TurnEvents {
        /** No use waiting for the rest. */
        private fun endIfLost() {
            if (words.lost) ended.complete(TurnRecognition(TurnStatus.INCOMPLETE))
        }

        // Speech in audio it never read came from elsewhere, such as a microphone: end that at once.
        override fun speechBegan() {
            words.began()
            if (!recognizer.audioRead()) ended.complete(TurnRecognition(TurnStatus.SOURCE_IGNORED))
        }

        override fun speechEnded() {
            words.ended()
            endIfLost()
        }

        override fun partial(text: String) = words.partial(text)

        override fun segment(text: String) {
            words.segment(text)
            endIfLost()
        }

        override fun sessionEnded() {
            val all = words.all()
            ended.complete(
                when {
                    !recognizer.audioRead() -> TurnRecognition(TurnStatus.SOURCE_IGNORED)
                    all == null || !recognizer.audioFinished() -> TurnRecognition(TurnStatus.INCOMPLETE)
                    all.isEmpty() -> TurnRecognition(TurnStatus.NO_SPEECH)
                    else -> TurnRecognition(TurnStatus.RECOGNIZED, all)
                },
            )
        }

        override fun unsegmentedResult(text: String) {
            val status = when {
                !recognizer.audioRead() -> TurnStatus.SOURCE_IGNORED
                text.isBlank() && words.all()?.isEmpty() == true -> TurnStatus.NO_SPEECH
                else -> TurnStatus.INCOMPLETE
            }
            ended.complete(TurnRecognition(status))
        }

        override fun error(code: Int) {
            val status = if (SpeechErrors.map(code) == null) TurnStatus.NO_SPEECH else TurnStatus.RECOGNIZER_ERROR
            ended.complete(TurnRecognition(status, errorCode = code))
        }
    }
    try {
        val started = try {
            recognizer.start(events)
            true
        } catch (_: RuntimeException) {
            false
        }
        if (started) {
            withTimeoutOrNull(timeoutMs) { ended.await() } ?: TurnRecognition(TurnStatus.TIMED_OUT)
        } else {
            TurnRecognition(TurnStatus.FAILED)
        }
    } finally {
        withContext(NonCancellable) { recognizer.release() }
    }
}

/**
 * The words of one finished utterance (16 kHz mono PCM16, with its trailing silence), from the platform's on-device
 * recognizer only (Android 13+). There is no fallback to the installed recognition service, and Autobahn opens no
 * microphone and writes no file for it. Null whenever there is no final result for exactly this audio.
 *
 * The session is segmented and ends with the audio, not at the first pause. An ordinary session would also not do: on a
 * Samsung SM-X730 (API 37) it decodes supplied audio and then delivers a final result without words.
 *
 * The audio goes through a pipe at a few times the speed of speech. Given all at once, as a file or a full pipe, that
 * same recognizer reads everything and silently drops what follows a pause. It does so too when the device is
 * overloaded, at any speed; [TurnWords] refuses such a turn. Silence is added at the end because background noise, or
 * speech up to the very end, otherwise leaves the last stretch open when the audio stops.
 *
 * A recognizer that ignores the supplied audio could open the microphone itself, which Android offers no way to rule out
 * beforehand; its result is refused, and it is released when it reports speech or at the deadline.
 *
 * Callable from any thread. Turns are recognized one at a time.
 */
internal class AndroidTurnTranscriber(private val context: Context) : TurnTranscriber {
    private val oneAtATime = Mutex()

    override suspend fun transcribe(pcm16: ByteArray): String? = recognize(pcm16).text

    suspend fun recognize(pcm16: ByteArray): TurnRecognition = when {
        pcm16.isEmpty() || pcm16.size % 2 != 0 -> TurnRecognition(TurnStatus.INVALID_AUDIO)
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> TurnRecognition(TurnStatus.UNSUPPORTED)
        else -> oneAtATime.withLock { recognizeOnDevice(pcm16) }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun recognizeOnDevice(pcm16: ByteArray): TurnRecognition = withContext(Dispatchers.IO) {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            return@withContext TurnRecognition(TurnStatus.UNSUPPORTED)
        }
        val audio = try {
            PcmPipe(pcm16.copyOf(pcm16.size + SILENCE_BYTES))
        } catch (_: IOException) {
            return@withContext TurnRecognition(TurnStatus.FAILED)
        }
        // A recognizer may read no faster than speech is spoken.
        val timeoutMs = GRACE_MS + pcm16.size / BYTES_PER_MS
        audio.use {
            val supply = launch { audio.supply() }
            try {
                recognizeTurn(OnDeviceTurn(context, audio), Dispatchers.Main, timeoutMs)
            } finally {
                withContext(NonCancellable) { supply.cancelAndJoin() }
            }
        }
    }

    private companion object {
        /** For binding the recognizer, loading its model and finishing. */
        const val GRACE_MS = 5_000L
    }
}

private const val BYTES_PER_MS = 32

/** One second. */
private const val SILENCE_BYTES = 1_000 * BYTES_PER_MS

/**
 * Times the speed of speech. On the one device measured, 4, 6 and 10 all kept every word when it was idle; with half its
 * cores busy, 10 had a turn refused and 6 had none.
 */
private const val SPEED = 6

/** 100 ms. Less than a page, so writing it into an empty pipe never blocks. */
private const val PIECE_BYTES = 100 * BYTES_PER_MS
private const val PIECE_MS = 100L / SPEED

private const val UNREAD_POLL_MS = 5L

/** One turn's PCM through a pipe. This side keeps the read end open too, until [close]. */
private class PcmPipe(private val pcm: ByteArray) : Closeable {
    val read: ParcelFileDescriptor
    private val write: ParcelFileDescriptor
    private val input: FileInputStream

    private var written = 0

    init {
        val ends = ParcelFileDescriptor.createPipe()
        read = ends[0]
        write = ends[1]
        input = ParcelFileDescriptor.AutoCloseInputStream(read)
    }

    /** Each piece only after the one before was read: a recognizer that starts late does not find a backlog. */
    suspend fun supply() {
        try {
            val out = FileOutputStream(write.fileDescriptor)
            for (at in pcm.indices step PIECE_BYTES) {
                while (unread() > 0) delay(UNREAD_POLL_MS)
                put(out, at)
                delay(PIECE_MS)
            }
        } catch (_: IOException) {
            // Never finished, so the turn is not taken for complete.
        } finally {
            runCatching { write.close() }
        }
    }

    /** Written and counted as one, for [wasRead]. The pipe is empty, so the lock is held only briefly. */
    @Synchronized
    private fun put(out: FileOutputStream, at: Int) {
        val piece = minOf(PIECE_BYTES, pcm.size - at)
        out.write(pcm, at, piece)
        written += piece
    }

    private fun unread(): Int = input.available()

    @Synchronized
    private fun taken(): Int = try {
        written - unread()
    } catch (_: IOException) {
        0
    }

    fun wasRead(): Boolean = taken() > 0

    fun wasFinished(): Boolean = taken() == pcm.size

    override fun close() {
        runCatching { write.close() }
        runCatching { input.close() }
        pcm.fill(0)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class OnDeviceTurn(private val context: Context, private val audio: PcmPipe) : TurnRecognizer {
    private var recognizer: SpeechRecognizer? = null

    override fun start(events: TurnEvents) {
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit

            override fun onBeginningOfSpeech() = events.speechBegan()

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() = events.speechEnded()

            override fun onError(error: Int) = events.error(error)

            override fun onSegmentResults(segmentResults: Bundle) = events.segment(words(segmentResults))

            override fun onEndOfSegmentedSession() = events.sessionEnded()

            override fun onResults(results: Bundle?) = events.unsegmentedResult(words(results))

            override fun onPartialResults(partialResults: Bundle?) = events.partial(words(partialResults))

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(
            suppliedAudioIntent(context, audio.read, PcmFormat(SAMPLE_RATE, channels = 1))
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE),
        )
    }

    private fun words(results: Bundle?): String =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    override fun audioRead(): Boolean = audio.wasRead()

    override fun audioFinished(): Boolean = audio.wasFinished()

    override suspend fun release() {
        val r = recognizer ?: return
        recognizer = null
        runCatching { r.cancel() }
        // The platform hands the descriptor over from a message of its own on this thread, after startListening. Posted
        // behind it, so the audio is not closed under a start that is still queued.
        suspendCoroutine<Unit> { released ->
            Handler(Looper.getMainLooper()).post {
                runCatching { r.destroy() }
                released.resume(Unit)
            }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}
