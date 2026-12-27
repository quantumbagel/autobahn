// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutChoicesTest {
    private val all = setOf(
        BuiltInTiles.CLOCK, BuiltInTiles.MEDIA, BuiltInTiles.PLACES, BuiltInTiles.VEHICLE, BuiltInTiles.TRIP,
    )
    private val fresh = DefaultScreens.builtIn().layout

    private fun starters(offer: LayoutOffer) = offer.choices.map { (it as LayoutChoice.Starter).starter }

    @Test
    fun capabilitiesComeFromTheThreeQuestions() {
        val c = LayoutChoices.capabilities(navigation = true, car = false, appWindowsOn = true)
        assertTrue(c.navigation)
        assertFalse(c.car)
        assertTrue(c.appWindows)
    }

    @Test
    fun onAFreshInstallTheRecommendedStarterIsFirstAndSelected() {
        val plain = LayoutChoices.offer(LayoutChoices.capabilities(false, false, false), fresh, fresh, all)
        assertEquals(listOf(StarterLayout.CLOCK_MEDIA, StarterLayout.CUSTOM), starters(plain))
        assertEquals(LayoutChoice.Starter(StarterLayout.CLOCK_MEDIA), plain.preselected)

        val maps = LayoutChoices.offer(LayoutChoices.capabilities(true, false, false), fresh, fresh, all)
        assertEquals(
            listOf(StarterLayout.NAVIGATION_MEDIA, StarterLayout.CLOCK_MEDIA, StarterLayout.CUSTOM),
            starters(maps),
        )
        assertEquals(LayoutChoice.Starter(StarterLayout.NAVIGATION_MEDIA), maps.preselected)
    }

    @Test
    fun whatIsOfferedFollowsTheCarAndAppWindows() {
        val car = starters(LayoutChoices.offer(LayoutChoices.capabilities(false, true, false), fresh, fresh, all))
        assertEquals(listOf(StarterLayout.CLOCK_MEDIA, StarterLayout.MEDIA_VEHICLE, StarterLayout.CUSTOM), car)

        val everything = starters(LayoutChoices.offer(LayoutChoices.capabilities(true, true, true), fresh, fresh, all))
        assertEquals(StarterLayout.entries.toList(), everything)
        assertEquals(StarterLayout.CUSTOM, everything.last())

        val windowsOff = starters(LayoutChoices.offer(LayoutChoices.capabilities(true, true, false), fresh, fresh, all))
        assertFalse(StarterLayout.TWO_APPS in windowsOff || StarterLayout.ONE_APP in windowsOff)
    }

    /** The same empty window, but One app goes Home and Custom opens editing: both stay on offer, and apart. */
    @Test
    fun bothEmptyStartsAreOfferedAndToldApartByTheirKey() {
        val offered = LayoutChoices.offer(LayoutChoices.capabilities(false, false, true), fresh, fresh, all).choices
        val one = LayoutChoice.Starter(StarterLayout.ONE_APP)
        val custom = LayoutChoice.Starter(StarterLayout.CUSTOM)
        assertTrue(one in offered && custom in offered)
        assertEquals(LayoutChoices.layoutOf(one, all), LayoutChoices.layoutOf(custom, all))
        assertFalse(one.key == custom.key)
    }

    @Test
    fun anUnknownLayoutCountsAsFresh() {
        val offer = LayoutChoices.offer(LayoutChoices.capabilities(false, false, false), null, fresh, all)
        assertEquals(LayoutChoice.Starter(StarterLayout.CLOCK_MEDIA), offer.preselected)
        assertFalse(LayoutChoice.Keep in offer.choices)
    }

    @Test
    fun aLayoutOfThePersonsOwnIsKeptByDefault() {
        val own = ScreenLayout(
            listOf(
                Pane(PaneId("p1"), PaneContent.Tile(BuiltInTiles.MEDIA)),
                Pane(PaneId("p7"), PaneContent.Empty),
            ),
            wide = LayoutNode.Split(Axis.COLUMN, listOf(LayoutNode.Leaf(PaneId("p1")), LayoutNode.Leaf(PaneId("p7")))),
        )
        val offer = LayoutChoices.offer(LayoutChoices.capabilities(true, false, false), own, fresh, all)
        assertEquals(LayoutChoice.Keep, offer.choices.first())
        assertEquals(LayoutChoice.Keep, offer.preselected)
        assertNull("Keep changes nothing", LayoutChoices.layoutOf(LayoutChoice.Keep, all))
    }

    @Test
    fun backOnTheStepTheStarterInPlaceStaysSelected() {
        // The editor fills in tile defaults when it stores a layout; that is still the same starter.
        val stored = StarterLayouts.layout(StarterLayout.CLOCK_MEDIA, all).let { l ->
            l.copy(panes = l.panes.map { p ->
                (p.content as? PaneContent.Tile)?.let { p.copy(content = it.copy(config = it.config + ("extra" to "1"))) }
                    ?: p
            })
        }
        val offer = LayoutChoices.offer(LayoutChoices.capabilities(true, false, false), stored, fresh, all)
        assertEquals(LayoutChoice.Starter(StarterLayout.CLOCK_MEDIA), offer.preselected)
        assertFalse(LayoutChoice.Keep in offer.choices)
    }

    @Test
    fun aStarterBecomesItsLayoutWithTheTilesThisBuildDraws() {
        val layout =
            LayoutChoices.layoutOf(LayoutChoice.Starter(StarterLayout.NAVIGATION_MEDIA), setOf(BuiltInTiles.MEDIA))!!
        assertEquals(PaneContent.Empty, layout.panes[0].content)
        assertEquals(BuiltInTiles.MEDIA, (layout.panes[1].content as PaneContent.Tile).tileId)
    }

    @Test
    fun sameComparesArrangementAndContentNotTileSettings() {
        val a = StarterLayouts.layout(StarterLayout.CLOCK_MEDIA, all)
        assertTrue(LayoutChoices.same(a, a.copy(panes = a.panes.map { p ->
            (p.content as? PaneContent.Tile)?.let { p.copy(content = PaneContent.Tile(it.tileId)) } ?: p
        })))
        assertFalse(LayoutChoices.same(a, StarterLayouts.layout(StarterLayout.NAVIGATION_MEDIA, all)))
        assertFalse(LayoutChoices.same(a, a.copy(wide = (a.wide as LayoutNode.Split).copy(axis = Axis.COLUMN))))
    }

    @Test
    fun choiceKeysAreStable() {
        assertEquals("keep", LayoutChoice.Keep.key)
        assertEquals("navigation_media", LayoutChoice.Starter(StarterLayout.NAVIGATION_MEDIA).key)
        assertEquals("setup_layout_custom", SetupTags.layout(LayoutChoice.Starter(StarterLayout.CUSTOM).key))
    }
}

