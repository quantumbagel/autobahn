// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.AudioPort
import kotlinx.coroutines.flow.StateFlow

/** Where speech recognition happens, as the Talk screen states it. */
enum class RecognitionMode {
    /** The platform's on-device recognizer, when the phone offers one. Audio stays on the phone. */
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

/** What a recognizer is told before it listens. Read at every start. */
class SpeechPreferences(
    /** A language tag the person chose; null: the phone's language, which the recognizer takes by itself. */
    val language: String? = null,
    /** Names the person is likely to say. */
    val names: List<String> = emptyList(),
) {
    /**
     * The [names] a recognizer may have: none but the on-device one. An installed service may send what it is given to its own
     * servers, and what someone saved, or has open, is nobody's business there.
     */
    fun namesFor(mode: RecognitionMode): List<String> = if (mode == RecognitionMode.ON_DEVICE) names else emptyList()

    companion object {
        val NONE = SpeechPreferences()

        /** A long list makes a recognizer hear names everywhere. */
        const val MOST_NAMES = 50
    }
}

interface SpeechInputListener {
    fun onReady()

    fun onSpeechBegin()

    /** The words so far, for the screen only. They can still change. */
    fun onHearing(words: String) = Unit

    /** Whether nobody has made a sound for a moment ([now]). More may come. Only from an input that can tell. */
    fun onQuiet(now: Boolean) = Unit

    /** [others] is what else it could have been, the likeliest first. */
    fun onResult(text: String, others: List<String> = emptyList())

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

/**
 * Spoken replies. [speak] says a text sentence by sentence and calls [onHeard][speak] after each with how many characters of the text
 * that was up to. `onDone` runs once when the utterance finished, failed or was stopped.
 */
interface SpeechOutput {
    val available: Boolean

    fun voices(): List<String>

    fun speak(text: String, voice: String?, onHeard: (Int) -> Unit = {}, onDone: () -> Unit)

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

/** One utterance of a reply: its words, and the character of the reply they end at. */
data class SpokenPart(val text: String, val end: Int)

/** Splits a reply into what a speech engine is given at a time. Pure. */
object SpeechChunks {
    /**
     * [text] by sentences, so that the first is heard while the next one is prepared, and it is known what was heard. A cut in the
     * wrong place sounds worse than a late one, so whatever may be an abbreviation or a number goes on, and very short
     * sentences go together. A sentence longer than [max] is [split].
     */
    fun sentences(text: String, max: Int): List<SpokenPart> {
        val out = ArrayList<SpokenPart>()
        var from = 0
        for (i in text.indices) {
            if (i < text.lastIndex && !endsSentence(text, from, i)) continue
            for (part in split(text.substring(from, i + 1), max).filter { it.isNotEmpty() }) {
                val end = text.indexOf(part, from) + part.length
                out += SpokenPart(part, end)
                from = end
            }
            from = i + 1
        }
        return out
    }

    private fun endsSentence(text: String, from: Int, at: Int): Boolean {
        if (text.substring(from, at + 1).trim().length < SHORT) return false
        if (text[at] == '\n' || text[at] in FULL_WIDTH_ENDS) return true
        if (!text[at + 1].isWhitespace()) return false
        val end = if (text[at] in CLOSING && at > from) at - 1 else at
        if (text[end] !in MARKS) return false
        if (text.substring(at + 1).trimStart().firstOrNull()?.isLowerCase() == true) return false
        if (text[end] != '.' || end != at) return true
        val word = text.substring(from, end).takeLastWhile { !it.isWhitespace() }
        return '.' !in word && !(word.length <= 3 && (word.firstOrNull()?.isUpperCase() == true || word.all(Char::isDigit)))
    }

    /** Shorter than this, with the next one. */
    private const val SHORT = 20
    private val MARKS = setOf('.', '!', '?', '\u2026', '\u061F', '\u0964')
    private val FULL_WIDTH_ENDS = setOf('\u3002', '\uFF01', '\uFF1F')
    private val CLOSING = setOf('"', '\u201D', '\u201C', '\u2019', '\u00BB', ')')

    /**
     * For an engine that accepts at most [max] characters per utterance (`TextToSpeech` refuses longer text, which used to end the
     * reply silently): after the last sentence end that fits, else at the last space that fits, else hard at [max].
     */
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

    /**
     * [first] flushes what was queued; later parts queue after it. [whole] is the reply it belongs to, whose language it is read in: a
     * short sentence may not show its own. [onDone] says whether it completed. False: refused.
     */
    fun speakChunk(text: String, voice: String?, first: Boolean, whole: String = text, onDone: (Boolean) -> Unit): Boolean

    fun stop()

