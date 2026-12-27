// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import dev.quantumbagel.autobahn.link.message.KeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusKeysTest {
    private var now = 1_000L
    private val keys = FocusKeys { now }
    private fun List<ViewKey>.codes() = map { Triple(it.code, it.shift, it.down) }

    @Test
    fun everyStepOfATurnIsOneTabAndTurningLeftHoldsShift() {
        val tab = FocusKeys.TAB
        assertEquals(listOf(Triple(tab, false, true), Triple(tab, false, false)), keys.turn(1).codes())
        assertEquals(3, keys.turn(3).count { it.down && !it.shift })
        assertEquals(2, keys.turn(-2).count { it.down && it.shift })
        assertTrue(keys.turn(0).isEmpty())
    }

    @Test
    fun anAbsurdTurnIsBounded() {
        assertEquals(FocusKeys.MAX_STEPS, keys.turn(Int.MAX_VALUE).count { it.down })
        assertEquals(FocusKeys.MAX_STEPS, keys.turn(Int.MIN_VALUE).count { it.down })
    }

    @Test
    fun aTiltMovesOnceForEveryDownAndNeedsNoRelease() {
        val left = KeyCode.DPAD_LEFT
        val once = listOf(Triple(left, false, true), Triple(left, false, false))
        assertEquals(once, keys.key(left, true).codes())
        assertEquals("a held tilt that the car repeats goes on", once, keys.key(left, true).codes())
        assertTrue(keys.key(left, false).isEmpty())
        assertFalse(keys.holding)
    }

    @Test
    fun aPressKeepsBothEdgesAndTheTimeItBegan() {
        assertEquals(listOf(ViewKey(KeyCode.DPAD_CENTER, true, false, 1_000, 1_000)), keys.key(KeyCode.DPAD_CENTER, true))
        assertTrue(keys.holding)
        now = 1_700
        assertTrue("the car repeats the held key", keys.key(KeyCode.DPAD_CENTER, true).isEmpty())
        assertEquals(listOf(ViewKey(KeyCode.DPAD_CENTER, false, false, 1_000, 1_700)), keys.key(KeyCode.DPAD_CENTER, false))
        assertFalse(keys.holding)
        assertTrue("one release only", keys.key(KeyCode.DPAD_CENTER, false).isEmpty())
    }

    @Test
    fun aPressWhoseReleaseNeverComesIsReleasedOnceItsTimeIsUp() {
        keys.key(KeyCode.ENTER, true)
        now = 2_500
        assertEquals(listOf(ViewKey(KeyCode.ENTER, false, false, 1_000, 2_500)), keys.expired())
        assertTrue(keys.expired().isEmpty())
        assertEquals("the next press acts again", 1, keys.key(KeyCode.ENTER, true).size)
    }

    @Test
    fun aCancelledPressIsNeverReleasedIntoAView() {
        keys.key(KeyCode.DPAD_CENTER, true)
        keys.cancel()
        assertTrue(keys.key(KeyCode.DPAD_CENTER, false).isEmpty())
        assertTrue(keys.expired().isEmpty())
    }

    @Test
    fun aSecondPressKeyWhileOneIsDownIsNotASecondPress() {
        keys.key(KeyCode.DPAD_CENTER, true)
        assertTrue(keys.key(KeyCode.ENTER, true).isEmpty())
        assertTrue(keys.key(KeyCode.ENTER, false).isEmpty())
        assertEquals(1, keys.key(KeyCode.DPAD_CENTER, false).size)
    }
}
