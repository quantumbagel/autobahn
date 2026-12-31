// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.prefs.PreloadedAppPrefs
import dev.quantumbagel.autobahn.prefs.StartChoice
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
        val hadItOn = PreloadedAppPrefs.Answer(StartChoice.THIS_DEVICE, keepAppWindowsOn = true)
        assertTrue(startsAgain(ModeState.Off, hadItOn))
        assertFalse("not read yet", startsAgain(ModeState.Off, null))
        assertFalse("pressed Get Shizuku in the first setup", startsAgain(ModeState.Off, PreloadedAppPrefs.Answer(null, keepAppWindowsOn = true)))
        assertFalse("turned it off", startsAgain(ModeState.Off, hadItOn.copy(keepAppWindowsOn = false)))
        assertFalse("the page says itself why it was lost", startsAgain(ModeState.Lost(LostReason.CompanionStopped("stopped")), hadItOn))
    }

    @Test
    fun crashRecoveryDoesNotRequireTheComponentItDisables() {
        assertNull(requiredWindowSetup(ModeState.Off, applied = false, safeStart = true))
    }
}
