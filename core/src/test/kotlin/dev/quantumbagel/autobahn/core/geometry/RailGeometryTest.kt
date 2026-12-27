// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RailGeometryTest {
    private val solver = LayoutSolver()

    private fun doc(shortcuts: Int, dock: DockPosition? = null) = rowDoc(tile("clock"), tile("media")).copy(
        rail = RailConfig(
            dock = dock ?: DockPosition.START,
            shortcuts = (1..shortcuts).map { Shortcut("org.example.app$it") },
            autoDock = dock == null,
        ),
    )

    @Test
    fun statusBackAndHomeStayFixedAndPinsAreCenteredBetweenThem() {
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            val empty = solver.solve(doc(0, dock), profile).rail
            val vertical = dock == DockPosition.START || dock == DockPosition.END
            fun RectDp.start() = if (vertical) y else x
            fun RectDp.end() = if (vertical) bottom else right
            assertEquals(empty.boundsDp.start(), empty.clockDp.start(), 1e-9)
            assertEquals(listOf(RailItem.Back, RailItem.Home), empty.items.map { it.item })
            assertEquals(empty.boundsDp.end(), empty.items.last().boundsDp.end(), 1e-9)
            assertEquals(empty.items.last().boundsDp.start(), empty.items.first().boundsDp.end(), 1e-9)
            for (n in 0..4) {
                val doc = doc(n, dock)
                val r = solver.solve(doc, profile).rail
                assertEquals(empty.clockDp, r.clockDp)
                assertEquals(empty.items, r.items.takeLast(2))
                val pins = r.items.dropLast(2)
                val limit = if (!vertical && profile == DisplayProfiles.PORTRAIT_PHONE) 3 else 4
                assertEquals(doc.rail.shortcuts.take(limit).map { RailItem.App(it) }, pins.map { it.item })
                if (pins.isNotEmpty()) {
                    assertEquals(pins.first().boundsDp.start() - r.clockDp.end(),
                        empty.items.first().boundsDp.start() - pins.last().boundsDp.end(), 1e-9)
                }
            }
        }
    }

    @Test
    fun targetsDoNotOverlapInDpOrAfterRoundingAndHitsMatch() {
        val profiles = DisplayProfiles.ALL + listOf(192, 319, 320, 360, 383, 384, 447, 448).map {
            DisplayProfile("$it dp", it, it, 160)
        }
        for (profile in profiles) for (dock in DockPosition.entries) for (n in 0..4) {
            val layout = solver.solve(doc(n, dock), profile)
            val r = layout.rail
            val vertical = dock == DockPosition.START || dock == DockPosition.END
            val targets = listOf(r.clockDp) + r.items.map { it.boundsDp }
            for (target in targets) {
                assertTrue("${profile.name} $dock $target", minOf(target.width, target.height) >= PaneMinimums.TOUCH_TARGET_DP)
            }
            targets.zipWithNext().forEach { (a, b) ->
                assertTrue(if (vertical) a.bottom <= b.y + 1e-9 else a.right <= b.x + 1e-9)
                val first = a.toPx(profile.density)
                val next = b.toPx(profile.density)
                assertTrue(if (vertical) first.bottom <= next.top else first.right <= next.left)
            }
            for (slot in r.items) {
                val px = slot.boundsPx
                assertEquals(HitTarget.Rail(slot.item), layout.hitTest(px.left, px.top))
                assertEquals(HitTarget.Rail(slot.item), layout.hitTest(px.right - 1, px.bottom - 1))
            }
        }
    }

    @Test
    fun aNarrowRailDoesNotRewritePinsOrRemoveTheLogicalTalkCommand() {
        val doc = doc(4)
        val phone = solver.solve(doc, DisplayProfiles.PORTRAIT_PHONE).rail
        assertEquals(3, phone.items.count { it.item is RailItem.App })
        val car = solver.solve(doc, DisplayProfiles.WIDE_CAR).rail
        assertEquals(4, car.items.count { it.item is RailItem.App })
        assertTrue(doc.rail.items.contains(RailItem.Talk))
        assertTrue((phone.items + car.items).none { it.item == RailItem.Talk })
    }

    @Test
    fun previouslyValidRailsStillFitAllReferenceDisplays() {
        val fit = FitValidator(TileRegistry.builtIn(), solver)
        for (n in 0..4) {
            val problems = fit.validate(doc(n), DisplayProfiles.ALL).filter { it.code == ProblemCode.RAIL_CROWDED }
            assertEquals("$n pinned: ${problems.map { it.detail }}", emptyList<Any>(), problems)
        }
    }

    private fun screen(content: PaneContent, dock: DockPosition) =
        rowDoc(content, tile("clock")).copy(rail = RailConfig(dock))

    /** What is left of [profile] beside a rail that takes [side] or [bar] dp. */
    private fun beside(profile: DisplayProfile, dock: DockPosition, side: Double, bar: Double): RectDp = when (dock) {
        DockPosition.START -> RectDp(side, 0.0, profile.widthDp - side, profile.heightDp)
        DockPosition.END -> RectDp(0.0, 0.0, profile.widthDp - side, profile.heightDp)
        DockPosition.TOP -> RectDp(0.0, bar, profile.widthDp, profile.heightDp - bar)
        DockPosition.BOTTOM -> RectDp(0.0, 0.0, profile.widthDp, profile.heightDp - bar)
    }

    @Test
    fun theRailIs96DpAtTheSideAnd76DpAsABarWhateverTheWindowsShow() {
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            for (content in listOf(tile("media"), app("org.example.music"), app("com.amazon.mp3"))) {
                val rail = solver.solve(screen(content, dock), profile).rail
                val side = dock == DockPosition.START || dock == DockPosition.END
                val thickness = if (side) rail.boundsDp.width else rail.boundsDp.height
                assertEquals("$dock on ${profile.name}", if (side) 96.0 else 76.0, thickness, 1e-9)
            }
        }
    }

    @Test
    fun autobahnsOwnWindowsGetTheRoomTheNarrowerRailGivesBack() {
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            for (content in listOf(tile("media"), app("com.amazon.mp3", HostingMode.SHORTCUT))) {
                val solved = solver.solve(screen(content, dock), profile)
                val expected = beside(profile, dock, side = 96.0, bar = 76.0)
                assertTrue("$dock on ${profile.name}: ${solved.contentDp}", expected.approximately(solved.contentDp))
            }
        }
    }

    @Test
    fun aRunningAppKeepsTheWindowAreaItWasMeasuredInWhicheverSolverAsks() {
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            for (mode in HostingMode.entries - HostingMode.SHORTCUT) for (pkg in listOf("com.amazon.mp3", "org.example.music")) {
                val doc = screen(app(pkg, mode), dock)
                val solved = solver.solve(doc, profile)
                val expected = beside(profile, dock, side = 112.0, bar = 88.0)
                assertTrue("$pkg $mode, $dock on ${profile.name}: ${solved.contentDp}", expected.approximately(solved.contentDp))
                val withQuirks = LayoutSolver(CompatProfiles.builtIn()).solve(doc, profile)
                assertEquals(solved.panes.map { it.boundsDp }, withQuirks.panes.map { it.boundsDp })
            }
        }
    }

    @Test
    fun theWindowAreaFollowsTheAppsThatAreShownAndFullScreenDoesNotMoveIt() {
        val doc = screen(app("org.example.music"), DockPosition.START)
        fun left(d: dev.quantumbagel.autobahn.core.screen.ScreenDocument) =
            solver.solve(d, DisplayProfiles.WIDE_CAR).contentDp.x
        assertEquals(112.0, left(doc), 1e-9)
        assertEquals(112.0, left(doc.copy(fullscreen = id("b"))), 1e-9)
        assertEquals(96.0, left(doc.copy(layout = doc.layout.copy(minimized = id("a")))), 1e-9)
    }

    @Test
    fun theStripBetweenTheRailAndARunningAppBelongsToTheRailAndDoesNothing() {
        val start = solver.solve(screen(app("org.example.music"), DockPosition.START), DisplayProfiles.COMPACT)
        assertEquals(HitTarget.Rail(RailItem.Home), start.hitTest(95, 479))
        assertEquals(HitTarget.RailBackground, start.hitTest(96, 479))
        assertEquals(HitTarget.RailBackground, start.hitTest(111, 479))
        assertTrue(start.hitTest(112, 479) is HitTarget.Pane)
        val bottom = solver.solve(screen(app("org.example.music"), DockPosition.BOTTOM), DisplayProfiles.COMPACT)
        assertTrue(bottom.hitTest(799, 391) is HitTarget.Pane)
        assertEquals(HitTarget.RailBackground, bottom.hitTest(799, 392))
        assertEquals(HitTarget.RailBackground, bottom.hitTest(799, 403))
        assertEquals(HitTarget.Rail(RailItem.Home), bottom.hitTest(799, 404))
        assertEquals(HitTarget.Outside, bottom.hitTest(800, 392))
    }

    /** 912 dp less the rail Amazon Music was measured beside is 800 dp, the widest pane its inset covers. */
    @Test
    fun theNarrowerRailDoesNotPushAmazonMusicOutOfItsInset() {
        val profile = DisplayProfile("912 dp car", 912, 480, 160)
        val slot = LayoutSolver(CompatProfiles.builtIn()).solve(rowDoc(app("com.amazon.mp3")), profile).panes.single()
        assertEquals(RectDp(112.0, 1.0, 800.0, 478.0), slot.surfaceDp)
    }
}
