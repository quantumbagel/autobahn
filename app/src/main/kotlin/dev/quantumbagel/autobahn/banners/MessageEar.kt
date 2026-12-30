// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.AudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermission
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechError
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInputListener
import dev.quantumbagel.autobahn.assistant.android.audio.SuppliedAudioSupport
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSound
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Why nothing could be heard. */
enum class HearingProblem {
    PERMISSION,

    /** Android's question can only be shown on the phone. */
    PERMISSION_ON_PHONE,
    NO_RECOGNIZER,

    /** Recognizing the car's microphone needs Android 13. */
    NEEDS_ANDROID_13,

    /** The microphone did not open, or failed. */
    MICROPHONE,
    SOUND_BUSY,
    NETWORK,

    /** The longest reply was reached, or the recognizer never answered. */
    TOOK_TOO_LONG,
    FAILED,
}

internal sealed interface Heard {
    // No generated toString: it is what the person said.
    class Words(val text: String) : Heard

    data object Silence : Heard

    data class Not(val why: HearingProblem) : Heard
}

/** The microphone to use now: [input], or why there is none. */
internal class Ear(val input: SpeechInput?, val problem: HearingProblem = HearingProblem.NO_RECOGNIZER)

/** The car's microphone through the recognizer Talk uses, as one more [SpeechInput]. Never this device's instead. */
internal class CarSpeechInput(
    private val recognizer: PcmRecognizer,
    private val microphone: () -> Flow<ByteArray>,
    private val format: PcmFormat,
) : SpeechInput {
    override val mode: RecognitionMode
        get() = if (recognizer.support == SuppliedAudioSupport.Supported) recognizer.mode else RecognitionMode.UNAVAILABLE

    override fun start(listener: SpeechInputListener) {
        val audio = microphone().catch { e ->
            if (e is CancellationException) throw e
            listener.onError(SpeechError.AUDIO)
        }
        recognizer.start(audio, format, listener)
    }

    override fun finish() = recognizer.finish()

    override fun cancel() = recognizer.cancel()
}

/**
 * Hears one sentence, only when asked. Other sound pauses meanwhile, and the microphone is closed on every way out. [sounds]
 * frame it as they frame Talk's own listening, and say when it could not. Main thread.
 */
internal class MessageEar(
    private val ear: () -> Ear,
    private val permission: MicPermission,
    private val sounds: () -> TalkSounds = { TalkSounds.NONE },
    /** Returns once the recognizer has done what it was told last: only then is its microphone closed. */
    private val settled: suspend () -> Unit = {},
    private val focus: () -> AudioFocus,
) {
    private val open = MutableStateFlow<TalkMicrophone?>(null)

    /** The microphone that is open or opening: shown wherever Autobahn shows its microphone. */
    val microphone: StateFlow<TalkMicrophone?> = open.asStateFlow()
    private var active: SpeechInput? = null

    /** [speaking] runs when the person starts to speak. */
    suspend fun listen(speaking: () -> Unit = {}): Heard {
        val heard = hear(speaking)
        // A call or another app that has the sound gets none of ours.
        if (heard is Heard.Not && heard.why != HearingProblem.SOUND_BUSY) sounds().play(TalkSound.FAILURE)
        return heard
    }

    private suspend fun hear(speaking: () -> Unit): Heard {
        val chosen = ear()
        val input = chosen.input ?: return Heard.Not(chosen.problem)
        if (input.mode == RecognitionMode.UNAVAILABLE) return Heard.Not(chosen.problem)
        when (ask()) {
            MicAnswer.GRANTED -> Unit
            MicAnswer.DENIED -> return Heard.Not(HearingProblem.PERMISSION)
            MicAnswer.NEEDS_PHONE -> return Heard.Not(HearingProblem.PERMISSION_ON_PHONE)
        }
        val focus = focus()
        // The car's microphone reports its failures from another thread; only the first answer counts.
        val answer = CompletableDeferred<Heard>()
        try {
            if (!focus.request(FocusPurpose.CAPTURE) { answer.complete(Heard.Not(HearingProblem.SOUND_BUSY)) }) {
                return Heard.Not(HearingProblem.SOUND_BUSY)
            }
            return withTimeoutOrNull(LONGEST_MS) { capture(input, answer, speaking) }
                ?: Heard.Not(HearingProblem.TOOK_TOO_LONG).also { answer.complete(it) }
        } finally {
            val listened = active != null
            active = null
            open.value = null
            input.cancel()
            focus.abandon()
            withContext(NonCancellable) { settled() }
            // Also when it was cancelled. A failure has a sound of its own, and one that lost the sound has none.
            if (listened && (!answer.isCompleted || answer.await() !is Heard.Not)) sounds().play(TalkSound.CLOSE)
        }
    }

    /** The person is done speaking: use what was heard. */
    fun finish() {
        active?.finish()
    }

    private suspend fun ask(): MicAnswer = if (permission.granted()) MicAnswer.GRANTED else suspendCancellableCoroutine { c ->
        permission.requestAnswer { if (c.isActive) c.resume(it) }
    }

    private suspend fun capture(input: SpeechInput, answer: CompletableDeferred<Heard>, speaking: () -> Unit): Heard {
        open.value = if (input is CarSpeechInput) TalkMicrophone.CAR else TalkMicrophone.PHONE
        // Heard to its end first, or the recognizer would hear it too.
        sounds().play(TalkSound.OPEN)?.let { sound ->
            select {
                sound.onJoin {}
                answer.onAwait {}
            }
        }
        if (answer.isCompleted) return answer.await()
        active = input
        try {
            input.start(object : SpeechInputListener {
                override fun onReady() = Unit
                override fun onSpeechBegin() = speaking()
                override fun onResult(text: String, others: List<String>) = done(Heard.Words(text))
                override fun onNoSpeech() = done(Heard.Silence)
                override fun onError(error: SpeechError) = done(Heard.Not(problem(error)))
                private fun done(heard: Heard) {
                    answer.complete(heard)
                }
            })
        } catch (_: RuntimeException) {
            answer.complete(Heard.Not(HearingProblem.FAILED))
        }
        return answer.await()
    }

    private fun problem(error: SpeechError) = when (error) {
        SpeechError.PERMISSION -> HearingProblem.PERMISSION
        SpeechError.NETWORK, SpeechError.SERVER -> HearingProblem.NETWORK
        SpeechError.AUDIO -> HearingProblem.MICROPHONE
        SpeechError.UNAVAILABLE -> HearingProblem.NO_RECOGNIZER
        SpeechError.TIMED_OUT -> HearingProblem.TOOK_TOO_LONG
        SpeechError.BUSY, SpeechError.OTHER -> HearingProblem.FAILED
    }

    private companion object {
        /** Recognizers end at a pause. One that never does ends here. */
        const val LONGEST_MS = 60_000L
    }
}
