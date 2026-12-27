// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.guest.Claim
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteWindowsTest {
    private val garden = NavDestination(null, "Garden", null, 39.96, -83.0)
    private val maps = AppWindow("maps", 1, 4, ready = true)
    private val osmand = AppWindow("net.osmand", 2, 7, ready = true)
    private val music = AppWindow("music", 3, 1, ready = true)

    private inner class Rig(test: TestScope, vararg windows: AppWindow, large: String? = null) {
        val car = MutableStateFlow(ShownWindows(windows.toList(), large))
        val phone = MutableStateFlow(ShownWindows())
        var chosen: String? = null
        var takes: (String) -> Boolean = { true }
        val opened = mutableListOf<Pair<Int, String>>()
        val restored = mutableListOf<String>()
        val routes = RouteWindows(
            shown = { if (it) car else phone },
            mapApps = { listOf(MapApp("maps", "Maps", true), MapApp("net.osmand", "OsmAnd", true), MapApp("rides", "Rides", false)) },
            preferred = { chosen },
            open = { number, _, links ->
                links.indexOfFirst(takes).takeIf { it >= 0 }?.also { opened += number to links[it] }
            },
            restore = { pkg, _ ->
                restored += pkg
                car.value = ShownWindows(car.value.windows.map { if (it.packageName == pkg) it.copy(ready = true, minimized = false) else it })
            },
            main = StandardTestDispatcher(test.testScheduler),
        )

        suspend fun go(onCar: Boolean = true) = routes.open(garden, preview = false, onCar)
    }

    @Test
    fun theMapWindowOnTheDisplayThatAskedTakesTheRoute() = runTest {
        val rig = Rig(this, music, maps)
        assertEquals(WindowRoute("Maps", route = true), rig.go())
        assertEquals(listOf(1 to "google.navigation:q=39.96,-83.0"), rig.opened)
        assertNull("the phone shows no map", rig.go(onCar = false))
        assertEquals(1, rig.opened.size)
    }

    @Test
    fun aWindowThatOnlyShowsThePlaceSaysSo() = runTest {
        val rig = Rig(this, maps)
        rig.takes = { it.startsWith("geo:") }
        val shown = rig.go()!!
        assertEquals(WindowRoute("Maps", route = false), shown)
        assertEquals(NavigationShown.PLACE_ONLY, shown.response().shown)
        rig.takes = { false }
        assertNull("nothing was opened, so the phone is next", rig.go())
    }

    @Test
    fun ofSeveralMapsTheChosenThenTheLargeThenOneThatGuides() = runTest {
        val rides = AppWindow("rides", 9, 1, ready = true)
        assertEquals("Maps", Rig(this, rides, maps, osmand).go()?.app)
        assertEquals("OsmAnd", Rig(this, maps, osmand, large = "net.osmand").go()?.app)
        val rig = Rig(this, maps, osmand, large = "maps")
        rig.chosen = "net.osmand"
        assertEquals("OsmAnd", rig.go()?.app)
        rig.chosen = "app.organicmaps"
        assertEquals("a choice with no window here", "Maps", rig.go()?.app)
        assertEquals("Rides", Rig(this, rides).go()?.app)
    }

    @Test
    fun aMapThatIsStillStartingIsWaitedForButNotForever() = runTest {
        val rig = Rig(this, maps.copy(ready = false))
        val going = async { rig.go() }
        runCurrent()
        assertTrue(rig.opened.isEmpty())
        // It was restarted meanwhile: the attempt that runs now gets the link.
        rig.car.value = ShownWindows(listOf(maps.copy(number = 5)))
        assertEquals("Maps", going.await()?.app)
        assertEquals(5, rig.opened.single().first)
        val stuck = Rig(this, maps.copy(ready = false))
        val before = currentTime
        assertNull(stuck.go())
        assertEquals(8_000, currentTime - before)
    }

    @Test
    fun aSharedPlaceIsOfferedTheCarOnlyWhileItShowsAMap() = runTest {
        assertTrue(Rig(this, music, maps).routes.shows(onCar = true))
        assertFalse("the phone shows no map", Rig(this, music, maps).routes.shows(onCar = false))
        assertFalse(Rig(this, music).routes.shows(onCar = true))
    }

    @Test
    fun aMinimizedMapComesBackForIt() = runTest {
        val rig = Rig(this, music, maps.copy(ready = false, minimized = true))
        assertEquals("Maps", rig.go()?.app)
        assertEquals(listOf("maps"), rig.restored)
    }

    @Test
    fun placesSaysWhereItReallyWentAndKeepsIt() = runTest {
        val rig = Rig(this, maps)
        var phoneRequests = 0
        val phone = object : NavigationPort {
            override val available = true
            override suspend fun navigate(destination: NavDestination, preview: Boolean): NavigationResponse {
                phoneRequests++
                return NavigationResponse.Requested("Maps", false, NavigationShown.OPENED_ON_PHONE)
            }
        }
        val places = PlacesService(
            InMemoryPlaces(), phone, backgroundScope, StandardTestDispatcher(testScheduler),
            window = { to, onCar -> rig.routes.open(to, false, onCar) },
        )
        places.go("Garden", onCar = true)
        runCurrent()
        assertEquals(NavOutcome.Opened("Garden", "Maps", placeOnly = false, inWindow = true), places.state.value?.last)
        assertEquals(0, phoneRequests)
        places.go("Museum", onCar = false)
        runCurrent()
        assertEquals(NavOutcome.Opened("Museum", "Maps", placeOnly = false), places.state.value?.last)
        assertEquals(1, phoneRequests)
        assertEquals(listOf("Museum", "Garden"), places.state.value?.places?.map { it.label })
    }

    @Test
    fun theChosenMapAppIsKeptAndOneThatWentAwayIsNotUsed() {
        val installed = mutableListOf(MapApp("maps", "Maps", true), MapApp("net.osmand", "OsmAnd", true))
        val store = object : MapChoiceStore {
            var kept: String? = null
            override fun read() = kept
            override fun write(packageName: String?) {
                kept = packageName
            }
        }
        val apps = MapApps({ installed.toList() }, store)
        assertNull(apps.look().chosen)
        apps.choose("net.osmand")
        assertEquals("net.osmand", apps.state.value?.chosen)
        val away = installed.removeAt(1)
        assertNull(apps.look().chosen)
        installed += away
        assertEquals("back after its update", "net.osmand", apps.look().chosen)
        assertTrue(MapApps({ error("binder") }, store).look().installed.isEmpty())
    }

    @Test
    fun onlyWindowsThatRunOnTheDisplayThatAskedCount() {
        val map = PaneContent.App("maps", HostingMode.EMBEDDED, "Maps")
        val panes = listOf(Pane(PaneId("a"), PaneContent.Tile("clock")), Pane(PaneId("b"), map))
        val document = DefaultScreens.builtIn().copy(
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        val slot = AppPaneSlot(PaneId("b"), 3, 2, map, PaneState.INTERACTIVE, null)
        val ui = HomeUiState(
            DisplayProfiles.TABLET, document = document, appPanes = mapOf(slot.pane to slot), appWindowsOn = true,
            appsOnCar = true,
        )
        assertEquals(ShownWindows(listOf(AppWindow("maps", 3, 2, ready = true))), shownWindows(ui, null, onCar = true))
        // The phone's own layout, while the car shows its own: an app that is in both runs on the car's display.
        val mine = ShownWindows(listOf(AppWindow("maps", 3, 2, ready = true)))
        assertEquals("a map only the phone has", mine, shownWindows(ui, null, onCar = false))
        assertEquals("in both", ShownWindows(), shownWindows(ui.copy(appsElsewhere = setOf(PaneId("b"))), null, onCar = false))
        assertEquals("arranging the car's", ShownWindows(), shownWindows(ui.copy(appsElsewhere = null), null, onCar = false))
        assertEquals("no car picture", ShownWindows(), shownWindows(ui.copy(appsOnCar = false), null, onCar = true))
        assertEquals(ShownWindows(), shownWindows(ui.copy(appWindowsOn = false), null, onCar = true))
        val starting = ui.copy(appPanes = mapOf(slot.pane to slot.copy(state = PaneState.REQUESTED)))
        assertEquals(false, shownWindows(starting, null, onCar = true).windows.single().ready)
        val away = ui.copy(document = document.copy(layout = document.layout.copy(minimized = PaneId("b"))))
        assertEquals(AppWindow("maps", 3, 2, ready = false, minimized = true), shownWindows(away, null, true).windows.single())
        val guest = Guest(Claim(0, false), "net.osmand", "OsmAnd", BannerTarget.FULLSCREEN, Stage.LIVE, 5)
        val over = shownWindows(ui, guest, onCar = true)
        assertEquals("net.osmand", over.large)
        assertEquals(AppWindow("net.osmand", 0, 5, ready = true), over.windows.last())
        assertEquals(1, shownWindows(ui, guest.copy(stage = Stage.HIDDEN), onCar = true).windows.size)
        assertEquals("the temporary window is the car's", mine, shownWindows(ui, guest, onCar = false))
    }
}
