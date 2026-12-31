// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.assistant.voice.ReplyLanguage
import dev.quantumbagel.autobahn.assistant.voice.VoiceChoice
import dev.quantumbagel.autobahn.assistant.voice.VoiceOption
import java.util.Locale
import java.util.UUID

// Thin wrappers over the platform. Everything here is implemented but unverified on a device; the state logic they
// feed (PhoneAudioPort, CarAudioPort) is tested on the JVM with fakes.

/** Runs blocks on the main thread, after the current call returns. */
class MainPoster : Poster {
    private val handler = Handler(Looper.getMainLooper())

    override fun post(block: () -> Unit) {
        handler.post(block)
    }
}

/** Maps a `SpeechRecognizer` error code; null means "no speech" (silence or no match), not a failure. */
object SpeechErrors {
    fun map(code: Int): SpeechError? = when (code) {
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH -> null
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError.PERMISSION
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> SpeechError.NETWORK
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, TOO_MANY_REQUESTS -> SpeechError.BUSY
        SpeechRecognizer.ERROR_SERVER, SERVER_DISCONNECTED -> SpeechError.SERVER
        SpeechRecognizer.ERROR_AUDIO -> SpeechError.AUDIO
        LANGUAGE_NOT_SUPPORTED, LANGUAGE_UNAVAILABLE -> SpeechError.UNAVAILABLE
        else -> SpeechError.OTHER
    }

    // Added in API 31; written as values so the mapping compiles against minSdk 29 without InlinedApi.
    private const val TOO_MANY_REQUESTS = 10
    private const val SERVER_DISCONNECTED = 11
    private const val LANGUAGE_NOT_SUPPORTED = 12
    private const val LANGUAGE_UNAVAILABLE = 13
}

private fun recognitionListener(listener: SpeechInputListener, done: () -> Unit) = object : RecognitionListener {
    override fun onReadyForSpeech(params: Bundle?) = listener.onReady()

    override fun onBeginningOfSpeech() = listener.onSpeechBegin()

    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    /** The recognizer has heard enough, and now makes up its mind. */
    override fun onEndOfSpeech() = listener.onQuiet(true)

    override fun onError(error: Int) {
        done()
        val mapped = SpeechErrors.map(error)
        if (mapped == null) listener.onNoSpeech() else listener.onError(mapped)
    }

    override fun onResults(results: Bundle?) {
        done()
        val guesses = guesses(results)
        if (guesses.isEmpty()) listener.onNoSpeech() else listener.onResult(guesses.first(), guesses.drop(1))
    }

    override fun onPartialResults(partialResults: Bundle?) {
        guesses(partialResults).firstOrNull()?.let(listener::onHearing)
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

/** What was heard, the recognizer's first choice first. Empty where that is nothing: another guess is no better then. */
private fun guesses(results: Bundle?): List<String> =
    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filterNotNull()
        .takeIf { !it.firstOrNull().isNullOrBlank() }.orEmpty().filter { it.isNotBlank() }

/** For the recognizer of [mode], which decides what it may be told ([SpeechPreferences.namesFor]). */
internal fun recognizeIntent(context: Context, wanted: SpeechPreferences, mode: RecognitionMode): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        wanted.language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, GUESSES)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        // A recognizer puts stars in place of words it finds offensive, unless it is told not to.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        val names = wanted.namesFor(mode)
        if (names.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names))
        }
    }

private const val GUESSES = 5

/**
 * Recognition of PCM16 read from [source], which stays open until the recognizer is done, instead of a microphone. It goes on
 * through pauses, and ends with the audio.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun suppliedAudioIntent(
    context: Context, source: ParcelFileDescriptor, format: PcmFormat, wanted: SpeechPreferences, mode: RecognitionMode,
): Intent =
    recognizeIntent(context, wanted, mode).apply {
        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, format.channels)
        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, format.sampleRate)
        putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
    }

/**
 * Platform `SpeechRecognizer`, one instance per utterance. **Main thread only**: the platform throws on any other
 * thread, so the app wraps it in [OwnerThreadSpeechInput] with [MainPoster] (the platform does that in
 * `AndroidAssistantPlatform`). Created and destroyed on the main thread. With [onDevice] it is the platform's
 * on-device recognizer (Android 12+, when the phone has one); otherwise the installed recognition service with
 * "prefer offline" set, which that service may or may not honour. The platform puts the two behind a
 * [FallbackSpeechInput], so an on-device recognizer that lacks the language falls back to the service.
 *
 * A new recognizer per utterance (rather than one reused) on purpose: destroying it on every end of an utterance is what
 * guarantees the recognizer's binding and microphone are released on every release path; reuse would save some
 * Talk-to-microphone time and is **deferred** until that time is measured on hardware.
 */
