// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Linear PCM, little-endian, signed 16-bit unless [bitsPerSample] says otherwise. */
data class PcmFormat(val sampleRate: Int, val channels: Int, val bitsPerSample: Int = 16) {
    /** Of one sample on every channel. */
    val frameBytes: Int get() = channels * bitsPerSample / 8
    val bytesPerSecond: Int get() = sampleRate * frameBytes
}

/** Where reply audio goes (the car module's audio channel). */
interface PcmSink {
    fun begin(format: PcmFormat)

    suspend fun write(chunk: ByteArray)

    /** The reply ended normally; play out what was written. */
    fun end()

    /** For automatic follow-ups, wait for the transport to finish consuming the reply. */
    suspend fun drain() = end()

    /** The reply was interrupted; drop what is queued. */
    fun abort()
}

/** What the car module supplies: microphone audio from the car and a sink for reply audio. */
class CarAudioSeam(
    /** A fresh flow of microphone PCM for one utterance; collecting it starts the car microphone, cancelling stops it. */
    val microphone: () -> Flow<ByteArray>,
    val microphoneFormat: PcmFormat,
    val replies: PcmSink,
)

sealed interface SuppliedAudioSupport {
    data object Supported : SuppliedAudioSupport

    data class Unavailable(val reason: String) : SuppliedAudioSupport
}

/** Recognition of audio Autobahn supplies (never the phone microphone). */
interface PcmRecognizer {
    val support: SuppliedAudioSupport

    /** Which recognizer hears the car's audio, for the Talk surface to state. */
    val mode: RecognitionMode get() = RecognitionMode.RECOGNIZER_SERVICE

    fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener)

    fun finish()

    fun cancel()
}

/** Text to PCM for the car. Null format from [synthesize] means "cannot". */
interface PcmSynthesizer {
    val available: Boolean

    /** Emits the format once, then chunks; collecting it synthesizes, cancelling stops. */
    fun synthesize(text: String, voice: String?): Flow<PcmChunk>
}

sealed interface PcmChunk {
    data class Format(val format: PcmFormat) : PcmChunk

    class Data(val bytes: ByteArray) : PcmChunk

    /** What came before this says the text up to its character [upTo], the end of a sentence. */
    data class Said(val upTo: Int) : PcmChunk
}

/**
 * The transport-neutral car `AudioPort`: microphone PCM from [seam] goes to [recognizer]; reply PCM from
 * [synthesizer] goes to the seam's sink. When the phone has no recognizer Talk ends in a capture error with
 * [AudioProblem.CAR_RECOGNITION_UNAVAILABLE]; it never falls back to the phone's microphone.
 *
 * The same token rules as [PhoneAudioPort] apply: one capture per Talk, late callbacks dropped, events posted. A car
 * microphone that fails or is refused (`:car` fails the flow) ends that capture here, whatever the recognizer makes of
 * the ended audio: the recognizer is cancelled and Talk shows [AudioProblem.CAR_MICROPHONE_REFUSED]. Nothing retries.
 *
 * The phone's own audio stands back too, through [focus] and as in [PhoneAudioPort]: its music pauses while the car
 * listens and is lowered while a reply plays, and a call that takes the audio ends the capture or the reply (a call in
 * progress refuses it). [sounds] go out through the same [CarAudioSeam.replies]: a reply waits for a sound still playing
 * to stop, and a sound for a reply being stopped, so neither ends up in the other. A reply counts as finished when the
 * car has played it, not when it was handed over. So does each sentence of it: the car takes the sound faster than it plays it and
 * doesn't say how far it is, so that is worked out from the length of the sound ([now]).
 */
