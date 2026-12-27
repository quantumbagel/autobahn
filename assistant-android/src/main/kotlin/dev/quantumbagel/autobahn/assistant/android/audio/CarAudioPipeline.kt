// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

// The car's audio path without Android types, so its file-descriptor and file lifetimes are tested on the JVM. The
// platform pieces (ParcelFileDescriptor, SpeechRecognizer, TextToSpeech) are in AndroidAudio.kt. Implemented but
// unverified on a device: see the on-device checks in the README.

/** One pipe for supplied audio: the recognizer reads its read end (handed over in the intent); Autobahn writes PCM. */
interface AudioPipe {
    val write: OutputStream

    /** Idempotent and safe from any thread. */
    fun closeRead()

    /** Idempotent and safe from any thread. */
    fun closeWrite()
}

/** A recognition started on a pipe. */
interface Listening {
    /** No more audio is coming: deliver what was heard. */
    fun stop()

    /** Drop the result and release the recognizer. */
    fun cancel()
}

/** The platform side of recognizing supplied audio (`RecognizerIntent.EXTRA_AUDIO_SOURCE`, Android 13 and later). */
interface SuppliedAudioPlatform {
    val support: SuppliedAudioSupport
    val mode: RecognitionMode

    fun pipe(): AudioPipe

    /** Starts recognition that reads [pipe]'s read end. Callbacks arrive on the owner (main) thread. */
    fun listen(pipe: AudioPipe, format: PcmFormat, listener: SpeechInputListener): Listening
}

/**
 * Car microphone PCM into a recognizer through a pipe. The rule the platform's contract sets: the pipe's **read end
 * stays open until the recognizer is done with it** (a result, an error, or this capture cancelled). The platform
 * parcels the intent, and with it the file descriptor, to the recognition service after `startListening` returns, so
 * closing the read end right after starting (as Autobahn once did) hands the service a dead descriptor. The pump stops,
 * and the car microphone flow with it, on every end of the utterance.
 *
 * [platform] is null below Android 13, where supplied audio does not exist: [support] then says so, and nothing falls
 * back to the phone microphone. Owner (main) thread only, through [OwnerThreadPcmRecognizer].
 */
class PipedPcmRecognizer(
    private val platform: SuppliedAudioPlatform?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PcmRecognizer {
    private var pipe: AudioPipe? = null
    private var listening: Listening? = null
    private var pump: Job? = null

    override val support: SuppliedAudioSupport
        get() = platform?.support
            ?: SuppliedAudioSupport.Unavailable("the car microphone needs Android 13 or later")

    override val mode: RecognitionMode get() = platform?.mode ?: RecognitionMode.UNAVAILABLE

    override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
        val p = platform ?: return listener.onError(SpeechError.UNAVAILABLE)
        cancel()
        val pipe = p.pipe()
        this.pipe = pipe
        val ending = object : SpeechInputListener {
            override fun onReady() = listener.onReady()

            override fun onSpeechBegin() = listener.onSpeechBegin()

            override fun onResult(text: String) {
                done(pipe)
                listener.onResult(text)
            }

            override fun onNoSpeech() {
                done(pipe)
                listener.onNoSpeech()
            }

            override fun onError(error: SpeechError) {
                done(pipe)
                listener.onError(error)
            }
        }
        listening = try {
            p.listen(pipe, format, ending)
        } catch (e: RuntimeException) {
            this.pipe = null
            pipe.closeWrite()
            pipe.closeRead()
            throw e
        }
        pump = scope.launch(io) {
            try {
                audio.collect { pipe.write.write(it) }
            } catch (e: IOException) {
                // The recognizer closed its end: this capture is over, and its end is reported through the listener.
            } finally {
                pipe.closeWrite()
            }
        }
    }

    /** No more car audio: the write end closes (end of stream), and the recognizer delivers what it heard. */
    override fun finish() {
        pump?.cancel()
        listening?.stop()
    }

    override fun cancel() {
        val p = pipe ?: return
        val l = listening
        pump?.cancel()
        pump = null
        pipe = null
        listening = null
        try {
            l?.cancel()
        } finally {
            p.closeWrite()
            p.closeRead()
        }
    }

    /** The recognizer is finished with [p]: release it all (a later capture's pipe is left alone). */
    private fun done(p: AudioPipe) {
        if (pipe !== p) return
        cancel()
    }
}

/** What the car's reply synthesis needs from the speech engine (`TextToSpeech` in the app). */
interface SynthesisEngine {
    val available: Boolean
    val maxInputLength: Int

    /** Writes [text] spoken in [voice] as a WAV file to [file]; [onDone] says whether it completed. False: refused. */
    fun synthesizeToFile(text: String, voice: String?, file: File, onDone: (Boolean) -> Unit): Boolean

    fun stop()
}

/**
 * Reply PCM for the car, from the speech engine's `synthesizeToFile` into a **real temporary file** in the app's own
 * cache ([dir]), read only once the engine says it completed. The platform's file synthesis writes a placeholder
 * header first and the real RIFF header last (when the length is known), which a pipe cannot take, so the header is
 * read from the completed file. Long replies are synthesized in parts under the engine's input limit. Every temporary
 * file is deleted, also on failure and cancellation, and leftovers from an earlier process are removed on creation.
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
        for (part in SpeechChunks.split(text, engine.maxInputLength.coerceAtLeast(1))) {
            val folder = dir().apply { mkdirs() }
            val file = File.createTempFile(PREFIX, ".wav", folder)
            try {
                if (!render(part, voice, file)) return@flow
                FileInputStream(file).use { input ->
                    val f = WavHeader.read(input) ?: return@flow
                    // The sink was opened for one format; a part in another cannot be appended.
                    if (format == null) {
                        format = f
                        emit(PcmChunk.Format(f))
                    } else if (f != format) {
                        return@flow
                    }
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) emit(PcmChunk.Data(buf.copyOf(n)))
                    }
                }
            } finally {
                file.delete()
            }
        }
    }.flowOn(io)

    private suspend fun render(text: String, voice: String?, file: File): Boolean =
        suspendCancellableCoroutine { cont ->
            val answered = AtomicBoolean(false)
            fun answer(ok: Boolean) {
                if (answered.compareAndSet(false, true)) cont.resume(ok)
            }
            cont.invokeOnCancellation { if (answered.compareAndSet(false, true)) engine.stop() }
            if (!engine.synthesizeToFile(text, voice, file) { completed -> answer(completed) }) answer(false)
        }

    private companion object {
        const val PREFIX = "reply-"
        const val BUFFER = 4096
    }
}

/** Reads a RIFF/WAVE header up to the start of the `data` chunk; null for anything but linear PCM. */
object WavHeader {
    fun read(input: InputStream): PcmFormat? {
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
            if (id == "data") return format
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
