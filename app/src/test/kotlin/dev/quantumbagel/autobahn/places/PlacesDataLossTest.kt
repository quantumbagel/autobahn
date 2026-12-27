// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.talk.FaultyStoreFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors

/** Audit item 9: nothing the person kept is lost to a failed read, an early change, a race or a failed write. */
class PlacesDataLossTest {
    @get:Rule
    val folder = TemporaryFolder()

    private object Maps : IntentLauncher {
        override fun handlerLabel(intent: ViewIntent): String = "Maps"
        override fun launch(intent: ViewIntent): Boolean = true
    }

    /** What is on disk; a read fails while [unreadable], moving it aside while [stuck], a write while [full]. */
    private class Disk(
        var stored: List<Place>,
        var unreadable: Boolean = false,
        var stuck: Boolean = false,
        var full: Boolean = false,
    ) : PlacesPersistence {
        var saves = 0
        var keptAside = 0
        override fun load(): List<Place> {
            if (unreadable) throw IOException("injected read failure")
            return stored
        }

        override fun save(places: List<Place>) {
            if (full) throw IOException("write failed: ENOSPC (No space left on device)")
            saves++
            stored = places
        }

        override fun keepAside(): String {
            if (stuck) throw IOException("injected rename failure")
            keptAside++
            unreadable = false
            stored = emptyList()
            return "places.json.unreadable"
        }
    }

    private fun TestScope.service(disk: PlacesPersistence) = PlacesService(
        disk, IntentNavigation(Maps) { DisplayMode.LOCAL }, backgroundScope, StandardTestDispatcher(testScheduler),
    )

    @Test
    fun aListThatCouldNotBeReadIsNeverWrittenOver() = runTest {
        val disk = Disk(listOf(Place("Home", saved = true)), unreadable = true, stuck = true)
        val places = service(disk)
        places.load()
        runCurrent()
        places.go("Station")
        runCurrent()
        assertEquals(0, disk.saves)
        assertEquals(listOf(Place("Home", saved = true)), disk.stored)
        assertTrue(places.state.value?.problem is PlacesProblem.Unreadable)
    }

    @Test
    fun aListThatCouldNotBeReadIsKeptAsideBeforeAnythingIsSaved() = runTest {
        val disk = Disk(listOf(Place("Home", saved = true)), unreadable = true)
        val places = service(disk)
        places.load()
        runCurrent()
        assertEquals(1, disk.keptAside)
        assertEquals(PlacesProblem.KeptAside("places.json.unreadable"), places.state.value?.problem)
        places.go("Station")
        runCurrent()
        assertEquals(listOf(Place("Station")), disk.stored)
        assertNull("a saved change clears the notice", places.state.value?.problem)
    }

    @Test
    fun aChangeBeforeTheFirstLoadKeepsWhatWasStored() = runTest {
        val disk = Disk(listOf(Place("Home", saved = true)))
        val places = service(disk)
        places.go("Station")
        runCurrent()
        assertEquals(listOf(Place("Home", saved = true), Place("Station")), disk.stored)
    }

    @Test
    fun aChangeThatCannotBeWrittenSaysSoAndTheListStaysAsStored() = runTest {
        val disk = Disk(listOf(Place("Home")))
        val places = service(disk)
        places.load()
        runCurrent()
        disk.full = true
        places.setSaved("Home", true)
        runCurrent()
        val state = places.state.value!!
        assertEquals(listOf(Place("Home")), state.places)
        assertEquals(listOf(Place("Home")), disk.stored)
        assertTrue((state.problem as PlacesProblem.NotSaved).reason.contains("ENOSPC"))
        val tile = PlacesTileModel.from(state, dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision.OffTrip)
        assertEquals(state.problem, (tile as PlacesTileState.Ready).problem)

        disk.full = false
        places.setSaved("Home", true)
        runCurrent()
        assertEquals(listOf(Place("Home", saved = true)), disk.stored)
        assertNull(places.state.value?.problem)
    }

