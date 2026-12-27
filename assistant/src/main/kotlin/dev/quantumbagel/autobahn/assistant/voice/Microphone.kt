// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.voice

import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import kotlinx.coroutines.CancellationException
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the visible microphone indicator shows. */
enum class MicState {
    /** Not capturing. The only state after Stop, End, disconnect and reconnect. */
    OFF,

    /** Talk was pressed; waiting for the microphone permission and the capture to start. */
    REQUESTING,

    /** Capturing; no speech yet. */
    LISTENING,

    /** Capturing; speech is coming in. */
    HEARING_SPEECH,

    /** Capture closed; the assistant is working on the turn. */
    THINKING,

    /** The reply is playing. Capture is closed. */
    SPEAKING,

    /** A policy (a phone call, audio focus, a setting) forbids the microphone now. */
    MUTED_BY_POLICY,

    /** Capture failed or the permission is missing or was revoked. Talk tries again. */
    ERROR,
}

/** What the audio side reports. */
sealed interface AudioEvent {
    data object PermissionGranted : AudioEvent

    data object PermissionDenied : AudioEvent

    data object CaptureStarted : AudioEvent

    data object SpeechStarted : AudioEvent

    /** End of speech with the recognised words (from an on-device or provider recogniser). */
    data class SpeechEnded(val transcript: String) : AudioEvent

    data object PlaybackFinished : AudioEvent

    data class CaptureError(val reason: String) : AudioEvent

    data object PermissionLost : AudioEvent
}

/**
 * The microphone and speaker. The app implements it with the platform's audio APIs and posts [AudioEvent]s back to
 * [Microphone.onAudio] on the session's dispatcher.
 */
interface AudioPort {
    /** Asks for the microphone permission (on the phone's screen); the answer arrives as an event. */
    fun requestPermission()

    fun openCapture()

    fun closeCapture()

    /** Asks the recogniser to finish the utterance now (Talk pressed while speaking). */
    fun finishUtterance()

    fun speak(text: String, voice: String?)

    fun stopSpeaking()
}

/**
 * The microphone state machine, and the one source of the indicator's state. Capture opens only as a consequence of a
 * Talk press while [captureAllowed] (the host's Talk surface is open and on screen): a permission answer is acted on
 * only in [MicState.REQUESTING], and a capture that starts after it was released is closed again at once. The ports
 * bind every asynchronous callback to the capture or reply it belongs to (a token) and drop it once that one was
 * closed; this machine additionally ignores any event that does not fit its state. Reconnecting does nothing; only a
 * new Talk does. Not thread-safe: drive it from one serialized dispatcher (the session's), and let the port deliver
 * events there too; a port that throws while being released cannot leave this machine thinking capture is closed
 * when it is open, because the flags are cleared first and every release step runs.
 */
class Microphone(private val audio: AudioPort, private val clock: Clock, private val metrics: AssistantMetrics) {
    private val mutable = MutableStateFlow(MicState.OFF)
    val state: StateFlow<MicState> = mutable.asStateFlow()

    /** True while this machine has asked the port to capture and not yet closed it. */
    var captureOpen: Boolean = false
        private set

    private var speaking = false
    private var talkAtMs = 0L

    /** Capture is for the answer to a waiting question, and the work that asked goes on waiting behind it. */
    private var answering = false

    /** What plays is a question of the work in progress, not its reply. */
    private var asking = false

    /** The state after a capture ends without words, or with an answer. */
    private val resting: MicState get() = if (answering) MicState.THINKING else MicState.OFF

    /**
     * Whether capture may open now: the host's Talk surface, which shows this machine's [state], is open and on screen.
     * Read at every step that could open the microphone (Talk, a permission answer, a capture start). The default
     * suits a host without such a surface.
     */
    var captureAllowed: () -> Boolean = { true }

    /** Clock time of the last end of speech, for the end-of-speech-to-reply metric. */
    var speechEndedAtMs: Long? = null
        private set

    /** Called with the words of a finished utterance; the session turns them into a speech turn. */
    var onUtterance: (String) -> Unit = {}

