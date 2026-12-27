// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePacerTest {
    @Test
    fun anEarlyBufferWaitsForItsSlotButLateAndIdleFramesDoNotWait() {
        val p = FramePacer(60)
        assertEquals(0L, p.waitMicros(10_000, 1_000_000))
        p.sent(1_000_000)
        assertEquals(4_666L, p.waitMicros(26_667, 1_012_000))
        p.sent(1_016_666)
        assertEquals(0L, p.waitMicros(43_334, 1_040_000))
        p.sent(1_040_000)
        assertEquals(0L, p.waitMicros(1_043_334, 2_040_000))
    }

    @Test
    fun backpressureDoesNotAddAnotherQueueOrAnAccumulatingDelay() {
        val p = FramePacer(30)
        p.waitMicros(0, 0)
        p.sent(120_000)
        assertEquals(0L, p.waitMicros(33_333, 120_000))
        var now = 120_000L
        for (i in 2..1000) {
            p.sent(now)
            val pts = i * 1_000_000L / 30
            now = maxOf(now, pts + (i % 4) * 3_000)
            val wait = p.waitMicros(pts, now)
            assertTrue(wait in 0..16_666L)
            now += wait
            if (i >= 5) assertTrue(now <= pts + 16_666)
        }
    }

    @Test
    fun resetOrDiscontinuousTimestampsStartImmediately() {
        val p = FramePacer(60)
        p.waitMicros(100, 500)
        p.sent(500)
        assertEquals(0L, p.waitMicros(99, 510))
        p.sent(510)
        p.reset()
        assertEquals(0L, p.waitMicros(16_766, 515))
    }
}
