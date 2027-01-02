// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.session.AudioResult
import dev.quantumbagel.autobahn.link.session.CarSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream

/** Where the sound of the phone's apps comes from. */
interface PhoneSound {
    /** The connection allowed to hear the phone, or null. Check again before handing over each block. */
    val access: Flow<Int?>
    val allowedGeneration: Int?

    /** What the apps play from now on, as 16-bit PCM in [format], silence included. Closing it gives the sound back to the phone. Null: not now. */
    fun open(format: AudioConfig): InputStream?

    /** The person chose another source in the car, such as the radio. */
    fun onCarTookOver()

    /** For the log: a silent car gives no other hint. */
    fun note(what: String) = Unit
}

/**
 * The sound of the phone's apps in the car, over the same connection as the picture. It asks for the car's speakers when
 * something plays and lets go after [REST_MICROS] of silence, so the radio can come back. The assistant speaks over
 * them, and Android makes them quieter meanwhile. When the car takes its speakers back, it waits until the car gives them again or something new plays.
 */
class CarAppSound(
    private val session: CarSession,
    private val scope: CoroutineScope,
    private val format: AudioConfig?,
    private val phone: PhoneSound?,
    private val speakers: CarSpeakers,
    private val replyPlaying: StateFlow<Boolean>,
) {
    @Volatile
    private var barred = false

    @Volatile
    private var open: InputStream? = null
    private var job: Job? = null

    /** Blocks left out to keep up. For the log. */
    @Volatile
    var leftOut = 0
        private set

    fun start() {
        val f = format?.takeIf { it.bitsPerSample == 16 && it.channels in 1..2 } ?: return
        val source = phone ?: return
        job = scope.launch(Dispatchers.IO) {
            source.access.distinctUntilChanged().onEach {
                // Closing the pipe also wakes a read that can't be interrupted by cancelling the coroutine.
                if (it != session.generation) runCatching { open?.close() }
            }.collectLatest { generation ->
                if (generation == session.generation) coroutineScope {
                    // Keep listening for revocation even while the helper is opening or reading the pipe.
                    launch { capture(f, source) }
                }
            }
        }
    }

    private suspend fun capture(f: AudioConfig, source: PhoneSound) {
        var wait = REOPEN_MILLIS
        while (currentCoroutineContext().isActive && source.allowedGeneration == session.generation) {
            // The helper can start late, or again.
            val stream = source.open(f)
            if (stream != null) {
                wait = REOPEN_MILLIS
                open = stream
                try {
                    stream.use { if (!play(it, f, source)) return }
                } catch (_: IOException) {
                    // It ended. Asked for again below.
                } finally {
                    open = null
                    letGo()
                }
            }
            delay(wait)
            // Each try moves the sound of the phone for a moment.
            wait = (wait * 2).coerceAtMost(MAX_REOPEN_MILLIS)
        }
    }

    /** The car gave or took its speakers. */
    fun onFocusChange(gained: Boolean) {
        if (gained) barred = false
    }

    suspend fun close() {
        val j = job ?: return
        j.cancel()
        // A block comes every 43 ms, also of silence. Only a stuck helper needs the pipe pulled from under it.
        if (withTimeoutOrNull(500) { j.join() } == null) runCatching { open?.close() }
    }

    /** False once the session has ended or lost access. */
    private suspend fun play(stream: InputStream, f: AudioConfig, source: PhoneSound): Boolean {
        val size = CarSpeakers.PIECE_FRAMES * f.channels * 2
        val micros = CarSpeakers.PIECE_FRAMES * 1_000_000L / f.sampleRate
        val rest = REST_MICROS / micros
        val newSound = NEW_SOUND_MICROS / micros
        var noted = 0
        // When the car will have played all it has.
        var playedAt = 0L
        var quiet = 0
        while (currentCoroutineContext().isActive && source.allowedGeneration == session.generation) {
            val block = ByteArray(size)
            runInterruptible {
                // A slow car must not leave the sound behind the picture for the rest of the drive.
                while (stream.available() > size * MAX_BEHIND) stream.readBlock(block)
                stream.readBlock(block)
            }
            if (source.allowedGeneration != session.generation) return false
            quiet = if (block.all { it == 0.toByte() }) quiet + 1 else 0
            if (quiet > newSound) barred = false
            // A reply that began in silence has the speakers to itself. One that began over music is laid over it.
            if (replyPlaying.value && !speakers.held) continue
            if (!speakers.held) {
                if (quiet > 0 || barred) continue
                val granted = try {
                    session.startAudio(lasting = true)
                } catch (e: CancellationException) {
                    // The request may already be on its way to the car.
                    if (!replyPlaying.value) session.stopAudio()
                    throw e
                }
                if (!granted) {
                    barred = true
                    source.note("the car gave no speakers")
                    continue
                }
                speakers.micros = System.nanoTime() / 1_000
                source.note("the car plays the apps' sound")
                speakers.held = true
            }
            // After a hiccup several blocks come at once. Sent like that, the sound would stay behind the picture from then on.
            val now = System.nanoTime() / 1_000
            playedAt = maxOf(playedAt, now)
            if (playedAt - now > MAX_AHEAD_MICROS) {
                leftOut++
                continue
            }
            speakers.mixInto(block)
            if (source.allowedGeneration != session.generation) return false
            when (session.offerAudio(block, speakers.micros)) {
                AudioResult.Sent -> {
                    speakers.micros += micros
                    playedAt += micros
                    if (++noted in NOTED) source.note("${session.soundSoFar}")
                    if (quiet > rest && !replyPlaying.value) {
                        letGo()
                        source.note("the apps are quiet")
                    }
                }
                AudioResult.NotStarted -> {
                    speakers.held = false
                    barred = true
                    source.note("the car took its speakers back")
                    if (source.allowedGeneration == session.generation) source.onCarTookOver()
                }
                AudioResult.SessionEnded -> return false
            }
        }
        return false
    }

    private fun letGo() {
        if (!speakers.held) return
        speakers.held = false
        if (!replyPlaying.value) session.stopAudio()
    }

    private fun InputStream.readBlock(into: ByteArray) {
        if (readNBytes(into, 0, into.size) < into.size) throw IOException("the phone's sound ended")
    }

    private companion object {
        const val MAX_BEHIND = 4

        /** Two blocks. The car's own buffer gets over that much without a gap. */
        const val MAX_AHEAD_MICROS = 90_000L
        val NOTED = setOf(5, 25, 100, 500, 3_000)

        /** Longer than the gap between two songs. */
        const val REST_MICROS = 5_000_000L
        const val NEW_SOUND_MICROS = 1_000_000L
        const val REOPEN_MILLIS = 2_000L
        const val MAX_REOPEN_MILLIS = 60_000L
    }
}