    fun shutdown()
}

/**
 * A [SpeechOutput] over a [ChunkEngine]: a reply is spoken as consecutive sentences ([SpeechChunks]), and [speak]'s `onDone`
 * runs once, after the last part, or at once when a part is refused or fails (the rest is stopped, never spoken out of order).
 * An engine reports the parts of a stopped reply late, and that stops nothing of the reply after it.
 */
class ChunkedSpeechOutput(private val engine: ChunkEngine) : SpeechOutput {
    /** The reply being spoken. Null once it was stopped. */
    @Volatile
    private var current: Any? = null

    override val available: Boolean get() = engine.available

    override fun voices(): List<String> = engine.voices()

    override fun speak(text: String, voice: String?, onHeard: (Int) -> Unit, onDone: () -> Unit) {
        val mine = Any()
        current = mine
        val parts = SpeechChunks.sentences(text, engine.maxInputLength.coerceAtLeast(1))
        val ended = java.util.concurrent.atomic.AtomicBoolean(false)
        val next = java.util.concurrent.atomic.AtomicInteger()
        val end = { if (ended.compareAndSet(false, true)) onDone() }
        if (parts.isEmpty()) return end()
        parts.forEachIndexed { i, part ->
            val last = i == parts.lastIndex
            val accepted = engine.speakChunk(part.text, voice, first = i == 0, whole = text) { completed ->
                // A late or missing earlier callback mustn't let the last chunk certify the entire warning.
                if (completed && !ended.get() && next.compareAndSet(i, i + 1)) onHeard(part.end)
                if (!completed && !last && current === mine) stop()
                if (last || !completed) end()
            }
            if (!accepted) {
                if (i > 0) stop()
                end()
                return
            }
        }
    }

    override fun stop() {
        current = null
        engine.stop()
    }

    override fun shutdown() = engine.shutdown()
}

/**
 * On-device recognition with a fallback to the installed recognition service when the on-device one is unavailable
 * or lacks the language. Android often reports an on-device recognizer whose model for the phone's language is not
 * downloaded; it then fails every utterance with `ERROR_LANGUAGE_NOT_SUPPORTED` / `ERROR_LANGUAGE_UNAVAILABLE`
 * ([SpeechError.UNAVAILABLE]). Such an error before any speech starts the service for the same Talk, and the service
 * is used from then on, so [mode] (which the Talk surface states) says the service. That holds for the [language] it was asked
 * for: with another one the on-device recognizer is tried again. Other errors are reported as they
 * are. An error can still come after [cancel], and then starts nothing. Called on the platform's owner thread, like the inputs it wraps.
 */
class FallbackSpeechInput(
    private val onDevice: SpeechInput,
    private val service: SpeechInput,
    private val language: () -> String? = { null },
) : SpeechInput {
    private val missing = MissingLanguages()
    private var active: SpeechInput? = null

    /** The utterance that is listened to. Null once it was cancelled. */
    private var current: Any? = null

    private val useOnDevice: Boolean get() = language() !in missing && onDevice.mode == RecognitionMode.ON_DEVICE

    override val mode: RecognitionMode get() = if (useOnDevice) RecognitionMode.ON_DEVICE else service.mode

    override fun start(listener: SpeechInputListener) {
        if (!useOnDevice) {
            active = service
            service.start(listener)
            return
        }
        active = onDevice
        val mine = Any()
        current = mine
        val asked = language()
        onDevice.start(object : SpeechInputListener {
            private var heard = false

            override fun onReady() = listener.onReady()

            override fun onSpeechBegin() {
                heard = true
                listener.onSpeechBegin()
            }

            override fun onHearing(words: String) = listener.onHearing(words)

            override fun onQuiet(now: Boolean) = listener.onQuiet(now)

            override fun onResult(text: String, others: List<String>) = listener.onResult(text, others)

            override fun onNoSpeech() = listener.onNoSpeech()

            override fun onError(error: SpeechError) {
                if (error == SpeechError.UNAVAILABLE && !heard && service.mode != RecognitionMode.UNAVAILABLE) {
                    missing += asked
                    if (current !== mine) return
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
        current = null
        active?.cancel()
    }
}

/** The languages the on-device recognizer turned out to lack; null is the phone's own. Safe from any thread. */
internal class MissingLanguages {
    private val tags = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    operator fun contains(language: String?) = language.orEmpty() in tags

    operator fun plusAssign(language: String?) {
        tags += language.orEmpty()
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

    /** Android's question can only be shown on the phone, and that is away: Talk was pressed in the car, or Autobahn isn't in front there. */
    PERMISSION_NEEDS_PHONE,
    RECOGNIZER_UNAVAILABLE,
    RECOGNIZER_ERROR,

    /** Listening took longer than it may ([SpeechError.TIMED_OUT]). */
    TIMED_OUT,
    FOCUS_DENIED,
    FOCUS_LOST,

    /** The phone has no recognizer for the car's microphone audio. */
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
