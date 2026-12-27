// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicProbeTest {
    private val silence = ByteArray(MusicProbe.BLOCK)
    private val signal = byteArrayOf(1, 0, 0, -128) // Right channel, signed 16-bit minimum.

    @Test
    fun meterOnlyAndSignedPeak() = runTest {
        val probe = MusicProbe()
        assertNull(probe.run(flowOf(silence, signal), null))
        assertEquals(32768, probe.peak)
        assertEquals(3844L, probe.bytes)
    }

    @Test
    fun silenceAndDitherDoNotOpenTheSink() = runTest {
        val probe = MusicProbe()
        assertNull(probe.run(flowOf(silence, byteArrayOf(-1, -1, 1, 0))) { error("requested focus") })
        assertEquals(1, probe.peak)
    }

    @Test
    fun excludesLeadingSilenceButKeepsPausesOncePlaying() = runTest {
        val outcome = MusicProbe().run(flowOf(silence, signal, silence)) { pcm ->
            val pieces = pcm.toList()
            assertEquals(listOf(signal, silence), pieces)
            ReplyOutcome.Completed(pieces.sumOf { it.size.toLong() })
        }
        assertEquals(ReplyOutcome.Completed(3844), outcome)
    }

    @Test
    fun backpressureIsBoundedAndReported() = runTest {
        val probe = MusicProbe()
        val result = probe.run(flow { repeat(12) { emit(signal) } }) { pcm ->
            delay(1000)
            ReplyOutcome.Completed(pcm.toList().size * 4L)
        }
        assertEquals(ReplyOutcome.Completed(12), result)
        assertEquals(9, probe.dropped)
    }

    @Test
    fun refusesAndClosesSourceRatherThanRecordingTheWholeTest() = runTest {
        var released = false
        val probe = MusicProbe()
        val result = probe.run(flow {
            try {
                repeat(100) { emit(signal); delay(20) }
            } finally {
                released = true
            }
        }) { ReplyOutcome.Refused }
        assertEquals(ReplyOutcome.Refused, result)
        assertTrue(probe.bytes < 400)
        assertTrue(released)
    }

    @Test
    fun cancellationStopsBothSides() = runTest {
        var captureClosed = false
        var playbackClosed = false
        val test = launch {
            MusicProbe().run(flow {
                try {
                    emit(signal)
                    awaitCancellation()
                } finally {
                    captureClosed = true
                }
            }) { pcm ->
                try {
                    pcm.collect()
                    ReplyOutcome.NoSession
                } finally {
                    playbackClosed = true
                }
            }
        }
        yield()
        yield()
        test.cancelAndJoin()
        assertTrue(captureClosed && playbackClosed)
    }
}
