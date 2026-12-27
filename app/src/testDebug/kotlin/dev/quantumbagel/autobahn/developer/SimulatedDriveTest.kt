// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.vehicle.policy.DecisionCode
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.code
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimulatedDriveTest {
    private val clock = ManualClock(0)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val simulated = MutableStateFlow(false)

    /** Moves the vehicle clock with the test's virtual time, as the real monotonic clock moves with real time. */
    private fun TestScope.followTime() {
        backgroundScope.launch {
            while (true) {
                kotlinx.coroutines.delay(50)
                clock.set(testScheduler.currentTime)
            }
        }
    }

    @Test
    fun theBuiltInDrivePlaysIntoTheLiveMonitorParkDriveLightParkRelease() = runTest {
        followTime()
        val drive = SimulatedDrive(monitor, clock, backgroundScope, simulated)
        assertTrue(drive.start())
        runCurrent()
        assertTrue(simulated.value)
        assertEquals(DecisionCode.VERIFIED_PARK_GEAR, monitor.decision.value.code)

        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(DecisionCode.DRIVING_SPEED, monitor.decision.value.code)
        assertEquals("driving", (drive.state.value as SimulatedDrive.Status.Running).phase)

        advanceTimeBy(17_000)
        runCurrent()
        assertEquals("stopped-at-light", (drive.state.value as SimulatedDrive.Status.Running).phase)
        assertEquals(DecisionCode.DRIVING_GEAR_NOT_PARK, monitor.decision.value.code)

        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(DecisionCode.VERIFIED_PARK_GEAR, monitor.decision.value.code)

        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(SimulatedDrive.Status.Idle, drive.state.value)
        assertEquals(LinkState.NoCar, monitor.linkState)
        assertEquals(DecisionCode.OFF_TRIP, monitor.decision.value.code)
        assertFalse(simulated.value)
    }

    @Test
    fun stopReleasesOnlyTheSimulatedSessionAndACarSessionRefusesTheDrive() = runTest {
        followTime()
        val drive = SimulatedDrive(monitor, clock, backgroundScope, simulated)
        assertTrue(drive.start())
        advanceTimeBy(8_000)
        runCurrent()
        assertTrue(monitor.decision.value.restricted)
        drive.stop()
        assertEquals("stopping releases the simulated car surface", LinkState.NoCar, monitor.linkState)
        assertFalse(simulated.value)

        // A car session holds the monitor: the drive refuses, and never touches that session.
        monitor.onLink(LinkEvent.LinkUp("car-1"))
        assertFalse(drive.start())
        drive.stop()
        assertEquals(LinkState.Connected("car-1"), monitor.linkState)
    }

    @Test
    fun aRestartIsNotUndoneByTheOldRun() = runTest {
        followTime()
        val drive = SimulatedDrive(monitor, clock, backgroundScope, simulated)
        drive.start()
        drive.start()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(simulated.value)
        assertTrue(drive.state.value is SimulatedDrive.Status.Running)
        drive.stop()
        runCurrent()
        assertFalse(simulated.value)
    }
}
