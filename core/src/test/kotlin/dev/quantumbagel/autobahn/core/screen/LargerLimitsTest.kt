// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.edit.ANY
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.edit.UNRESTRICTED
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** More windows and pins on a large display, the usual limits elsewhere, and files that earlier builds still open. */
class LargerLimitsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val registry = TileRegistry.builtIn()
    private val fit = FitValidator(registry)
    private var n = 0

    private fun editor(display: DisplayProfile, start: ScreenDocument = rowDoc(tile("clock"), tile("trip"))) = ScreenEditor(
        InMemoryScreenStore(start, FakeClock()), registry, FakeClock(), { display }, DrivingCheck.UNRESTRICTED, CapabilityCheck.ANY,
    )

    private fun ScreenEditor.run(op: EditOp) = submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op))

    private fun ScreenEditor.fill(): ScreenEditor {
        while (true) if (run(EditOp.AddPane(PaneContent.Empty)) !is EditResult.Committed) return this
    }

    private val largeCar = DisplayProfile("Large car", 1920, 1080, 160)

    @Test
    fun theLimitFollowsTheDisplaysSize() {
        val windows = mapOf(
            DisplayProfiles.WIDE_CAR to 4, DisplayProfiles.COMPACT to 4, DisplayProfiles.PORTRAIT_PHONE to 4,
            DisplayProfiles.TABLET to 8, largeCar to 8,
            DisplayProfile("Tablet held upright", 1600, 2560, 320) to 8,
            DisplayProfile("Small tablet", 1024, 640, 160) to 6,
            DisplayProfile("Low tablet", 1280, 600, 160) to 8,
            DisplayProfile("Unfolded phone", 700, 840, 160) to 4,
        )
        assertEquals(windows, windows.mapValues { it.key.maxWindows })
        val pins = mapOf(
            DisplayProfiles.WIDE_CAR to 4, DisplayProfiles.COMPACT to 4, DisplayProfiles.PORTRAIT_PHONE to 4,
            DisplayProfiles.TABLET to 7, largeCar to 8,
        )
        assertEquals(pins, pins.mapValues { LayoutSolver().solve(rowDoc(tile("clock")), it.key).rail.pinLimit })
    }

    @Test
    fun aLargeDisplayTakesWindowsWhileEachKeepsItsMinimum() {
        for ((display, most) in listOf(DisplayProfiles.TABLET to 8, largeCar to 8, DisplayProfiles.WIDE_CAR to 4)) {
            val editor = editor(display).fill()
            assertEquals(display.name, most, editor.live.layout.panes.size)
            assertEquals(emptyList<Any>(), fit.validate(editor.live, listOf(display)))
            val more = editor.run(EditOp.AddPane(PaneContent.Empty)) as EditResult.Rejected
            assertTrue(more.reason, more.reason.startsWith("A layout holds at most $most windows. Close "))
        }
    }

    @Test
    fun pinsUpToTheLimitAreAllOnTheRailInFullSlots() {
        val editor = editor(DisplayProfiles.TABLET)
        val results = (1..8).map { editor.run(EditOp.PinShortcut("org.example.app$it")) }
        assertEquals(7, results.count { it is EditResult.Committed })
        assertEquals("The rail holds at most 7 apps on Tablet.", (results.last() as EditResult.Rejected).reason)
        val rail = LayoutSolver().solve(editor.live, DisplayProfiles.TABLET).rail
        assertEquals(7 + 2, rail.items.size)
        assertTrue(rail.items.all { it.boundsDp.height == LayoutSolver.RAIL_SLOT_DP })
        assertFalse(rail.items.first().boundsDp.y < rail.clockDp.bottom)

        val car = editor(DisplayProfiles.WIDE_CAR)
        assertEquals(4, (1..5).count { car.run(EditOp.PinShortcut("org.example.app$it")) is EditResult.Committed })
    }

    @Test
    fun aLayoutWithTooManyWindowsForADisplayIsRefusedThereByName() {
        val many = editor(DisplayProfiles.TABLET).fill().live.layout
        val small = editor(DisplayProfiles.COMPACT)
        val r = small.run(EditOp.ReplaceScreen(many)) as EditResult.Rejected
        assertEquals("A layout holds at most 4 windows on Compact car.", r.problems.first().detail)
    }

    // ------------------------------------------------------------------ earlier builds, which know the first limits only

    @Serializable
    private class OldRail(val dock: DockPosition, val shortcuts: List<Shortcut> = emptyList(), val autoDock: Boolean = false)

    @Serializable
    private class OldLayout(
        val panes: List<Pane>, val wide: LayoutNode, val compact: LayoutNode? = null, val portrait: LayoutNode? = null,
        val minimized: PaneId? = null,
    )

    @Serializable
    private class OldDocument(val schemaVersion: Int, val layout: OldLayout, val rail: OldRail, val fullscreen: PaneId? = null)

    /** What the first limits checked before a document was accepted, on what such a build reads. */
    private fun oldBuildAccepts(text: String): OldDocument {
        val old = ScreenCodec.json.decodeFromString(OldDocument.serializer(), text)
        val ids = old.layout.panes.map { it.id }
        assertEquals(1, old.schemaVersion)
        assertTrue("${ids.size} windows", ids.size in 1..4)
        for (root in listOfNotNull(old.layout.wide, old.layout.compact, old.layout.portrait)) {
            assertEquals(ids.toSet(), root.leaves().toSet())
            assertEquals(ids.size, root.leaves().size)
            assertTrue(root.depth() <= 3)
        }
        assertTrue(old.rail.shortcuts.size <= 4)
        assertTrue(old.fullscreen == null || old.fullscreen in ids)
        assertTrue(old.layout.minimized == null || (old.layout.minimized in ids && ids.size > 1 && old.layout.minimized != old.fullscreen))
        return old
    }

    private fun large(): ScreenDocument {
        val editor = editor(DisplayProfiles.TABLET).fill()
        (1..7).forEach { editor.run(EditOp.PinShortcut("org.example.app$it")) }
        return editor.live
    }

    @Test
    fun everythingIsReadBackAndAnEarlierBuildGetsFourWindowsAndPins() {
        val doc = large()
        val away = doc.copy(layout = doc.layout.minimizing(id("a")).minimizing(doc.layout.ids[5]))
        for (d in listOf(doc, away) + doc.layout.ids.map { doc.copy(fullscreen = it) } +
            doc.layout.ids.map { doc.copy(layout = doc.layout.minimizing(it)) }) {
            val text = ScreenCodec.encode(d)
            assertEquals(Parsed.Ok(d), ScreenCodec.decode(text))
            assertEquals(4, oldBuildAccepts(text).layout.panes.size)
        }
        // The windows on screen come before those put away.
        assertFalse(id("a") in oldBuildAccepts(ScreenCodec.encode(away)).layout.panes.map { it.id })
    }

    @Test
    fun aDocumentWithinTheFirstLimitsIsWrittenAsItAlwaysWas() {
        val text = ScreenCodec.encode(rowDoc(tile("clock"), tile("trip")))
        for (added in listOf("whole", "alsoMinimized", "moreShortcuts", "wholeFullscreen")) assertFalse(added, text.contains(added))
        val old = """{"schemaVersion":1,"revision":3,"layout":{"panes":[{"id":"a","content":{"kind":"tile","tileId":"clock"}},""" +
            """{"id":"b","content":{"kind":"empty"}}],"wide":{"kind":"split","axis":"row","children":[""" +
            """{"kind":"pane","pane":"a"},{"kind":"pane","pane":"b"}]},"minimized":"b"},"rail":{"dock":"start"}}"""
        val doc = (ScreenCodec.decode(old) as Parsed.Ok).value
        assertEquals(listOf(id("b")), doc.layout.minimizedPanes)
        assertNull(doc.layout.compact)
    }

    @Test
    fun theStoreKeepsItAllAndSoDoesASavedLayout() {
        val directory = folder.root.toPath()
        val doc = large()
        val store = FileScreenStore.open(directory, FakeClock()) { doc.copy(revision = 1) }
        val editor = ScreenEditor(
            store, registry, FakeClock(), { DisplayProfiles.TABLET }, DrivingCheck.UNRESTRICTED, CapabilityCheck.ANY,
        )
        assertTrue(editor.run(EditOp.SaveAs("Desk")) is EditResult.Committed)
        val again = FileScreenStore.open(directory, FakeClock()) { error("nothing was lost") }
        assertEquals(LoadReport.Loaded, again.loadReport)
        assertEquals(doc.layout, again.read().named.single().layout)
        assertEquals(doc.rail, again.read().head.document.rail)
    }
}
