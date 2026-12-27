// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** AudioTrack reports bytes written but advances its unsigned 32-bit playback head in frames. */
internal class LivePlayout(
    private val bufferFrames: Int,
    private val head: () -> Int,
    private val offer: (ByteArray, Int, Int) -> Int,
) {
    private var written = 0L

    suspend fun write(bytes: ByteArray) {
        check(withTimeoutOrNull(2_000) {
            var offset = 0
            while (offset < bytes.size) {
                currentCoroutineContext().ensureActive()
                val count = offer(bytes, offset, bytes.size - offset)
                check(count in 0..(bytes.size - offset) && count % 2 == 0)
                if (count == 0) delay(4)
                offset += count
            }
            written += offset / 2
            true
        } == true)
    }

    suspend fun drain() {
        val start = head().toLong()
        val pending = (written - start) and 0xffff_ffffL
        if (pending == 0L) return
        // Short replies (or tails following an underrun) may be below the device's start threshold. Prime at
        // most one buffer with silence, but wait for the head to consume the real samples, not a wall-clock guess.
        val silence = ByteArray(960)
        var padding = bufferFrames * 2
        check(withTimeoutOrNull(2_000 + bufferFrames * 1_000L / LIVE_REPLY.sampleRate) {
            while (((head().toLong() - start) and 0xffff_ffffL) < pending) {
                currentCoroutineContext().ensureActive()
                val size = minOf(padding, silence.size)
                val count = if (size > 0) offer(silence, 0, size) else 0
                check(count in 0..size && count % 2 == 0)
                padding -= count
                if (count == 0) delay(4)
            }
            true
        } == true)
    }
}
