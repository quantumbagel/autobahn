// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

// The car's audio path without Android types, so its file-descriptor and file lifetimes are tested on the JVM. The
// platform pieces (ParcelFileDescriptor, SpeechRecognizer, TextToSpeech) are in AndroidAudio.kt. Tried on one
// tablet with a simulated car (docs/TESTED.md, "The assistant by voice").

/** One pipe for supplied audio: the recognizer reads its read end (handed over in the intent); Autobahn writes PCM. */
interface AudioPipe {
    val write: OutputStream

    /** Bytes written that the recognizer has not read yet. Safe from any thread. */
    fun unread(): Int

    /** Idempotent and safe from any thread. */
    fun closeRead()

    /** Idempotent and safe from any thread. */
    fun closeWrite()
}

/** What a recognizer says about supplied audio. [onResult] is the one result of a recognizer that does not segment. */
interface SegmentListener : SpeechInputListener {
    /** A stretch of speech is over. Its words may still come. */
    fun onSpeechEnd()

    /** The final words of one stretch of speech, possibly none, and what else they could have been. More can follow. */
    fun onSegment(text: String, others: List<String> = emptyList())

    /** The audio is over, and every segment was delivered. */
    fun onSessionEnd()
}

/** A recognition started on a pipe. */
fun interface Listening {
    /** Drops the result, releases the recognizer, and closes the pipe's read end once the platform is done with it. */
    fun cancel()
}

/** The platform side of recognizing supplied audio (`RecognizerIntent.EXTRA_AUDIO_SOURCE`). */
interface SuppliedAudioPlatform {
    /** Whether the phone has that recognizer. */
    fun has(mode: RecognitionMode): Boolean

    fun pipe(): AudioPipe

    /**
     * Starts the recognizer of [mode] in a session that ends with the audio in [pipe], not at the first pause. Callbacks
     * arrive on the owner (main) thread after this returned.
     */
    fun listen(mode: RecognitionMode, pipe: AudioPipe, format: PcmFormat, listener: SegmentListener): Listening
}

/**
 * Car microphone PCM into a recognizer through a pipe. The session is segmented and ends with the audio. An ordinary one
 * would not do: on a Samsung SM-X730 (API 37) it decodes supplied audio and then delivers a final result without words. So
 * the end of the request is found here ([EndPointer], or [finish]), and the microphone closes then, whatever the recognizer
 * does. Where the sound itself stops coming, the clock ends it ([STOPPED_MS]). [LONGEST_MS] and [ANSWER_MS] bound a person
 * who never pauses and a recognizer that never answers: both end in [SpeechError.TIMED_OUT], and a request that was cut
 * short is not acted on.
 *
 * The on-device recognizer comes first. If it lacks the language, the installed service gets the same audio from its
 * beginning, for this capture and from then on, as in [FallbackSpeechInput]. For that the capture is kept in memory until it
 * ends. The microphone stays open meanwhile and is never opened twice.
 *
 * When the pause that ends a request is over, the recognizer has often given the final words of all of it long before. Then nothing waits
 * for it to end its session too.
 *
 * The audio is handed over at a few times the speed of speech at most, and only as it is read. Given all at once, the same
 * recognizer reads everything and silently drops what follows a pause. Silence is added at the end, because background
 * noise, or speech up to the very end, otherwise leaves the last stretch open. Words from a recognizer that has read nothing
 * came from elsewhere, such as the phone's own microphone: they are refused and it is released.
 *
 * The pipe's **read end stays open until the recognizer is done with it** (a result, an error, or this capture cancelled):
 * the platform parcels the intent, and with it the file descriptor, to the recognition service after `startListening`
 * returns.
 *
 * Nothing falls back to the phone microphone. Owner (main) thread only, through [OwnerThreadPcmRecognizer]; [owner] posts there.
 */
