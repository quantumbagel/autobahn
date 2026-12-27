// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AckDelaysTest {
    private var now = 0L
    private val delays = AckDelays { now }

    @Test
    fun theLongestDelaySinceTheLastLookIsReportedOnce() {
        assertNull(delays.take())
        delays.sent()
        now = 10
        delays.sent()
        now = 40
        delays.confirmed(1)
        now = 45
        delays.confirmed(1)
        assertEquals("40 ms for the first, 35 for the second", 40L, delays.take())
        assertNull(delays.take())
    }

    @Test
    fun aPictureThatIsStillWaitingCountsAsItStands() {
        delays.sent()
        now = 700
        assertEquals(700L, delays.take())
        now = 900
        assertEquals("a stall is seen before anything is confirmed", 900L, delays.take())
    }

    @Test
    fun picturesThatNobodyWillConfirmAreForgotten() {
        delays.sent()
        delays.forget()
        now = 5_000
        delays.sent()
        now = 5_020
        delays.confirmed(3)
        assertEquals(20L, delays.take())
    }

    @Test
    fun aCarThatConfirmsNothingDoesNotFillTheMemory() {
        repeat(10_000) { delays.sent() }
        now = 50
        delays.confirmed(Int.MAX_VALUE)
        assertEquals(50L, delays.take())
        assertNull(delays.take())
    }
}
