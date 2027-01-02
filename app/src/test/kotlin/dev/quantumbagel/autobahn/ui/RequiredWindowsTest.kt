// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.UnreadableReason
import dev.quantumbagel.autobahn.onboarding.CarSetup
import dev.quantumbagel.autobahn.onboarding.carSetup
import dev.quantumbagel.autobahn.prefs.AppPrefs
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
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
        val lost = ModeState.Lost(LostReason.CompanionStopped("stopped"))
        assertFalse("the page says itself why it was lost", startsAgain(lost, hadItOn))
        assertTrue("pairing help and the computer shortcut still apply", restartGuide(lost, hadItOn))
        assertFalse(restartGuide(lost, hadItOn.copy(keepAppWindowsOn = false)))
    }

    @Test
    fun setupEndsWithoutACar() {
        assertEquals("offered, and not counted", CarSetup.OFFERED, carSetup(IdentityStatus.None, AppPrefs()))
        assertEquals("gone once its line on Home was hidden", CarSetup.HIDDEN, carSetup(IdentityStatus.None, AppPrefs(carLineClosed = true)))
        val broken = IdentityStatus.Unreadable(UnreadableReason.DAMAGED, null)
        assertEquals("who has started is told what is wrong", CarSetup.MISSING, carSetup(broken, AppPrefs(carLineClosed = true)))
    }

    @Test
    fun setupLinksAndTheCarShortcutKeepTheirOwnWayBackAfterRecreation() {
        val setup = Route.Settings(SettingsPage.SETUP)
        val car = setup.open(SettingsPage.CAR_SCREEN)
        val shortcut = Route.Settings(SettingsPage.CAR_SCREEN, carShortcut = true)
        for (wide in listOf(false, true)) {
            assertEquals(setup, Route.restore(setup.open(SettingsPage.ASSISTANT).saved()).back(wide))
            val report = Route.restore(car.open(SettingsPage.REPORT).saved())
            assertEquals(car, report.back(wide))
            assertEquals(setup, report.back(wide)?.back(wide))
            val windows = Route.restore(shortcut.open(SettingsPage.APP_WINDOWS).saved())
            assertEquals(shortcut, windows.back(wide))
            assertEquals(Route.Home, windows.back(wide)?.back(wide))
        }
        assertEquals(Route.Home, Route.Settings(SettingsPage.ASSISTANT).back(twoPane = true))
        assertEquals(Route.Settings(), setup.back())
        assertEquals(shortcut, Route.restore("car"))
        assertEquals(Route.Settings(), Route.restore("settings:REMOVED"))
    }

    @Test
    fun crashRecoveryDoesNotRequireTheComponentItDisables() {
        assertNull(requiredWindowSetup(ModeState.Off, applied = false, safeStart = true))
    }
}
