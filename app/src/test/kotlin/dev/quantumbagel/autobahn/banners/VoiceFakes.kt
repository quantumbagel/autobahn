// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.AudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.ChunkEngine
import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermission
import dev.quantumbagel.autobahn.assistant.android.audio.PcmChunk
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSynthesizer
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInputListener
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSound
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.link.message.AudioConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList

/** A speech engine that finishes only when told to. */
internal class FakeEngine(override val maxInputLength: Int = 4_000) : ChunkEngine {
    override val available = true
    val spoken = mutableListOf<String>()
    var stops = 0
    var closed = false
    private var done: ((Boolean) -> Unit)? = null

    override fun voices() = listOf("offline")

    override fun speakChunk(text: String, voice: String?, first: Boolean, whole: String, onDone: (Boolean) -> Unit): Boolean {
        spoken += text
        done = onDone
        return true
    }

    fun finish(completed: Boolean = true) {
        done.also { done = null }?.invoke(completed)
    }

    override fun stop() {
        stops++
        finish(false)
    }

    override fun shutdown() {
        closed = true
    }
}

internal class FakeSound(var grant: Boolean = true) : AudioFocus {
    val asked = mutableListOf<FocusPurpose>()
    var held = false
    private var lost: (() -> Unit)? = null

    override fun request(purpose: FocusPurpose, onLoss: () -> Unit): Boolean {
        asked += purpose
        lost = onLoss
        held = grant
        return grant
    }

    override fun abandon() {
        held = false
    }

    fun lose() = lost!!.invoke()
}

/** Text as "PCM": its bytes, so a test can say what the car was sent. */
internal object TextAsPcm : PcmSynthesizer {
    override val available = true

    override fun synthesize(text: String, voice: String?): Flow<PcmChunk> = flow {
        emit(PcmChunk.Format(PcmFormat(24_000, 1)))
        text.chunked(40).forEach { emit(PcmChunk.Data(it.toByteArray())) }
    }
}

/** A car that has played everything only once [end] completes. */
internal class FakeCar(var accepts: Boolean = true) : CarSpeaker {
    val end = CompletableDeferred<ReplyOutcome>()
    val played = mutableListOf<String>()
    var stopped = false

    override fun canPlay(source: AudioConfig) = accepts

    override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome {
        played += pcm.toList().joinToString("") { String(it) }
        try {
            return end.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            stopped = true
            throw e
        }
    }
}

internal class VoiceRig(
    var car: FakeCar? = null, val engine: FakeEngine = FakeEngine(), val sound: FakeSound = FakeSound(),
    sounds: TalkSounds = TalkSounds.NONE,
) {
    var offline = true
    val voice = MessageVoice({ if (offline) OfflineVoice("offline", engine, TextAsPcm) else null }, { sound }, { car }, { sounds })
}

/** Talk's sounds, in order, each over only when the test says so. */
internal class FakeSounds : TalkSounds {
    val heard = mutableListOf<String>()
    private var playing: CompletableJob? = null

    override fun play(sound: TalkSound, after: Job?): Job {
        heard += sound.name
        return Job().also { playing = it }
    }

    override suspend fun quiet() {
        heard += "quiet"
        over()
    }

    fun over() {
        playing?.complete()
    }
}

/** A recognizer the test speaks into. */
internal class FakeSpeech(override var mode: RecognitionMode = RecognitionMode.ON_DEVICE) : SpeechInput {
    var starts = 0
    var cancels = 0
    var finished = 0
    var listener: SpeechInputListener? = null

    override fun start(listener: SpeechInputListener) {
        starts++
        this.listener = listener
    }

    override fun finish() {
        finished++
    }

    override fun cancel() {
        cancels++
    }

    val open get() = starts > cancels
}

internal class FakePermission(var granted: Boolean = true, var answer: MicAnswer = MicAnswer.GRANTED) : MicPermission {
    override fun granted() = granted
    override fun request(onResult: (Boolean) -> Unit) = onResult(answer == MicAnswer.GRANTED)
    override fun requestAnswer(onResult: (MicAnswer) -> Unit) = onResult(answer)
}