class PipedPcmRecognizer(
    private val platform: SuppliedAudioPlatform,
    private val scope: CoroutineScope,
    private val owner: Poster,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The language the recognizers are asked for; null: the phone's. */
    private val language: () -> String? = { null },
) : PcmRecognizer {
    private var capture: Capture? = null

    /** What the on-device recognizer lacked. */
    private val missing = MissingLanguages()

    override val support: SuppliedAudioSupport
        get() = when {
            mode == RecognitionMode.UNAVAILABLE -> SuppliedAudioSupport.Unavailable("no speech recognizer is installed")
            else -> SuppliedAudioSupport.Supported
        }

    override val mode: RecognitionMode
        get() = when {
            language() !in missing && platform.has(RecognitionMode.ON_DEVICE) -> RecognitionMode.ON_DEVICE
            platform.has(RecognitionMode.RECOGNIZER_SERVICE) -> RecognitionMode.RECOGNIZER_SERVICE
            else -> RecognitionMode.UNAVAILABLE
        }

    override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
        cancel()
        if (mode == RecognitionMode.UNAVAILABLE) return listener.onError(SpeechError.UNAVAILABLE)
        val c = Capture(platform, audio, SpeechFrames(format), listener)
        capture = c
        try {
            c.listen()
        } catch (e: Exception) {
            c.end()
            throw e
        }
        c.microphone.start()
    }

    /** The person is done: the recognizer delivers what it heard. */
    override fun finish() {
        capture?.finish()
    }

    override fun cancel() {
        capture?.end()
    }

    private inner class Capture(
        private val platform: SuppliedAudioPlatform,
        audio: Flow<ByteArray>,
        private val frames: SpeechFrames,
        private val listener: SpeechInputListener,
    ) {
        /** Everything since the microphone opened, for each recognizer from the start. Null: that was all. */
        private val heard = MutableSharedFlow<ByteArray?>(replay = Int.MAX_VALUE)
        val microphone: Job = scope.launch(io, CoroutineStart.LAZY) { hear(audio) }
        private var session: Session? = null
        private var ready = false

        /** Bytes for the recognizer since the microphone opened. */
        @Volatile
        private var all = 0

        /** Nobody makes a sound now, as far as the owner thread knows. */
        private var quiet = false

        private suspend fun hear(audio: Flow<ByteArray>) {
            val pointer = EndPointer()
            var told: Boolean? = null
            // Goes up for as long as somebody speaks. 0: nobody has.
            val spoke = MutableStateFlow(0)
            var late = false
            val ended = withTimeoutOrNull(LONGEST_MS) {
                val sound = launch {
                    audio.takeWhile { chunk ->
                        frames.accept(chunk) {
                            pointer.accept(it)
                            all += it.size
                            heard.emit(it)
                            val now = pointer.resting
                            if (now != told) owner.post { sound(now) }
                            told = now
                            if (!pointer.hasSpeech) spoke.value = 0 else if (pointer.speaking) spoke.value++
                        }
                        !pointer.done
                    }.collect()
                }
                // The pause is measured in sound, and the sound can stop coming.
                val clock = launch {
                    spoke.collectLatest {
                        delay(if (it == 0) UNSPOKEN_MS else STOPPED_MS)
                        late = true
                        sound.cancel()
                    }
                }
                sound.join()
                clock.cancel()
            }
            // Cut off in the middle of a word, or the car never sent anything.
            val broken = late && if (pointer.hasSpeech) !pointer.resting else !pointer.started
            if (ended == null || pointer.full || broken) owner.post { if (capture === this) fail(SpeechError.TIMED_OUT) }
            else {
                heard.emit(null)
                owner.post { session?.paused() }
            }
        }

        private fun sound(rests: Boolean) {
            if (capture !== this) return
            quiet = rests
            if (!rests) session?.goesOn()
            listener.onQuiet(rests)
        }

        fun listen() {
            val s = Session(mode, platform.pipe())
            s.listening = try {
                platform.listen(s.mode, s.pipe, SPEECH_PCM, s)
            } catch (e: Exception) {
                s.pipe.closeWrite()
                s.pipe.closeRead()
                throw e
            }
            session = s
            s.start()
        }

        fun finish() {
            microphone.cancel()
            heard.tryEmit(null)
        }

        /** The microphone first: nothing the recognizer does can keep it open. */
        fun end() {
            microphone.cancel()
            if (capture === this) capture = null
            session?.release()
            session = null
        }

        private fun fail(error: SpeechError) {
            end()
            listener.onError(error)
        }

        /** Said once, and also for a recognizer that forgets to: what follows counts only after it. */
        private fun ready() {
            if (ready) return
            ready = true
            listener.onReady()
        }

        /** One recognizer on this capture. */
        private inner class Session(val mode: RecognitionMode, val pipe: AudioPipe) : SegmentListener {
            lateinit var listening: Listening
            private lateinit var work: Job

            @Volatile
            private var given = 0
            private val segments = ArrayList<String>()

            /** For each segment, what else it could have been. */
            private val others = ArrayList<List<String>>()
            private val asked = language()
            private var stretches = 0
            private var behind = false

            /** The last words are final, they came in the silence after them, and nothing was heard since. */
            private var complete = false
            private val current get() = capture === this@Capture && session === this

            fun start() {
                work = scope.launch(io) {
                    launch { supply() }
                    microphone.join()
                    delay(ANSWER_MS)
                    owner.post { if (current) fail(SpeechError.TIMED_OUT) }
                }
            }

            fun release() {
                work.cancel()
                try {
                    listening.cancel()
                } finally {
                    pipe.closeWrite()
                }
            }

            private suspend fun supply() {
                try {
                    heard.takeWhile { it != null }.collect { give(it!!) }
                    repeat(SILENCE_MS / PIECE_MS) { give(ByteArray(PIECE_MS * BYTES_PER_MS)) }
                } catch (_: IOException) {
                    // The recognizer closed its end. How it ended is reported through the listener.
                } finally {
                    pipe.closeWrite()
                }
            }

            /** Never more than a page in the pipe, so that writing does not block. */
            private suspend fun give(pcm: ByteArray) {
                while (pipe.unread() > UNREAD_MS * BYTES_PER_MS) delay(POLL_MS)
                pipe.write.write(pcm)
                given += pcm.size
                delay((pcm.size / BYTES_PER_MS / SPEED).toLong())
            }

            fun goesOn() {
                complete = false
            }

            /** The pause was long enough. What a recognizer that lags still has to read could be words. */
            fun paused() {
                val unread = all - given + pipe.unread()
                if (current && complete && !behind && stretches <= segments.size && unread <= LAG_MS * BYTES_PER_MS) answer()
            }

            private fun readNothing() = given - pipe.unread() <= 0

            override fun onReady() {
                if (current) ready()
            }

            override fun onSpeechBegin() {
                if (!current) return
                if (readNothing()) return fail(SpeechError.OTHER)
                ready()
                complete = false
                listener.onSpeechBegin()
            }

            override fun onSpeechEnd() {
                if (stretches > segments.size) behind = true
                stretches++
            }

            override fun onHearing(words: String) {
                complete = false
                if (current && !readNothing()) listener.onHearing((segments + words.trim()).filter { it.isNotEmpty() }.joinToString(" "))
            }

            override fun onSegment(text: String, others: List<String>) {
                segments += text.trim()
                complete = quiet && text.isNotBlank()
                this.others += others
            }

            /**
             * A recognizer that falls behind the audio drops whole stretches of speech without an error. Every loss seen on a
             * device had a second stretch end before the first one's words came. Half a request could mean something else.
             */
            override fun onSessionEnd() {
                if (!current) return
                if (behind && segments.count { it.isNotEmpty() } < stretches) fail(SpeechError.OTHER) else answer()
            }

            override fun onResult(text: String, others: List<String>) {
                if (!current) return
                onSegment(text, others)
                answer()
            }

            override fun onNoSpeech() {
                if (current) answer()
            }

            override fun onError(error: SpeechError) {
                if (!current) return
                if (error != SpeechError.UNAVAILABLE || mode != RecognitionMode.ON_DEVICE ||
                    !platform.has(RecognitionMode.RECOGNIZER_SERVICE)
                ) return fail(error)
                missing += asked
                release()
                session = null
                try {
                    listen()
                } catch (e: Exception) {
                    fail(startError(e))
                }
            }

            private fun answer() {
                val words = segments.filter { it.isNotEmpty() }.joinToString(" ")
                if (words.isNotEmpty() && readNothing()) return fail(SpeechError.OTHER)
                ready()
                end()
                if (words.isEmpty()) return listener.onNoSpeech()
                // One stretch at a time: only the names in it are of interest.
                val guesses = others.flatMapIndexed { at, all ->
                    all.map { other -> segments.mapIndexed { i, s -> if (i == at) other.trim() else s }.filter { it.isNotEmpty() }.joinToString(" ") }
                }
                listener.onResult(words, guesses)
            }
        }
    }

    private companion object {
        /** From the microphone opening to the end of the request. */
        const val LONGEST_MS = 30_000L

        /**
         * After the last that was said, by the clock. Twice the pause that ends a request ([EndPointer]), so it only counts where the sound stops
         * coming, and sound that is a little late still makes it.
         */
        const val STOPPED_MS = 3_000L

        /** The same where nobody has said anything. In sound that is 7 s. */
        const val UNSPOKEN_MS = 10_000L

        /** For the recognizer to deliver after the last audio, or after it took over from the other one. */
        const val ANSWER_MS = 10_000L

        const val BYTES_PER_MS = 32
        const val PIECE_MS = 20
        const val SILENCE_MS = 1_000

        /** A recognizer that starts late does not find more than this waiting for it. */
        const val UNREAD_MS = 100
        const val POLL_MS = 5L

        /** Of the pause at the end, so all that was said has been read. */
        const val LAG_MS = 300

        /** Times the speed of speech. 4 and 6 kept every word on the one device measured, also with half its cores busy. */
        const val SPEED = 6
    }
}