    @Test
    fun aSavedPlaceThatWouldGoIsAskedAboutFirst() {
        val home = Place("Home", true, "1 Example Road", pin = PlacePin.HOME)
        val flat = Place("Our flat", true, "3 Example Road", pin = PlacePin.HOME)
        val cafe = Place("Cafe", true, latitude = 39.96, longitude = -83.0)
        val here = listOf(home, cafe, Place("Gym", true), Place("Station", address = "Platform 1"))
        fun lost(before: Place?, after: Place) = (PlacesService.conflict(here, before, after) as? PlaceConflict.Replaces)?.places

        assertEquals("another Home", listOf(home), lost(null, flat))
        assertEquals("another place of that name", listOf(cafe), lost(null, Place(" cafe ", address = "elsewhere")))
        assertEquals("a name that is taken", listOf(cafe), lost(here[2], here[2].copy(label = "Cafe")))
        assertNull("its own edit", lost(home, flat))
        assertNull("the same again", lost(null, home))
        assertNull("a bare name loses nothing", lost(null, Place("Gym", address = "5 Example Road")))
        assertNull("where somebody only went is not kept", lost(null, Place("Station", address = "Platform 2")))
    }

    @Test
    fun oneTooManyIsRefusedAndNoneOfTheOthersGoes() = runTest {
        val full = (1..PlacesService.MAX_SAVED).map { Place("P$it", saved = true) }
        val disk = Disk(full)
        val places = service(disk)
        assertEquals(PlaceConflict.Full, PlacesService.conflict(full, null, Place("Cafe")))
        assertFalse(places.store(Place("Cafe"), Place("Cafe")))
        places.save(Place("Cafe"))
        runCurrent()
        assertEquals(full, disk.stored)
        // Home has a room of its own, and an edit takes none.
        assertTrue(places.store(Place("Home"), Place("Home", address = "1 Example Road", pin = PlacePin.HOME)))
        assertTrue(places.store(Place("P3"), Place("Cafe")))
        assertEquals(PlacesService.MAX_SAVED + 1, disk.stored.size)
        assertTrue(full.minus(full[2]).all { it in disk.stored })
    }

    @Test
    fun savedIsSaidOnlyOnceItIsStored() = runTest {
        val disk = Disk(listOf(Place("Home", saved = true)), full = true)
        val places = service(disk)
        assertFalse(places.store(Place("Cafe"), Place("Cafe")))
        assertTrue(places.state.value?.problem is PlacesProblem.NotSaved)
        disk.full = false
        assertTrue(places.store(Place("Cafe"), Place("Cafe")))
        assertEquals(listOf("Home", "Cafe"), disk.stored.map { it.label })
        assertEquals(NavOutcome.Opened("Cafe", "Maps", placeOnly = false), places.open(Place("Cafe"), onCar = false))
        assertNull(places.open(Place("  "), onCar = false))
    }

    @Test
    fun goingToAPlaceNeverChangesWhatWasSaved() = runTest {
        val home = Place("Home", true, "1 Example Road", pin = PlacePin.HOME)
        val disk = Disk(listOf(home))
        val places = service(disk)
        places.open(Place("home", address = "Somebody else's"), onCar = false)
        assertEquals(listOf(home), disk.stored)
    }

    @Test
    fun aRemovalCanBeTakenBackUntilSomethingElseChanges() = runTest {
        val all = listOf(Place("A", true), Place("B", true, "2 Example Road"), Place("Cafe"), Place("Station"))
        val disk = Disk(all)
        val places = service(disk)
        places.remove("b")
        runCurrent()
        assertEquals(listOf(all[1]), places.state.value?.removed)
        places.undoRemoval()
        runCurrent()
        assertEquals("where it stood", all, disk.stored)
        assertEquals(emptyList<Place>(), places.state.value?.removed)

        places.clearRecent()
        runCurrent()
        assertEquals(all.take(2), disk.stored)
        assertEquals(all.drop(2), places.state.value?.removed)
        places.save(Place("C"))
        runCurrent()
        assertEquals(emptyList<Place>(), places.state.value?.removed)
        places.undoRemoval()
        runCurrent()
        assertEquals("too late", listOf("A", "B", "C"), disk.stored.map { it.label })
    }

