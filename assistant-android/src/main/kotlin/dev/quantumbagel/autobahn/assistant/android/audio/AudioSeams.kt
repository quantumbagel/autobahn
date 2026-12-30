// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.AudioPort
import kotlinx.coroutines.flow.StateFlow

/** Where speech recognition happens, as the Talk screen states it. */
enum class RecognitionMode {
    /** The platform's on-device recognizer (Android 12+ when the phone offers one). Audio stays on the phone. */
    ON_DEVICE,

    /** The recognition service installed on the phone; it may send audio to its own servers under its own terms. */
    RECOGNIZER_SERVICE,

    /** No recognizer is installed or usable; typed conversation still works. */
    UNAVAILABLE,
}

/** Recognition errors in words the UI can explain. */
enum class SpeechError {
    PERMISSION, NETWORK, BUSY, SERVER, AUDIO, UNAVAILABLE,

    /** Autobahn ended it: the longest request was reached, or the recognizer never answered. */
    TIMED_OUT,
    OTHER,
}

interface SpeechInputListener {
    fun onReady()

    fun onSpeechBegin()

    fun onResult(text: String)

    /** The utterance ended without words (silence, no match). */
    fun onNoSpeech()

    fun onError(error: SpeechError)
}

/** One utterance of platform recognition. [start] opens the microphone; [cancel] closes it and drops the result. */
interface SpeechInput {
    val mode: RecognitionMode

    fun start(listener: SpeechInputListener)

    /** Stop listening and deliver what was heard. */
    fun finish()

    fun cancel()
}

/** Spoken replies. [speak]'s [onDone] runs once when the utterance finished, failed or was stopped. */
interface SpeechOutput {
    val available: Boolean

    fun voices(): List<String>

    fun speak(text: String, voice: String?, onDone: () -> Unit)

    fun stop()

    fun shutdown()
}

enum class FocusPurpose { CAPTURE, SPEECH }

/** Audio focus for capture (exclusive, transient) and speech (transient, others may duck). */
interface AudioFocus {
    /** False when focus was refused (a call is in progress). [onLoss] runs when another app takes it. */
    fun request(purpose: FocusPurpose, onLoss: () -> Unit): Boolean

    fun abandon()
}

/** What a permission request came to. */
enum class MicAnswer {
    GRANTED,
    DENIED,

    /** No phone screen could show the prompt (Talk was pressed on the car surface first): ask on the phone. */
    NEEDS_PHONE,
}

/** The RECORD_AUDIO runtime permission. [request] shows the system prompt (the app supplies the Activity side). */
interface MicPermission {
    fun granted(): Boolean

    fun request(onResult: (Boolean) -> Unit)

    /** [request] with the reason a refusal happened; the default knows only yes and no. */
    fun requestAnswer(onResult: (MicAnswer) -> Unit) = request { onResult(if (it) MicAnswer.GRANTED else MicAnswer.DENIED) }
}

/**
 * Splits a reply for a speech engine that accepts at most [max] characters per utterance (`TextToSpeech` refuses longer
 * text, which used to end the reply silently): after the last sentence end that fits, else at the last space that
 * fits, else hard at [max]. Pure.
 */
object SpeechChunks {
    fun split(text: String, max: Int): List<String> {
        require(max > 0) { "max must be positive" }
        var rest = text.trim()
        if (rest.length <= max) return listOf(rest)
        val out = ArrayList<String>()
        while (rest.length > max) {
            var cut = -1
            for (i in 0 until max) {
                if (rest[i] in SENTENCE_ENDS && (i + 1 == rest.length || rest[i + 1].isWhitespace())) cut = i + 1
            }
            if (cut <= 0) cut = (max downTo 1).firstOrNull { rest[it].isWhitespace() } ?: max
            out += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out += rest
        return out.filter { it.isNotEmpty() }
    }

    private val SENTENCE_ENDS = setOf('.', '!', '?', ';', ':', '\n')
}

/** A speech engine that speaks one utterance of at most [maxInputLength] characters at a time. */
interface ChunkEngine {
    val available: Boolean
    val maxInputLength: Int

    fun voices(): List<String>

    /** [first] flushes what was queued; later parts queue after it. [onDone] says whether it completed. False: refused. */
    fun speakChunk(text: String, voice: String?, first: Boolean, onDone: (Boolean) -> Unit): Boolean

    fun stop()

    fun shutdown()
}

/**
 * A [SpeechOutput] over a [ChunkEngine]: a reply longer than the engine accepts is spoken as consecutive parts
 * ([SpeechChunks]), and [speak]'s `onDone` runs once, after the last part, or at once when a part is refused or fails
 * (the rest is stopped, never spoken out of order).
 */
class ChunkedSpeechOutput(private val engine: ChunkEngine) : SpeechOutput {
    override val available: Boolean get() = engine.available

    override fun voices(): List<String> = engine.voices()

