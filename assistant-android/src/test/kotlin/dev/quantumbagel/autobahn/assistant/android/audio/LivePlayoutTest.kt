// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlayoutTest {
    @Test
    fun partialWritesAndShortReplyWaitForPlayedFramesNotPadding() = runTest {
        val samples = byteArrayOf(1, 2, 3, 4, 5, 6)
        val offsets = mutableListOf<Int>()
        var head = 0
        var padded = 0
        val player = LivePlayout(8, { head }) { bytes, offset, size ->
            if (bytes === samples) {
                offsets.add(offset)
                if (offsets.size == 1) 0 else 2
            } else {
                assertTrue(bytes.all { it == 0.toByte() })
                padded += size
                size
            }
        }
        player.write(samples)
        assertEquals(listOf(0, 0, 2, 4), offsets)
        val pending = launch { player.drain() }
        testScheduler.runCurrent()
        assertEquals(16, padded)
        head = 2
        testScheduler.advanceTimeBy(10)
        assertFalse(pending.isCompleted)
        head = 3
        pending.join()
        assertTrue(testScheduler.currentTime < 100)
    }

    @Test
    fun negativeWritesAndStalledHeadsAreNotSuccess() = runTest {
        val broken = LivePlayout(4, { 0 }) { _, _, _ -> -1 }
        assertTrue(runCatching { broken.write(ByteArray(2)) }.isFailure)
        val stalled = LivePlayout(4, { 0 }) { _, _, size -> size }
        stalled.write(ByteArray(2))
        assertTrue(runCatching { stalled.drain() }.isFailure)
    }

    @Test
    fun cancellationDoesNotWaitForBufferSpace() = runTest {
        val full = LivePlayout(4, { 0 }) { _, _, _ -> 0 }
        val job = launch { full.write(ByteArray(2)) }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertEquals(0L, testScheduler.currentTime)
    }
}
