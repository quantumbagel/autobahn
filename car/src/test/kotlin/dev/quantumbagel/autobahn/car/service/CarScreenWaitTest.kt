// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * A car that shows its own screen (reverse camera, radio) is a healthy session, not a stall: the host's phase says
 * [Phase.WAITING_FOR_CAR_SCREEN] for as long as the car withholds video focus, before the first picture and after the
 * car takes its screen back, and the link stays up. Simulated, virtual time, both behaviours.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class CarScreenWaitTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    @Test
    fun theStateSaysTheCarShowsItsOwnScreenUntilItSwitchesAndAgainWhenItTakesItBack() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        var sim: SimulatedHeadUnit? = null
        val port = object : AccessoryPort {
            override suspend fun requestPermission(): Boolean = true
            override suspend fun open(): LinkTransport {
                val link = MemoryLink.pair()
                sim = SimulatedHeadUnit(link.headUnit, unit.profile, HeadUnitFaults(grantFocus = false), clock)
                    .also { it.start(backgroundScope) }
                return link.phone
            }
        }
        val hostScope = CoroutineScope(coroutineContext + Job())
        val phone = throwawayPhone("Autobahn focus wait test")
        val link = hostLinkController(
            hostScope, port, { phone }, CarProjectionConfig.DEFAULT_SESSION, clock, ReconnectPolicy.NONE, LinkSignals(),
        )
        var waiting = false
        backgroundScope.launch { awaitingCarScreen(link.session).collect { waiting = it } }
        fun phase() = phaseOf(link.state.value, waiting)

        assertEquals(Phase.IDLE, phase())
        link.accessoryAttached(permitted = true)
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(
            "a minute on the car's own screen is still a live link: ${link.state.value}",
            link.state.value.isLive
        )
        assertEquals(Phase.WAITING_FOR_CAR_SCREEN, phase())

        sim!!.setVideoFocus(true)
        withTimeout(10_000) { link.state.first { it is LinkState.Streaming && it.videoFocused } }
        runCurrent()
        assertFalse(waiting)
        assertEquals(Phase.PROJECTING, phase())

        sim!!.setVideoFocus(false)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("the car took its screen back", Phase.WAITING_FOR_CAR_SCREEN, phase())
        sim!!.setVideoFocus(true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(Phase.PROJECTING, phase())

        link.stop()
        withTimeout(10_000) { link.state.first { it is LinkState.Ended } }
        runCurrent()
        assertFalse("nothing is awaited once the session ended", waiting)
        assertEquals(Phase.ENDED, phase())
        hostScope.coroutineContext[Job]!!.cancel()
    }

    @Test
    fun onlyALiveSessionCanBeWaitingForTheCarsScreen() {
        assertEquals(Phase.CONNECTING, phaseOf(LinkState.Connecting(SessionStage.DISPLAY), awaitingCarScreen = false))
        assertEquals(
            Phase.WAITING_FOR_CAR_SCREEN,
            phaseOf(LinkState.Connecting(SessionStage.DISPLAY), awaitingCarScreen = true),
        )
        assertEquals(Phase.WAITING_FOR_CAR_SCREEN, phaseOf(LinkState.Streaming(videoFocused = false), true))
        assertEquals(Phase.PROJECTING, phaseOf(LinkState.Streaming(videoFocused = true), false))
        assertEquals(Phase.STOPPING, phaseOf(LinkState.Stopping(), true))
        assertEquals(Phase.ENDED, phaseOf(LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED)), true))
    }
}