    override fun speak(text: String, voice: String?, onDone: () -> Unit) {
        val parts = SpeechChunks.split(text, engine.maxInputLength.coerceAtLeast(1))
        val ended = java.util.concurrent.atomic.AtomicBoolean(false)
        val end = { if (ended.compareAndSet(false, true)) onDone() }
        parts.forEachIndexed { i, part ->
            val last = i == parts.lastIndex
            val accepted = engine.speakChunk(part, voice, first = i == 0) { completed ->
                if (!completed && !last) engine.stop()
                if (last || !completed) end()
            }
            if (!accepted) {
                if (i > 0) engine.stop()
                end()
                return
            }
        }
    }

    override fun stop() = engine.stop()

    override fun shutdown() = engine.shutdown()
}

/**
 * On-device recognition with a fallback to the installed recognition service when the on-device one is unavailable
 * or lacks the language. Android 12+ often reports an on-device recognizer whose model for the phone's language is not
 * downloaded; it then fails every utterance with `ERROR_LANGUAGE_NOT_SUPPORTED` / `ERROR_LANGUAGE_UNAVAILABLE`
 * ([SpeechError.UNAVAILABLE]). Such an error before any speech starts the service for the same Talk, and the service
 * is used from then on, so [mode] (which the Talk surface states) says the service. Other errors are reported as they
 * are. Called on the platform's owner thread, like the inputs it wraps.
 */
class FallbackSpeechInput(private val onDevice: SpeechInput, private val service: SpeechInput) : SpeechInput {
    @Volatile
    private var onDeviceFailed = false
    private var active: SpeechInput? = null

    private val useOnDevice: Boolean get() = !onDeviceFailed && onDevice.mode == RecognitionMode.ON_DEVICE

    override val mode: RecognitionMode get() = if (useOnDevice) RecognitionMode.ON_DEVICE else service.mode

    override fun start(listener: SpeechInputListener) {
        if (!useOnDevice) {
            active = service
            service.start(listener)
            return
        }
        active = onDevice
        onDevice.start(object : SpeechInputListener {
            private var heard = false

            override fun onReady() = listener.onReady()

            override fun onSpeechBegin() {
                heard = true
                listener.onSpeechBegin()
            }

            override fun onResult(text: String) = listener.onResult(text)

            override fun onNoSpeech() = listener.onNoSpeech()

            override fun onError(error: SpeechError) {
                if (error == SpeechError.UNAVAILABLE && !heard && service.mode != RecognitionMode.UNAVAILABLE) {
                    onDeviceFailed = true
                    active = service
                    service.start(listener)
                } else {
                    listener.onError(error)
                }
            }
        })
    }

    override fun finish() {
        active?.finish()
    }

    override fun cancel() {
        active?.cancel()
    }
}

/** Shows Android's permission prompt for the microphone. The app implements it with an Activity result launcher. */
fun interface MicPermissionRequester {
    fun request(onResult: (granted: Boolean) -> Unit)
}

/** Why the microphone is not working, for the explanation under the Talk button. */
enum class AudioProblem {
    PERMISSION_DENIED,

    /** The permission was revoked while Autobahn was running. */
    PERMISSION_REVOKED,

    /** The permission prompt can only be shown on the phone (the car surface pressed Talk first). */
    PERMISSION_NEEDS_PHONE,
    RECOGNIZER_UNAVAILABLE,
    RECOGNIZER_ERROR,

    /** Listening took longer than it may ([SpeechError.TIMED_OUT]). */
    TIMED_OUT,
    FOCUS_DENIED,
    FOCUS_LOST,

    /** The car's microphone audio cannot be recognized on this Android version (needs Android 13). */
    CAR_RECOGNITION_UNAVAILABLE,

    /** The car refused to open its microphone, or the microphone channel failed while listening. */
    CAR_MICROPHONE_REFUSED,
}

/** What a recognizer's error is to the person. Without the permission it can only have been taken away. */
internal fun SpeechError.problem(): AudioProblem = when (this) {
    SpeechError.PERMISSION -> AudioProblem.PERMISSION_REVOKED
    SpeechError.TIMED_OUT -> AudioProblem.TIMED_OUT
    else -> AudioProblem.RECOGNIZER_ERROR
}

/** Delivers work to the session's thread later, never from inside the call that caused it. */
fun interface Poster {
    fun post(block: () -> Unit)
}

/** An [AudioPort] this module implements: it reports events through [events] and can be released for good. */
interface ManagedAudioPort : AudioPort {
    /** Set by the assembly to the session's `Microphone.onAudio`. Always called through the [Poster]. */
    var events: (AudioEvent) -> Unit

    val problem: StateFlow<AudioProblem?>

    val recognition: RecognitionMode

    /** The app saw the microphone permission disappear (checked on resume). */
    fun onPermissionRevoked()

    /** Releases recognizer, speech output and focus for good. */
    fun close()

    /** No capture is open or armed. Every release path must leave this true. */
    val captureClosed: Boolean get() = true
}
