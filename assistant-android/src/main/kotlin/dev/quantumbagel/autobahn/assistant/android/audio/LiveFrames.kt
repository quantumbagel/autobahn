// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal val LIVE_MIC = PcmFormat(16_000, 1)
internal val LIVE_REPLY = PcmFormat(24_000, 1)

/**
 * Reframe arbitrary byte boundaries into at most 20 ms of owned PCM per write. Downmix before rate conversion.
 * Integrate the input over each output sample (box filter): each input spans targetRate ticks, each output spans
 * source.sampleRate ticks. Integer phase survives packet boundaries, including non-integral ratios like 44.1:16.
 */
internal class LiveFrames(private val source: PcmFormat, private val targetRate: Int) {
    init {
        require(source.bitsPerSample == 16 && source.channels in 1..2 && source.sampleRate in 8_000..192_000)
    }

    private val packet = ByteArray(targetRate / 50 * 2)
    private var raw = 0
    private var bytes = 0
    private var remaining = source.sampleRate
    private var sum = 0L

    suspend fun accept(input: ByteArray, write: suspend (ByteArray) -> Unit) {
        val context = currentCoroutineContext()
        context.ensureActive()
        var size = 0
        for (byte in input) {
            raw = raw or ((byte.toInt() and 255) shl (8 * bytes))
            if (++bytes < 2 * source.channels) continue
            val left = raw.toShort().toInt()
            val sample = if (source.channels == 1) left else (left + (raw shr 16)) / 2
            raw = 0
            bytes = 0
            var ticks = targetRate
            while (ticks > 0) {
                val n = minOf(ticks, remaining)
                sum += sample.toLong() * n
                ticks -= n
                remaining -= n
                if (remaining == 0) {
                    val value = (sum / source.sampleRate).toInt()
                    packet[size++] = value.toByte()
                    packet[size++] = (value shr 8).toByte()
                    remaining = source.sampleRate
                    sum = 0
                    if (size == packet.size) {
                        context.ensureActive()
                        write(packet.copyOf())
                        size = 0
                    }
                }
            }
        }
        if (size > 0) write(packet.copyOf(size))
    }

    fun finish() {
        check(bytes == 0) { "Incomplete PCM frame" }
    }
}
