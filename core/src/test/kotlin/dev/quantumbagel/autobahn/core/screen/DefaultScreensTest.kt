// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultScreensTest {
    private val registry = TileRegistry.builtIn()
    private val fit = FitValidator(registry, LayoutSolver())
    private val everyTileId = registry.all.map { it.id }.toSet()

    private fun tilesOf(doc: ScreenDocument): List<String> =
        doc.layout.panes.mapNotNull { (it.content as? PaneContent.Tile)?.tileId }

    @Test
    fun theBuiltInDefaultHasOnlyTilesThatAreBuilt() {
        val doc = DefaultScreens.builtIn()
        assertEquals(listOf("clock", "counter", "vehicle"), tilesOf(doc))
        assertEquals(setOf("clock", "counter", "vehicle"), BuiltInTiles.BUILT)
        assertTrue(tilesOf(doc).none { it in setOf(BuiltInTiles.MEDIA, BuiltInTiles.PLACES, BuiltInTiles.TRIP) })
    }

    @Test
    fun theCallerSaysWhichTilesAreAvailableAndTheDefaultNeverContainsAnyOther() {
        // Every subset of every registered tile id: the default only ever holds available, built tiles.
        val ids = everyTileId.toList()
        for (mask in 0 until (1 shl ids.size)) {
            val available = ids.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            val doc = DefaultScreens.builtIn(available)
            val tiles = tilesOf(doc)
            assertTrue("$available -> $tiles", tiles.all { it in available && it in BuiltInTiles.BUILT })
            assertEquals("$available", BuiltInTiles.BUILT.count { it in available }.coerceAtLeast(0), tiles.size)
            assertTrue(doc.layout.panes.isNotEmpty())
        }
        assertEquals(listOf("clock"), tilesOf(DefaultScreens.builtIn(setOf("clock", "media"))))
        assertEquals(
            listOf("counter", "vehicle"),
            tilesOf(DefaultScreens.builtIn(setOf("vehicle", "counter", "places")))
        )
    }

    @Test
    fun withNothingAvailableItIsOneEmptyPaneToTapAndFill() {
        val doc = DefaultScreens.builtIn(emptySet())
        assertEquals(listOf(PaneContent.Empty), doc.layout.panes.map { it.content })
        assertEquals(emptyList<ScreenProblem>(), ScreenRules.check(doc))
    }

    @Test
    fun everyVariantObeysTheRulesAndFitsEveryReferenceDisplay() {
        val variants = listOf(
            setOf("clock", "counter", "vehicle"), setOf("clock", "counter"), setOf("clock", "vehicle"),
            setOf("counter", "vehicle"), setOf("clock"), setOf("counter"), setOf("vehicle"), emptySet(),
        )
        for (available in variants) {
            val doc = DefaultScreens.builtIn(available)
            assertEquals("$available", emptyList<ScreenProblem>(), ScreenRules.check(doc))
            val problems = fit.validate(doc, DisplayProfiles.ALL)
            assertEquals("$available: ${problems.map { it.detail }}", emptyList<ScreenProblem>(), problems)
            assertTrue(ScreenCodec.decode(ScreenCodec.encode(doc)) is Parsed.Ok)
        }
    }

    @Test
    fun theRailFollowsTheShape() {
        val doc = DefaultScreens.builtIn()
        val solver = LayoutSolver()
        assertEquals(DockPosition.BOTTOM, solver.solve(doc, DisplayProfiles.PORTRAIT_PHONE).rail.dock)
        assertEquals(DockPosition.START, solver.solve(doc, DisplayProfiles.COMPACT).rail.dock)
        assertEquals(DockPosition.START, solver.solve(doc, DisplayProfiles.WIDE_CAR).rail.dock)
    }

    @Test
    fun theOldDefaultStillWorksAndIsUnchanged() {
        val old = DefaultScreens.standard()
        assertEquals(listOf("clock", "media"), tilesOf(old))
        assertEquals(1L, old.revision)
        assertFalse(old.rail.autoDock)
        assertEquals(emptyList<ScreenProblem>(), ScreenRules.check(old))
    }
}