class AndroidSpeechInput(
    private val context: Context,
    private val onDevice: Boolean,
    private val wanted: () -> SpeechPreferences = { SpeechPreferences.NONE },
) : SpeechInput {
    private var recognizer: SpeechRecognizer? = null

    override val mode: RecognitionMode
        get() = when {
            onDevice -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                RecognitionMode.ON_DEVICE
            } else {
                RecognitionMode.UNAVAILABLE
            }

            SpeechRecognizer.isRecognitionAvailable(context) -> RecognitionMode.RECOGNIZER_SERVICE
            else -> RecognitionMode.UNAVAILABLE
        }

    override fun start(listener: SpeechInputListener) {
        cancel()
        val r = if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = r
        r.setRecognitionListener(recognitionListener(listener) { release(r) })
        r.startListening(recognizeIntent(
            context, wanted(), if (onDevice) RecognitionMode.ON_DEVICE else RecognitionMode.RECOGNIZER_SERVICE,
        ))
        // A recognizer ends at a pause by itself. One that never does must not keep the microphone.
        Handler(Looper.getMainLooper()).postDelayed({
            if (recognizer === r) {
                cancel()
                listener.onError(SpeechError.TIMED_OUT)
            }
        }, LONGEST_MS)
    }

    override fun finish() {
        recognizer?.stopListening()
    }

    override fun cancel() {
        val r = recognizer ?: return
        // Release completes even if cancel() throws: destroy() closes the binding and the microphone.
        try {
            r.cancel()
        } finally {
            release(r)
        }
    }

    private fun release(r: SpeechRecognizer) {
        if (recognizer === r) recognizer = null
        // destroy() from inside a callback is allowed; posted so it runs after the callback returns.
        Handler(Looper.getMainLooper()).post { runCatching { r.destroy() } }
    }

    private companion object {
        const val LONGEST_MS = 60_000L
    }
}

/**
 * Platform `TextToSpeech`, created when the assistant is switched on and shut down with it. Driven from the main thread
 * through [OwnerThreadSpeechOutput] over a [ChunkedSpeechOutput] (a reply longer than
 * `TextToSpeech.getMaxSpeechInputLength()` is spoken in parts); its completion callbacks (binder threads) go through
 * [poster]. A reply is read by a voice of its own language ([ReplyLanguage]): the configured one where it speaks that,
 * otherwise the engine's own for it. That holds for the phone and, through [synthesizeToFile], for the car.
 */
