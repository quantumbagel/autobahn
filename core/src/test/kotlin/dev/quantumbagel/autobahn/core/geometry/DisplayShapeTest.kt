// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.UNRESTRICTED
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenCodec
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Arrangement and rail position follow the display's shape, and every consumer sees the same resolved geometry. */
class DisplayShapeTest {
    private val solver = LayoutSolver()
    private val registry = TileRegistry.builtIn()
    private val phone = DisplayProfiles.PORTRAIT_PHONE

    private val twoPanes = listOf(pane("a", tile("clock")), pane("b", tile("trip")))
    private val side = doc(twoPanes, row(leaf("a"), leaf("b")))
    private val auto = side.copy(rail = RailConfig(autoDock = true))

    @Test
    fun aRailNobodyPlacedIsOnTheDriversSideAndAChoiceWins() {
        val solver = LayoutSolver()
        for (left in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)) {
            val right = left.copy(driverOnRight = true)
            assertEquals(DockPosition.START, solver.solve(auto, left).rail.dock)
            val rail = solver.solve(auto, right).rail
            assertEquals(DockPosition.END, rail.dock)
            assertEquals("at the display's right edge", right.widthDp, rail.boundsDp.right, 0.01)
            val apart = solver.solve(auto, right).contentDp
            assertEquals("the windows keep clear of it there", 0.0, apart.x, 0.01)
            for (chosen in DockPosition.entries) {
                val doc = auto.copy(rail = RailConfig(dock = chosen, autoDock = false))
                assertEquals("placed by a person", chosen, solver.solve(doc, right).rail.dock)
            }
        }
        val tall = DisplayProfiles.PORTRAIT_PHONE.copy(driverOnRight = true)
        assertEquals(DockPosition.BOTTOM, solver.solve(auto, tall).rail.dock)
    }

    /** Two small tiles, so a divider has room to move on a 411 dp phone. */
    private val roomy = doc(listOf(pane("a", tile("counter")), pane("b", tile("clock"))), row(leaf("a"), leaf("b")))
        .copy(rail = RailConfig(autoDock = true))

    @Test
    fun theShapeOfEachPresetAndTheUnchangedSizeClass() {
        assertEquals(DisplayShape.WIDE, DisplayProfiles.WIDE_CAR.shape)
        assertEquals(DisplayShape.COMPACT_LANDSCAPE, DisplayProfiles.COMPACT.shape)
        assertEquals(DisplayShape.WIDE, DisplayProfiles.TABLET.shape)
        assertEquals(DisplayShape.PORTRAIT, phone.shape)
        // Width alone, as before: the phone and the 800 dp car are both "compact".
        assertEquals(SizeClass.COMPACT, phone.sizeClass)
        assertEquals(SizeClass.COMPACT, DisplayProfiles.COMPACT.sizeClass)
        assertEquals(DisplayShape.PORTRAIT, DisplayProfile("Big portrait tablet", 1600, 2560, 320).shape)
    }

    // ------------------------------------------------------------------ documents written before shapes existed

    @Test
    fun aDocumentWithOnlyWideAndCompactBehavesExactlyAsBeforeOnEveryPreset() {
        val old = doc(
            listOf(pane("a", tile("clock")), pane("b", tile("trip")), pane("c", tile("vehicle"))),
            row(leaf("a"), column(leaf("b"), leaf("c"))),
            compact = column(row(leaf("a"), leaf("b")), leaf("c")),
        )
        for (p in DisplayProfiles.ALL) {
            assertEquals(p.name, old.layout.arrangementFor(p.sizeClass), old.layout.arrangementFor(p.shape))
            val solved = solver.solve(old, p)
            assertEquals(p.name, DockPosition.START, solved.rail.dock)
        }
        // A wide-only document too (the compact one is shared).
        val wideOnly = side
        for (p in DisplayProfiles.ALL) assertEquals(wideOnly.layout.wide, wideOnly.layout.arrangementFor(p.shape))
    }

    @Test
    fun aStoredDocumentWithoutTheNewFieldsLoadsAndMeansWhatItAlwaysMeant() {
        val stored =
            ScreenCodec.encode(side.copy(rail = RailConfig(DockPosition.END, listOf(Shortcut("org.example.maps")))))
        assertTrue(stored.contains("\"autoDock\""))
        val oldFile = stored.replace(Regex(",?\"autoDock\":false"), "")
        assertFalse(oldFile.contains("autoDock"))
        assertFalse(oldFile.contains("portrait"))
        val loaded = (ScreenCodec.decode(oldFile) as Parsed.Ok).value
        assertNull(loaded.layout.portrait)
        assertFalse("an old document's dock is a choice it already made", loaded.rail.autoDock)
        assertEquals(DockPosition.END, loaded.rail.dock)
        for (p in DisplayProfiles.ALL) assertEquals(DockPosition.END, solver.solve(loaded, p).rail.dock)
    }

    // ------------------------------------------------------------------ the portrait arrangement

    @Test
    fun aPortraitArrangementIsUsedOnPortraitDisplaysOnly() {
        val withPortrait = side.copy(layout = side.layout.copy(portrait = column(leaf("a"), leaf("b"))))
        val onPhone = solver.solve(withPortrait, phone)
        val a = onPhone.pane(id("a"))!!.boundsDp
        val b = onPhone.pane(id("b"))!!.boundsDp
        assertTrue("stacked: ${a} over ${b}", b.y >= a.bottom && a.x == b.x)

        val onCar = solver.solve(withPortrait, DisplayProfiles.COMPACT)
        assertTrue("beside each other", onCar.pane(id("a"))!!.boundsDp.right <= onCar.pane(id("b"))!!.boundsDp.x)
        assertEquals(side.layout.wide, withPortrait.layout.arrangementFor(DisplayShape.COMPACT_LANDSCAPE))
    }

    @Test
    fun aPortraitDisplayFallsBackToCompactThenWide() {
        val compact = column(leaf("a"), leaf("b"))
        val layout = side.layout.copy(compact = compact)
        assertEquals(compact, layout.arrangementFor(DisplayShape.PORTRAIT))
        assertEquals(side.layout.wide, side.layout.arrangementFor(DisplayShape.PORTRAIT))
    }

    @Test
    fun theDocumentRulesCheckThePortraitArrangementToo() {
        val broken = side.copy(layout = side.layout.copy(portrait = leaf("a")))
        val problems = dev.quantumbagel.autobahn.core.screen.ScreenRules.check(broken)
        assertTrue(
            problems.joinToString { it.detail },
            problems.any { it.code == ProblemCode.STRUCTURE && "portrait" in it.detail })
        val round = ScreenCodec.decode(
            ScreenCodec.encode(
                side.copy(
                    layout = side.layout.copy(
                        portrait = column(
                            leaf("a"),
                            leaf("b")
                        )
                    )
                )
            )
        )
        assertTrue(round is Parsed.Ok)
        assertTrue(ScreenCodec.decode(ScreenCodec.encode(broken)) is Parsed.Invalid)
    }

    // ------------------------------------------------------------------ the rail's default position per shape

    @Test
    fun anAutomaticRailIsAtTheBottomOnPortraitAndAtTheSideElsewhere() {
        assertEquals(DockPosition.BOTTOM, solver.solve(auto, phone).rail.dock)
        assertEquals(LayoutSolver.RAIL_BAR_DP, solver.solve(auto, phone).rail.boundsDp.height, 1e-9)
        for (p in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT, DisplayProfiles.TABLET)) {
            assertEquals(p.name, DockPosition.START, solver.solve(auto, p).rail.dock)
        }
    }

    @Test
    fun anExplicitChoiceBeatsTheDefaultOnEveryDisplay() {
        for (dock in DockPosition.entries) {
            val chosen = side.copy(rail = RailConfig(dock = dock, autoDock = false))
            for (p in DisplayProfiles.ALL) assertEquals("$dock on ${p.name}", dock, solver.solve(chosen, p).rail.dock)
        }
    }

    @Test
    fun hitTestingFollowsTheResolvedRail() {
        val solved = solver.solve(auto, phone)
        val bar = solved.rail.boundsPx
        assertEquals(HitTarget.RailBackground, solved.hitTest(bar.left + 5, bar.top + 5))
        assertTrue(solved.hitTest(bar.right - 1, bar.top + 5) is HitTarget.Rail)
        assertTrue("above the bar is content", solved.hitTest(10, 10) is HitTarget.Pane)
    }

    // ------------------------------------------------------------------ fit uses the same rail

    @Test
    fun fitJudgesTheRailWhereTheSolverDrawsIt() {
        val narrow = DisplayProfile("Narrow phone", 720, 1600, 320) // 360 x 800 dp
        val crowded = side.copy(
            rail = RailConfig(autoDock = true, shortcuts = (1..4).map { Shortcut("org.example.app$it") }),
        )
        val fit = FitValidator(registry, solver)
        val problems = fit.validate(crowded, listOf(narrow))
        assertTrue(
            "six items along 360 dp are 60 dp each: ${problems.map { it.detail }}",
            problems.any { it.code == ProblemCode.RAIL_CROWDED && it.profile == narrow.name },
        )
        // The same rail on the side (an explicit choice) has 800 dp of length, so it is fine.
        val chosen = crowded.copy(rail = crowded.rail.copy(dock = DockPosition.START, autoDock = false))
        assertTrue(fit.validate(chosen, listOf(narrow)).none { it.code == ProblemCode.RAIL_CROWDED })
    }

    // ------------------------------------------------------------------ edit planning uses the same geometry

    private fun editorOn(profile: DisplayProfile, start: ScreenDocument): ScreenEditor {
        val clock = FakeClock()
        return ScreenEditor(
            store = InMemoryScreenStore(start, clock),
            registry = registry,
            clock = clock,
            activeProfile = { profile },
            driving = DrivingCheck.UNRESTRICTED,
        )
    }

    private var n = 0
    private fun ScreenEditor.run(op: EditOp): EditResult.Committed =
        submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op)) as? EditResult.Committed
            ?: throw AssertionError("rejected: ${submit(EditRequest("x${n}", EditSource.TOUCH, live.revision, op))}")

    @Test
    fun aDividerDragPlannedForAPortraitPhoneUsesThePortraitGeometry() {
        val editor = editorOn(phone, roomy)
        val before = solver.solve(editor.live, phone).pane(id("a"))!!.boundsDp.width
        editor.run(EditOp.ResizeDivider(DividerRef(emptyList(), 0), 30.0))
        val after = solver.solve(editor.live, phone).pane(id("a"))!!.boundsDp.width
        // The drag is in the dp of what is drawn: 30 dp moved on screen, whatever the rail's edge.
        assertEquals(30.0, after - before, 0.01)
        // 411 dp of content with the rail at the bottom; with the rail at the side it would be only 315 dp.
        val weights = (editor.live.layout.wide as LayoutNode.Split).children.map { it.weight }
        val total = phone.widthDp - LayoutSolver.GAP_DP
        assertEquals(weights[0] / (weights[0] + weights[1]), (total / 2 + 30.0) / total, 1e-6)
    }

    @Test
    fun theSameDragOnACarWithTheRailAtTheSideStillUsesTheSideGeometry() {
        val editor = editorOn(DisplayProfiles.COMPACT, roomy)
        val before = solver.solve(editor.live, DisplayProfiles.COMPACT).pane(id("a"))!!.boundsDp.width
        editor.run(EditOp.ResizeDivider(DividerRef(emptyList(), 0), 30.0))
        val after = solver.solve(editor.live, DisplayProfiles.COMPACT).pane(id("a"))!!.boundsDp.width
        assertEquals(30.0, after - before, 0.01)
    }

    @Test
    fun swappingOnAPortraitPhoneChangesOnlyThePortraitArrangement() {
        val start = side.copy(layout = side.layout.copy(portrait = column(leaf("a"), leaf("b"))))
        val editor = editorOn(phone, start)
        editor.run(EditOp.SwapPanes(id("a"), id("b")))
        assertEquals(listOf(id("b"), id("a")), editor.live.layout.portrait!!.leaves())
        assertEquals(listOf(id("a"), id("b")), editor.live.layout.wide.leaves())
        assertNull(editor.live.layout.compact)
    }

    @Test
    fun withoutAPortraitArrangementAPhoneEditChangesTheSharedOneAsBefore() {
        val start = side.copy(layout = side.layout.copy(compact = column(leaf("a"), leaf("b"))))
        val editor = editorOn(phone, start)
        editor.run(EditOp.SwapPanes(id("a"), id("b")))
        assertEquals(listOf(id("b"), id("a")), editor.live.layout.compact!!.leaves())
        assertNull(editor.live.layout.portrait)
    }

    @Test
    fun aPortraitArrangementCanBeSetAndRemovedAndWideCannot() {
        val editor = editorOn(phone, auto)
        editor.run(EditOp.SetShapeArrangement(DisplayShape.PORTRAIT, column(leaf("a"), leaf("b"))))
        assertEquals(column(leaf("a"), leaf("b")), editor.live.layout.portrait)
        editor.run(EditOp.AddPane(tile("vehicle")))
        assertTrue(id("p1") in editor.live.layout.portrait!!.leaves() && id("p1") in editor.live.layout.wide.leaves())
        editor.run(EditOp.ClosePane(id("p1")))
        assertFalse(id("p1") in editor.live.layout.portrait!!.leaves())
        editor.run(EditOp.SetShapeArrangement(DisplayShape.PORTRAIT, null))
        assertNull(editor.live.layout.portrait)
        val refused = editor.submit(
            EditRequest(
                "w",
                EditSource.TOUCH,
                editor.live.revision,
                EditOp.SetShapeArrangement(DisplayShape.WIDE, null)
            ),
        )
        assertTrue(refused is EditResult.Rejected)
    }

    @Test
    fun choosingTheRailEdgeIsExplicitAndTheDefaultCanBeHandedBack() {
        val editor = editorOn(phone, auto)
        editor.run(EditOp.SetDockPosition(DockPosition.TOP))
        assertEquals(RailConfig(DockPosition.TOP, emptyList(), autoDock = false), editor.live.rail)
        assertEquals(DockPosition.TOP, solver.solve(editor.live, phone).rail.dock)
        assertEquals(DockPosition.TOP, solver.solve(editor.live, DisplayProfiles.COMPACT).rail.dock)
        editor.run(EditOp.UseDefaultDock)
        assertTrue(editor.live.rail.autoDock)
        assertEquals(DockPosition.BOTTOM, solver.solve(editor.live, phone).rail.dock)
    }
}
