// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.AudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.ChunkEngine
import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.PcmChunk
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSynthesizer
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechChunks
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSound
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.car.audio.InterruptReason
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.link.message.AudioConfig
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How reading something aloud ended. */
internal enum class Spoken {
    DONE,

    /** Stopped, or something else took the sound: Talk, a call, another app. */
    STOPPED,
    NO_VOICE,

    /** Android keeps the sound for something else, a call above all, or Talk did not fall silent. */
    SOUND_BUSY,

    /** The car did not take the sound, or went away. */
    CAR_REFUSED,
    FAILED,
}

/** The car's speakers: `CarProjection` in the app, a fake in tests. */
internal interface CarSpeaker {
    fun canPlay(source: AudioConfig): Boolean

    /** Returns when the car has played [pcm], or why it did not. Cancelling stops it. */
    suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome
}

/** A speech engine with a voice that works offline, for one reading: a message never goes to a network voice. */
internal class OfflineVoice(val name: String, val engine: ChunkEngine, val files: PcmSynthesizer)

/**
 * Reads text aloud where the person listens: through [car] while there is one, on this device otherwise. The engine
 * and the car's side are the ones the assistant's replies use. Other sound is asked to go quieter, and losing the sound
 * ends the reading. Main thread.
 */
internal class MessageVoice(
    private val open: suspend () -> OfflineVoice?,
    private val focus: () -> AudioFocus,
    private val car: () -> CarSpeaker?,
    private val sounds: () -> TalkSounds = { TalkSounds.NONE },
) {
    /** [opening] is heard first. [still] is asked again once the engine is ready, which can take seconds. */
    suspend fun speak(text: String, opening: TalkSound? = null, still: () -> Boolean = { true }): Spoken {
        val voice = open() ?: return Spoken.NO_VOICE
        val focus = focus()
        try {
            if (!still()) return Spoken.STOPPED
            val lost = CompletableDeferred<Unit>()
            if (!focus.request(FocusPurpose.SPEECH) { lost.complete(Unit) }) return Spoken.SOUND_BUSY
            return coroutineScope {
                val reading = async {
                    val sound = opening?.let { sounds().play(it) }
                    try {
                        sound?.join()
                    } finally {
                        sound?.cancel()
                    }
                    // The microphone's closing sound may still play: on the car's channel the later one would cut the other off.
                    if (sound == null) sounds().quiet()
                    withTimeoutOrNull(LONGEST_MS) {
                        if (!still()) return@withTimeoutOrNull Spoken.STOPPED
                        car()?.let { play(it, voice, text) } ?: speakHere(voice, text, still)
                    } ?: Spoken.FAILED
                }
                select {
                    reading.onAwait { it }
                    lost.onAwait {
                        reading.cancelAndJoin()
                        Spoken.STOPPED
                    }
                }
            }
        } finally {
            focus.abandon()
            voice.engine.shutdown()
        }
    }

    private suspend fun speakHere(voice: OfflineVoice, text: String, still: () -> Boolean): Spoken {
        for (part in SpeechChunks.split(text, voice.engine.maxInputLength.coerceAtLeast(1))) {
            if (!still()) return Spoken.STOPPED
            val spoken = suspendCancellableCoroutine { waiting ->
                waiting.invokeOnCancellation { voice.engine.stop() }
                val accepted = voice.engine.speakChunk(part, voice.name, first = true) { completed ->
                    if (waiting.isActive) waiting.resume(completed)
                }
                if (!accepted && waiting.isActive) waiting.resume(false)
            }
            if (!spoken) return Spoken.FAILED
        }
        return Spoken.DONE
    }

    private suspend fun play(car: CarSpeaker, voice: OfflineVoice, text: String): Spoken = coroutineScope {
        val chunks = voice.files.synthesize(text, voice.name).produceIn(this)
        try {
            val format = (chunks.receiveCatching().getOrNull() as? PcmChunk.Format)?.format
                ?: return@coroutineScope Spoken.FAILED
            val source = AudioConfig(format.sampleRate, format.bitsPerSample, format.channels)
            if (!car.canPlay(source)) return@coroutineScope Spoken.CAR_REFUSED
            val pcm = chunks.consumeAsFlow().mapNotNull { (it as? PcmChunk.Data)?.bytes }
            when (val end = car.play(pcm, source)) {
                is ReplyOutcome.Completed -> Spoken.DONE
                is ReplyOutcome.Interrupted ->
                    if (end.reason == InterruptReason.SESSION_ENDED) Spoken.CAR_REFUSED else Spoken.STOPPED

                ReplyOutcome.Refused, ReplyOutcome.NoSession -> Spoken.CAR_REFUSED
            }
        } finally {
            chunks.cancel()
        }
    }

    private companion object {
        /** Longer than [BannerPolicy.MAX_SPOKEN] takes at a slow voice. An engine that never answers ends here. */
        const val LONGEST_MS = 180_000L
    }
}

