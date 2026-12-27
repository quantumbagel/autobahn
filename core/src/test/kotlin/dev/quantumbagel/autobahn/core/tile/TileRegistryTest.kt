// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.tile

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.edit.DriveState
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ParkGate
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.edit.Stage
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tile that exists only in this test: registering it is the whole change. The solver, fit validation, the driving
 * check, the edit pipeline and the headless dashboard all learn about it from the registry.
 */
private class ParkingTimerTile : TileDefinition {
    val started = mutableListOf<PaneId>()
    override val id = "parking_timer"
    override val title = "Parking timer"
    override val minSize = DpSize(300.0, 220.0)
    override val distracting = false
    override val defaultConfig = mapOf("minutes" to "60")

    override fun onTap(tap: TileTap): TapEffect {
        started += tap.pane
        return TapEffect.Changed("started ${tap.config["minutes"]} minutes")
    }
}

class TileRegistryTest {
    private val clock = FakeClock()
    private var profile: DisplayProfile = DisplayProfiles.WIDE_CAR
    private var drive = DriveState.PARKED_VERIFIED

    private fun editor(registry: TileRegistry) = ScreenEditor(
        InMemoryScreenStore(rowDoc(tile("clock"), tile("trip")), clock),
        registry,
        clock,
        { profile },
        ParkGate { drive },
    )

    private var n = 0

    private fun ScreenEditor.run(op: EditOp) = submit(EditRequest("r${++n}", EditSource.VOICE, live.revision, op))

    @Test
    fun builtInTilesAreRegistered() {
        assertEquals(
            listOf("clock", "counter", "trip", "media", "places", "vehicle"),
            TileRegistry.builtIn().all.map { it.id })
        assertTrue(TileRegistry.builtIn()["places"]!!.distracting)
    }

    @Test
    fun aNewTileIsPlacedSizedAndTappedWithoutChangingAnythingElse() {
        val timer = ParkingTimerTile()
        val registry = TileRegistry.builtIn().with(timer)
        val editor = editor(registry)
        assertTrue(editor.run(EditOp.AddPane(PaneContent.Tile("parking_timer"))) is EditResult.Committed)
        assertEquals(PaneContent.Tile("parking_timer", mapOf("minutes" to "60")), editor.live.layout.content(id("p1")))

        val dash = HeadlessDashboard({ editor.live }, registry, profile)
        val slot = dash.layout().pane(id("p1"))!!
        val tap = dash.tap(slot.boundsPx.left + 5, slot.boundsPx.top + 5) as TapResult.Tile
        assertEquals(TapEffect.Changed("started 60 minutes"), tap.effect)
        assertEquals(listOf(id("p1")), timer.started)
    }

    @Test
    fun fitValidationUsesTheNewTilesMinimumSize() {
        val registry = TileRegistry.builtIn().with(ParkingTimerTile())
        profile = DisplayProfile("Small car", 640, 480, 160)
        val e = editor(registry)
        val r = e.run(EditOp.AddPane(PaneContent.Tile("parking_timer"), beside = id("a"))) as EditResult.Rejected
        assertEquals(Stage.FIT, r.stage)
        assertTrue("${r.problems}", id("p1") in r.problems.map { it.pane })
        assertEquals("No room for Parking timer on Small car. Close Trip first.", r.reason)
        assertEquals(DpSize(300.0, 220.0), FitValidator(registry).minimumFor(PaneContent.Tile("parking_timer"), ThemeRef()))
    }

    @Test
    fun aNewDistractingTileIsParkOnly() {
        val news = SimpleTile("headlines", "Headlines", DpSize(200.0, 140.0), distracting = true)
        val e = editor(TileRegistry.builtIn().with(news))
        // Replacing content is detailed editing anyway; switching to a saved screen is not, so the tile itself decides.
        e.run(EditOp.ReplaceContent(id("b"), PaneContent.Tile("headlines")))
        e.run(EditOp.SaveAs("News"))
        e.run(EditOp.ReplaceContent(id("b"), tile("trip")))
        drive = DriveState.MOVING
        val r = e.run(EditOp.SwitchTo("News")) as EditResult.Rejected
        assertEquals(Stage.DRIVING, r.stage)
        assertEquals("Park to see Headlines.", r.reason)
    }

    @Test
    fun anUnknownTileIsRejectedAsUnsupported() {
        val r =
            editor(TileRegistry.builtIn()).run(EditOp.AddPane(PaneContent.Tile("parking_timer"))) as EditResult.Rejected
        assertEquals(Stage.CAPABILITY, r.stage)
    }

    @Test
    fun tileIdsAreUnique() {
        assertThrows(IllegalArgumentException::class.java) {
            TileRegistry.builtIn().with(SimpleTile("clock", "Another clock", DpSize(1.0, 1.0)))
        }
    }
}
