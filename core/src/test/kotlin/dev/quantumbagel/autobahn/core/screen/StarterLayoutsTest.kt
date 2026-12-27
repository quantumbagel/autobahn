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

class StarterLayoutsTest {
    private val registry = TileRegistry.builtIn()
    private val fit = FitValidator(registry, LayoutSolver())

    private fun tilesOf(layout: ScreenLayout): List<String> =
        layout.panes.mapNotNull { (it.content as? PaneContent.Tile)?.tileId }

    @Test
    fun everyStarterObeysTheRulesAndFitsEveryReferenceDisplay() {
        for (starter in StarterLayout.entries) {
            val doc = StarterLayouts.document(starter)
            assertEquals("$starter", emptyList<ScreenProblem>(), ScreenRules.check(doc))
            val problems = fit.validate(doc, DisplayProfiles.ALL)
            assertEquals("$starter: ${problems.map { it.detail }}", emptyList<ScreenProblem>(), problems)
            assertTrue(ScreenCodec.decode(ScreenCodec.encode(doc)) is Parsed.Ok)
            assertTrue("$starter keeps the rail automatic", doc.rail.autoDock)
        }
    }

    @Test
    fun noStarterContainsTheTestCounter() {
        for (starter in StarterLayout.entries) {
            assertFalse("$starter", BuiltInTiles.COUNTER in tilesOf(StarterLayouts.layout(starter)))
        }
    }

    @Test
    fun aTileTheHostCannotDrawBecomesAnEmptyWindowAndTheShapeStays() {
        val full = StarterLayouts.layout(StarterLayout.NAVIGATION_MEDIA)
        val withoutPlaces = StarterLayouts.layout(StarterLayout.NAVIGATION_MEDIA, setOf(BuiltInTiles.MEDIA))
        assertEquals(listOf(BuiltInTiles.PLACES, BuiltInTiles.MEDIA), tilesOf(full))
        assertEquals(listOf(BuiltInTiles.MEDIA), tilesOf(withoutPlaces))
        assertEquals(PaneContent.Empty, withoutPlaces.panes.first().content)
        assertEquals(full.wide, withoutPlaces.wide)
    }

    @Test
    fun whatIsOfferedFollowsWhatTheDeviceCanDo() {
        val nothing = StarterCapabilities(navigation = false, car = false, appWindows = false)
        assertEquals(listOf(StarterLayout.CLOCK_MEDIA, StarterLayout.CUSTOM), StarterLayouts.offered(nothing))
        assertEquals(StarterLayout.CLOCK_MEDIA, StarterLayouts.recommended(nothing))

        val everything = StarterCapabilities(navigation = true, car = true, appWindows = true)
        assertEquals(StarterLayout.entries.toList(), StarterLayouts.offered(everything))
        assertEquals(StarterLayout.NAVIGATION_MEDIA, StarterLayouts.recommended(everything))

        // Windows for apps are only offered while apps can run in them.
        val noWindows = StarterLayouts.offered(everything.copy(appWindows = false))
        assertFalse(StarterLayout.TWO_APPS in noWindows || StarterLayout.ONE_APP in noWindows)
        // Vehicle readings are only offered to someone who uses a car.
        assertFalse(StarterLayout.MEDIA_VEHICLE in StarterLayouts.offered(everything.copy(car = false)))
        // A route cannot be started without a navigation app, so that starter is not offered.
        assertFalse(StarterLayout.NAVIGATION_MEDIA in StarterLayouts.offered(everything.copy(navigation = false)))
    }

    @Test
    fun starterIdsAreStable() {
        assertEquals(
            listOf("navigation_media", "clock_media", "media_vehicle", "two_apps", "one_app", "custom"),
            StarterLayout.entries.map { it.id },
        )
        assertEquals(StarterLayout.TWO_APPS, StarterLayout.of("two_apps"))
        assertEquals(null, StarterLayout.of("counter"))
    }
}