/** What Talk is doing, as far as sound goes. */
internal enum class TalkActivity {
    NONE,

    /** Working on something said, whose answer may be spoken. */
    WORKING,

    /** Its microphone is open or it speaks. */
    AUDIBLE,
}

/**
 * One voice at a time: what the person started last has the turn, Talk, a message being read or a reply being said. It is
 * the one owner of the microphone too: Talk asks for it with [giveWay] before it listens, and [take] has Talk close its own
 * with [quietTalk] first, so the one before has always closed it when the next one opens it. What nobody started waits for
 * all of them ([whenFree]). Main thread.
 */
internal class VoiceTurn(
    private val talk: Flow<TalkActivity>,
    /** Stops Talk if it listens, works or speaks; returns once its microphone is closed. */
    private val quietTalk: suspend () -> Unit,
) {
    private val turn = MutableStateFlow<Job?>(null)
    private var holder by turn::value

    /** Held from the start of a turn until nothing of it is heard and its microphone is closed. */
    private val sounding = Mutex()

    /** Silences whatever has the turn: the phone rings. */
    fun yield() {
        holder?.cancel()
    }

    /** [yield] to Talk, which opens the microphone next: returns once it is closed here. */
    suspend fun giveWay() {
        holder?.cancel()
        sounding.withLock {}
    }

    /**
     * [take] for what nobody asked for just now. It interrupts nothing: it waits up to [patienceMs] until Talk is done, also with
     * what it works on, nobody else has the turn, and [calls] says no. [busy] when that took longer.
     */
    suspend fun <T : Any> whenFree(patienceMs: Long, calls: Flow<Boolean>, busy: T, block: suspend () -> T): T? {
        do {
            withTimeoutOrNull(patienceMs) {
                combine(talk, turn, calls) { t, other, call -> t == TalkActivity.NONE && other == null && !call }.first { it }
            } ?: return busy
        } while (holder != null)
        return take(busy, block, interrupts = false)
    }

    /** Runs [block] with everything else quiet: [busy] when Talk does not fall silent, null when the turn was taken. */
    suspend fun <T : Any> take(busy: T, block: suspend () -> T): T? = take(busy, block, interrupts = true)

    private suspend fun <T : Any> take(busy: T, block: suspend () -> T, interrupts: Boolean): T? = coroutineScope {
        val work = async(start = CoroutineStart.LAZY) {
            // Talk may have been pressed since: then it goes first.
            if (!interrupts && talk.first() != TalkActivity.NONE) return@async busy
            if (interrupts) withTimeoutOrNull(QUIET_MS) {
                // Asked even if nothing shows yet: Talk may have been pressed or closed a moment ago.
                quietTalk()
                talk.first { it == TalkActivity.NONE }
            } ?: return@async busy
            val yielding = launch {
                talk.first { it == TalkActivity.AUDIBLE }
                this@async.cancel()
            }
            try {
                block()
            } finally {
                yielding.cancel()
            }
        }
        holder?.cancel()
        holder = work
        try {
            sounding.withLock {
                try {
                    work.await()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } finally {
                    withContext(NonCancellable) { work.cancelAndJoin() }
                }
            }
        } finally {
            // A turn that never started must not keep its scope waiting.
            work.cancel()
            if (holder === work) holder = null
        }
    }

    private companion object {
        const val QUIET_MS = 2_000L
    }
}