class AndroidSpeechOutput(
    context: Context,
    private val poster: Poster,
    /** Only voices that are installed and need no network, whatever language a text is in: it must not leave the phone. */
    private val offlineOnly: Boolean = false,
    /** Heard as an alarm is: at its volume, and from Android 17 on the only sound of an app that isn't on the screen. */
    private val alarm: Boolean = false,
) : ChunkEngine, SynthesisEngine {
    @Volatile
    private var ready = false
    private val pending = HashMap<String, (Boolean) -> Unit>()

    /** The reply the engine's voice was last chosen for: the sentences of one reply are read by one voice, asked for once. */
    private var chosenFor: Pair<String?, String>? = null
    private val context = context.applicationContext

    /** What was asked for while the engine is connected again. Null while it isn't. */
    private var waiting: LinkedHashMap<String, (String) -> Boolean>? = null

    @Volatile
    private var engine: TextToSpeech = connect { ready = it }

    private fun connect(done: (Boolean) -> Unit): TextToSpeech = TextToSpeech(context) { done(it == TextToSpeech.SUCCESS) }.also(::prepare)

    private fun prepare(engine: TextToSpeech) {
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(if (alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) = finished(utteranceId, true)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finished(utteranceId, false)

            override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId, false)

            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId, false)
        })
    }

    /** Also with an engine that was installed, or came back, after Autobahn started. */
    override val available: Boolean get() = ready || runCatching { engine.engines.isNotEmpty() }.getOrDefault(false)

    override val maxInputLength: Int get() = TextToSpeech.getMaxSpeechInputLength()

    override fun voices(): List<String> =
        runCatching { engine.voices.orEmpty().map { it.name }.sorted() }.getOrDefault(emptyList())

    override fun speakChunk(text: String, voice: String?, first: Boolean, whole: String, onDone: (Boolean) -> Unit): Boolean {
        val queue = if (first) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        return ask(onDone) { id -> applyVoice(voice, whole) && engine.speak(text, queue, null, id) == TextToSpeech.SUCCESS }
    }

    /**
     * Android doesn't bring an engine back that went away, such as one that was updated, and says so only by refusing. Without a new
     * connection the assistant would be silent until Autobahn starts again. What was refused is then asked for once more.
     */
    private fun ask(onDone: (Boolean) -> Unit, block: (id: String) -> Boolean): Boolean {
        val id = UUID.randomUUID().toString()
        synchronized(pending) {
            pending[id] = onDone
            waiting?.let { return true.also { _ -> it[id] = block } }
        }
        if (block(id)) return true
        // Null only without a connection. An engine that is there has refused for a reason.
        if (runCatching { engine.voices }.getOrNull() != null) {
            synchronized(pending) { pending.remove(id) }
            return false
        }
        synchronized(pending) { waiting = linkedMapOf(id to block) }
        chosenFor = null
        runCatching { engine.shutdown() }
        engine = connect { connected ->
            ready = connected
            poster.post {
                synchronized(pending) { waiting.orEmpty().also { waiting = null } }.forEach { (id, again) -> if (!again(id)) finished(id, false) }
            }
        }
        return true
    }

    /**
     * Synthesizes [text] into [file] (a real file: the engine writes the WAV header last, once the length is known, so
     * only a completed file has a valid header). [onDone] says whether it completed. False: refused at once.
     */
    override fun synthesizeToFile(
        text: String, voice: String?, file: java.io.File, whole: String, onDone: (Boolean) -> Unit,
    ): Boolean {
        return ask(onDone) { id -> applyVoice(voice, whole) && engine.synthesizeToFile(text, Bundle(), file, id) == TextToSpeech.SUCCESS }
    }

    /** False when nothing may read it: [offlineOnly], and no such voice took. The phone's calls and the car's come from two threads. */
    @Synchronized
    private fun applyVoice(chosen: String?, text: String): Boolean {
        if (chosenFor == chosen to text) return true
        chosenFor = null
        return chooseVoice(chosen, text).also { if (it) chosenFor = chosen to text }
    }

    private fun chooseVoice(chosen: String?, text: String): Boolean {
        val phone = LocaleList.getDefault()
        val language = ReplyLanguage.of(text, List(phone.size()) { phone[it] })
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val options = voices.map { VoiceOption(it.name, it.locale, it.offline) }
        if (offlineOnly) {
            val own = VoiceChoice.offline(chosen, language, options)
            val voice = voices.firstOrNull { it.name == own } ?: return false
            return engine.setVoice(voice) == TextToSpeech.SUCCESS && engine.voice == voice
        }
        val name = VoiceChoice.pick(chosen, language, options)
        val voice = voices.firstOrNull { it.name == name }
        if (voice != null) {
            engine.voice = voice
        } else if (engine.isLanguageAvailable(language) >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = language
        } else {
            // No voice for that language: the person's own choice reads it as well as it can.
            voices.firstOrNull { it.name == chosen }?.let { engine.voice = it }
        }
        return true
    }

    /** The name of an installed voice for [language] that needs no network, or null. */
    fun offlineVoice(language: Locale): String? = VoiceChoice.offline(
        null, language, runCatching { engine.voices }.getOrNull().orEmpty().map { VoiceOption(it.name, it.locale, it.offline) },
    )

    private val Voice.offline: Boolean
        get() = !isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features

    override fun stop() {
        synchronized(pending) { waiting?.keys?.toList().orEmpty().also { waiting?.clear() } }.forEach { finished(it, false) }
        engine.stop()
    }

    override fun shutdown() {
        engine.stop()
        engine.shutdown()
    }

    private fun finished(id: String?, completed: Boolean) {
        val done = synchronized(pending) { id?.let { pending.remove(it) } } ?: return
        poster.post { done(completed) }
    }
}

/**
 * Audio focus. `AudioManager` focus calls are binder calls the platform allows from any thread, and [request] must answer
 * synchronously, so they run on the caller's (the session's) thread; the change listener is pinned to the main looper.
 */
class AndroidAudioFocus(context: Context, /** As [AndroidSpeechOutput]'s. */ private val alarm: Boolean = false) : AudioFocus {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    override fun request(purpose: FocusPurpose, onLoss: () -> Unit): Boolean {
        abandon()
        val gain = when (purpose) {
            FocusPurpose.CAPTURE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            FocusPurpose.SPEECH -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        val r = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            // Delivered on the main looper; the port hands it to the session's dispatcher.
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLoss()
            }, Handler(Looper.getMainLooper()))
            .build()
        val granted = manager.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) request = r
        return granted
    }

    override fun abandon() {
        request?.let { manager.abandonAudioFocusRequest(it) }
        request = null
    }
}

