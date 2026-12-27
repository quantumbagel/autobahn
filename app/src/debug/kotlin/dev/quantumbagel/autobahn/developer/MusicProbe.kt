// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.link.message.AudioConfig
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Keep capture in the service's scope, not the longer-lived car session that collects the audio. */
internal class MusicProbe {
    var bytes = 0L
        private set
    var peak = 0
        private set
    var dropped = 0
        private set
    val hasSignal get() = peak >= 32 // Ignore near-zero PCM, including conversion dither.

    private fun measure(block: ByteArray) {
        require(block.size % 4 == 0)
        bytes += block.size
        for (i in block.indices step 2) {
            val sample = (block[i].toInt() and 255) or (block[i + 1].toInt() shl 8)
            peak = maxOf(peak, abs(sample))
        }
    }

    suspend fun run(
        source: Flow<ByteArray>,
        send: (suspend (Flow<ByteArray>) -> ReplyOutcome)?,
    ): ReplyOutcome? = coroutineScope {
        if (send == null) {
            source.collect { measure(it) }
            return@coroutineScope null
        }
        // Do not take the receiver's audio focus when the app only supplies silence. Keep at most 60 ms queued.
        val queue = Channel<ByteArray>(3)
        var outcome: ReplyOutcome? = null
        var receiver: kotlinx.coroutines.Job? = null
        try {
            source.collect { block ->
                measure(block)
                if (!hasSignal) return@collect
                if (receiver == null) receiver = launch {
                    outcome = send(queue.receiveAsFlow())
                    queue.close()
                }
                val offered = queue.trySend(block)
                if (offered.isClosed) throw PlaybackEnded()
                if (offered.isFailure) dropped++
            }
        } catch (_: PlaybackEnded) {
            // Car refused focus, the session ended, or a newer reply took over.
        } finally {
            queue.close()
        }
        receiver?.join()
        outcome
    }

    private class PlaybackEnded : Exception()

    companion object {
        val FORMAT = AudioConfig(48_000, 16, 2)
        const val BLOCK = 3840 // 20 ms of stereo PCM16 at 48 kHz
    }
}
