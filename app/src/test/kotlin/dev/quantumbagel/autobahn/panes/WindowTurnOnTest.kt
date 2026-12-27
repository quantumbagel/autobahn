// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.R as WindowsR
import dev.quantumbagel.autobahn.core.screen.PaneId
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turn on in a window: one tap where that is enough, else one sentence and the page on the phone. */
class WindowTurnOnTest {
    private class FakeShizuku : ShizukuGateway {
        var installed = true
        var alive = true
        var version = 13
        var uid = 2000
        var granted = true
        var starts = 0
        var listener: ShizukuGateway.Listener? = null
        var outcome: StarterOutcome = StarterOutcome.Ran(0, emptyList())

        override fun isInstalled() = installed
        override fun binderAlive() = alive
        override fun isPreV11() = false
        override fun serverVersion() = version
        override fun uid() = uid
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

    private val shizuku = FakeShizuku()
    private val mode = MutableStateFlow<ModeState>(ModeState.Off)
    private val on = ModeState.On("1", emptySet())
    private var pages = 0

    private fun TestScope.windows(): WindowTurnOn {
        val controller = ShizukuController(
            shizuku, "/data/app/autobahn/base.apk", backgroundScope, StandardTestDispatcher(testScheduler),
            connectWaitMs = 5_000,
        )
        return WindowTurnOn(controller, mode, backgroundScope, openPage = { pages++ }).also { runCurrent() }
    }

    private val render = AppPaneRender(
        PaneId("p1"), "com.example.music", "Music", AppPaneShow.OFF, 1, 1,
        interactionAllowed = false, offerOpenOnPhone = false,
    )

    private fun WindowTurnOn.onCar() = WindowCovers.of(render, WindowSituation(mode.value, step.value, onPhone = false))!!

    @Test
    fun withShizukuReadyOneTapStartsTheHelperAndNothingElseIsAsked() = runTest {
        val w = windows()
        assertEquals(WindowsR.string.windows_pane_off, w.onCar().message)
        assertEquals(CoverAction.TURN_ON, w.onCar().action)
        w.turnOn()
        w.turnOn() // a second tap while it starts
        runCurrent()
        assertEquals(1, shizuku.starts)
        assertEquals(WindowsR.string.windows_pane_connecting, w.onCar().message)
        assertNull("nothing to press while it starts", w.onCar().action)
        mode.value = ModeState.Connecting
        runCurrent()
        mode.value = on
        runCurrent()
        assertEquals(HelperStep.NONE, w.step.value)
        assertEquals("the phone was not needed", 0, pages)
        assertNull("it stops listening", shizuku.listener)
    }

    @Test
    fun everythingInTheWayIsOneSentenceOnTheCarAndThePageOnThePhone() = runTest {
        fun pressed(setup: FakeShizuku.() -> Unit): Int {
            shizuku.apply { installed = true; alive = true; version = 13; uid = 2000; granted = true }.setup()
            val before = pages
            val w = windows()
            w.turnOn()
            runCurrent()
            assertEquals("the page opens", before + 1, pages)
            assertEquals("it can be pressed again", CoverAction.TURN_ON, w.onCar().action)
            val onPhone = WindowCovers.of(render, WindowSituation(mode.value, w.step.value))!!
            assertEquals(WindowsR.string.windows_pane_off, onPhone.message)
            return w.onCar().message
        }
        assertEquals(R.string.window_phone_install, pressed { installed = false; alive = false })
        assertEquals(R.string.window_phone_start, pressed { alive = false })
        assertEquals(R.string.window_phone_update, pressed { version = 12 })
        assertEquals(R.string.window_phone_allow, pressed { granted = false })
        assertEquals(R.string.window_phone_restart, pressed { uid = 0 })
        assertEquals(0, shizuku.starts)
        assertEquals(R.string.window_phone_failed, pressed { outcome = StarterOutcome.Ran(1, listOf("x")) })
    }

    @Test
    fun whenShizukuComesUpTheWindowOffersTurnOnAgainButStartsNothing() = runTest {
        shizuku.alive = false
        val w = windows()
        w.turnOn()
        runCurrent()
        assertEquals(R.string.window_phone_start, w.onCar().message)
        shizuku.alive = true
        shizuku.listener!!.onBinderReceived()
        runCurrent()
        assertEquals(WindowsR.string.windows_pane_off, w.onCar().message)
        advanceTimeBy(60 * 60_000L)
        assertEquals("never by itself", 0, shizuku.starts)
        w.turnOn()
        runCurrent()
        assertEquals(1, shizuku.starts)
    }

    @Test
    fun aHelperThatNeverConnectsOpensThePageAndSaysSo() = runTest {
        val w = windows()
        w.turnOn()
        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(1, pages)
        assertEquals(R.string.window_phone_failed, w.onCar().message)
    }

    @Test
    fun nothingIsSaidAboutShizukuBeforeSomebodyPresses() = runTest {
        shizuku.alive = false
        val w = windows()
        w.shizuku.attach() // the page looks at it
        runCurrent()
        assertEquals(HelperStep.NONE, w.step.value)
        assertEquals(WindowsR.string.windows_pane_off, w.onCar().message)
    }

    @Test
    fun aHelperThatStoppedIsTurnedOnTheSameWay() = runTest {
        mode.value = ModeState.Lost(LostReason.CompanionStopped("ended"))
        val w = windows()
        assertEquals(WindowsR.string.windows_pane_needs_restart, w.onCar().message)
        assertEquals(CoverAction.TURN_ON, w.onCar().action)
        w.turnOn()
        runCurrent()
        assertEquals(1, shizuku.starts)
    }

    @Test
    fun anAndroidVersionWithoutItOffersDetailsAndARunningAppOffScreenSaysNothing() = runTest {
        val w = windows()
        val unsupported = WindowCovers.of(render, WindowSituation(ModeState.Unsupported("x"), onPhone = false))!!
        assertEquals(CoverAction.DETAILS, unsupported.action)
        w.details()
        assertEquals(1, pages)
        assertNull(WindowCovers.of(render, WindowSituation(on, onPhone = false)))
        val phone = WindowCovers.of(render.copy(offerOpenOnPhone = true), WindowSituation(ModeState.Off))!!
        assertEquals(CoverAction.OPEN_ON_PHONE, phone.secondAction)
        assertTrue(phone.action == CoverAction.TURN_ON)
        val car = WindowCovers.of(render, WindowSituation(ModeState.Off, onPhone = false))!!
        assertEquals("the car can put something else in the window", CoverAction.CHOOSE, car.secondAction)
    }
}