    @Test
    fun changesFromManyThreadsAreAllKept() {
        val labels = (1..PlacesService.MAX_RECENT).map { "Stop $it" }
        val disk = Disk(labels.map { Place(it) })
        val pool = Executors.newFixedThreadPool(4)
        val scope = CoroutineScope(SupervisorJob())
        try {
            val places = PlacesService(disk, IntentNavigation(Maps) { DisplayMode.LOCAL }, scope, pool.asCoroutineDispatcher())
            runBlocking { labels.map { places.setSaved(it, true) }.joinAll() }
            assertEquals(labels.map { Place(it, saved = true) }, disk.stored)
        } finally {
            scope.cancel()
            pool.shutdown()
        }
    }

    // ------------------------------------------------------------------ the file

    private fun path() = folder.root.toPath().resolve("places/places.json")

    private class Legacy(var text: String?) : LegacyPlaces {
        override fun read(): String? = text
        override fun clear() {
            text = null
        }
    }

    @Test
    fun theEarlierPreferencesEntryLoadsAndMovesToTheFileOnTheFirstSave() {
        val legacy = Legacy("""[{"label":"Home","saved":true},{"label":"Gym"}]""")
        val file = FilePlaces({ path() }, legacy)
        assertEquals(listOf(Place("Home", saved = true), Place("Gym")), file.load())
        file.save(listOf(Place("Home", saved = true)))
        assertNull(legacy.text)
        assertEquals(listOf(Place("Home", saved = true)), FilePlaces({ path() }, Legacy(null)).load())
    }

    @Test
    fun anUnreadableFileIsMovedAsideWithItsBytesAndAnEarlierOneIsNeverReplaced() {
        Files.createDirectories(path().parent)
        val file = FilePlaces({ path() })
        for (damage in listOf("[{ first", "[{ second")) {
            Files.write(path(), damage.toByteArray())
            try {
                file.load()
                throw AssertionError("a damaged list was read")
            } catch (expected: IOException) {
            }
            file.keepAside()
        }
        assertArrayEquals("[{ first".toByteArray(), Files.readAllBytes(path().resolveSibling("places.json.unreadable")))
        assertArrayEquals("[{ second".toByteArray(), Files.readAllBytes(path().resolveSibling("places.json.unreadable-2")))
        assertEquals(emptyList<Place>(), file.load())
    }

    @Test
    fun anUnreadableEarlierEntryIsCopiedAsideBeforeItIsRemoved() {
        val legacy = Legacy("not json")
        val file = FilePlaces({ path() }, legacy)
        try {
            file.load()
            throw AssertionError("a damaged entry was read")
        } catch (expected: IOException) {
        }
        assertEquals("places.json.unreadable", file.keepAside())
        assertNull(legacy.text)
        assertArrayEquals("not json".toByteArray(), Files.readAllBytes(path().resolveSibling("places.json.unreadable")))
        assertEquals(emptyList<Place>(), file.load())
    }

    @Test
    fun aSaveIsForcedToStorageBeforeTheRenameAndACutKeepsTheOldList() {
        val files = FaultyStoreFiles()
        val file = FilePlaces({ path() }, files = files)
        file.save(listOf(Place("Home")))
        assertEquals(listOf("places.json.tmp"), files.writes)
        val before = Files.readAllBytes(path())
        for (step in listOf(FaultyStoreFiles.Step.WRITE, FaultyStoreFiles.Step.FSYNC, FaultyStoreFiles.Step.RENAME)) {
            files.broken = step
            try {
                file.save(listOf(Place("Gym")))
                throw AssertionError("$step did not fail")
            } catch (expected: IOException) {
            }
            files.broken = null
            assertArrayEquals(step.name, before, Files.readAllBytes(path()))
            assertEquals(step.name, listOf(Place("Home")), file.load())
        }
    }
}
