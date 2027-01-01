// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.UnreadableReason
import dev.quantumbagel.autobahn.onboarding.CarSetup
import dev.quantumbagel.autobahn.onboarding.carSetup
import dev.quantumbagel.autobahn.prefs.AppPrefs
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequiredWindowsTest {
    private val connected = ModeState.On("test", emptySet())

    @Test
    fun onlyAConfirmedConnectionAppliedToHomeOpensTheDashboard() {
        assertEquals(ModeState.Connecting, requiredWindowSetup(connected, applied = false, safeStart = false))
        assertNull(requiredWindowSetup(connected, applied = true, safeStart = false))
    }

    @Test
    fun lossBlocksImmediatelyEvenBeforeHomeReceivesTheChange() {
        val blocked = listOf(
            ModeState.Off, ModeState.Connecting, ModeState.Unsupported("missing platform feature"),
            ModeState.Lost(LostReason.CompanionStopped("stopped")),
            ModeState.Lost(LostReason.CompanionOutdated("old", "update")),
            ModeState.Lost(LostReason.HandshakeFailed("refused")),
        )
        for (mode in blocked) {
            assertEquals(mode, requiredWindowSetup(mode, applied = true, safeStart = false))
            assertEquals(mode, requiredWindowSetup(mode, applied = false, safeStart = false))
        }
    }

    @Test
    fun onlySomebodyWhoHadItOnIsToldThatItStopped() {
        val hadItOn = AppPrefs(keepAppWindowsOn = true, appWindowsRan = true)
        assertTrue(startsAgain(ModeState.Off, hadItOn))
        assertFalse("not read yet", startsAgain(ModeState.Off, null))
        assertFalse("pressed Get Shizuku in the first setup", startsAgain(ModeState.Off, AppPrefs(keepAppWindowsOn = true)))
        assertFalse("turned it off", startsAgain(ModeState.Off, hadItOn.copy(keepAppWindowsOn = false)))
        assertFalse("the page says itself why it was lost", startsAgain(ModeState.Lost(LostReason.CompanionStopped("stopped")), hadItOn))
    }

    @Test
    fun setupEndsWithoutACar() {
        assertEquals("offered, and not counted", CarSetup.OFFERED, carSetup(IdentityStatus.None, AppPrefs()))
        assertEquals("gone once its line on Home was hidden", CarSetup.HIDDEN, carSetup(IdentityStatus.None, AppPrefs(carLineClosed = true)))
        val broken = IdentityStatus.Unreadable(UnreadableReason.DAMAGED, null)
        assertEquals("who has started is told what is wrong", CarSetup.MISSING, carSetup(broken, AppPrefs(carLineClosed = true)))
    }

    @Test
    fun crashRecoveryDoesNotRequireTheComponentItDisables() {
        assertNull(requiredWindowSetup(ModeState.Off, applied = false, safeStart = true))
    }
}