    /** Called with the words of an utterance that answers a waiting question ([talkForAnswer]). */
    var onAnswer: (String) -> Unit = {}

    /** Called when a press or an event interrupts the work in progress; the session cancels the task. */
    var onInterrupt: (CancelCause) -> Unit = {}

    /** Talk (rail or steering wheel): starts listening, ends the utterance, or barges in. False when refused. */
    fun talk(): Boolean {
        val opens = state.value in setOf(MicState.OFF, MicState.ERROR, MicState.THINKING, MicState.SPEAKING)
        if (opens && !captureAllowed()) return false
        when (state.value) {
            MicState.MUTED_BY_POLICY -> return false
            MicState.OFF, MicState.ERROR -> startRequest()
            MicState.REQUESTING -> release(MicState.OFF)
            MicState.LISTENING -> release(MicState.OFF)
            MicState.HEARING_SPEECH -> audio.finishUtterance()
            MicState.THINKING -> {
                onInterrupt(CancelCause.TALK_BARGE_IN)
                startRequest()
            }

            MicState.SPEAKING -> {
                stopSpeaking()
                onInterrupt(CancelCause.TALK_BARGE_IN)
                startRequest()
            }
        }
        return true
    }

    /**
     * Talk while a question waits: listens for its answer, or ends that. The work that asked is not interrupted, and
     * nothing opens the microphone here but the press itself. False when refused.
     */
    fun talkForAnswer(): Boolean {
        when (state.value) {
            MicState.MUTED_BY_POLICY -> return false
            MicState.REQUESTING, MicState.LISTENING -> release(resting)
            MicState.HEARING_SPEECH -> audio.finishUtterance()
            MicState.OFF, MicState.ERROR, MicState.THINKING, MicState.SPEAKING -> {
                if (!captureAllowed()) return false
                stopSpeaking()
                answering = true
                startRequest()
            }
        }
        return true
    }

    /** Says a question of the work in progress aloud; afterwards the work is waiting, as before. */
    fun ask(text: String, voice: String?) {
        if (state.value != MicState.THINKING) return
        speaking = true
        asking = true
        mutable.value = MicState.SPEAKING
        audio.speak(text, voice)
    }

    /** The question was answered (or dropped) and the work goes on: stops asking and listening for the answer. */
    fun answered() {
        if (asking && state.value == MicState.SPEAKING) {
            stopSpeaking()
            mutable.value = MicState.THINKING
        } else if (answering) {
            if (state.value != MicState.THINKING) release(MicState.THINKING)
            answering = false
        }
    }

    fun onAudio(event: AudioEvent) {
        when (event) {
            AudioEvent.PermissionGranted -> if (state.value == MicState.REQUESTING) {
                if (captureAllowed()) {
                    audio.openCapture()
                    captureOpen = true
                } else {
                    release(resting)
                }
            }

            AudioEvent.PermissionDenied -> if (state.value == MicState.REQUESTING) release(MicState.ERROR)
            AudioEvent.CaptureStarted -> when {
                // A capture that starts after it was released is closed again at once.
                !captureOpen -> audio.closeCapture()
                !captureAllowed() -> release(resting)
                state.value == MicState.REQUESTING -> {
                    metrics.record(Histogram.TALK_TO_MIC_MS, clock.nowMillis() - talkAtMs)
                    mutable.value = MicState.LISTENING
                }
            }

            AudioEvent.SpeechStarted -> if (state.value == MicState.LISTENING) mutable.value = MicState.HEARING_SPEECH
            is AudioEvent.SpeechEnded -> if (state.value == MicState.LISTENING || state.value == MicState.HEARING_SPEECH) {
                closeCapture()
                if (event.transcript.isBlank()) {
                    mutable.value = resting
                } else if (answering) {
                    mutable.value = MicState.THINKING
                    onAnswer(event.transcript)
                } else {
                    speechEndedAtMs = clock.nowMillis()
                    mutable.value = MicState.THINKING
                    onUtterance(event.transcript)
                }
            }

            AudioEvent.PlaybackFinished -> if (state.value == MicState.SPEAKING) {
                speaking = false
                mutable.value = if (asking) MicState.THINKING else MicState.OFF
                asking = false
            }

            is AudioEvent.CaptureError -> release(MicState.ERROR)
            AudioEvent.PermissionLost -> {
                val wasCapturing = captureOpen
                release(MicState.ERROR)
                if (wasCapturing) onInterrupt(CancelCause.PERMISSION_LOST)
            }
        }
    }

