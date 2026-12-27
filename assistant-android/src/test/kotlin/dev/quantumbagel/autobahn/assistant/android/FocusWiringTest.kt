// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** F-11: the host's focus reaches the assistant's view of the screen; without a Retry hook there is none. */
class FocusWiringTest {
    @Test
    fun `the host's focus is the session's focused pane and no retry hook is invented`() = runTest {
        val clock = Clock { testScheduler.currentTime }
        val vclock = VehicleClock { testScheduler.currentTime }
        val tiles = TileRegistry.builtIn()
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:clock", "tile:media")), clock), tiles, clock,
            { DisplayProfiles.WIDE_CAR }, VehicleBridge.parkGate { monitor },
        )
        var focused: PaneId? = PaneId("p2")
        val runtime = AssistantRuntime(
            AssistantRuntimeTest.CountingPlatform(backgroundScope), backgroundScope,
            AssistantDeps(
                editor = { editor }, tiles = tiles, profile = { DisplayProfiles.WIDE_CAR }, monitor = monitor,
                rail = FakeRailNavigator(), clock = clock, focus = { focused },
            ),
        )
        runtime.onSettingsIntent(SettingsIntent.SetEnabled(true))
        settle()
        val dashboard = runtime.session!!.dashboard!!
        assertEquals(PaneId("p2"), dashboard.view().focused)
        focused = null
        assertNull(dashboard.view().focused)
        assertNull(dashboard.showAgain)
    }
}
