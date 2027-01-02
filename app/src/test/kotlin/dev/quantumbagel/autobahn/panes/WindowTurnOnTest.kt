// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.prefs.AppPrefs
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuController
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuGateway
import dev.quantumbagel.autobahn.windows.shizuku.StarterOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a helper with adb privileges may be started without a press, and when never. */
class WindowTurnOnTest {
    private class FakeShizuku : ShizukuGateway {
        var granted = true
        var starts = 0
        var outcome: StarterOutcome = StarterOutcome.Ran(0, emptyList())
        var listener: ShizukuGateway.Listener? = null

        override fun isInstalled() = true
        override fun binderAlive() = true
        override fun isPreV11() = false
        override fun serverVersion() = 13
        override fun uid() = 2000
        override fun permissionGranted() = granted
        override fun permanentlyDenied() = false
        override fun requestPermission() = Unit
        override fun runStarter(apkPath: String): StarterOutcome = outcome.also { starts++ }
        override fun openShizuku() = true
        override fun openDownload() = true
        override fun listen(listener: ShizukuGateway.Listener): AutoCloseable {
            this.listener = listener
            return AutoCloseable { this.listener = null }
        }
    }

    private class Kept(var on: Boolean) : WindowTurnOn.Choice {
        override suspend fun keepOn() = on
        override fun setKeepOn(on: Boolean) {
            this.on = on
        }
    }

    private val shizuku = FakeShizuku()
    private val mode = MutableStateFlow<ModeState>(ModeState.Off)
    private val on = ModeState.On("1", emptySet())
    private val lost = ModeState.Lost(LostReason.CompanionStopped("ended"))

    /** The setup page, opened. */
    private fun TestScope.page(kept: Kept, inFront: Boolean = true): WindowTurnOn {
        val controller = ShizukuController(
            shizuku, "/data/app/autobahn/base.apk", backgroundScope, StandardTestDispatcher(testScheduler),
        )
        val turnOn = WindowTurnOn(
            controller, mode, backgroundScope, kept, stopHelper = { mode.value = ModeState.Off }, openPage = {},
        )
        controller.attach()
        turnOn.inFront(inFront)
        runCurrent()
        return turnOn
    }

    private fun TestScope.wait(millis: Long = 10 * 60_000L) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun waitsForSetupToBeVisibleAndRespectsTurnOff() = runTest {
        page(Kept(false))
        wait()
        assertEquals("turned off", 0, shizuku.starts)

        val behind = page(Kept(true), inFront = false)
        wait()
        assertEquals("in the background", 0, shizuku.starts)

        behind.inFront(true)
        wait(1_000)
        assertEquals(1, shizuku.starts)
    }

    @Test
    fun anExistingShizukuGrantNeedsNoExtraPressOnFirstOpen() = runTest {
        val turnOn = page(Kept(AppPrefs().keepAppWindowsOn), inFront = false)
        turnOn.inFront(true, onCar = true)
        turnOn.inFront(true)
        turnOn.inFront(false)
        wait(WindowTurnOn.RECONNECT_MS + 1)
        assertEquals(1, shizuku.starts)
    }

    @Test
    fun aHelperThatIsStillRunningIsLeftToReconnect() = runTest {
        val turnOn = page(Kept(true))
        assertTrue(turnOn.startingItself.value)
        wait(WindowTurnOn.RECONNECT_MS - 1)
        mode.value = on
        wait()
        assertEquals(0, shizuku.starts)
        assertFalse(turnOn.startingItself.value)
    }

    @Test
    fun turnOffHoldsUntilSomebodyTurnsItOn() = runTest {
        val kept = Kept(true)
        val turnOn = page(kept)
        mode.value = on
        wait()
        turnOn.turnOff()
        turnOn.shizuku.refresh()
        wait()
        assertEquals(0, shizuku.starts)
        assertFalse(kept.on)
    }

    @Test
    fun aFailedOrShortLivedHelperIsNotStartedOverAndOver() = runTest {
        shizuku.outcome = StarterOutcome.Ran(1, listOf("no"))
        val turnOn = page(Kept(true))
        wait()
        assertEquals(1, shizuku.starts)
        turnOn.inFront(false)
        turnOn.shizuku.refresh()
        turnOn.inFront(true)
        wait()
        assertEquals("back on the page after a failure", 1, shizuku.starts)

        shizuku.outcome = StarterOutcome.Ran(0, emptyList())
        turnOn.asked()
        turnOn.shizuku.turnOn()
        runCurrent()
        mode.value = on
        wait(5_000)
        mode.value = lost
        wait()
        assertEquals("ended at once", 2, shizuku.starts)

        turnOn.shizuku.turnOn()
        runCurrent()
        mode.value = on
        wait(WindowTurnOn.STEADY_MS + 1)
        mode.value = lost
        wait(1_000)
        assertEquals("ended after it had worked", 4, shizuku.starts)
    }

    @Test
    fun allowGoesOnToTheStart() = runTest {
        shizuku.granted = false
        val turnOn = page(Kept(false))
        wait()
        turnOn.asked()
        turnOn.shizuku.allow()
        runCurrent()
        assertEquals("not before Shizuku allows it", 0, shizuku.starts)
        shizuku.granted = true
        shizuku.listener!!.onPermissionResult(true)
        runCurrent()
        assertEquals(1, shizuku.starts)
    }
}
