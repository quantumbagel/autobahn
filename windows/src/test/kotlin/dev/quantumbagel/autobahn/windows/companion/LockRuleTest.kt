// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.wire.CarMay
import dev.quantumbagel.autobahn.windows.wire.LockBar
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stands between a locked phone and somebody with a receiver of their own. */
class LockRuleTest {
    private val open = LockFacts(locked = false)
    private val locked = LockFacts(locked = true)
    private val more = LockFacts(locked = true, LockBar.MORE_THAN_A_LOCK)
    private val unreadable = LockFacts(locked = true, LockBar.UNREADABLE)
    private fun rule() = LockRule(supported = true)

    /** What becomes of the apps, in a car that needs the phone unlocked first unless it is [trusted]. */
    private fun LockRule.apps(car: Boolean, facts: LockFacts, now: Long, trusted: Boolean = false) =
        decide(car, facts, now, if (trusted) CarMay.GO_ON else CarMay.GO_ON_ONCE_UNLOCKED).state

    @Test
    fun aLockedPhoneThatIsPluggedInGivesNothingUntilItWasOpenedAndThenGoesOn() {
        val rule = rule()
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, locked, now = 0))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, locked, now = 60_000))
        assertEquals(WhileLocked.ON, rule.apps(car = true, open, now = 61_000))
        assertEquals(WhileLocked.ON, rule.apps(car = true, locked, now = 62_000))

        // The next car, or the same one plugged in again: the phone in a stranger's hands is locked.
        rule.end(now = 63_000)
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, locked, now = 64_000))
    }

    @Test
    fun itEndsWithTheCarDisplayAndComesBackOnlyFromAShortDrop() {
        val rule = rule()
        rule.apps(car = true, open, now = 0)
        assertEquals(WhileLocked.NO_CAR, rule.apps(car = false, locked, now = 1_000))
        assertEquals(WhileLocked.ON, rule.apps(car = true, locked, now = 20_000))
        assertEquals(WhileLocked.NO_CAR, rule.apps(car = false, locked, now = 21_000 + LockRule.RECONNECT_MS))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, locked, now = 22_000 + LockRule.RECONNECT_MS))
    }

    @Test
    fun aTrustedCarBeginsBehindTheLockButNotBehindMoreThanThat() {
        val trusted = rule()
        assertEquals("no car display, no car", WhileLocked.NO_CAR, trusted.apps(car = false, locked, now = 0, trusted = true))
        assertEquals(WhileLocked.UNLOCK_FIRST, trusted.apps(car = true, locked, now = 1_000))
        assertEquals(WhileLocked.ON, trusted.apps(car = true, locked, now = 2_000, trusted = true))
        trusted.end(now = 3_000)
        assertEquals("plugged in again", WhileLocked.ON, trusted.apps(car = true, locked, now = 4_000, trusted = true))

        val rule = rule()
        assertEquals("before its display is there", WhileLocked.UNLOCK_FIRST, rule.apps(car = false, more, now = 0, trusted = true))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, more, now = 0, trusted = true))
        // Unplugged and plugged in again, or a reason that Android takes back by itself: only opening the phone ends it.
        rule.end(now = 1_000)
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, locked, now = 2_000, trusted = true))
        assertEquals(WhileLocked.ON, rule.apps(car = true, open, now = 4_000, trusted = true))
        assertEquals(WhileLocked.ON, rule.apps(car = true, locked, now = 5_000, trusted = true))
    }

    /** Autobahn closes the whole car with it: the assistant and messages, too, also where no app would go on anyway. */
    @Test
    fun whatIsMoreThanALockIsToldAboutEveryCarAndOnEveryAndroid() {
        for (rule in listOf(rule(), LockRule(supported = false))) for (may in CarMay.entries) {
            assertEquals("$may", LockBar.MORE_THAN_A_LOCK, rule.decide(car = true, more, now = 0, may).bar)
            assertEquals("$may, once Android drops the reason", LockBar.MORE_THAN_A_LOCK, rule.decide(car = true, locked, now = 1, may).bar)
            assertEquals("$may", LockBar.NONE, rule.decide(car = true, open, now = 2, may).bar)
            assertEquals("$may, somebody else's turn", LockBar.OTHER_USER, rule.decide(car = true, LockFacts(true, LockBar.OTHER_USER), now = 3, may).bar)
            assertEquals("$may", LockBar.NONE, rule.decide(car = true, open, now = 4, may).bar)
        }
        assertEquals(WhileLocked.UNSUPPORTED, LockRule(supported = false).apps(car = true, open, now = 0))
        val no = rule()
        assertEquals(LockDecision(WhileLocked.OFF, LockBar.NONE), no.decide(car = true, open, now = 0, CarMay.STOP_WITH_THE_LOCK))
    }

    @Test
    fun oneAnswerThatIsMissingClosesNothingButSilenceDoes() {
        val rule = rule()
        rule.apps(car = true, locked, now = 0, trusted = true)
        assertEquals(WhileLocked.ON, rule.apps(car = true, unreadable, now = 1_000, trusted = true))
        assertEquals(WhileLocked.UNLOCK_FIRST, rule.apps(car = true, unreadable, now = LockRule.GLITCH_MS, trusted = true))
        assertEquals(LockBar.UNREADABLE, rule.decide(car = true, unreadable, now = LockRule.GLITCH_MS + 1, CarMay.GO_ON).bar)
    }

    /** As Android 17 prints it. */
    @Test
    fun theFactsAreAboutTheMainUserInFront() {
        fun trust(user: String, auth: String = "0x0", locked: Int = 1) = "Trust manager state:\n User \"Owner\" ($user: trustState=UNTRUSTED, trustManaged=0, " +
                "deviceLocked=$locked, isActiveUnlockRunning=0, strongAuthRequired=$auth\n   Enabled agents:\n"
        val owner = "id=0, flags=0x4c13) (current)"
        // Locked by the person's own hand, 72 hours without a PIN, an update, trust that ran out: no more than a lock.
        for (auth in listOf("0x0", "0x4", "0x10", "0x40", "0x80", "0x94")) assertEquals(auth, locked, LockRule.facts(trust(owner, auth)))
        // After a restart, a device policy's lock, too many wrong tries, Lockdown, and two no Android has yet.
        for (auth in listOf("0x1", "0x2", "0x8", "0x20", "0x24", "0x100", "0x4000")) assertEquals(auth, more, LockRule.facts(trust(owner, auth)))
        assertEquals("open is open", open, LockRule.facts(trust(owner, "0x1", locked = 0)))
        assertEquals(
            "somebody else uses the phone", LockBar.OTHER_USER,
            LockRule.facts(trust("id=0, flags=0x4c13)") + trust("id=10, flags=0x412) (current)")).bar,
        )
        assertEquals(unreadable, LockRule.facts("Trust manager state:\n"))
        assertEquals(unreadable, LockRule.facts(null))
    }

    /** As Android 17 lists it over a window that then stays black for as long as the phone sleeps. */
    @Test
    fun androidsBlackLayerIsSeenOnTheDisplayItLiesOn() {
        val dump = listOf(449 to "ColorFade BLAST#11402", 449 to "f33a983 a.b/a.b.Main", 448 to "5cec4d4 a.c/a.c.Main").joinToString("\n") { (display, name) ->
            "      0: name=$name, id=11402, displayId=$display, inputConfig=NO_INPUT_CHANNEL, alpha=1, frame=[0,0][1000,720], globalScale=1"
        }
        assertTrue(TouchDiagnostics.isBlack(dump, 449))
        assertFalse(TouchDiagnostics.isBlack(dump, 448))
    }

    /** As Android 13 lists them: a display has no line until its app has a window, and a touch before that is lost. */
    @Test
    fun aNewDisplayWithoutAWindowTakesNoTouchesYet() {
        val phone = "    Windows:\n      0: name='1befda5 a.b/a.b.Main', id=3980, displayId=0, inputConfig=0x0, alpha=1.00, frame=[0,0][1080,2400], globalScale=1.0"
        val app = "\n      1: name='e4f0980 a.c/a.c.Main', id=4018, displayId=79, inputConfig=NOT_FOCUSABLE, alpha=1.00, frame=[0,0][720,600], globalScale=1.0"
        assertEquals(false, TouchDiagnostics.readiness(phone, 79, "a.c", 720, 600).ready)
        assertEquals(true, TouchDiagnostics.readiness(phone + app, 79, "a.c", 720, 600).ready)
        assertEquals("a text that can't be read holds nobody up", null, TouchDiagnostics.readiness("Windows: ?", 79, "a.c", 720, 600).ready)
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