    /** A typed turn or the session started thinking about something. Capture is not touched. */
    fun thinking() {
        if (state.value == MicState.SPEAKING) stopSpeaking()
        if (state.value == MicState.OFF || state.value == MicState.SPEAKING) mutable.value = MicState.THINKING
    }

    /** The reply is ready. Speaks it if the turn came from speech, otherwise goes back to off. */
    fun reply(text: String, voice: String?, speak: Boolean) {
        if (state.value != MicState.THINKING) return
        if (speak && text.isNotBlank()) {
            speaking = true
            mutable.value = MicState.SPEAKING
            audio.speak(text, voice)
        } else {
            mutable.value = MicState.OFF
        }
    }

    /** New input interrupts a reply that is playing. */
    fun interruptReply() {
        if (state.value == MicState.SPEAKING) {
            stopSpeaking()
            mutable.value = MicState.OFF
        }
    }

    /** Stop and End: release everything. The state is off unless a policy mute applies. */
    fun stop() = release(if (state.value == MicState.MUTED_BY_POLICY) MicState.MUTED_BY_POLICY else MicState.OFF)

    /** The car link dropped: release everything. Nothing reopens by itself after a reconnect. */
    fun disconnect() = stop()

    /** The car link is back. Deliberately does nothing to the microphone. */
    fun reconnect() = Unit

    /**
     * The Talk surface went off screen (rotation, the app sent to the background, the car showing its own screen):
     * a pending request or an open capture is dropped, so the microphone is never open without its indicator in view.
     * A turn that is already being worked on, and its spoken reply, are left alone; nothing reopens by itself.
     */
    fun releaseCapture() {
        if (state.value == MicState.REQUESTING || state.value == MicState.LISTENING || state.value == MicState.HEARING_SPEECH) {
            release(resting)
        }
    }

    fun setPolicyMuted(muted: Boolean) {
        if (muted) {
            val wasActive = state.value != MicState.OFF && state.value != MicState.ERROR
            release(MicState.MUTED_BY_POLICY)
            if (wasActive) onInterrupt(CancelCause.STOP)
        } else if (state.value == MicState.MUTED_BY_POLICY) {
            mutable.value = MicState.OFF
        }
    }

    private fun startRequest() {
        talkAtMs = clock.nowMillis()
        mutable.value = MicState.REQUESTING
        audio.requestPermission()
    }

    /**
     * Runs to completion whatever the port does: each step is guarded (a failing step is counted as
     * [Counter.AUDIO_RELEASE_FAILURES] and the next one still runs), the machine's own flags are cleared before the port
     * is called, and the microphone-closed guarantee is checked at the end.
     */
    private fun release(to: MicState) {
        // A request still waiting for its permission answer is abandoned too, so the port drops that answer.
        val requested = state.value == MicState.REQUESTING
        guarded { closeCapture(abandonRequest = requested) }
        guarded { stopSpeaking() }
        if (to != MicState.THINKING) answering = false
        mutable.value = to
        check(!captureOpen && !speaking) { "the microphone must be closed after a release" }
    }

    private inline fun guarded(step: () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            metrics.count(Counter.AUDIO_RELEASE_FAILURES)
        }
    }

    private fun closeCapture(abandonRequest: Boolean = false) {
        if (captureOpen || abandonRequest) {
            captureOpen = false
            audio.closeCapture()
        }
    }

    private fun stopSpeaking() {
        asking = false
        if (speaking) {
            speaking = false
            audio.stopSpeaking()
        }
    }
}
