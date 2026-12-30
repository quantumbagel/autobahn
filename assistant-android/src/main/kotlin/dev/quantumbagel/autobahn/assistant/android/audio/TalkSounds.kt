// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.system.measureTimeMillis

/** What Talk, and a reply by voice, say without words, for a person who is not looking at the screen. */
enum class TalkSound {
    /** The microphone opens as this ends. */
    OPEN,

    /** The microphone is closed. */
    CLOSE,

    /** Talk could not listen, or the voice conversation broke off. */
    FAILURE,

    /** Work goes on. The only one that repeats: it plays until it is replaced or cancelled. */
    WORKING,

    /** Autobahn says something by itself after this. */
    NOTICE,

    /** The same, for a timer that is up: it wants to be heard over music and talk. */
    RING,
}

/** The sounds themselves, computed: Autobahn ships no audio files. Pure; PCM in [LIVE_REPLY]'s format. */
internal object TalkTones {
    /** [hertz] 0 is silence. */
    private class Note(val hertz: Double, val millis: Int, val peak: Double = PEAK)

    /**
     * Up for open, down for close, low and longer for a failure: told apart without having learned them. One soft note for
     * work, with a long pause after it, and silence first, in which it can still be called off. Three notes for a notice.
     */
    private fun notes(sound: TalkSound): List<Note> = when (sound) {
        TalkSound.OPEN -> listOf(Note(660.0, 60), Note(880.0, 70))
        TalkSound.CLOSE -> listOf(Note(880.0, 60), Note(660.0, 70))
        TalkSound.FAILURE -> listOf(Note(330.0, 130), Note(262.0, 170))
        TalkSound.WORKING -> listOf(Note(0.0, 60), Note(440.0, 90, SOFT), Note(0.0, 1_850))
        TalkSound.NOTICE -> listOf(Note(660.0, 90), Note(784.0, 90), Note(988.0, 160))
        TalkSound.RING -> List(2) { listOf(Note(988.0, 120, LOUD), Note(0.0, 40), Note(1_319.0, 160, LOUD), Note(0.0, 160)) }.flatten()
    }

    fun millis(sound: TalkSound): Int = notes(sound).sumOf { it.millis }

    fun pcm(sound: TalkSound): ByteArray {
        val samples = notes(sound).flatMap { note ->
            val count = LIVE_REPLY.sampleRate * note.millis / 1_000
            val edge = LIVE_REPLY.sampleRate * EDGE_MS / 1_000
            List(count) { i ->
                // Every note fades in and out, or it would click.
                val level = min(1.0, min(i, count - 1 - i).toDouble() / edge)
                (sin(2 * PI * note.hertz * i / LIVE_REPLY.sampleRate) * level * note.peak).roundToInt()
            }
        }
        return ByteArray(samples.size * 2) { i -> (samples[i / 2] shr (i % 2 * 8)).toByte() }
    }

    private const val EDGE_MS = 8

    /** A quarter of full scale: audible beside speech, never louder than it. */
    private const val PEAK = 8_000.0

    /** For one that somebody waits for. */
    private const val LOUD = 14_000.0

    /** For a sound that comes again and again. */
    private const val SOFT = 2_500.0
}

/**
 * The one owner of these sounds. Talk's ports, a voice conversation and a dictated reply all play theirs through it, one at
 * a time whichever route they take, and whatever speaks [quiet]s it first, so a sound is never in the middle of a reply or
 * a message. A sound that cannot be played (no session, focus refused) is skipped: it never holds up or fails anything.
 * Callable from any thread.
 */
interface TalkSounds {
    /** The person wants them, and no phone rings. */
    val on: Boolean get() = true

    /**
     * Plays [sound] once [after] (a reply being stopped on the same channel) is over, in place of a sound still
     * playing. The result is over when it was heard, failed or was replaced, and at the latest after [LONGEST_MS], except for
     * [TalkSound.WORKING]. Null,
     * and nothing plays, while the sounds are off, and for a closing sound while an opening one plays: something else
     * listens already.
     */
    fun play(sound: TalkSound, after: Job? = null): Job?

    /** Ends a sound still playing, so that speech can have the channel. */
    suspend fun quiet()

    companion object {
        /** A route that has no sounds. */
        val NONE: TalkSounds = object : TalkSounds {
            override val on = false
            override fun play(sound: TalkSound, after: Job?): Job? = null
            override suspend fun quiet() = Unit
        }

        /** Longest a sound may hold up what comes after it: a car's answer can be slow, or not come. */
        const val LONGEST_MS: Long = 1_200
    }
}

