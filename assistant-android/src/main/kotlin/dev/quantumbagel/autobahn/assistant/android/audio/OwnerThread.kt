// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** Returns once everything posted here before has run, such as the `cancel` that closes a recognizer's microphone. */
suspend fun Poster.caughtUp(): Unit = suspendCancellableCoroutine { c -> post { c.resume(Unit) } }

/**
 * The thread rule for the platform's speech classes. `SpeechRecognizer` must be used only from the application's main
 * thread (it throws otherwise), and `TextToSpeech` is driven from there too. These wrappers take any caller (the
 * session's serialized dispatcher) and hand **every** call to [owner] (the main looper in the app), in order. Each call
 * runs guarded on the owner thread: a platform exception is reported through [failed] and never escapes into the main
 * looper (where it would kill the process). A `start` that throws is answered with an error (a `SecurityException`, the
 * permission gone, as [SpeechError.PERMISSION]), so the port releases.
 * Availability queries ([SpeechInput.mode], [SpeechOutput.available], [SpeechOutput.voices]) are read directly; the
 * platform allows those on any thread.
 *
 * **Generations.** A `start` (or `speak`) waits in the owner's queue until the owner runs it. If a `cancel` (or `stop`)
 * was asked for after it, it is skipped there: a microphone that was closed, or a reply that was stopped, before the
 * main thread got to it is never opened or spoken at all.
 */
class OwnerThreadSpeechInput(
    private val inner: SpeechInput,
    private val owner: Poster,
    private val failed: (String, Throwable) -> Unit = { _, _ -> },
) : SpeechInput {
    private val cancels = AtomicLong()

    override val mode: RecognitionMode get() = inner.mode

    override fun start(listener: SpeechInputListener) {
        val at = cancels.get()
        owner.post {
            if (cancels.get() != at) return@post
            guard("start") { inner.start(listener) }?.let { listener.onError(startError(it)) }
        }
    }

    override fun finish() = owner.post { guard("finish") { inner.finish() } }

    override fun cancel() {
        cancels.incrementAndGet()
        owner.post { guard("cancel") { inner.cancel() } }
    }

    private inline fun guard(what: String, block: () -> Unit): Exception? = try {
        block()
        null
    } catch (e: Exception) {
        failed(what, e)
        e
    }
}

/** How a recognizer that could not start is reported: a refusal to record is a lost permission. */
internal fun startError(e: Exception): SpeechError =
    if (e is SecurityException) SpeechError.PERMISSION else SpeechError.OTHER

class OwnerThreadSpeechOutput(
    private val inner: SpeechOutput,
    private val owner: Poster,
    private val failed: (String, Throwable) -> Unit = { _, _ -> },
) : SpeechOutput {
    private val stops = AtomicLong()

    override val available: Boolean get() = inner.available

    override fun voices(): List<String> = inner.voices()

    override fun speak(text: String, voice: String?, onHeard: (Int) -> Unit, onDone: () -> Unit) {
        val at = stops.get()
        owner.post {
            // Stopped before it began: never spoken, and its end is still reported (the port drops it by token).
            if (stops.get() != at) return@post onDone()
            // A reply that cannot start must still end, or the indicator would stay on "speaking".
            if (!guard("speak") { inner.speak(text, voice, onHeard, onDone) }) onDone()
        }
    }

    override fun stop() {
        stops.incrementAndGet()
        owner.post { guard("stop") { inner.stop() } }
    }

    override fun shutdown() = owner.post { guard("shutdown") { inner.shutdown() } }

    private inline fun guard(what: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: Exception) {
        failed(what, e)
        false
    }
}

/** The same rule for recognition of supplied (car) audio. */
class OwnerThreadPcmRecognizer(
    private val inner: PcmRecognizer,
    private val owner: Poster,
    private val failed: (String, Throwable) -> Unit = { _, _ -> },
) : PcmRecognizer {
    private val cancels = AtomicLong()

    override val support: SuppliedAudioSupport get() = inner.support

    override val mode: RecognitionMode get() = inner.mode

    override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
        val at = cancels.get()
        owner.post {
            // Cancelled before the main thread got to it: the car microphone is never asked to open.
            if (cancels.get() != at) return@post
            guard("start") { inner.start(audio, format, listener) }?.let { listener.onError(startError(it)) }
        }
    }

    override fun finish() = owner.post { guard("finish") { inner.finish() } }

    override fun cancel() {
        cancels.incrementAndGet()
        owner.post { guard("cancel") { inner.cancel() } }
    }

    private inline fun guard(what: String, block: () -> Unit): Exception? = try {
        block()
        null
    } catch (e: Exception) {
        failed(what, e)
        e
    }
}
