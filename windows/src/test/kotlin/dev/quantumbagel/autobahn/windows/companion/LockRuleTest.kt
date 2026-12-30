// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stands between a locked phone and somebody with a receiver of their own. */
class LockRuleTest {
    private val open = LockFacts(locked = false, strongAuth = 0)
    private val locked = LockFacts(locked = true, strongAuth = 0)
    private fun rule() = LockRule(supported = true)

    @Test
    fun aLockedPhoneThatIsPluggedInGivesNothingUntilItWasOpenedAndThenGoesOn() {
        val rule = rule()
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.decide(car = true, locked, now = 0))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.decide(car = true, locked, now = 60_000))
        assertEquals(WhileLocked.ON, rule.decide(car = true, open, now = 61_000))
        assertEquals(WhileLocked.ON, rule.decide(car = true, locked, now = 62_000))

        // The next car, or the same one plugged in again: the phone in a stranger's hands is locked.
        assertEquals(WhileLocked.OFF, rule.end(now = 63_000))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.decide(car = true, locked, now = 64_000))
    }

    @Test
    fun itEndsWithTheCarDisplayAndComesBackOnlyFromAShortDrop() {
        val rule = rule()
        rule.decide(car = true, open, now = 0)
        assertEquals(WhileLocked.NO_CAR, rule.decide(car = false, locked, now = 1_000))
        assertEquals(WhileLocked.ON, rule.decide(car = true, locked, now = 20_000))
        assertEquals(WhileLocked.NO_CAR, rule.decide(car = false, locked, now = 21_000 + LockRule.RECONNECT_MS))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.decide(car = true, locked, now = 22_000 + LockRule.RECONNECT_MS))
    }

    @Test
    fun anythingMoreThanALockEndsItUntilThePhoneWasOpenedAgain() {
        // After a restart, a device policy's lock, too many wrong tries, Lockdown, and one no Android has yet.
        for (reason in listOf(0x1, 0x2, 0x8, 0x20, 0x100, 0x4000)) {
            val rule = rule()
            rule.decide(car = true, open, now = 0)
            assertEquals("$reason", WhileLocked.UNLOCK_FIRST, rule.decide(car = true, LockFacts(true, reason or 0x4), now = 1_000))
            assertEquals("$reason", WhileLocked.UNLOCK_FIRST, rule.decide(car = true, locked, now = 2_000))
        }
        val rule = rule()
        rule.decide(car = true, open, now = 0)
        assertEquals("72 hours without a PIN", WhileLocked.ON, rule.decide(car = true, LockFacts(true, 0x10), now = 1_000))
        assertEquals("nothing to go by", WhileLocked.UNLOCK_FIRST, rule.decide(car = true, null, now = 2_000))
        assertEquals(WhileLocked.UNSUPPORTED, LockRule(supported = false).decide(car = true, open, now = 0))
    }

    /** As Android 17 prints it. */
    @Test
    fun theFactsAreAboutTheMainUserInFront() {
        fun trust(user: String) = "Trust manager state:\n User \"Owner\" ($user: trustState=UNTRUSTED, trustManaged=0, " +
                "deviceLocked=1, isActiveUnlockRunning=0, strongAuthRequired=0x20\n   Enabled agents:\n"
        assertEquals(LockFacts(locked = true, strongAuth = 0x20), LockRule.facts(trust("id=0, flags=0x4c13) (current)")))
        assertNull("somebody else uses the phone", LockRule.facts(trust("id=0, flags=0x4c13)") + trust("id=10, flags=0x412) (current)")))
        assertNull(LockRule.facts("Trust manager state:\n"))
        assertNull(LockRule.facts(null))
    }

    @Test
    fun onlyAutobahnsOwnCarDisplayCounts() {
        fun shown(id: String) = LockRule.hasDisplay("DisplayDeviceInfo{\"autobahn-car\": uniqueId=\"virtual:$id\", 1920 x 1080", "a.b", 10159, "autobahn-car")
        assertTrue(shown("a.b,10159,autobahn-car,3"))
        for (other in listOf("a.b,10160,autobahn-car,3", "a.c,10159,autobahn-car,3", "a.b,10159,autobahn-lab,3", "axb,10159,autobahn-car,3")) {
            assertFalse(other, shown(other))
        }
        assertFalse(LockRule.hasDisplay(null, "a.b", 10159, "autobahn-car"))
    }
}
