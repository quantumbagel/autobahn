// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * `:assistant`'s `AudioPort` for the phone or tablet: platform speech recognition in, text-to-speech out.
 *
 * The microphone opens only in [openCapture], and only once per [requestPermission] (which `Microphone` calls on a
 * Talk press): a capture request that was not preceded by one is refused, so nothing (a reconnect, a late callback,
 * a bug elsewhere) can open the microphone without a Talk. Every callback from the platform carries the token of the
 * capture or utterance it belongs to and is dropped once that one was closed. Events are always delivered through
 * [poster], never from inside the port call that caused them (`Microphone` marks capture open only after
 * `openCapture` returns).
 *
 * Threading: confined to the session's serialized dispatcher. Call it there and give it a [poster] that runs blocks
 * there; platform callbacks arrive on the main thread and are handed over through [poster]. The platform classes it
 * calls are wrapped ([OwnerThreadSpeechInput], [OwnerThreadSpeechOutput]) so they run on the main thread.
 *
 * Release paths ([closeCapture], [stopSpeaking], [close], focus loss) clear this port's own state first and run every
 * platform step guarded, so a step that throws cannot leave the microphone open or skip the next step; each path ends
 * by checking [captureClosed]. [releaseFailures] counts the steps that threw.
 *
 * [sounds] frame a capture: one before the recognizer starts, so that it does not hear it, and one when it is closed or
 * failed. Another repeats while there is nothing to say yet. Nothing sounds when a call or another app took the audio.
 */