/** What the car's reply synthesis needs from the speech engine (`TextToSpeech` in the app). */
interface SynthesisEngine {
    val available: Boolean
    val maxInputLength: Int

    /**
     * Writes [text] spoken in [voice] as a WAV file to [file], in the language of [whole], the reply it belongs to. [onDone] says
     * whether it completed. False: refused.
     */
    fun synthesizeToFile(text: String, voice: String?, file: File, whole: String = text, onDone: (Boolean) -> Unit): Boolean

    fun stop()
}

/**
 * Reply PCM for the car, from the speech engine's `synthesizeToFile` into a **real temporary file** in the app's own
 * cache ([dir]), read only once the engine says it completed. The platform's file synthesis writes a placeholder
 * header first and the real RIFF header last (when the length is known), which a pipe cannot take, so the header is
 * read from the completed file.
 *
 * One file per sentence, one after the other: the first is heard while the next is made. What follows waits in the buffers behind
 * this flow for several seconds of speech, so there is no gap as long as the engine is faster than the voice. All of them are one
 * stream of whole samples, or the join would be heard. Every temporary file is deleted, also on failure and cancellation, and
 * leftovers from an earlier process are removed on creation.
 */
class FileSynthesizer(
    private val engine: SynthesisEngine,
    private val dir: () -> File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PcmSynthesizer {
    override val available: Boolean get() = engine.available

    /** Removes reply files a previous process left behind (it died mid-reply). */
    fun clearLeftovers() {
        dir().listFiles()?.forEach { if (it.name.startsWith(PREFIX)) it.delete() }
    }

    override fun synthesize(text: String, voice: String?): Flow<PcmChunk> = flow {
        var format: PcmFormat? = null
        for (part in SpeechChunks.sentences(text, engine.maxInputLength.coerceAtLeast(1))) {
            val folder = dir().apply { mkdirs() }
            val file = File.createTempFile(PREFIX, ".wav", folder)
            try {
                if (!render(part.text, voice, file, text)) return@flow
                FileInputStream(file).buffered().use { input ->
                    val wav = WavHeader.read(input) ?: return@flow
                    val f = wav.format
                    // The sink was opened for one format; a part in another cannot be appended.
                    if (format == null) {
                        format = f
                        emit(PcmChunk.Format(f))
                    } else if (f != format) {
                        return@flow
                    }
                    // Behind the sound a file may have other data, or half a sample. Either would be noise, the half one to the end.
                    var left = if (wav.size > 0) wav.size else Int.MAX_VALUE
                    val buf = ByteArray(BUFFER)
                    while (left > 0) {
                        var n = 0
                        while (n < minOf(BUFFER, left)) {
                            val r = input.read(buf, n, minOf(BUFFER, left) - n)
                            if (r < 0) break
                            n += r
                        }
                        if (n < f.frameBytes) break
                        emit(PcmChunk.Data(buf.copyOf(n - n % f.frameBytes)))
                        left -= n
                    }
                }
                emit(PcmChunk.Said(part.end))
            } finally {
                file.delete()
            }
        }
    }.flowOn(io)

    private suspend fun render(text: String, voice: String?, file: File, whole: String): Boolean =
        suspendCancellableCoroutine { cont ->
            val answered = AtomicBoolean(false)
            fun answer(ok: Boolean) {
                if (answered.compareAndSet(false, true)) cont.resume(ok)
            }
            cont.invokeOnCancellation { if (answered.compareAndSet(false, true)) engine.stop() }
            if (!engine.synthesizeToFile(text, voice, file, whole) { completed -> answer(completed) }) answer(false)
        }

    private companion object {
        const val PREFIX = "reply-"
        const val BUFFER = 4096
    }
}

/** Reads a RIFF/WAVE header up to the start of the `data` chunk; null for anything but linear PCM. */
object WavHeader {
    /** [size]: the bytes of sound that follow, 0 where the header doesn't say. */
    class Wav(val format: PcmFormat, val size: Int)

    fun read(input: InputStream): Wav? {
        fun bytes(n: Int): ByteArray? {
            val b = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(b, off, n - off)
                if (r < 0) return null
                off += r
            }
            return b
        }

        fun le32(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
                ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

        fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        val riff = bytes(12) ?: return null
        if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF" || String(
                riff,
                8,
                4,
                Charsets.US_ASCII
            ) != "WAVE"
        ) return null
        var format: PcmFormat? = null
        repeat(MAX_CHUNKS) {
            val head = bytes(8) ?: return null
            val id = String(head, 0, 4, Charsets.US_ASCII)
            val size = le32(head, 4)
            if (size < 0) return null
            if (id == "data") return format?.let { Wav(it, size) }
            val body = bytes(size + (size and 1)) ?: return null
            if (id == "fmt " && size >= 16) {
                if (le16(body, 0) != 1) return null
                format = PcmFormat(sampleRate = le32(body, 4), channels = le16(body, 2), bitsPerSample = le16(body, 14))
            }
        }
        return null
    }

    private const val MAX_CHUNKS = 16
}

/**
 * Talk was routed to the car, but its audio went away between the choice and the capture. The person was told the car
 * microphone is in use, so the phone's is **not** opened instead: the capture fails plainly.
 */
class NoCarAudioPort(private val poster: Poster) : ManagedAudioPort {
    override var events: (AudioEvent) -> Unit = {}
    private val problemFlow = MutableStateFlow<AudioProblem?>(null)
    override val problem: StateFlow<AudioProblem?> = problemFlow.asStateFlow()
    override val recognition: RecognitionMode get() = RecognitionMode.UNAVAILABLE

    override fun requestPermission() {
        problemFlow.value = AudioProblem.CAR_MICROPHONE_REFUSED
        poster.post { events(AudioEvent.CaptureError("the car's audio is not available")) }
    }

    override fun openCapture() = poster.post { events(AudioEvent.CaptureError("the car's audio is not available")) }

    override fun closeCapture() = Unit

    override fun finishUtterance() = Unit

    override fun speak(text: String, voice: String?) = poster.post { events(AudioEvent.PlaybackFinished) }

    override fun stopSpeaking() = Unit

    override fun onPermissionRevoked() = Unit

    override fun close() = Unit
}
