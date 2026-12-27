// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.headless

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.UNRESTRICTED
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.CounterState
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HeadlessDashboardTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private val counters = CounterState()
    private val registry = TileRegistry.builtIn(counters)
    private val screen = rowDoc(tile("counter"), tile("counter"), tile("clock"))

    private fun dashboard(profile: DisplayProfile = DisplayProfiles.WIDE_CAR) =
        HeadlessDashboard(InMemoryScreenStore(screen, clock), registry, profile)

    private fun counts() = listOf(counters.count(id("a")), counters.count(id("b")))

    @Test
    fun eachCornerOfACounterPaneIncrementsThatCounterAndNoOther() {
        for (profile in DisplayProfiles.ALL) {
            val state = CounterState()
            val dash = HeadlessDashboard(InMemoryScreenStore(screen, clock), TileRegistry.builtIn(state), profile)
            val r = dash.layout().pane(id("a"))!!.boundsPx
            for ((x, y) in listOf(
                r.left to r.top,
                r.right - 1 to r.top,
                r.left to r.bottom - 1,
                r.right - 1 to r.bottom - 1
            )) {
                val tap = dash.tap(x, y) as TapResult.Tile
                assertEquals(id("a"), tap.pane)
                assertTrue(tap.effect is TapEffect.Changed)
            }
            assertEquals(profile.name, 4L, state.count(id("a")))
            assertEquals(profile.name, 0L, state.count(id("b")))
        }
    }

    @Test
    fun theSecondCounterCountsOnItsOwn() {
        val dash = dashboard()
        val b = dash.layout().pane(id("b"))!!.boundsPx
        dash.tap((b.left + b.right) / 2, (b.top + b.bottom) / 2)
        assertEquals(listOf(0L, 1L), counts())
        assertEquals(mapOf(id("b") to 1L), counters.all.value)
    }

    @Test
    fun aTileTapCarriesThePanesSolvedSizeOnEveryDisplay() {
        for (profile in DisplayProfiles.ALL) {
            var seen: dev.quantumbagel.autobahn.core.tile.TileTap? = null
            val probe = object : dev.quantumbagel.autobahn.core.tile.TileDefinition {
                override val id = "probe"
                override val title = "Probe"
                override val minSize = dev.quantumbagel.autobahn.core.screen.DpSize(40.0, 40.0)
                override val distracting = false
                override val defaultConfig = emptyMap<String, String>()
                override fun onTap(tap: dev.quantumbagel.autobahn.core.tile.TileTap): TapEffect {
                    seen = tap
                    return TapEffect.None
                }
            }
            val doc = rowDoc(tile("probe"), tile("clock"))
            val dash = HeadlessDashboard({ doc }, TileRegistry.builtIn().with(probe), profile)
            val slot = dash.layout().pane(id("a"))!!
            dash.tap(slot.boundsPx.right - 1, slot.boundsPx.bottom - 1)
            val tap = seen!!
            assertEquals(profile.name, slot.boundsDp.width, tap.widthDp, 0.0)
            assertEquals(profile.name, slot.boundsDp.height, tap.heightDp, 0.0)
            assertTrue(profile.name, tap.xDp in (tap.widthDp - 1.0)..tap.widthDp)
            assertTrue(profile.name, tap.yDp in (tap.heightDp - 1.0)..tap.heightDp)
        }
    }

    @Test
    fun dividersRailAndOtherTilesNeverCount() {
        val dash = dashboard()
        val layout = dash.layout()
        for (divider in layout.dividers) {
            val d = divider.boundsPx
            assertEquals(TapResult.Divider(divider.ref), dash.tap(d.left, d.top))
            assertEquals(TapResult.Divider(divider.ref), dash.tap(d.right - 1, d.bottom - 1))
        }
        val status = layout.rail.clockDp.toPx(layout.profile.density)
        assertEquals(TapResult.RailBackground, dash.tap(status.left, status.top))
        assertEquals(
            TapResult.Rail(RailItem.Home),
            dash.tap(layout.rail.items.last().boundsPx.left + 3, layout.rail.items.last().boundsPx.bottom - 1)
        )
        // The gap before the two trailing controls is not a target.
        val back = layout.rail.items.first { it.item == RailItem.Back }.boundsPx
        assertEquals(TapResult.Rail(RailItem.Back), dash.tap(back.left, back.top))
        assertEquals(TapResult.RailBackground, dash.tap(back.left, back.top - 1))
        val clock = layout.pane(id("c"))!!.boundsPx
        assertEquals(TapResult.Tile(id("c"), "clock", TapEffect.None), dash.tap(clock.left, clock.top))
        assertEquals(listOf(0L, 0L), counts())
    }

    @Test
    fun aTapFollowsThePaneWhenItMovesAndWhenTheRailMoves() {
        val store = InMemoryScreenStore(screen, clock)
        val editor = ScreenEditor(store, registry, clock, { DisplayProfiles.WIDE_CAR }, DrivingCheck.UNRESTRICTED)
        val dash = HeadlessDashboard({ editor.live }, registry, DisplayProfiles.WIDE_CAR)
        val firstSlot = dash.layout().panes.first().boundsPx
        assertTrue(
            editor.submit(
                EditRequest(
                    "swap",
                    EditSource.TOUCH,
                    editor.live.revision,
                    EditOp.SwapPanes(id("a"), id("c"))
                )
            ) is EditResult.Committed
        )
        assertEquals(TapResult.Tile(id("c"), "clock", TapEffect.None), dash.tap(firstSlot.left, firstSlot.top))
        assertTrue(
            editor.submit(
                EditRequest(
                    "dock",
                    EditSource.TOUCH,
                    editor.live.revision,
                    EditOp.SetDockPosition(DockPosition.BOTTOM)
                )
            ) is EditResult.Committed
        )
        val a = dash.layout().pane(id("a"))!!.boundsPx
        dash.tap(a.right - 1, a.bottom - 1)
        assertEquals(listOf(1L, 0L), counts())
        assertEquals(TapResult.Rail(RailItem.Home), dash.tap(1743, 719))
    }

    @Test
    fun theEditorFormHitTestsTheLiveScreenIncludingTemporaryChangesAndTheStoreFormOnlyTheSavedOne() {
        val store = InMemoryScreenStore(screen, clock)
        val editor = ScreenEditor(store, registry, clock, { DisplayProfiles.WIDE_CAR }, DrivingCheck.UNRESTRICTED)
        val live = HeadlessDashboard(editor, registry, DisplayProfiles.WIDE_CAR)
        val saved = HeadlessDashboard(store, registry, DisplayProfiles.WIDE_CAR)
        val where = live.layout().pane(id("a"))!!.boundsPx
        val x = (where.left + where.right) / 2
        val y = (where.top + where.bottom) / 2
        assertTrue((live.tap(x, y) as TapResult.Tile).tileId == "counter")

        // A temporary change (mid-edit, not saved): the first pane becomes a clock.
        val temporary = editor.submit(
            EditRequest(
                "t",
                EditSource.TOUCH,
                editor.live.revision,
                EditOp.ReplaceContent(id("a"), tile("clock")),
                temporary = true,
            ),
        )
        assertTrue(temporary is EditResult.Committed)
        assertTrue(editor.hasUnsavedChanges)
        assertEquals("the live dashboard sees what is on screen", "clock", (live.tap(x, y) as TapResult.Tile).tileId)
        assertEquals("the saved one does not", "counter", (saved.tap(x, y) as TapResult.Tile).tileId)
        assertEquals("one counter tap before the change, one through the saved view", listOf(2L, 0L), counts())

        // After Save they agree.
        editor.submit(EditRequest("s", EditSource.TOUCH, editor.live.revision, EditOp.Save))
        assertEquals("clock", (saved.tap(x, y) as TapResult.Tile).tileId)
    }

    @Test
    fun aDashboardReadsTheSavedScreenFromAFileStore() {
        val dir = folder.root.toPath().resolve("store")
        FileScreenStore.open(dir, clock) { screen.copy(rail = RailConfig(DockPosition.END)) }
        val dash = HeadlessDashboard(FileScreenStore.open(dir, clock) { screen }, registry, DisplayProfiles.COMPACT)
        // The rail is on the end edge: Home is in its far corner.
        assertEquals(TapResult.Rail(RailItem.Home), dash.tap(799, 479))
        dash.tap(0, 0)
        assertEquals(listOf(1L, 0L), counts())
    }

    @Test
    fun appPanesAreLeftToTheHost() {
        val dash = HeadlessDashboard(
            InMemoryScreenStore(rowDoc(app("org.example.music", HostingMode.SYSTEM_SPLIT)), clock),
            registry,
            DisplayProfiles.COMPACT
        )
        assertTrue(dash.tap(400, 240) is TapResult.OtherPane)
    }
}