/** RECORD_AUDIO through the app's [requester]; without one (the car surface) the answer is "ask on the phone". */
class AndroidMicPermission(
    private val context: Context,
    private val requester: () -> MicPermissionRequester?,
    private val onNeedsPhone: () -> Unit = {},
) : MicPermission {
    override fun granted(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    override fun request(onResult: (Boolean) -> Unit) = requestAnswer { onResult(it == MicAnswer.GRANTED) }

    /**
     * The prompt is an Activity call: always made on the main thread. With no phone Activity in front no prompt can be shown: the
     * answer is [MicAnswer.NEEDS_PHONE], so Talk says where to allow it instead of "denied". A requester that throws is a refusal.
     */
    override fun requestAnswer(onResult: (MicAnswer) -> Unit) {
        Handler(Looper.getMainLooper()).post {
            val r = requester()
            if (r == null) {
                onNeedsPhone()
                onResult(MicAnswer.NEEDS_PHONE)
            } else {
                try {
                    r.request { granted -> onResult(if (granted) MicAnswer.GRANTED else MicAnswer.DENIED) }
                } catch (e: RuntimeException) {
                    onResult(MicAnswer.DENIED)
                }
            }
        }
    }
}

/**
 * The platform side of recognizing car microphone PCM: a `ParcelFileDescriptor` pipe whose read end goes into the
 * intent as `RecognizerIntent.EXTRA_AUDIO_SOURCE` (Android 13, API 33, and later; the platform builds this class only
 * there). [PipedPcmRecognizer] chooses the recognizer and keeps the read end open until it is done. Main thread only.
 *
 * **Implemented but unverified**: whether a given recognizer honours a supplied source must be checked on each device.
 * Autobahn never opens the phone microphone itself for a car Talk, but a recognizer that ignores the extra may record
 * from the phone microphone on its own; the README's on-device check says how to see that.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class AndroidSuppliedAudio(
    private val context: Context,
    private val wanted: () -> SpeechPreferences = { SpeechPreferences.NONE },
) : SuppliedAudioPlatform {
    override fun has(mode: RecognitionMode): Boolean = when (mode) {
        RecognitionMode.ON_DEVICE -> SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        RecognitionMode.RECOGNIZER_SERVICE -> SpeechRecognizer.isRecognitionAvailable(context)
        RecognitionMode.UNAVAILABLE -> false
    }

    override fun pipe(): AudioPipe = PfdPipe(ParcelFileDescriptor.createPipe())

    override fun listen(mode: RecognitionMode, pipe: AudioPipe, format: PcmFormat, listener: SegmentListener): Listening {
        val r = if (mode == RecognitionMode.ON_DEVICE) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
        r.setRecognitionListener(object : RecognitionListener by recognitionListener(listener, {}) {
            override fun onEndOfSpeech() = listener.onSpeechEnd()
            override fun onSegmentResults(segmentResults: Bundle) =
                guesses(segmentResults).let { listener.onSegment(it.firstOrNull().orEmpty(), it.drop(1)) }

            override fun onEndOfSegmentedSession() = listener.onSessionEnd()
        })
        try {
            r.startListening(suppliedAudioIntent(context, (pipe as PfdPipe).read, format, wanted(), mode))
        } catch (e: RuntimeException) {
            r.destroy()
            throw e
        }
        return Listening {
            try {
                r.cancel()
            } finally {
                // The platform hands the descriptor over from a message of its own on this thread, after startListening.
                // Posted behind it, so the read end is not closed under a start that is still queued.
                Handler(Looper.getMainLooper()).post {
                    runCatching { r.destroy() }
                    pipe.closeRead()
                }
            }
        }
    }

    /** A platform pipe; each end is closed once, from whichever thread gets there first. */
    private class PfdPipe(fds: Array<ParcelFileDescriptor>) : AudioPipe {
        val read: ParcelFileDescriptor = fds[0]
        private val writeFd: ParcelFileDescriptor = fds[1]
        override val write: java.io.OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(writeFd)
        private val waiting = java.io.FileInputStream(read.fileDescriptor)
        private val readClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        private val writeClosed = java.util.concurrent.atomic.AtomicBoolean(false)

        override fun unread(): Int = try {
            waiting.available()
        } catch (_: java.io.IOException) {
            0
        }

        override fun closeRead() {
            if (readClosed.compareAndSet(false, true)) runCatching { read.close() }
        }

        override fun closeWrite() {
            if (writeClosed.compareAndSet(false, true)) runCatching { write.close() }
        }
    }
}