class CarAudioPort(
    private val seam: CarAudioSeam,
    private val recognizer: PcmRecognizer?,
    private val synthesizer: PcmSynthesizer?,
    private val permission: MicPermission,
    private val scope: CoroutineScope,
    private val poster: Poster,
    focus: AudioFocus? = null,
    private val sounds: TalkSounds = TalkSounds.NONE,
    /** Milliseconds that never go back. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : ManagedAudioPort {
    override var events: (AudioEvent) -> Unit = {}
    private val held = focus?.let { FocusHold(it) { releaseFailures++ } }
    private val waiting = WaitingSound(sounds, held)
    private val problemFlow = MutableStateFlow<AudioProblem?>(null)
    override val problem: StateFlow<AudioProblem?> = problemFlow.asStateFlow()

    override val recognition: RecognitionMode
        get() = recognizer?.takeIf { it.support == SuppliedAudioSupport.Supported }?.mode ?: RecognitionMode.UNAVAILABLE

    var capturing: Boolean = false
        private set
    var speaking: Boolean = false
        private set
    private var armed = false
    private var token = 0L
    private var speechToken = 0L
    private var speech: Job? = null

    /** The recognizer was started for this capture; before that the opening sound plays. */
    private var listening = false
    private var closed = false

    /** Release steps that threw (skipped over; the release still completed). */
    var releaseFailures: Int = 0
        private set

    /** No car capture is open or armed. True after every release path. */
    override val captureClosed: Boolean get() = !capturing && !armed

    private inline fun step(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            releaseFailures++
        }
    }

    override fun requestPermission() {
        if (closed) return
        val t = ++token
        val r = recognizer
        if (r == null || r.support != SuppliedAudioSupport.Supported) {
            fail(AudioProblem.CAR_RECOGNITION_UNAVAILABLE)
            poster.post { if (t == token) events(AudioEvent.CaptureError("car audio cannot be recognized here")) }
            return
        }
        armed = true
        // Recognition services check the caller's RECORD_AUDIO even for supplied audio, so it is needed here too. The phone is away
        // now, so nothing is asked there: Talk says where it can be allowed later.
        val allowed = permission.granted()
        poster.post {
            if (t != token || closed) return@post
            if (allowed) events(AudioEvent.PermissionGranted) else {
                armed = false
                fail(AudioProblem.PERMISSION_NEEDS_PHONE)
                events(AudioEvent.PermissionDenied)
            }
        }
    }

    override fun openCapture() {
        val r = recognizer
        if (closed || !armed || r == null) {
            poster.post { events(AudioEvent.CaptureError("capture not started by Talk")) }
            return
        }
        armed = false
        waiting.again()
        val t = ++token
        if (held?.take(FocusPurpose.CAPTURE) { onFocusLost(r, t) } == false) {
            problemFlow.value = AudioProblem.FOCUS_DENIED
            poster.post { events(AudioEvent.CaptureError("audio focus refused")) }
            return
        }
        capturing = true
        problemFlow.value = null
        val sound = sounds.play(TalkSound.OPEN, after = speech)
        if (sound == null) begin(r, t) else sound.invokeOnCompletion { poster.post { begin(r, t) } }
    }

    private fun begin(r: PcmRecognizer, t: Long) {
        if (t != token || !capturing || closed) return
        listening = true
        try {
            start(r, t)
        } catch (e: Exception) {
            releaseFailures++
            finish(r)
            fail(AudioProblem.RECOGNIZER_ERROR)
            poster.post { events(AudioEvent.CaptureError("car recognizer could not start")) }
        }
    }

    private fun start(r: PcmRecognizer, t: Long) {
        // Collected by the recognizer (off this dispatcher); a failure is handed back here, bound to this capture.
        val audio = seam.microphone().catch { e ->
            if (e is CancellationException) throw e
            deliver(t) {
                finish(r)
                fail(AudioProblem.CAR_MICROPHONE_REFUSED)
                AudioEvent.CaptureError("car microphone: ${e.javaClass.simpleName}")
            }
        }
        r.start(audio, seam.microphoneFormat, object : SpeechInputListener {
            override fun onReady() = deliver(t) { AudioEvent.CaptureStarted }

            override fun onSpeechBegin() = deliver(t) { AudioEvent.SpeechStarted }

            override fun onHearing(words: String) = deliver(t) { AudioEvent.Hearing(words) }

            override fun onQuiet(now: Boolean) = deliver(t) { AudioEvent.Quiet(now) }

            override fun onResult(text: String, others: List<String>) =
                deliver(t) { heard(r); AudioEvent.SpeechEnded(text, others) }

            override fun onNoSpeech() = deliver(t) { heard(r); AudioEvent.SpeechEnded("") }

            override fun onError(error: SpeechError) = deliver(t) {
                finish(r)
                fail(error.problem())
                if (error == SpeechError.PERMISSION) AudioEvent.PermissionLost
                else AudioEvent.CaptureError("recognizer: ${error.name.lowercase()}")
            }
        })
    }

    override fun closeCapture() {
        token++
        armed = false
        val was = capturing
        val wasListening = listening
        capturing = false
        listening = false
        if (was) step { recognizer?.cancel() }
        held?.release(FocusPurpose.CAPTURE)
        if (wasListening && !closed) sounds.play(TalkSound.CLOSE)
        check(captureClosed) { "car capture must be closed after closeCapture" }
    }

    override fun finishUtterance() {
        if (capturing) recognizer?.finish()
    }

    override fun speak(text: String, voice: String?) {
        stopSpeaking()
        val s = synthesizer
        val t = ++speechToken
        // The reply is on the screen whether or not it can be heard.
        if (closed || s == null || !s.available || held?.take(FocusPurpose.SPEECH) { onSpeechFocusLost(t) } == false) {
            poster.post { if (t == speechToken) events(AudioEvent.PlaybackFinished) }
            return
        }
        speaking = true
        val before = speech
        speech = scope.launch {
            var format: PcmFormat? = null
            var playedAt = 0L
            val sentences = ArrayList<Job>()
            var hasAudio = false
            var lastSentence: Int? = null
            var drained = false
            try {
                before?.join()
                sounds.quiet()
                s.synthesize(text, voice).collect { chunk ->
                    when (chunk) {
                        is PcmChunk.Format -> if (format == null) {
                            seam.replies.begin(chunk.format)
                            format = chunk.format
                        }

                        is PcmChunk.Data -> format?.let { f ->
                            playedAt = maxOf(playedAt, now()) + chunk.bytes.size * 1_000L / f.bytesPerSecond
                            seam.replies.write(chunk.bytes)
                            if (chunk.bytes.isNotEmpty()) hasAudio = true
                        }

                        is PcmChunk.Said -> {
                            check(hasAudio)
                            hasAudio = false
                            // The elapsed time is only an estimate. The final sentence needs the car's acknowledgment.
                            if (chunk.upTo >= text.trimEnd().length) lastSentence = chunk.upTo
                            else sentences += launch {
                                delay(playedAt - now())
                                poster.post { if (t == speechToken && speaking) events(AudioEvent.Heard(chunk.upTo)) }
                            }
                        }
                    }
                }
                if (format != null) seam.replies.drain()
                // The car has played it all.
                sentences.forEach { it.join() }
                delay(playedAt - now())
                drained = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The car could not play it, or stopped it.
                sentences.forEach { it.cancel() }
                if (format != null && t == speechToken) step { seam.replies.abort() }
            } finally {
                poster.post {
                    if (t == speechToken && speaking) {
                        speaking = false
                        held?.release(FocusPurpose.SPEECH)
                        if (drained) lastSentence?.let { events(AudioEvent.Heard(it)) }
                        events(AudioEvent.PlaybackFinished)
                    }
                }
            }
        }
    }

    override val fillsWaits: Boolean get() = !closed && waiting.wanted

    override fun startWaiting() {
        if (!closed && !capturing && !speaking) waiting.start(poster, after = speech)
    }

    override fun stopWaiting() = waiting.stop()

    override fun stopSpeaking() {
        waiting.stop()
        speechToken++
        val was = speaking
        speaking = false
        if (was) {
            step { speech?.cancel() }
            step { seam.replies.abort() }
        }
        held?.release(FocusPurpose.SPEECH)
    }

    /** A call, or another app that plays now: the car's microphone closes. */
    private fun onFocusLost(r: PcmRecognizer, t: Long) = poster.post {
        if (t != token || !capturing) return@post
        finish(r)
        problemFlow.value = AudioProblem.FOCUS_LOST
        events(AudioEvent.CaptureError("audio focus lost"))
    }

    private fun onSpeechFocusLost(t: Long) = poster.post {
        if (t != speechToken || !speaking) return@post
        waiting.taken()
        stopSpeaking()
        events(AudioEvent.PlaybackFinished)
    }

    override fun onPermissionRevoked() {
        if (permission.granted()) return
        val was = capturing
        closeCapture()
        problemFlow.value = AudioProblem.PERMISSION_REVOKED
        if (was) poster.post { events(AudioEvent.PermissionLost) }
    }

    override fun close() {
        closed = true
        step { closeCapture() }
        step { stopSpeaking() }
        capturing = false
        armed = false
        check(captureClosed) { "car capture must be closed after close" }
    }

    /** The utterance is over: the recognizer is told to stop too, so the car microphone's pump always ends here. */
    private fun finish(r: PcmRecognizer) {
        capturing = false
        listening = false
        token++
        step { r.cancel() }
        held?.release(FocusPurpose.CAPTURE)
    }

    private fun heard(r: PcmRecognizer) {
        finish(r)
        sounds.play(TalkSound.CLOSE)
    }

    private fun fail(problem: AudioProblem) {
        problemFlow.value = problem
        if (!closed) sounds.play(TalkSound.FAILURE, after = speech)
    }

    private fun deliver(t: Long, event: () -> AudioEvent) = poster.post {
        if (t != token || !capturing || closed) return@post
        events(event())
    }
}

