// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapHost
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.places.AppWindow
import dev.quantumbagel.autobahn.places.RouteWindows
import dev.quantumbagel.autobahn.places.ShownWindows
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWhileLockedTest {
    private val dropped = Diagnosis(DiagnosisCode.TRANSPORT_FAILURE)
    private fun state(link: LinkState, session: Int, up: SurfacePhase = SurfacePhase.SHOWING) =
        ProjectionState(link = link, generation = session, surface = SurfaceStatus(session, up))

    /** Each "ask" that follows a "stop" waits for the phone to be opened: a cable may lead to a stranger's receiver now. */
    @Test
    fun itIsAskedForAnewWithEveryCableButNotWhenThePairedCarComesBack() = runTest {
        val allowed = MutableStateFlow(false)
        val car = MutableStateFlow(ProjectionState())
        var wireless = true
        val asks = ArrayList<String>()
        fun asked() = asks.toList().also { asks.clear() }
        fun now(state: ProjectionState) {
            car.value = state
            runCurrent()
        }
        backgroundScope.launch { CarWhileLocked(allowed, car, { wireless }) { asks += if (it) "ask" else "stop" }.follow() }
        now(state(LinkState.Streaming(true), 1))
        assertEquals("nobody allowed it", emptyList<String>(), asked())
        allowed.value = true
        runCurrent()
        assertEquals(listOf("ask"), asked())

        now(state(LinkState.Reconnecting(1, 1_000, dropped), 1, SurfacePhase.RELEASED))
        now(state(LinkState.Opening(1, dropped), 1, SurfacePhase.RELEASED))
        now(state(LinkState.Streaming(true, attempt = 1), 2))
        now(state(LinkState.Streaming(true), 2))
        assertEquals("the paired car came back", emptyList<String>(), asked())

        wireless = false
        now(state(LinkState.Reconnecting(1, 1_000, dropped), 2, SurfacePhase.RELEASED))
        now(state(LinkState.Streaming(true, attempt = 1), 3))
        assertEquals(listOf("stop", "ask"), asked())
        // Pulled out and plugged in so fast that nobody saw the end of it.
        now(state(LinkState.Streaming(true), 4))
        assertEquals(listOf("stop", "ask"), asked())

        now(state(LinkState.Ended(dropped), 4, SurfacePhase.RELEASED))
        assertEquals(listOf("stop"), asked())
        now(state(LinkState.Streaming(true), 5))
        allowed.value = false
        runCurrent()
        assertEquals(listOf("ask", "stop"), asked())
    }

    @Test
    fun aRouteBehindTheLockOpensTheMapInTheCarWhenNoWindowHasOne() = runTest {
        val maps = MapApp("com.example.maps", "Maps", guides = true)
        val shown = MutableStateFlow(ShownWindows())
        val sent = ArrayList<Int>()
        var locked = true
        val routes = RouteWindows(
            shown = { shown }, mapApps = { listOf(maps) }, guiding = { null },
            open = { number, _, _ -> sent += number; 0 },
            restore = { pkg, _ -> shown.value = ShownWindows(listOf(AppWindow(pkg, number = 7, generation = 1, ready = true))) },
            instead = { onCar, apps -> apps.first().takeIf { onCar && locked } }, main = EmptyCoroutineContext,
        )
        val home = NavDestination(null, "Home", "1 Main Street", null, null)
        assertNull("not in the phone's window", routes.open(home, preview = false, onCar = false))
        assertEquals("Maps", routes.open(home, preview = false, onCar = true)!!.app)
        assertEquals(listOf(7), sent)
        // With the phone open it goes where it went before.
        locked = false
        shown.value = ShownWindows()
        assertNull(routes.open(home, preview = false, onCar = true))

        // Where no window takes it, nothing opens unseen on the phone's own locked screen.
        var away = true
        val launched = ArrayList<ViewIntent>()
        val phone = object : IntentLauncher {
            override fun handlerLabel(intent: ViewIntent) = "Maps"
            override fun launch(intent: ViewIntent) = launched.add(intent)
        }
        val navigation = IntentNavigation(phone, { MapHost(phoneAway = { away }) }) { DisplayMode.PROJECTED }
        assertTrue(navigation.navigate(home, preview = false) is NavigationResponse.Unavailable)
        assertTrue(launched.isEmpty())
        away = false
        assertTrue(navigation.navigate(home, preview = false) is NavigationResponse.Requested)
        assertEquals(1, launched.size)
    }
}