class LayoutBlocksTest {
    private fun close(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-9)

    @Test
    fun windowsAreDrawnAtTheirWeights() {
        val layout = StarterLayouts.layout(StarterLayout.NAVIGATION_MEDIA)
        val blocks = LayoutBlocks.of(layout, DisplayShape.WIDE)
        assertEquals(listOf(PaneId("p1"), PaneId("p2")), blocks.map { it.pane })
        close(0.0, blocks[0].x)
        close(0.6, blocks[0].width)
        close(0.6, blocks[1].x)
        close(0.4, blocks[1].width)
        blocks.forEach { close(1.0, it.height) }
        assertEquals(BuiltInTiles.PLACES, (blocks[0].content as PaneContent.Tile).tileId)
    }

    @Test
    fun nestedSplitsAndThePortraitArrangement() {
        val layout = StarterLayouts.layout(StarterLayout.MEDIA_VEHICLE)
        val wide = LayoutBlocks.of(layout, DisplayShape.WIDE)
        close(0.6, wide[0].width)
        close(0.6, wide[1].x)
        close(0.5, wide[1].height)
        close(0.5, wide[2].y)
        close(0.4, wide[2].width)

        val portrait = LayoutBlocks.of(layout, DisplayShape.PORTRAIT)
        portrait.forEachIndexed { i, b ->
            close(1.0, b.width)
            close(i / 3.0, b.y)
        }
    }

    @Test
    fun oneWindowFillsTheAreaAndWeightsThatSayNothingShareEqually() {
        val one = LayoutBlocks.of(StarterLayouts.layout(StarterLayout.CUSTOM), DisplayShape.COMPACT_LANDSCAPE).single()
        close(1.0, one.width)
        close(1.0, one.height)

        val ids = listOf(PaneId("a"), PaneId("b"))
        val zero = ScreenLayout(
            ids.map { Pane(it, PaneContent.Empty) },
            wide = LayoutNode.Split(Axis.ROW, ids.map { LayoutNode.Leaf(it, 0.0) }),
        )
        LayoutBlocks.of(zero, DisplayShape.WIDE).forEach { close(0.5, it.width) }
    }
}
