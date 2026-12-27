// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Open on this phone" and pinned apps (audit R4, D4, B4): the car moving does not hold a launch back, a second request
 * for the same app within a moment is one launch, and an app that cannot be started is said plainly instead of ending
 * the collector.
 */
class AppLaunchGuardTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val launched = ArrayList<String>()
    private var answer: AppLauncher.Result = AppLauncher.Result.STARTED
    private val guard = AppLaunchGuard(monitor = { monitor }, now = clock::nowMs) { pkg ->
        launched += pkg
        answer
    }

    private fun drive() {
        val car = SignalSource("head unit", trusted = true, simulated = false)
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(50.0, SignalUnit.KM_PER_H), car, clock.nowMs()))
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE), car, clock.nowMs()))
    }

    @Test
    fun anAppRequestedBeforeTheCarMovedIsStillStarted() {
        // Home emitted the request, then the car moved before it was carried out on Main.
        drive()
        assertTrue(monitor.recheck().decision.restricted)
        assertEquals(AppLaunchGuard.Outcome.Started, guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
        assertEquals(listOf("com.example.music"), launched)
    }

    @Test
    fun aDoubleTapStartsTheAppOnce() {
        assertEquals(AppLaunchGuard.Outcome.Started, guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
        clock.advance(300)
        assertEquals(AppLaunchGuard.Outcome.Duplicate, guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
        // Another app at once, or the same one a moment later, is a new launch.
        assertEquals(AppLaunchGuard.Outcome.Started, guard.launch(HomeEffect.LaunchApp("com.example.maps", "Maps")))
        clock.advance(AppLaunchGuard.REPEAT_MS)
        assertEquals(AppLaunchGuard.Outcome.Started, guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
        assertEquals(listOf("com.example.music", "com.example.maps", "com.example.music"), launched)
    }

    @Test
    fun anAppThatCannotBeStartedIsSaidAndAFailedOneCanBeTriedAgainAtOnce() {
        answer = AppLauncher.Result.MISSING
        assertEquals(AppLaunchGuard.Outcome.Missing("Music"), guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
        answer = AppLauncher.Result.REFUSED
        assertEquals(AppLaunchGuard.Outcome.Refused("Music"), guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
        answer = AppLauncher.Result.STARTED
        assertEquals(AppLaunchGuard.Outcome.Started, guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
    }
}
