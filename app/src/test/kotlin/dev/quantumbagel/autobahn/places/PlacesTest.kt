// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileTap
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)

    /** Records launches; [handles] says which URI schemes an installed app opens. */
    private class FakeLauncher(var handles: Set<String> = setOf("google.navigation", "geo")) : IntentLauncher {
        val launched = mutableListOf<String>()
        override fun handlerLabel(intent: ViewIntent): String? =
            "Maps".takeIf { intent.uri.substringBefore(':') in handles }

        override fun launch(intent: ViewIntent): Boolean {
            launched += intent.uri
            return true
        }
    }

    private fun TestScope.service(launcher: FakeLauncher, stored: InMemoryPlaces = InMemoryPlaces()) = PlacesService(
        stored,
        IntentNavigation(launcher) { DisplayMode.LOCAL },
        backgroundScope,
        StandardTestDispatcher(testScheduler),
    )

    @Test
    fun nothingIsReadUntilTheTileLoadsAndThenItSaysWhetherAMapAppExists() = runTest {
        val launcher = FakeLauncher(handles = emptySet())
        val places = service(launcher, InMemoryPlaces(listOf(Place("Home", saved = true))))
        runCurrent()
        assertNull(places.state.value)
        assertEquals(PlacesTileState.Loading, PlacesTileModel.from(places.state.value, monitor.recheck().decision))
        places.load()
        runCurrent()
        val ready = PlacesTileModel.from(places.state.value, monitor.recheck().decision) as PlacesTileState.Ready
        assertEquals(false, ready.available)
        assertEquals(listOf(Place("Home", saved = true)), ready.places)
        assertNull(ready.typing)
    }

    @Test
    fun goingSomewhereUsesTheAssistantsNavigationIntentsAndKeepsThePlaceAsRecent() = runTest {
        val launcher = FakeLauncher()
        val stored = InMemoryPlaces()
        val places = service(launcher, stored)
        places.load()
        places.go("  Main   Street\u0007 ")
        runCurrent()
        assertEquals(listOf("google.navigation:q=Main%20Street"), launcher.launched)
        assertEquals(NavOutcome.Opened("Main Street", "Maps", placeOnly = false), places.state.value?.last)
        assertEquals(listOf(Place("Main Street")), stored.load())

        // Only geo: handled: the place is shown, no route, and the tile says so.
        launcher.handles = setOf("geo")
        places.go("Station")
        runCurrent()
        assertEquals(NavOutcome.Opened("Station", "Maps", placeOnly = true), places.state.value?.last)
        assertEquals(listOf("Station", "Main Street"), stored.load().map { it.label })

        // Saved places come first and survive; recents are capped.
        places.setSaved("main street", true)
        runCurrent()
        repeat(PlacesService.MAX_RECENT + 3) { places.go("Stop $it") }
        runCurrent()
        val list = stored.load()
        assertEquals(Place("Main Street", saved = true), list.first())
        assertEquals(PlacesService.MAX_RECENT, list.count { !it.saved })
        places.remove("Main Street")
        runCurrent()
        assertTrue(stored.load().none { it.label == "Main Street" })
    }

    @Test
    fun noMapAppIsSaidPlainlyAndNothingIsKept() = runTest {
        val launcher = FakeLauncher(handles = emptySet())
        val stored = InMemoryPlaces()
        val places = service(launcher, stored)
        places.load()
        places.go("Airport")
        runCurrent()
        val last = places.state.value?.last as NavOutcome.Failed
        assertTrue(last.reason, last.reason.contains("map"))
        assertEquals(emptyList<Place>(), stored.load())
        assertNull(PlacesService.clean("   "))
    }

    @Test
    fun theTileHeaderOpensEntryAndRowsStartRoutesParkedOrDriving() = runTest {
        val launcher = FakeLauncher()
        val places = service(launcher, InMemoryPlaces(listOf(Place("Home", saved = true), Place("Gym"))))
        places.load()
        runCurrent()
        var entries = 0
        val def = PlacesTileDefinition({ places }, { monitor.recheck().decision }, { entries++ })
        fun tap(y: Double, h: Double = 300.0) = TileTap(PaneId("p"), emptyMap(), 40.0, y, 320.0, h)

        // Rows: 300 dp tall leaves room for two rows under the header, with or without the line below them.
        val header = PlacesTileModel.HEADER_DP
        val row = PlacesTileModel.ROW_DP
        assertEquals(2, PlacesTileModel.rows(300.0, says = true))
        assertEquals(2, PlacesTileModel.rows(300.0))
        assertEquals(TapEffect.Changed("places entry"), def.onTap(tap(10.0)))
        assertEquals(1, entries)
        def.onTap(tap(header + row + 10.0))
        runCurrent()
        assertEquals(listOf("google.navigation:q=Gym"), launcher.launched)
        assertEquals(TapEffect.None, def.onTap(tap(header + 2 * row + 5.0)))

        // Driving: the header still opens entry and a saved place still starts with one tap.
        val car = SignalSource("head unit", trusted = true, simulated = false)
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(50.0, SignalUnit.KM_PER_H), car, 9_900))
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE), car, 9_900))
        assertTrue(monitor.recheck().decision.restricted)
        val driving = PlacesTileModel.from(places.state.value, monitor.recheck().decision) as PlacesTileState.Ready
        assertNull(driving.typing)
        assertEquals(TapEffect.Changed("places entry"), def.onTap(tap(10.0)))
        assertEquals(2, entries)
        def.onTap(tap(header + 10.0))
        runCurrent()
        assertEquals("google.navigation:q=Home", launcher.launched.last())
    }

    @Test
    fun aBackupHasTheKeptPlacesOnlyAndRestoringAddsToTheOnesHere() = runTest {
        val stored = InMemoryPlaces(listOf(Place("Home", saved = true), Place("Cafe")))
        val places = service(FakeLauncher(), stored)
        // Asked before a tile ever loaded the list.
        assertEquals(listOf(Place("Home", saved = true)), places.kept())
        assertEquals(emptyList<Place>(), places.keep(listOf("home", " Work ", "Cafe").map { Place(it) }))
        assertEquals(listOf(Place("Home", true), Place("Work", true), Place("Cafe", true)), stored.load())
        val more = (1..12).map { Place("P$it") }
        assertEquals("twelve fit", listOf("P10", "P11", "P12"), places.keep(more).map { it.label })
        assertEquals(PlacesService.MAX_SAVED, places.kept().size)
    }

    @Test
    fun aRunningRouteIsGivenUpOnlyAfterAYes() = runTest {
        val launcher = FakeLauncher()
        var running = true
        val places = PlacesService(
            InMemoryPlaces(listOf(Place("Home", saved = true))), IntentNavigation(launcher) { DisplayMode.LOCAL },
            backgroundScope, StandardTestDispatcher(testScheduler), routing = { running },
        )
        places.load()
        runCurrent()
        val def = PlacesTileDefinition({ places }, { monitor.recheck().decision }, { error("entry") })
        fun tap(x: Double, y: Double) {
            def.onTap(TileTap(PaneId("p"), emptyMap(), x, y, 320.0, 400.0))
            runCurrent()
        }
        val row = PlacesTileModel.HEADER_DP + 10.0
        val answers = PlacesTileModel.HEADER_DP + PlacesTileModel.QUESTION_DP + 10.0
        tap(40.0, row)
        assertEquals("Home", places.state.value?.instead?.label)
        assertTrue(launcher.launched.isEmpty())
        tap(200.0, PlacesTileModel.HEADER_DP + 5.0)
        assertEquals("the question itself is no answer", "Home", places.state.value?.instead?.label)
        tap(40.0, answers)
        assertNull(places.state.value?.instead)
        assertTrue(launcher.launched.isEmpty())
        tap(40.0, row)
        tap(200.0, answers)
        assertEquals(listOf("google.navigation:q=Home"), launcher.launched)
        assertNull(places.state.value?.instead)
        // Whoever has asked already, like the sharing screen, does not leave a second question behind on the tile.
        places.go(Place("Garden"), replace = true)
        runCurrent()
        assertNull(places.state.value?.instead)
        assertEquals("google.navigation:q=Garden", launcher.launched.last())
        // An automation has nobody to ask, so it hears that the place waits, and the question is there to be answered.
        assertEquals(NavOutcome.Waiting("Home"), places.navigate("home"))
        assertEquals("Home", places.state.value?.instead?.label)
        assertEquals(2, launcher.launched.size)
        places.keepRoute()
        running = false
        val opened = places.navigate("home") as NavOutcome.Opened
        assertEquals("the kept place, by its own name", "Home", opened.place)
        assertNull(places.navigate("  "))
        tap(40.0, row)
        assertEquals(4, launcher.launched.size)
    }

    @Test
    fun theTurnTakesItsBandInEveryWindowTheTileFitsAndTheRowsMoveWithIt() {
        val turn = NextTurn("maps", "300 m", "Turn left", null, null, null)
        val ready = PlacesTileState.Ready(List(5) { Place("$it") }, null, true, null, turn = turn)
        fun at(y: Double, h: Double) = PlacesTileModel.targetAt(40.0, y, 280.0, h, ready)
        val top = PlacesTileModel.top(band = true)
        assertTrue("smallest window", top <= 200.0)
        assertEquals(0, PlacesTileModel.rows(200.0, band = true))
        assertNull(at(PlacesTileModel.HEADER_DP + 20.0, 400.0))
        assertEquals(PlacesTarget.Enter, at(10.0, 400.0))
        assertEquals(PlacesTarget.Row(0), at(top + 1.0, 400.0))
        assertNull(at(top + 1.0, 200.0))
    }

    @Test
    fun theLineUnderThePlacesTakesRoomOnlyWhileItSaysSomething() {
        val home = Place("Home", saved = true)
        val quiet = PlacesTileState.Ready(List(5) { Place("$it") }, null, true, null)
        assertFalse(quiet.says)
        assertFalse("asked above the list", quiet.copy(last = NavOutcome.Waiting("Home"), instead = home).says)
        val saying = listOf(
            quiet.copy(problem = PlacesProblem.NotSaved("full")), quiet.copy(last = NavOutcome.Failed("Home", "no app")),
            quiet.copy(last = NavOutcome.Opened("Home", "Maps", placeOnly = false)), quiet.copy(places = emptyList()),
        )
        for (state in saying) assertTrue("$state", state.says)

        // The smallest window has a place, and a tap on it finds that place and no other.
        val y = PlacesTileModel.HEADER_DP + 10.0
        assertEquals(PlacesTarget.Row(0), PlacesTileModel.targetAt(40.0, y, 280.0, 200.0, quiet))
        assertNull(PlacesTileModel.targetAt(40.0, y, 280.0, 200.0, quiet.copy(last = NavOutcome.Failed("Home", "no app"))))
        for (height in listOf(200.0, 240.0, 300.0, 420.0)) for (state in saying.dropLast(1) + quiet) {
            val rows = PlacesTileModel.rows(height, state.band, state.says)
            val found = (0 until 5).count {
                val middle = PlacesTileModel.top(state.band) + (it + 0.5) * PlacesTileModel.ROW_DP
                PlacesTileModel.targetAt(40.0, middle, 280.0, height, state) == PlacesTarget.Row(it)
            }
            assertEquals("$height $state", rows, found)
        }
    }

    @Test
    fun aMapAppInstalledSinceIsFoundByOpeningOrTappingAgain() = runTest {
        val launcher = FakeLauncher(handles = emptySet())
        val places = service(launcher, InMemoryPlaces(listOf(Place("Home", saved = true))))
        places.load()
        runCurrent()
        assertEquals(false, places.state.value?.available)
        launcher.handles = setOf("geo")
        places.load()
        runCurrent()
        assertEquals(true, places.state.value?.available)

        launcher.handles = emptySet()
        places.look()
        runCurrent()
        assertEquals(false, places.state.value?.available)
        launcher.handles = setOf("geo")
        val def = PlacesTileDefinition({ places }, { monitor.recheck().decision }, { })
        def.onTap(TileTap(PaneId("p"), emptyMap(), 40.0, 180.0, 320.0, 300.0))
        runCurrent()
        assertEquals(true, places.state.value?.available)
        assertTrue("the tap only looked", launcher.launched.isEmpty())
    }

    @Test
    fun anAddressOrAPositionIsWhatTheMapAppGetsNotThePersonsNameForIt() = runTest {
        val launcher = FakeLauncher()
        val home = Place("Home", saved = true, address = "1 Example Road, Town", pin = PlacePin.HOME)
        val places = service(launcher, InMemoryPlaces(listOf(home, Place("Gym", latitude = 39.96, longitude = -83.0))))
        places.go("home")
        runCurrent()
        places.go("Gym")
        runCurrent()
        assertEquals(
            listOf("google.navigation:q=1%20Example%20Road%2C%20Town", "google.navigation:q=39.96,-83.0"), launcher.launched,
        )
        assertEquals("the person's own name is what is said", "Gym", (places.state.value?.last as NavOutcome.Opened).place)
        assertEquals("going there by name keeps its address", home, places.state.value?.places?.first())
    }

    @Test
    fun homeAndWorkComeFirstAndOldPlacesWithOnlyANameKeepWorking() = runTest {
        val old = Json.decodeFromString<List<Place>>("""[{"label":"Home","saved":true},{"label":"Cafe"}]""")
        val stored = InMemoryPlaces(old)
        val places = service(FakeLauncher(), stored)
        places.load()
        runCurrent()
        assertEquals(listOf("Home", "Cafe"), places.state.value?.places?.map { it.label })
        places.save(Place("Work", address = "2 Example Road", pin = PlacePin.WORK))
        places.save(Place("Home", address = "1 Example Road", pin = PlacePin.HOME))
        places.go("Station")
        runCurrent()
        assertEquals(listOf("Home", "Work", "Station", "Cafe"), stored.load().map { it.label })
        assertEquals("the old Home became the pinned one", "1 Example Road", stored.load().first().address)
        // Another address for Home replaces it, whatever it is called.
        places.save(Place("Our flat", address = "3 Example Road", pin = PlacePin.HOME))
        runCurrent()
        assertEquals(listOf("Our flat", "Work"), stored.load().filter { it.pin != null }.map { it.label })
        assertTrue(stored.load().none { it.label == "Home" })
        assertEquals("""{"label":"Cafe"}""", Json.encodeToString(stored.load().last()))
    }

    @Test
    fun editingKeepsThePlaceWhereItStandsAndNonsenseIsDropped() = runTest {
        val stored = InMemoryPlaces(listOf(Place("A", true), Place("B", true), Place("C", true)))
        val places = service(FakeLauncher(), stored)
        places.replace(Place("B", true), Place("Bee", address = " 5  Example\nRoad ", latitude = 99.0, longitude = 5.0))
        runCurrent()
        assertEquals(listOf("A", "Bee", "C"), stored.load().map { it.label })
        assertEquals(Place("Bee", true, "5 ExampleRoad"), stored.load()[1])
        places.replace(Place("Bee", true), Place("C", address = "x"))
        runCurrent()
        assertEquals("one name, one place", listOf("A", "C"), stored.load().map { it.label })
        places.replace(Place("A"), Place("  "))
        runCurrent()
        assertEquals(2, stored.load().size)
        places.setSaved("A", false)
        runCurrent()
        assertEquals(listOf("C", "A"), stored.load().map { it.label })
    }

    @Test
    fun aBackupsHomeNeverReplacesTheOneHere() = runTest {
        val stored = InMemoryPlaces(listOf(Place("Home", true, "1 Example Road", pin = PlacePin.HOME)))
        val places = service(FakeLauncher(), stored)
        places.keep(listOf(Place("Old flat", true, "9 Example Road", pin = PlacePin.HOME), Place("Home", true, "elsewhere")))
        assertEquals("1 Example Road", stored.load().first { it.pin == PlacePin.HOME }.address)
        assertEquals(Place("Old flat", true, "9 Example Road"), stored.load().last())
    }

    @Test
    fun anAddressIsShownInTheCarOnlyWhereItExplainsAMatch() {
        val home = Place("Home", address = "1 Main Street")
        assertNull(addressShown(home, ""))
        assertNull(addressShown(home, "hom"))
        assertEquals("1 Main Street", addressShown(home, "main"))
        assertNull(addressShown(Place("Main Street", address = "1 Main Street"), "main"))
    }

    @Test
    fun whatIsTypedInTheCarFindsPlacesByNameAndAddress() {
        val all = listOf(Place("Home", address = "1 Main Street"), Place("Old Mainz road"), Place("Mainz"))
        assertEquals(listOf("Mainz", "Home", "Old Mainz road"), matching(all, "main").map { it.label })
        assertEquals(all, matching(all, " "))
        assertTrue(matching(all, "zoo").isEmpty())
        assertFalse("nobody's address in a log", "Main" in all.first().toString())
    }
}
