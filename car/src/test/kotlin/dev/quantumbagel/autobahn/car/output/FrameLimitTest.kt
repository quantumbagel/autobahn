// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameLimitTest {
    private val second = 1_000_000_000L

    /** How many of a second's frames of a [phone] Hz display are used at [fps], with a little jitter. */
    private fun used(phone: Int, fps: Int): Int {
        val gate = FrameGate()
        val jitter = longArrayOf(0, 180_000, -150_000, 90_000)
        return (0 until phone * 10).count { gate.due(5 * second + it * second / phone + jitter[it % 4], fps) }
    }

    @Test
    fun aFasterPhoneDrawsNoMoreThanTheEncoderTakes() {
        for (phone in listOf(60, 90, 120, 144)) for (fps in listOf(30, 60)) {
            assertEquals("$phone Hz at $fps", (fps * 10).toDouble(), used(phone, fps).toDouble(), 6.0)
        }
    }

    @Test
    fun everyFrameIsUsedWhenThePhoneIsNotFaster() {
        assertEquals(600, used(60, 60))
        assertEquals(300, used(30, 60))
    }

    @Test
    fun oneFrameHasOneAnswer() {
        val gate = FrameGate()
        assertTrue(gate.due(second, 30))
        assertTrue("another caller in the same frame", gate.due(second, 30))
        assertFalse(gate.due(second + second / 60, 30))
        assertFalse(gate.due(second + second / 60, 30))
    }

    @Test
    fun aPauseIsNotMadeUpFor() {
        val gate = FrameGate()
        gate.due(second, 30)
        assertTrue(gate.due(4 * second, 30))
        assertFalse(gate.due(4 * second + second / 60, 30))
        assertTrue(gate.due(4 * second + second / 30, 30))
    }

    @Test
    fun aRateThatGoesUpAgainCountsAtOnce() {
        val gate = FrameGate()
        assertTrue(gate.due(second, 1))
        assertFalse(gate.due(second + second / 60, 1))
        assertTrue("the car shows the picture again", gate.due(second + 2 * second / 60, 60))
        assertTrue(gate.due(second + 3 * second / 60, 60))
    }

    @Test
    fun theClockWaitsForAFrameThatCountsAndPassesItsTimeAndResultOn() = runBlocking {
        var at = 0L
        var asked = 0
        val phone = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                asked++
                at += second / 120
                return onFrame(at)
            }
        }
        val clock = LimitedFrameClock(phone) { 30 }
        val first = clock.withFrameNanos { it }
        val next = clock.withFrameNanos { it }
        assertEquals(second / 30.0, (next - first).toDouble(), 1_000.0)
        assertEquals(5, asked)
        assertNull("a result of null is a result", clock.withFrameNanos { null })
    }
}
