// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A new window goes where it fits on the displays that count, and only a display with no room refuses it. */
class AddWindowTest {
    private val registry = TileRegistry.builtIn()
    private val solver = LayoutSolver(CompatProfiles.builtIn())
    private val fit = FitValidator(registry, solver)
    private var n = 0

    private fun editorOn(displays: List<DisplayProfile>, start: ScreenDocument) = ScreenEditor(
        store = InMemoryScreenStore(start, FakeClock()),
        registry = registry,
        clock = FakeClock(),
        activeProfile = { displays.first() },
        driving = DrivingCheck.UNRESTRICTED,
        capability = CapabilityCheck.ANY,
        fitProfiles = { displays },
    )

    private fun ScreenEditor.run(op: EditOp) = submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op))

    private fun ScreenEditor.add(content: PaneContent = PaneContent.Empty): PaneId {
        val before = live.layout.ids
        val r = run(EditOp.AddPane(content))
        assertTrue("$r", r is EditResult.Committed)
        return (live.layout.ids - before.toSet()).single()
    }

    private fun size(doc: ScreenDocument, pane: PaneId, on: DisplayProfile) = solver.solve(doc, on).pane(pane)!!.boundsDp

    /** Every display alone, and a person who has them all. */
    private val sets = DisplayProfiles.ALL.map { listOf(it) } + listOf(DisplayProfiles.ALL)

    @Test
    fun everyStarterTakesNewWindowsUpToTheLimitOnEveryReferenceDisplay() {
        for (starter in StarterLayout.entries) for (displays in sets) {
            val editor = editorOn(displays, StarterLayouts.document(starter))
            while (editor.live.layout.panes.size < displays.minOf { it.maxWindows }) {
                editor.add()
                val problems = fit.validate(editor.live, displays)
                assertTrue("$starter on ${displays.map { it.name }}: $problems", problems.isEmpty())
            }
        }
    }

    @Test
    fun theFirstNewWindowIsLargeEnoughForAnyContentOnEveryStarterAndDisplay() {
        val any = listOf(app("org.example.maps"), tile("places"), tile("media"), tile("vehicle"))
        for (starter in StarterLayout.entries) for (displays in sets) for (content in any) {
            val editor = editorOn(displays, StarterLayouts.document(starter))
            val added = editor.add()
            val r = editor.run(EditOp.ReplaceContent(added, content))
            assertTrue("$starter on ${displays.map { it.name }}, $content: $r", r is EditResult.Committed)
            assertEquals(emptyList<Any>(), fit.validate(editor.live, displays))
        }
    }

    @Test
    fun undoTakesTheNewWindowAndEveryShrunkNeighbourBack() {
        val start = StarterLayouts.document(StarterLayout.NAVIGATION_MEDIA)
        val editor = editorOn(listOf(DisplayProfiles.COMPACT), start)
        editor.add()
        editor.run(EditOp.Undo)
        assertTrue(editor.live.sameContentAs(start))
    }

    @Test
    fun aWindowThatFitsAsAskedChangesNothingElse() {
        val editor = editorOn(listOf(DisplayProfiles.TABLET), rowDoc(tile("clock"), tile("trip")))
        editor.add(tile("vehicle"))
        assertEquals(row(leaf("a"), leaf("b"), leaf("p1", 2.0)), editor.live.layout.wide)
    }

    @Test
    fun aDisplayNobodyHasNeverRefusesButIsStillPreferred() {
        // One 280 dp Places tile above another: the third window fits the wide car in a row, and a compact car too when it
        // is placed with that in mind.
        val editor = editorOn(listOf(DisplayProfiles.WIDE_CAR), StarterLayouts.document(StarterLayout.NAVIGATION_MEDIA))
        editor.add()
        assertEquals(emptyList<Any>(), fit.validate(editor.live, listOf(DisplayProfiles.COMPACT)))

        // Three Places tiles side by side fit no compact car. That does not stop the wide one.
        val three = editorOn(listOf(DisplayProfiles.WIDE_CAR), rowDoc(tile("places"), tile("places")))
        three.add(tile("places"))
        assertEquals(emptyList<Any>(), fit.validate(three.live, listOf(DisplayProfiles.WIDE_CAR)))
    }

    @Test
    fun shapesThatCannotShareAPlaceGetTheirOwn() {
        // Side by side on a low, wide car; one above the other on a phone. No single arrangement fits both.
        val low = DisplayProfile("Low car", 1280, 250, 160)
        val phone = DisplayProfiles.PORTRAIT_PHONE
        val start = rowDoc(tile("vehicle"), tile("clock")).copy(rail = RailConfig(autoDock = true))
        val editor = editorOn(listOf(low, phone), start)
        editor.add(tile("media"))
        assertEquals(emptyList<Any>(), fit.validate(editor.live, listOf(low, phone)))
        assertNotNull(editor.live.layout.portrait)
        assertNull(editor.live.layout.compact)
    }

    @Test
    fun aDisplayWithoutRoomSaysWhichWindowToClose() {
        // 340 dp high: an app fits under the clock but not under the taller trip tile.
        val small = DisplayProfile("This device", 420, 340, 160)
        val start = doc(listOf(pane("a", tile("clock")), pane("b", tile("trip"))), column(leaf("a"), leaf("b")))
        val editor = editorOn(listOf(small), start)
        val music = editor.run(EditOp.AddPane(app("org.example.music", label = "Music"))) as EditResult.Rejected
        assertEquals(Stage.FIT, music.stage)
        assertEquals("No room for Music on This device. Close Trip first.", music.reason)
        assertEquals("This device", music.problems.firstNotNullOf { it.profile })
        assertEquals(start.layout, editor.live.layout)

        // What it says to do is enough.
        editor.run(EditOp.ClosePane(id("b")))
        val again = editor.run(EditOp.AddPane(app("org.example.music", label = "Music")))
        assertTrue("$again", again is EditResult.Committed)
    }

    @Test
    fun theWindowToCloseIsTheSmallestThatMakesRoom() {
        val display = DisplayProfiles.COMPACT
        val start = doc(
            listOf(
                pane("a", app("org.example.maps", label = "Maps")), pane("b", app("org.example.music", label = "Music")),
                pane("c", tile("clock")),
            ),
            wide = row(leaf("a", 2.0), column(leaf("b", 3.0), leaf("c", 2.0), weight = 2.0)),
        )
        val editor = editorOn(listOf(display), start)
        // Two more apps would need a third column or row.
        editor.run(EditOp.AddPane(app("org.example.radio", label = "Radio")))
        val full = editor.run(EditOp.AddPane(PaneContent.Empty)) as EditResult.Rejected
        assertTrue(full.reason, full.reason.startsWith("A layout holds at most 4 windows. Close Clock first."))
    }

    @Test
    fun aStatedNeighbourIsKeptAndAnotherPlaceIsNotSubstituted() {
        val editor = editorOn(listOf(DisplayProfiles.PORTRAIT_PHONE), rowDoc(tile("places")))
        val beside = editor.run(EditOp.AddPane(tile("places"), beside = id("a"), side = Side.END))
        assertTrue("$beside", beside is EditResult.Rejected)
        val below = editor.run(EditOp.AddPane(tile("places"), beside = id("a"), side = Side.BOTTOM))
        assertTrue("$below", below is EditResult.Committed)
    }

    @Test
    fun neighboursShrinkNoFurtherThanTheirMinimum() {
        val wide = DisplayProfiles.WIDE_CAR
        val start = doc(listOf(pane("a", tile("places")), pane("b", tile("media"))), row(leaf("a", 9.0), leaf("b", 4.0)))
        val editor = editorOn(listOf(wide), start)
        editor.run(EditOp.AddPane(app("org.example.maps", HostingMode.EMBEDDED), beside = id("b"), side = Side.END))
        val doc = editor.live
        assertEquals(listOf(id("a"), id("b"), id("p1")), doc.layout.wide.leaves())
        for (pane in doc.layout.panes) {
            val min = fit.minimumFor(pane.content, doc.theme)
            assertTrue("${pane.id}", size(doc, pane.id, wide).width + 0.01 >= min.width)
        }
        assertEquals(emptyList<Any>(), fit.validate(doc, listOf(wide)))
    }

    @Test
    fun choosingSomethingLargerTakesRoomFromTheNeighbours() {
        val display = DisplayProfiles.COMPACT
        val start = doc(listOf(pane("a", tile("clock")), pane("b", tile("clock"))), row(leaf("a", 5.0), leaf("b", 2.0)))
        val editor = editorOn(listOf(display), start)
        val r = editor.run(EditOp.ReplaceContent(id("b"), app("org.example.maps")))
        assertTrue("$r", r is EditResult.Committed)
        assertTrue(size(editor.live, id("b"), display).width >= 280.0 - 0.01)
        // One that fits leaves every size alone.
        val before = editor.live.layout.wide
        editor.run(EditOp.ReplaceContent(id("a"), tile("vehicle")))
        assertEquals(before, editor.live.layout.wide)
    }

    @Test
    fun aMinimizedWindowKeepsItsRoom() {
        val display = DisplayProfiles.COMPACT
        val editor = editorOn(listOf(display), StarterLayouts.document(StarterLayout.NAVIGATION_MEDIA))
        editor.run(EditOp.MinimizePane(id("p2")))
        editor.add()
        assertEquals(id("p2"), editor.live.layout.minimized)
        editor.run(EditOp.RestorePane(id("p2")))
        assertEquals(emptyList<Any>(), fit.validate(editor.live, listOf(display)))
        assertEquals(DisplayShape.COMPACT_LANDSCAPE, display.shape)
    }
}
