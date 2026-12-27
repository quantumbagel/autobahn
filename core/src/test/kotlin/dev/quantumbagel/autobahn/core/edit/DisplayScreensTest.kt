// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.changedFrom
import dev.quantumbagel.autobahn.core.store.CarScreenStores
import dev.quantumbagel.autobahn.core.store.CommitResult
import dev.quantumbagel.autobahn.core.store.FileCarScreenStores
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryCarScreenStores
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.store.SharedNamesStore
import dev.quantumbagel.autobahn.core.store.StoreTransaction
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/** One current layout per display: the design of [DisplayScreens], on memory and on files. */
class DisplayScreensTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private val start = rowDoc(tile("clock"), tile("trip"))
    private var n = 0

    private fun editor(store: ScreenStore, look: (() -> ThemeRef)? = null, car: Boolean = look != null) = ScreenEditor(
        store = store,
        registry = TileRegistry.builtIn(),
        clock = clock,
        activeProfile = { if (car) DisplayProfiles.WIDE_CAR else DisplayProfiles.TABLET },
        driving = DrivingCheck.UNRESTRICTED,
        capability = CapabilityCheck.ANY,
        look = look,
    )

    private fun screens(
        phoneStore: ScreenStore = InMemoryScreenStore(start, clock), stores: CarScreenStores = InMemoryCarScreenStores(clock),
    ) = DisplayScreens(editor(phoneStore), phoneStore, stores, clock) { _, store, look -> editor(store, look) }

    private fun DisplayScreens.live(car: String?) = if (car == null) phone.live else open(car).live

    private fun DisplayScreens.run(car: String?, op: EditOp, temporary: Boolean = false, confirmed: Boolean = false): EditResult =
        submit(car, EditRequest("r${++n}", EditSource.TOUCH, live(car).revision, op, temporary, confirmed))

    private fun DisplayScreens.ok(car: String?, op: EditOp, temporary: Boolean = false, confirmed: Boolean = false) =
        run(car, op, temporary, confirmed).let { assertTrue("$op: $it", it is EditResult.Committed) }

    private fun DisplayScreens.content(car: String?, pane: String): PaneContent? = live(car).layout.content(id(pane))

    private val a = "acme/roadster/2026"
    private val b = "picture:800x480@160"

    @Test
    fun aCarStartsWithThePhonesLayoutAndTheTwoGoTheirOwnWays() {
        val s = screens()
        assertEquals(start.layout, s.open(a).live.layout)
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")))
        assertEquals(start.layout, s.phone.live.layout)
        s.ok(null, EditOp.ClosePane(id("b")))
        assertEquals(2, s.live(a).layout.panes.size)
        assertEquals(1, s.phone.live.layout.panes.size)
    }

    @Test
    fun connectingAndDisconnectingLeavesThePhoneAsItWasAndTheCarFindsItsOwnAgain() {
        val s = screens()
        s.ok(null, EditOp.SaveAs("Work"))
        val phone = s.phone.live
        s.open(a) { start.copy(layout = rowDoc(tile("media")).layout) }
        s.ok(a, EditOp.SaveAs("Drive"))
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true)
        s.close(a)
        assertEquals(phone, s.phone.live)
        // It was not saved when the cable came out, and is there all the same.
        val again = s.open(a) { error("it has one") }
        assertEquals(tile("vehicle", mapOf("reading" to "speed")), again.live.layout.content(id("a")))
        assertEquals("Drive", again.live.activeScreen)
        assertFalse(again.hasUnsavedChanges)
    }

    @Test
    fun eachDisplayUndoesOnlyItsOwnSteps() {
        val s = screens()
        s.open(a)
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")))
        s.ok(null, EditOp.ReplaceContent(id("b"), tile("media")))
        s.ok(b.also { s.open(it) }, EditOp.ClosePane(id("a")))
        assertTrue(s.undoAvailable(a))
        s.ok(a, EditOp.Undo)
        assertEquals(tile("clock"), s.content(a, "a"))
        assertEquals("the phone kept its change", tile("media"), s.content(null, "b"))
        assertFalse(s.undoAvailable(a))
        assertTrue(s.run(a, EditOp.Undo) is EditResult.Rejected)
        s.ok(null, EditOp.Undo)
        assertEquals(tile("trip"), s.content(null, "b"))
        assertEquals(1, s.live(b).layout.panes.size)
    }

    @Test
    fun savedLayoutsAreSharedAndAnotherDisplaysUpdateReadsAsChanged() {
        val s = screens()
        s.open(a)
        s.ok(null, EditOp.SaveAs("Weekend"))
        assertEquals(listOf("Weekend"), s.open(a).namedScreens)
        s.ok(a, EditOp.SwitchTo("Weekend"))
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("media")))
        s.ok(a, EditOp.SaveAs("Weekend"))
        val saved = s.phone.namedScreenLayouts
        assertEquals(tile("media"), saved.single().layout.content(id("a")))
        assertEquals("the phone did not move, but is no longer as saved", "Weekend", s.phone.live.changedFrom(saved)?.name)
        assertNull(s.live(a).changedFrom(saved))
    }

    @Test
    fun aRenameAndADeleteAreFollowedByEveryDisplayAlsoOneThatIsNotConnected() {
        val s = screens()
        s.ok(null, EditOp.SaveAs("Weekend"))
        s.open(a)
        s.open(b)
        s.close(b)
        val undoOnCar = s.undoAvailable(a)
        s.ok(a, EditOp.RenameScreen("weekend", "Trip"))
        assertEquals("Trip", s.phone.live.activeScreen)
        assertEquals("Trip", s.live(a).activeScreen)
        assertEquals("Trip", s.open(b).live.activeScreen)
        assertEquals("a name is not a step", undoOnCar, s.undoAvailable(a))
        s.close(b)
        s.ok(null, EditOp.DeleteScreen("Trip"), confirmed = true)
        assertEquals(listOf(null, null, null), listOf(null, a, b).map { s.live(it).activeScreen })
        assertEquals(start.layout, s.live(b).layout)
        assertEquals(emptyList<String>(), s.phone.namedScreens)
    }

    @Test
    fun unsavedChangesFollowANameToo() {
        val s = screens()
        s.ok(null, EditOp.SaveAs("Weekend"))
        s.ok(null, EditOp.ReplaceContent(id("a"), tile("media")), temporary = true)
        s.open(a)
        s.ok(a, EditOp.RenameScreen("Weekend", "Trip"))
        assertTrue(s.phone.hasUnsavedChanges)
        assertEquals("Trip", s.phone.live.activeScreen)
        assertEquals(tile("media"), s.content(null, "a"))
        s.ok(null, EditOp.Undo)
        assertEquals("Trip", s.phone.live.activeScreen)
    }

    @Test
    fun eachDisplayHasItsOwnRailAndPinsAndUndoesThemItself() {
        val s = screens()
        s.ok(null, EditOp.PinShortcut("org.example.music", "Music"))
        s.open(a)
        assertEquals("a new car starts with the phone's pins", s.phone.live.rail, s.live(a).rail)
        val phone = s.phone.live
        s.ok(a, EditOp.PinShortcut("org.example.maps", "Maps"))
        s.ok(a, EditOp.SetDockPosition(DockPosition.END))
        assertEquals(phone, s.phone.live)
        assertEquals(listOf("org.example.music", "org.example.maps"), s.live(a).rail.shortcuts.map { it.packageName })
        s.ok(null, EditOp.UnpinShortcut(phone.rail.items.first { it.id.contains("music") }.id))
        s.ok(a, EditOp.Undo)
        assertEquals(phone.rail.dock, s.live(a).rail.dock)
        s.ok(a, EditOp.Undo)
        assertEquals(phone.rail, s.live(a).rail)
        assertTrue(s.phone.live.rail.shortcuts.isEmpty())
    }

    @Test
    fun theThemeIsOneForAllAndACarsUndoTakesItsOwnChangeOfItBack() {
        val s = screens()
        s.open(a)
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")))
        s.ok(a, EditOp.SetTheme(ThemeRef(ThemeMode.NIGHT)))
        assertEquals(ThemeMode.NIGHT, s.phone.live.theme.mode)
        assertEquals(s.phone.live.theme, s.live(a).theme)
        s.ok(a, EditOp.Undo)
        assertEquals(start.theme, s.phone.live.theme)
        assertEquals("the older step is still there", tile("vehicle", mapOf("reading" to "speed")), s.content(a, "a"))
        s.ok(a, EditOp.Undo)
        assertEquals(tile("clock"), s.content(a, "a"))
    }

    @Test
    fun aCarsUndoNeverTakesBackWhatThePhoneDidSince() {
        val s = screens()
        s.open(a)
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")))
        s.ok(a, EditOp.SetTheme(ThemeRef(ThemeMode.NIGHT)))
        s.ok(null, EditOp.ReplaceContent(id("b"), tile("media")))
        s.ok(a, EditOp.Undo)
        assertEquals(tile("media"), s.content(null, "b"))
        assertEquals(ThemeMode.NIGHT, s.live(a).theme.mode)
        assertEquals(tile("clock"), s.content(a, "a"))
    }

    @Test
    fun aCarKeepsItsDayOrNightUntilSomebodyChoosesOnThePhone() {
        val s = screens()
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.DAY)))
        val phone = s.phone.live
        s.open(a, ThemeMode.NIGHT)
        assertEquals("connecting changes nothing on the phone", phone, s.phone.live)
        assertEquals(ThemeMode.NIGHT, s.live(a).theme.mode)
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.DAY, accent = "#ff8800")))
        assertEquals(ThemeRef(ThemeMode.NIGHT, accent = "#ff8800"), s.live(a).theme)
        // Day is what the phone has already, and picking it there is still picking it.
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.DAY, accent = "#ff8800")))
        assertEquals(ThemeMode.DAY, s.live(a).theme.mode)
    }

    @Test
    fun anAutomationsDayOrNightIsForOneDisplayUntilSomebodyChooses() {
        val s = screens()
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.DAY)))
        s.open(a)
        s.open(b)
        val phone = s.phone.live
        val undo = s.undoAvailable(a)
        assertNull(s.setMode(a, ThemeMode.NIGHT, "auto-1"))
        assertEquals(listOf(ThemeMode.NIGHT, ThemeMode.DAY), listOf(a, b).map { s.live(it).theme.mode })
        assertEquals("the phone is as it was", phone, s.phone.live)
        assertEquals("it is no step of the car's", undo, s.undoAvailable(a))

        // The phone's, and both cars keep what they have.
        assertNull(s.setMode(null, ThemeMode.HIGH_CONTRAST, "auto-2"))
        assertEquals(ThemeMode.HIGH_CONTRAST, s.phone.live.theme.mode)
        assertEquals(listOf(ThemeMode.NIGHT, ThemeMode.DAY), listOf(a, b).map { s.live(it).theme.mode })
        s.ok(null, EditOp.Undo)
        assertEquals("a person's Undo is a choice", phone.theme, s.phone.live.theme)
        assertEquals(listOf(ThemeMode.DAY, ThemeMode.DAY), listOf(a, b).map { s.live(it).theme.mode })

        assertNull(s.setMode(a, ThemeMode.NIGHT, "auto-3"))
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.AUTO)))
        assertEquals(ThemeMode.AUTO, s.live(a).theme.mode)
    }

    @Test
    fun anAccentPickedOnTheCarsLookDoesNotTakeItsNightToThePhone() {
        val s = screens()
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.DAY)))
        s.open(a, ThemeMode.NIGHT)
        s.ok(a, EditOp.SetTheme(s.live(a).theme.copy(accent = "#ff8800")))
        assertEquals(ThemeRef(ThemeMode.DAY, accent = "#ff8800"), s.phone.live.theme)
        assertEquals(ThemeRef(ThemeMode.NIGHT, accent = "#ff8800"), s.live(a).theme)
        s.ok(a, EditOp.SetTheme(s.live(a).theme.copy(mode = ThemeMode.AUTO)))
        assertEquals("day or night itself is for both", ThemeMode.AUTO, s.phone.live.theme.mode)
        assertEquals(ThemeMode.AUTO, s.live(a).theme.mode)
    }

    @Test
    fun anEditThatWentStraightToADisplaysEditorIsFollowedToo() {
        val s = screens()
        s.ok(null, EditOp.SaveAs("Weekend"))
        val car = s.open(a)
        car.submit(EditRequest("voice", EditSource.VOICE, car.live.revision, EditOp.RenameScreen("Weekend", "Trip")))
        assertEquals("Trip", s.phone.live.activeScreen)
        val refused = car.submit(EditRequest("look", EditSource.VOICE, car.live.revision, EditOp.SetTheme(ThemeRef(ThemeMode.NIGHT))))
        assertEquals(Stage.REQUEST, (refused as EditResult.Rejected).stage)
    }

    @Test
    fun aCarWhoseScreenCannotBeKeptStillHasOneUntilItGoes() {
        val s = screens(stores = object : CarScreenStores {
            override fun cars() = emptySet<String>()
            override fun open(car: String, first: () -> ScreenDocument): ScreenStore = throw java.io.IOException("disk full")
            override fun forget(car: String) = Unit
        })
        assertTrue(runCatching { s.open(a) }.exceptionOrNull() is java.io.IOException)
        s.open(a, kept = false)
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("media")))
        assertEquals(tile("clock"), s.content(null, "a"))
    }

    @Test
    fun anOldLayoutKeepsTodaysTheme() {
        val s = screens()
        s.open(a)
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")))
        val old = s.live(a).revision
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("media")))
        s.ok(null, EditOp.SetTheme(ThemeRef(ThemeMode.NIGHT)))
        s.ok(a, EditOp.RestoreRevision(old))
        assertEquals(ThemeMode.NIGHT, s.live(a).theme.mode)
        s.ok(a, EditOp.Reset)
        assertEquals(ThemeMode.NIGHT, s.live(a).theme.mode)
    }

    @Test
    fun aRequestIsJudgedByTheDisplayItWasMadeOnAndRunsOnce() {
        val s = screens()
        s.open(a)
        val base = s.live(a).revision
        s.ok(a, EditOp.ReplaceContent(id("a"), tile("vehicle")))
        for (op in listOf(EditOp.ClosePane(id("b")), EditOp.PinShortcut("org.example.maps"))) {
            val r = s.submit(a, EditRequest("s${++n}", EditSource.TOUCH, base, op)) as EditResult.Rejected
            assertEquals(Stage.REVISION, r.stage)
        }
        val pin = EditRequest("pin", EditSource.TOUCH, s.live(a).revision, EditOp.PinShortcut("org.example.maps"))
        assertEquals(s.submit(a, pin), s.submit(a, pin))
        assertEquals(1, s.live(a).rail.shortcuts.size)
    }

    // ------------------------------------------------------------------ files, and builds without this

    private fun files(): DisplayScreens {
        val directory = folder.root.toPath()
        return screens(FileScreenStore.open(directory, clock) { start }, FileCarScreenStores(directory, clock))
    }

    @Test
    fun everyDisplayIsAsItWasAfterARestart() {
        val long = "partial:make=" + "ø".repeat(400)
        files().run {
            ok(null, EditOp.SaveAs("Work"))
            for ((car, content) in listOf(a to "vehicle", long to "media")) {
                open(car)
                ok(car, EditOp.ReplaceContent(id("a"), tile(content)))
            }
        }
        val again = files()
        assertEquals("Work", again.phone.live.activeScreen)
        assertEquals(tile("clock"), again.content(null, "a"))
        assertEquals(tile("vehicle", mapOf("reading" to "speed")), again.content(a, "a"))
        assertEquals(tile("media"), again.content(long, "a"))
        assertTrue(again.undoAvailable(a))
        assertEquals(setOf(a, long), FileCarScreenStores(folder.root.toPath(), clock).cars())
        again.forget(a)
        assertEquals(setOf(long), FileCarScreenStores(folder.root.toPath(), clock).cars())
        assertEquals("starts again from the phone", tile("clock"), again.content(a, "a"))
    }

    @Test
    fun aBuildWithoutThisReadsThePhoneAndTheSavedLayoutsAndLosesNothingOnTheWayBack() {
        val directory = folder.root.toPath()
        files().run {
            open(a)
            ok(a, EditOp.ReplaceContent(id("a"), tile("media")))
            ok(a, EditOp.SaveAs("Drive"))
        }
        // Such a build opens screens.json alone, with one editor.
        val store = FileScreenStore.open(directory, clock) { error("nothing was lost") }
        assertEquals(LoadReport.Loaded, store.loadReport)
        val old = editor(store)
        assertEquals(tile("clock"), old.live.layout.content(id("a")))
        assertEquals(listOf("Drive"), old.namedScreens)
        val ops = listOf(
            EditOp.ReplaceContent(id("b"), tile("vehicle")), EditOp.SaveAs("Work"), EditOp.RenameScreen("Drive", "Road"),
        )
        for (op in ops) {
            val r = old.submit(EditRequest("old${++n}", EditSource.TOUCH, old.live.revision, op))
            assertTrue("$r", r is EditResult.Committed)
        }
        val text = String(Files.readAllBytes(directory.resolve(FileScreenStore.MAIN)))
        assertFalse("its file says nothing about cars", text.contains("cars"))

        val again = files()
        assertEquals(tile("media"), again.content(a, "a"))
        assertEquals(listOf("Drive", "Work").map { if (it == "Drive") "Road" else it }, again.phone.namedScreens)
        // The name went while nobody told the car. It reads as a layout without a saved name, and can be saved again.
        assertNull(again.live(a).changedFrom(again.phone.namedScreenLayouts))
        again.ok(a, EditOp.SaveAs("Drive"))
        assertEquals(listOf("Road", "Work", "Drive"), again.phone.namedScreens)
    }

    @Test
    fun aDamagedCarFileCostsNobodyElseAnything() {
        val directory = folder.root.toPath()
        files().run {
            ok(null, EditOp.SaveAs("Weekend"))
            open(a)
            open(b)
            ok(b, EditOp.ReplaceContent(id("a"), tile("media")))
        }
        val homes = Files.newDirectoryStream(directory.resolve(FileCarScreenStores.DIRECTORY)).use { it.toList() }
        val damaged = homes.first { String(Files.readAllBytes(it.resolve("car"))) == a }
        Files.write(damaged.resolve(FileScreenStore.MAIN), "{".toByteArray())
        Files.deleteIfExists(damaged.resolve(FileScreenStore.BACKUP))
        val again = files()
        assertEquals(start.layout, again.live(a).layout)
        assertEquals(tile("media"), again.content(b, "a"))
        again.ok(null, EditOp.RenameScreen("Weekend", "Trip"))
        assertEquals("Trip", again.live(b).activeScreen)
    }

    // ------------------------------------------------------------------ the two stores behind a car

    private class Broken(private val inner: ScreenStore) : ScreenStore by inner {
        var commits = true
        var names = true
        override fun commit(transaction: StoreTransaction) =
            if (commits) inner.commit(transaction) else CommitResult.Failed("disk full")

        override fun putNamed(named: List<dev.quantumbagel.autobahn.core.screen.NamedScreen>) = names && inner.putNamed(named)
        override fun reserveRevisions(upTo: Long) = inner.reserveRevisions(upTo)
    }

    @Test
    fun aSaveThatOnlyHalfReachesStorageIsTakenBack() {
        for (half in listOf("own", "names")) {
            val phone = Broken(InMemoryScreenStore(start, clock))
            val own = Broken(InMemoryScreenStore(start, clock))
            val car = editor(SharedNamesStore(own, phone), look = { start.theme })
            if (half == "own") own.commits = false else phone.names = false
            val r = car.submit(EditRequest("half", EditSource.TOUCH, car.live.revision, EditOp.SaveAs("Weekend")))
            assertEquals(half, Stage.EXECUTION, (r as EditResult.Rejected).stage)
            assertEquals(half, emptyList<Any>(), phone.read().named)
            assertEquals(half, 1L, own.read().head.revision)
            assertNull(half, car.live.activeScreen)
        }
    }
}