class PhoneAudioPort(
    private val input: SpeechInput,
    private val output: SpeechOutput,
    focus: AudioFocus,
    private val permission: MicPermission,
    private val poster: Poster,
    private val sounds: TalkSounds = TalkSounds.NONE,
) : ManagedAudioPort {
    override var events: (AudioEvent) -> Unit = {}

    private val problemFlow = MutableStateFlow<AudioProblem?>(null)
    override val problem: StateFlow<AudioProblem?> = problemFlow.asStateFlow()

    override val recognition: RecognitionMode get() = input.mode

    /** True between a Talk's permission request and the capture it allows. */
    var armed: Boolean = false
        private set
    var capturing: Boolean = false
        private set
    var speaking: Boolean = false
        private set

    private var permissionToken = 0L
    private var captureToken = 0L
    private var speechToken = 0L
    private val held = FocusHold(focus) { releaseFailures++ }
    private val waiting = WaitingSound(sounds, held)

    /** The recognizer was started for this capture; before that the opening sound plays. */
    private var listening = false
    private var closed = false

    /** Release steps that threw (they were skipped over; the release still completed). */
    var releaseFailures: Int = 0
        private set

    /** No capture is open or armed. True after every release path. */
    override val captureClosed: Boolean get() = !capturing && !armed

    override fun requestPermission() {
        if (closed) return
        // No recognizer: say so at once, and never ask for a permission that could not be used.
        if (input.mode == RecognitionMode.UNAVAILABLE) {
            armed = false
            permissionToken++
            fail(AudioProblem.RECOGNIZER_UNAVAILABLE)
            post { AudioEvent.CaptureError("no speech recognizer") }
            return
        }
        armed = true
        val token = ++permissionToken
        if (permission.granted()) {
            poster.post { if (token == permissionToken && !closed) events(AudioEvent.PermissionGranted) }
            return
        }
        permission.requestAnswer { answer ->
            poster.post {
                if (token != permissionToken || closed) return@post
                if (answer == MicAnswer.GRANTED) {
                    problemFlow.value = null
                    events(AudioEvent.PermissionGranted)
                } else {
                    armed = false
                    fail(if (answer == MicAnswer.NEEDS_PHONE) AudioProblem.PERMISSION_NEEDS_PHONE else AudioProblem.PERMISSION_DENIED)
                    events(AudioEvent.PermissionDenied)
                }
            }
        }
    }

    override fun openCapture() {
        if (closed || !armed) {
            post { AudioEvent.CaptureError("capture not started by Talk") }
            return
        }
        armed = false
        waiting.again()
        if (input.mode == RecognitionMode.UNAVAILABLE) {
            fail(AudioProblem.RECOGNIZER_UNAVAILABLE)
            post { AudioEvent.CaptureError("no speech recognizer") }
            return
        }
        val token = ++captureToken
        if (!held.take(FocusPurpose.CAPTURE) { onFocusLost(token) }) {
            problemFlow.value = AudioProblem.FOCUS_DENIED
            post { AudioEvent.CaptureError("audio focus refused") }
            return
        }
        capturing = true
        problemFlow.value = null
        val sound = sounds.play(TalkSound.OPEN)
        if (sound == null) startInput(token) else sound.invokeOnCompletion { poster.post { startInput(token) } }
    }

    private fun startInput(token: Long) {
        if (token != captureToken || !capturing || closed) return
        listening = true
        try {
            input.start(listener(token))
        } catch (e: Exception) {
            releaseFailures++
            endCapture()
            // A recognizer that refuses to record (the permission went away) is a permission loss, said plainly.
            if (e is SecurityException) {
                fail(AudioProblem.PERMISSION_REVOKED)
                post { AudioEvent.PermissionLost }
            } else {
                fail(AudioProblem.RECOGNIZER_ERROR)
                post { AudioEvent.CaptureError("recognizer could not start") }
            }
        }
    }

    private fun listener(token: Long) = object : SpeechInputListener {
        override fun onReady() = deliver(token) { AudioEvent.CaptureStarted }

        override fun onSpeechBegin() = deliver(token) { AudioEvent.SpeechStarted }

        override fun onHearing(words: String) = deliver(token) { AudioEvent.Hearing(words) }

        override fun onQuiet(now: Boolean) = deliver(token) { AudioEvent.Quiet(now) }

        override fun onResult(text: String, others: List<String>) = deliver(token) {
            endCapture()
            sounds.play(TalkSound.CLOSE)
            AudioEvent.SpeechEnded(text, others)
        }

        override fun onNoSpeech() = deliver(token) {
            endCapture()
            sounds.play(TalkSound.CLOSE)
            AudioEvent.SpeechEnded("")
        }

        override fun onError(error: SpeechError) = deliver(token) {
            endCapture()
            fail(error.problem())
            if (error == SpeechError.PERMISSION) AudioEvent.PermissionLost
            else AudioEvent.CaptureError("recognizer: ${error.name.lowercase()}")
        }
    }

    override fun closeCapture() {
        captureToken++
        // A permission answer still on its way belongs to the request this closes: it must not reach the microphone.
        permissionToken++
        val wasCapturing = capturing
        val wasListening = listening
        capturing = false
        listening = false
        armed = false
        if (wasCapturing) step { input.cancel() }
        held.release(FocusPurpose.CAPTURE)
        if (wasListening && !closed) step { sounds.play(TalkSound.CLOSE) }
        check(captureClosed) { "capture must be closed after closeCapture" }
    }

    override fun finishUtterance() {
        if (capturing) input.finish()
    }

    override fun speak(text: String, voice: String?) {
        stopSpeaking()
        if (closed) return
        val token = ++speechToken
        if (!output.available || !held.take(FocusPurpose.SPEECH) { onSpeechFocusLost(token) }) {
            // The reply is on screen either way; the indicator must not stay on "speaking".
            poster.post { if (token == speechToken && !closed) events(AudioEvent.PlaybackFinished) }
            return
        }
        speaking = true
        var lastSentence: Int? = null
        output.speak(
            text, voice,
            onHeard = { upTo ->
                poster.post {
                    if (token != speechToken || !speaking) return@post
                    // Losing focus before playback ends must also discard the final acknowledgment.
                    if (upTo >= text.trimEnd().length) lastSentence = upTo else events(AudioEvent.Heard(upTo))
                }
            },
        ) {
            poster.post {
                if (token != speechToken || !speaking) return@post
                speaking = false
                held.release(FocusPurpose.SPEECH)
                lastSentence?.let { events(AudioEvent.Heard(it)) }
                events(AudioEvent.PlaybackFinished)
            }
        }
    }

    override val fillsWaits: Boolean get() = !closed && waiting.wanted

    override fun startWaiting() {
        if (!closed && !capturing && !speaking) waiting.start(poster)
    }

    override fun stopWaiting() = waiting.stop()

    override fun stopSpeaking() {
        waiting.stop()
        speechToken++
        val wasSpeaking = speaking
        speaking = false
        if (wasSpeaking) step { output.stop() }
        held.release(FocusPurpose.SPEECH)
    }

    override fun onPermissionRevoked() {
        if (permission.granted()) return
        problemFlow.value = AudioProblem.PERMISSION_REVOKED
        val wasCapturing = capturing
        closeCapture()
        if (wasCapturing) post { AudioEvent.PermissionLost }
    }

    override fun close() {
        closed = true
        permissionToken++
        step { closeCapture() }
        step { stopSpeaking() }
        step { output.shutdown() }
        capturing = false
        armed = false
        check(captureClosed) { "capture must be closed after close" }
    }

    private fun deliver(token: Long, event: () -> AudioEvent) {
        poster.post {
            if (token != captureToken || !capturing || closed) return@post
            events(event())
        }
    }

    private fun endCapture() {
        capturing = false
        listening = false
        captureToken++
        held.release(FocusPurpose.CAPTURE)
    }

    private fun fail(problem: AudioProblem) {
        problemFlow.value = problem
        step { sounds.play(TalkSound.FAILURE) }
    }

    private fun onFocusLost(token: Long) = poster.post {
        if (token != captureToken || !capturing) return@post
        capturing = false
        listening = false
        captureToken++
        step { input.cancel() }
        held.drop()
        problemFlow.value = AudioProblem.FOCUS_LOST
        events(AudioEvent.CaptureError("audio focus lost"))
    }

    private fun onSpeechFocusLost(token: Long) = poster.post {
        if (token != speechToken || !speaking) return@post
        waiting.taken()
        stopSpeaking()
        events(AudioEvent.PlaybackFinished)
    }

    private inline fun step(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            releaseFailures++
        }
    }

    private fun post(event: () -> AudioEvent) = poster.post { if (!closed) events(event()) }
}