/**
 * Chooses the phone or the car port per Talk. The route is read when Talk asks for permission and kept until the
 * capture and reply are over, so a link change in between cannot move a live microphone.
 */
class RoutedAudioPort(
    private val phone: ManagedAudioPort,
    private val car: () -> ManagedAudioPort?,
    private val useCar: () -> Boolean,
    /** Delivers the plain failure when the car was chosen but its audio is gone (see [NoCarAudioPort]). */
    poster: Poster,
    /** Runs what it is given once nothing else of the host's has the microphone; cancelling the job drops it. */
    private val whenFree: (() -> Unit) -> Job? = { open -> open(); null },
) : ManagedAudioPort {
    private val noCar = NoCarAudioPort(poster)
    private var active: ManagedAudioPort = phone

    /** A capture that waits for the microphone. The port stays armed meanwhile. */
    private var waiting: Job? = null

    override var events: (AudioEvent) -> Unit = {}
        set(value) {
            field = value
            phone.events = value
        }

    override val problem: StateFlow<AudioProblem?> get() = active.problem
    override val recognition: RecognitionMode get() = active.recognition
    override val way: String get() = "${if (active === phone) "phone" else "car"}, ${recognition.name.lowercase()}"
    override val captureClosed: Boolean get() = phone.captureClosed && active.captureClosed

    override fun requestPermission() {
        closeCapture()
        active.stopSpeaking()
        // The person was told the car's microphone is in use: never the phone's in its place.
        val chosen = if (useCar()) car() ?: noCar else phone
        chosen.events = events
        active = chosen
        chosen.requestPermission()
    }

    override fun openCapture() {
        val port = active
        waiting = whenFree { port.openCapture() }
    }

    override fun closeCapture() {
        waiting?.cancel()
        active.closeCapture()
    }

    override fun finishUtterance() = active.finishUtterance()

    override fun speak(text: String, voice: String?) = active.speak(text, voice)

    override fun stopSpeaking() = active.stopSpeaking()

    override val fillsWaits: Boolean get() = active.fillsWaits

    override fun startWaiting() = active.startWaiting()

    override fun stopWaiting() = active.stopWaiting()

    override fun onPermissionRevoked() {
        phone.onPermissionRevoked()
        if (active !== phone) active.onPermissionRevoked()
    }

    /** Closes the phone port and the one in use; the owner of the car port closes it too. */
    override fun close() {
        waiting?.cancel()
        phone.close()
        if (active !== phone) active.close()
    }
}
