// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.DividerSpan
import dev.quantumbagel.autobahn.core.edit.DividerSpans
import dev.quantumbagel.autobahn.core.edit.DriveState
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ParkGate
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.theme.Dash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dragging windows and dividers: what is previewed is what the editor saves, and it is sent once or not at all. */
class ArrangeTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")
    private val registry = TileRegistry.builtIn()
    private val compat = CompatProfiles.builtIn()
    private val solver = LayoutSolver(compat)
    private val mapper = RenderModelMapper(solver)
    private val spans = DividerSpans(registry, compat)
    private val fit = FitValidator(registry, solver)
    private val doc = DefaultScreens.builtIn()
    private val wide = DisplayProfiles.WIDE_CAR
    private val music = PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")
    private val withMusic = doc.copy(layout = doc.layout.withContent(p2, music))
    private val sent = mutableListOf<SurfaceIntent>()

    /** What the editor makes of [op], or null when it refuses. */
    private fun saved(start: ScreenDocument, profile: DisplayProfile, op: EditOp): ScreenDocument? {
        val editor = ScreenEditor(
            InMemoryScreenStore(start, Clock { 0L }), registry, Clock { 0L }, { profile },
            driving = ParkGate { DriveState.PARKED_VERIFIED },
            capability = CapabilityCheck { CapabilityVerdict.Supported }, compat = compat,
        )
        val result = editor.submit(EditRequest("r1", EditSource.TOUCH, editor.live.revision, op))
        return editor.live.takeIf { result is EditResult.Committed }
    }

    private fun assertSameWindows(info: String, expected: SurfaceModel, actual: SurfaceModel) {
        assertEquals(info, expected.panes.map { it.id }, actual.panes.map { it.id })
        expected.panes.zip(actual.panes).forEach { (a, b) ->
            assertTrue("$info: ${a.id} ${a.bounds} / ${b.bounds}", a.bounds.approximately(b.bounds))
        }
    }

    private fun DividerSpan.control(gestures: ArrangeGestures, revision: Long = 7) =
        DividerControl(this, revision, gestures, snapDp = 8.0) { sent += it }

    private fun mover(start: ScreenDocument, gestures: ArrangeGestures, profile: DisplayProfile = wide) =
        PaneMover(mapper.build(start, profile), mapper, fit, gestures, edgeDp = 48.0, liftDp = 24.0) { sent += it }

    private fun SurfaceModel.middle(pane: PaneId) = pane(pane)!!.bounds.let { it.x + it.width / 2 to it.y + it.height / 2 }

    // ---------------------------------------------------------------- dividers

    @Test
    fun aDividerIsPreviewedExactlyWhereTheEditorSavesIt() {
        val minimized = withMusic.copy(layout = withMusic.layout.copy(minimized = p2))
        for (start in listOf(doc, withMusic, minimized)) for (profile in DisplayProfiles.ALL) {
            for (divider in mapper.build(start, profile).dividers) {
                val span = spans.of(start, profile, divider.ref)!!
                if (!span.movable) continue
                for (delta in listOf(-5_000.0, -40.0, 33.0, 5_000.0)) {
                    val move = span.dragged(delta, 8.0)
                    if (!move.changes) continue
                    val after = saved(start, profile, EditOp.ResizeDivider(divider.ref, move.deltaDp))
                    val info = "${profile.name} ${divider.ref} by $delta"
                    assertNotNull(info, after)
                    assertSameWindows(info, mapper.build(after!!, profile), mapper.build(start.with(move, profile), profile))
                }
            }
        }
    }

    @Test
    fun aDragStopsAtTheLimitsAndHoldsAtCommonShares() {
        val span = DividerSpan(DividerRef(emptyList(), 0), Axis.ROW, 1000.0, 550.0, 380.0, 640.0)
        assertEquals(500.0, span.dragged(-45.0, 8.0).firstDp, 1e-9)
        assertTrue(span.dragged(-45.0, 8.0).snapped)
        assertEquals(60, span.dragged(57.0, 8.0).percent)
        assertEquals("the smaller first side holds at the same shares", 40, span.dragged(-153.0, 8.0).percent)
        val free = span.dragged(20.0, 8.0)
        assertFalse(free.snapped)
        assertEquals(570.0, free.firstDp, 1e-9)
        val far = span.dragged(900.0, 8.0)
        assertEquals("two thirds does not fit, so it does not hold there", 640.0, far.firstDp, 1e-9)
        assertTrue(far.atMax && !far.snapped)
        assertTrue(span.dragged(-900.0, 8.0).atMin)
    }

    @Test
    fun aDividerDragSendsOneMoveOnReleaseAndNothingBefore() {
        val span = spans.of(doc, wide, DividerRef(emptyList(), 0))!!
        val gestures = ArrangeGestures()
        val control = span.control(gestures)
        control.begin()
        for (i in 1..30) control.drag(i * 2.0)
        assertEquals("only drawn while the finger is down", emptyList<SurfaceIntent>(), sent)
        assertTrue(gestures.held)
        val shown = gestures.divider!!
        control.release()
        assertEquals(listOf(EditIntent.MoveDivider(span.ref, shown.deltaDp, 7)), sent)

        // Still drawn there until the saved document arrives, and deaf until then.
        assertEquals(shown, gestures.divider)
        assertFalse(gestures.held)
        control.release()
        control.step(5)
        control.balance()
        control.begin()
        control.drag(-90.0)
        control.cancel()
        assertEquals(1, sent.size)
        assertEquals(shown, gestures.divider)
    }

    @Test
    fun aCancelledOrPointlessDividerDragSendsNothing() {
        val span = spans.of(doc, wide, DividerRef(emptyList(), 0))!!
        val gestures = ArrangeGestures()
        val control = span.control(gestures)
        control.begin()
        control.drag(80.0)
        control.cancel()
        assertFalse(gestures.busy)
        control.release()
        control.begin()
        control.drag(60.0)
        gestures.clear()
        control.drag(70.0)
        control.release()
        control.begin()
        control.release()
        assertFalse(gestures.busy)
        assertEquals(emptyList<SurfaceIntent>(), sent)
    }

    @Test
    fun aSecondFingerCannotTakeOverADrag() {
        val gestures = ArrangeGestures()
        val main = spans.of(doc, wide, DividerRef(emptyList(), 0))!!.control(gestures)
        val stack = spans.of(doc, wide, DividerRef(listOf(1), 0))!!.control(gestures)
        main.begin()
        main.drag(70.0)
        val held = gestures.divider
        stack.begin()
        stack.drag(-30.0)
        stack.release()
        stack.cancel()
        mover(doc, gestures).run { begin(p1, 300.0, 200.0); move(p1, 900.0, 100.0); release(p1) }
        assertEquals(held, gestures.divider)
        assertEquals(emptyList<SurfaceIntent>(), sent)
    }

    @Test
    fun stepsLimitsAndBalanceNeedNoDrag() {
        val span = spans.of(doc, wide, DividerRef(listOf(1), 0))!!.copy(firstDp = 200.0)
        fun once(act: DividerControl.() -> Unit): SurfaceIntent? {
            sent.clear()
            span.control(ArrangeGestures()).act()
            return sent.singleOrNull()
        }
        assertEquals(span.pairDp * 0.05, (once { step(5) } as EditIntent.MoveDivider).deltaDp, 1e-9)
        assertEquals(-span.pairDp * 0.01, (once { step(-1) } as EditIntent.MoveDivider).deltaDp, 1e-9)
        assertEquals(span.maxDp - 200.0, (once { toLimit(first = false) } as EditIntent.MoveDivider).deltaDp, 1e-9)
        assertEquals(span.minDp - 200.0, (once { toLimit(first = true) } as EditIntent.MoveDivider).deltaDp, 1e-9)
        assertEquals(span.pairDp / 2 - 200.0, (once { toShare(0.5) } as EditIntent.MoveDivider).deltaDp, 1e-9)
        assertEquals(EditIntent.BalanceDivider(span.ref, 7), once { balance() })
        sent.clear()
        span.copy(firstDp = span.balancedDp).control(ArrangeGestures()).balance()
        span.copy(firstDp = span.maxDp).control(ArrangeGestures()).step(5)
        assertEquals("already there", emptyList<SurfaceIntent>(), sent)
    }

    @Test
    fun aGripIsAFullTargetOnTheDividerAndLeavesNarrowWindowsUsable() {
        for (profile in DisplayProfiles.ALL) for (divider in mapper.build(doc, profile).dividers) {
            val span = spans.of(doc, profile, divider.ref)!!
            val grip = divider.grip(span, 76.0, 76.0)
            assertEquals(76.0, minOf(grip.width, grip.height), 0.01)
            assertEquals(divider.bounds.x + divider.bounds.width / 2, grip.x + grip.width / 2, 0.01)
            assertEquals(divider.bounds.y + divider.bounds.height / 2, grip.y + grip.height / 2, 0.01)
            val huge = divider.grip(span, 5_000.0, 5_000.0)
            val across = if (divider.axis == Axis.ROW) huge.width else huge.height
            assertTrue((across - LayoutSolver.GAP_DP) / 2 <= minOf(span.firstDp, span.pairDp - span.firstDp) / 3 + 0.01)
        }
    }

    @Test
    fun aGripNamesTheWindowsOnEachSideOfItsOwnDivider() {
        val model = mapper.build(doc, wide)
        assertEquals(listOf(p1) to listOf(p2, p3), model.sides(DividerRef(emptyList(), 0)))
        assertEquals(listOf(p2) to listOf(p3), model.sides(DividerRef(listOf(1), 0)))
        assertEquals(emptyList<PaneId>() to emptyList<PaneId>(), model.sides(DividerRef(listOf(0, 3), 0)))
    }

    // ---------------------------------------------------------------- windows

    @Test
    fun aDropIsAnEdgeAnotherWindowOrACancel() {
        val model = mapper.build(doc, wide)
        val (x3, y3) = model.middle(p3)
        assertEquals(Drop.Swap(p3), model.dropAt(p1, x3, y3, 48.0))
        assertEquals(Drop.Dock(Side.END), model.dropAt(p1, model.content.right - 5, y3, 48.0))
        assertEquals(Drop.Dock(Side.START), model.dropAt(p3, model.content.x + 5, 100.0, 48.0))
        val (x1, y1) = model.middle(p1)
        assertNull("its own place", model.dropAt(p1, x1, y1, 48.0))
        assertNull("the edge it already has", model.dropAt(p1, model.content.x + 5, y1, 48.0))
        assertNull("the rail", model.dropAt(p1, model.rail.bounds.width / 2, y1, 48.0))
        for ((x, y) in listOf(-20.0 to 100.0, 5_000.0 to 100.0, x3 to -4.0, x3 to 900.0)) assertNull(model.dropAt(p1, x, y, 48.0))
        val gap = model.dividers.first { it.axis == Axis.COLUMN }.bounds
        assertNotNull("no blink between two windows", model.dropAt(p1, x3, gap.y + 3.9, 48.0))
        assertNotNull(model.dropAt(p1, x3, gap.y + 4.1, 48.0))
    }

    @Test
    fun docksAreTheSidesOnLandscapeAndTopAndBottomOnPortrait() {
        assertEquals(listOf(Side.END), mapper.build(doc, wide).docks(p1))
        assertEquals(listOf(Side.START, Side.END), mapper.build(doc, wide).docks(p2))
        val phone = mapper.build(doc, DisplayProfiles.PORTRAIT_PHONE)
        assertEquals(setOf(Side.TOP, Side.BOTTOM), phone.panes.flatMap { phone.docks(it.id) }.toSet())
        assertEquals(emptyList<Side>(), mapper.build(doc.copy(fullscreen = p1), wide).docks(p1))
    }

    @Test
    fun aDropIsPreviewedAsTheEditorSavesIt() {
        for (start in listOf(doc, withMusic)) for (profile in DisplayProfiles.ALL) {
            val model = mapper.build(start, profile)
            val fits = { d: ScreenDocument -> fit.allows(start, d, profile) }
            for (pane in model.panes.map { it.id }) {
                val drops = model.docks(pane).map { Drop.Dock(it) to EditOp.DockPane(pane, it) } +
                        model.choices(pane).swaps.map { Drop.Swap(it) to EditOp.SwapPanes(pane, it) }
                for ((drop, op) in drops) {
                    val info = "${profile.name}: $pane $drop"
                    val shown = start.after(drop, pane, profile, fits)
                    val after = saved(start, profile, op)
                    assertEquals(info, after != null, fits(shown))
                    if (after != null) assertSameWindows(info, mapper.build(after, profile), mapper.build(shown, profile))
                }
            }
        }
    }

    @Test
    fun aWindowDragSendsOneEditForWhereItIsLetGo() {
        val gestures = ArrangeGestures()
        val model = mapper.build(doc, wide)
        val mover = mover(doc, gestures)
        val (x1, y1) = model.middle(p1)
        val (x3, y3) = model.middle(p3)
        mover.begin(p1, x1, y1)
        assertFalse(mover.move(p1, x1 + 5, y1))
        assertTrue(mover.move(p1, x3, y3))
        assertFalse("the same drop is announced once", mover.move(p1, x3 + 2, y3))
        assertEquals("the preview shows it landing in the other's place", model.pane(p3)!!.bounds, gestures.pane!!.landing!!.pane(p1)!!.bounds)
        assertTrue(mover.move(p1, model.content.right - 2, y3))
        assertEquals(emptyList<SurfaceIntent>(), sent)
        mover.release(p1)
        assertEquals(listOf<SurfaceIntent>(EditIntent.DockPane(p1, Side.END)), sent)
        assertFalse(gestures.busy)
    }

    @Test
    fun aWindowDragLetGoOutsideOrCancelledChangesNothing() {
        val gestures = ArrangeGestures()
        val model = mapper.build(doc, wide)
        val mover = mover(doc, gestures)
        val (x1, y1) = model.middle(p1)
        val (x3, y3) = model.middle(p3)
        mover.begin(p1, x1, y1)
        mover.move(p1, x3, y3)
        mover.move(p1, 20.0, y1)
        assertNull(gestures.pane!!.drop)
        mover.release(p1)

        mover.begin(p1, x1, y1)
        mover.move(p1, x3, y3)
        mover.cancel(p1)
        mover.release(p1)

        // Picked up beside an edge: the first few dp do not dock it there.
        mover.begin(p3, model.content.right - 20, y3)
        assertFalse(mover.move(p3, model.content.right - 12, y3))
        mover.release(p3)
        assertEquals(emptyList<SurfaceIntent>(), sent)
    }

    @Test
    fun aDropTheEditorWouldRefuseSaysSoAndSendsNothing() {
        // An app needs 280 × 200 dp. The clock's wide place has them; the stacked places are too low on this display.
        val short = DisplayProfile("Short", 1200, 380, 160)
        val start = doc.copy(layout = doc.layout.withContent(p1, music))
        val model = mapper.build(start, short)
        val gestures = ArrangeGestures()
        val mover = mover(start, gestures, short)
        val (x3, y3) = model.middle(p3)
        assertNull(saved(start, short, EditOp.SwapPanes(p1, p3)))
        mover.begin(p1, 300.0, 100.0)
        mover.move(p1, x3, y3)
        assertTrue(gestures.pane!!.refused)
        mover.release(p1)
        assertEquals(emptyList<SurfaceIntent>(), sent)
    }

    @Test
    fun theMenuOffersEverythingADragDoesAndOnlyWhatIsPossible() {
        val all = mapper.build(doc, wide).choices(p2)
        assertEquals(WindowChoices(listOf(p1, p3), listOf(Side.START, Side.END), minimize = true, restore = emptyList()), all)
        assertEquals(4, all.quickCount)
        assertEquals("two edges, Minimize and Close: Swap leads to the windows themselves", 4, all.rows)

        val minimized = doc.copy(layout = doc.layout.copy(minimized = p2))
        val pair = mapper.build(minimized, wide).choices(p3)
        assertEquals(listOf(p1), pair.swaps)
        assertEquals("Swap is still in the toolbar", 4, pair.quickCount)
        assertEquals("docks, minimize, restore, close", pair.docks.size + 3, pair.rows)
        assertEquals(41.dp + Dash.TARGET * pair.rows, pair.menuHeight(Dash.TARGET))
        assertTrue("another one can go too", pair.minimize)
        assertEquals(listOf(p2), pair.restore)
        assertFalse("but not the last", mapper.build(doc.copy(layout = minimized.layout.minimizing(p1)), wide).choices(p3).minimize)

        val full = mapper.build(doc.copy(fullscreen = p1), wide).choices(p1)
        assertEquals(WindowChoices(emptyList(), emptyList(), minimize = true, restore = emptyList()), full)
        assertEquals("no Swap without a target", 3, full.quickCount)
        assertEquals(2, full.rows)
    }

    @Test
    fun editingSaysOneThingAtATimeAndNothingOnceAWindowsMenuIsThere() {
        assertEquals(R.string.edit_hint_arrange, editHint(swapping = false, selected = false, movable = true))
        assertEquals("one window goes nowhere", R.string.edit_hint_choose, editHint(swapping = false, selected = false, movable = false))
        assertNull(editHint(swapping = false, selected = true, movable = true))
        // The window that is swapped stays chosen meanwhile.
        for (selected in listOf(true, false)) {
            assertEquals(R.string.edit_hint_swap, editHint(swapping = true, selected = selected, movable = false))
        }
    }

    @Test
    fun windowsOfTheSameNameAreNumbered() {
        assertEquals(listOf("Clock", "Trip"), numbered(listOf("Clock", "Trip")))
        assertEquals(listOf("Empty 1", "Clock", "Empty 2"), numbered(listOf("Empty", "Clock", "Empty")))
    }

    // ---------------------------------------------------------------- the minimized app

    @Test
    fun aMinimizedAppIsKeptAtTheCellItHadWhateverElseIsShown() {
        for (profile in DisplayProfiles.ALL) {
            val before = mapper.build(withMusic, profile).pane(p2)!!
            val minimized = withMusic.copy(layout = withMusic.layout.copy(minimized = p2))
            assertNull(mapper.build(minimized, profile).pane(p2))
            assertEquals(profile.name, listOf(before), mapper.minimizedApps(minimized, profile))
            assertEquals("${profile.name}, another full screen", listOf(before), mapper.minimizedApps(minimized.copy(fullscreen = p1), profile))
        }
        assertEquals("nothing is minimized", emptyList<PaneModel>(), mapper.minimizedApps(withMusic, wide))
        assertEquals("a tile keeps nothing", emptyList<PaneModel>(), mapper.minimizedApps(doc.copy(layout = doc.layout.copy(minimized = p2)), wide))
    }

    // ---------------------------------------------------------------- room for the tools

    @Test
    fun railToolsGetExactlyTheRoomBetweenStatusAndBack() {
        val pinned = doc.copy(rail = doc.rail.copy(shortcuts = listOf(Shortcut("com.example.music", "Music"))))
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            val placed = pinned.copy(rail = pinned.rail.copy(autoDock = false, dock = dock))
            val rail = mapper.build(placed, profile).rail
            val info = "${profile.name} $dock"
            val area = railToolArea(solver.solve(placed, profile).rail)!!
            assertEquals(info, rail.vertical, area.vertical)
            assertEquals(info, area, toolArea(rail.vertical, rail.middle, 1f))
            assertTrue(info, if (area.vertical) area.height >= Dash.TARGET * 2 else area.width >= Dash.TARGET * 2)
            val back = rail.items[rail.items.size - 2].bounds
            if (rail.vertical) {
                assertEquals(info, rail.clock.bottom, rail.middle.y, 0.01)
                assertEquals(info, back.y, rail.middle.bottom, 0.01)
            } else {
                assertEquals(info, rail.clock.right, rail.middle.x, 0.01)
                assertEquals(info, back.x, rail.middle.right, 0.01)
            }
        }
        assertNull("a car preset on a phone", railToolArea(solver.solve(pinned, wide).rail, 360f / wide.widthDp.toFloat()))
    }

    @Test
    fun floatingControlsStayInTheContentAndOffTheFinger() {
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            val model = mapper.build(doc.copy(rail = doc.rail.copy(autoDock = false, dock = dock)), profile)
            val area = arrangeArea(model, null, 1f, profile.widthDp, profile.heightDp)
            assertTrue(model.content.approximately(area))
            for (x in listOf(area.x, area.x + area.width / 2, area.right)) for (y in listOf(area.y, area.y + 200, area.bottom)) {
                val box = area.beside(x, y, stepsWidth(76.dp).value.toDouble(), 76.0, 46.0)
                assertInside("${profile.name} $dock $x $y", box, area)
                if (y in (area.y + 1)..(area.bottom - 130)) assertTrue(box.bottom <= y - 45 || box.y >= y + 45)
            }
        }
    }

    private fun assertInside(info: String, box: RectDp, area: RectDp) = assertTrue(
        "$info: $box in $area",
        box.x >= area.x - 0.01 && box.right <= area.right + 0.01 && box.y >= area.y - 0.01 && box.bottom <= area.bottom + 0.01,
    )

    @Test
    fun aTileWithAChoiceHasItInItsMenuAndTheMenuMakesRoomForIt() {
        val model = mapper.build(doc, wide)
        for (pane in doc.layout.panes) {
            val tile = (pane.content as? PaneContent.Tile)?.tileId
            val choices = model.choices(pane.id) { it == "vehicle" }
            assertEquals("$tile", tile == "vehicle", choices.settings)
            assertEquals(model.choices(pane.id).rows + (if (choices.settings) 1 else 0), choices.rows)
        }
        assertTrue(doc.layout.panes.any { (it.content as? PaneContent.Tile)?.tileId == "vehicle" })
    }
}