/** The sound that plays now, on whichever route. Also the lock for it. */
internal class SoundOrder {
    var current: Job? = null
    var sound: TalkSound? = null
}

/**
 * [TalkSounds] on one route: the phone's own output, or the car's reply channel, the same [LiveOutput]s a reply uses. Every
 * route shares the [order]. [wanted] is the person's setting, and that no phone rings, read for every sound.
 */
internal class RouteSounds(
    private val scope: CoroutineScope,
    private val wanted: () -> Boolean,
    private val order: SoundOrder = SoundOrder(),
    private val output: () -> LiveOutput,
) : TalkSounds {
    override val on: Boolean get() = wanted()

    override fun play(sound: TalkSound, after: Job?): Job? = synchronized(order) {
        val before = order.current
        if (!on || (sound == TalkSound.CLOSE && order.sound == TalkSound.OPEN && before?.isActive == true)) return null
        val job = scope.launch {
            try {
                withTimeoutOrNull(if (sound == TalkSound.WORKING) Long.MAX_VALUE else TalkSounds.LONGEST_MS) {
                    before?.cancelAndJoin()
                    after?.join()
                    sounded(sound)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The state it stands for is on the screen too.
            }
        }
        order.current = job
        order.sound = sound
        job
    }

    override suspend fun quiet() {
        val playing = synchronized(order) { order.current.also { order.current = null } }
        playing?.cancelAndJoin()
    }

    private suspend fun sounded(sound: TalkSound) {
        val device = output()
        var drained = false
        try {
            device.start()
            val pcm = TalkTones.pcm(sound)
            // In one piece for as long as it lasts: the car asks its own music to go quieter for every new one. Handed over as
            // it is heard, so that nothing of it is left to play once it ends.
            while (sound == TalkSound.WORKING) for (at in pcm.indices step PIECE) {
                val piece = pcm.copyOfRange(at, minOf(at + PIECE, pcm.size))
                val took = measureTimeMillis { device.write(piece) }
                delay(piece.size / BYTES_PER_MS - took)
            }
            device.write(pcm)
            device.drain()
            drained = true
        } finally {
            device.release(drained)
        }
    }

    private companion object {
        val BYTES_PER_MS = LIVE_REPLY.sampleRate * 2L / 1_000

        /** 200 ms: the note is in the first one, so nothing can come between its parts. */
        val PIECE = (BYTES_PER_MS * 200).toInt()
    }
}

/**
 * [TalkSound.WORKING] for a port, under the port's own focus. Whoever takes the sound from it, a call or music that begins,
 * keeps it until the person talks again.
 */
internal class WaitingSound(private val sounds: TalkSounds, private val held: FocusHold?) {
    private var playing: Job? = null
    private var lost = false

    val wanted: Boolean get() = sounds.on && !lost

    /** [after]: a reply being stopped on the same channel. [post] hands over to the port's thread. */
    fun start(post: Poster, after: Job? = null) {
        if (playing != null) return
        if (held?.take(FocusPurpose.SPEECH) { post.post { if (playing != null) taken() } } == false) return taken()
        playing = sounds.play(TalkSound.WORKING, after)
        if (playing == null) held?.release(FocusPurpose.SPEECH)
    }

    fun stop() {
        val sound = playing ?: return
        playing = null
        sound.cancel()
        held?.release(FocusPurpose.SPEECH)
    }

    fun taken() {
        lost = true
        stop()
    }

    fun again() {
        lost = false
    }
}

/** The one [AudioFocus] a port holds, for the purpose it was taken. A step that throws is a refusal and is reported. */
internal class FocusHold(private val focus: AudioFocus, private val failed: () -> Unit) {
    private var held: FocusPurpose? = null

    fun take(purpose: FocusPurpose, onLoss: () -> Unit): Boolean {
        drop()
        val granted = try {
            focus.request(purpose, onLoss)
        } catch (e: Exception) {
            failed()
            false
        }
        if (granted) held = purpose
        return granted
    }

    fun release(purpose: FocusPurpose) {
        if (held == purpose) drop()
    }

    /** Gives back whatever is held, also after it was lost. */
    fun drop() {
        if (held == null) return
        held = null
        try {
            focus.abandon()
        } catch (e: Exception) {
            failed()
        }
    }
}
