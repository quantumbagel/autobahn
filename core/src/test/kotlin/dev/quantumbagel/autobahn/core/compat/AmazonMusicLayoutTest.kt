// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.compat

import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Amazon Music's measured layout cases against Autobahn's data-driven compatibility profile. At exactly 480 dp tall
 * Amazon Music overlays Lyrics and X-Ray on its transport controls; a 1 dp inset top and bottom (478 dp) selects its compact control row. The stage comes from
 * Autobahn's own rail geometry (112 dp rail).
 */
class AmazonMusicLayoutTest {
    private val compat = CompatProfiles.builtIn()
    private val amazon = requireNotNull(compat["com.amazon.mp3"])
    private val solver = LayoutSolver(compat)

    private fun lone(mode: HostingMode = HostingMode.EMBEDDED) = rowDoc(app("com.amazon.mp3", mode, "Amazon Music"))

    @Test
    fun compactCarKeepsAmazonMusicAloneBesideTheRail() {
        val slot = solver.solve(lone(), DisplayProfiles.COMPACT).panes.single()
        assertEquals(688.0, slot.boundsDp.width, 0.01)
        assertNull(amazon.pairedWidth(slot.boundsDp.width, slot.boundsDp.height))
        assertEquals(RectDp(112.0, 1.0, 688.0, 478.0), slot.surfaceDp)
        // The pane itself, which hit-testing and fit use, keeps its full height.
        assertEquals(480.0, slot.boundsDp.height, 1e-9)
    }

    @Test
    fun compactPlayerKeepsTheFullWidthWithTheRailHidden() {
        assertEquals(RectDp(0.0, 1.0, 800.0, 478.0), amazon.surface(RectDp(0.0, 0.0, 800.0, 480.0)))
    }

    @Test
    fun leavesOtherPlayerSizesAlone() {
        for (area in listOf(
            RectDp(0.0, 0.0, 640.0, 480.0),
            RectDp(0.0, 0.0, 688.0, 478.0),
            RectDp(0.0, 0.0, 688.0, 520.0),
            RectDp(0.0, 0.0, 1050.0, 480.0)
        )) {
            assertEquals(area, amazon.surface(area))
        }
    }

    @Test
    fun keepsThePreferredWidthOnTheWideCarAndTheCapOnTallDisplays() {
        val slot = solver.solve(lone(), DisplayProfiles.WIDE_CAR).panes.single()
        assertEquals(374.4, requireNotNull(amazon.pairedWidth(slot.boundsDp.width, slot.boundsDp.height)), 0.01)
        assertEquals(slot.boundsDp, slot.surfaceDp)
        assertEquals(560.0, requireNotNull(amazon.pairedWidth(1200.0, 900.0)), 0.01)
    }

    @Test
    fun onlyPairsWhenBothPanesFitWithoutShrinkingAmazonMusic() {
        assertEquals(390.0, requireNotNull(amazon.pairedWidth(742.0, 500.0)), 0.01)
        assertNull(amazon.pairedWidth(741.0, 500.0))
        assertNull(amazon.pairedWidth(800.0, 400.0))
    }

    @Test
    fun theQuirkFollowsThePackageNotACallSite() {
        // Beside a tile the pane is no longer 672–800 dp wide, so nothing changes.
        val paired = solver.solve(rowDoc(app("com.amazon.mp3"), tile("clock")), DisplayProfiles.COMPACT).panes.first()
        assertEquals(paired.boundsDp, paired.surfaceDp)
        // A shortcut draws Autobahn's own icon, not Amazon's player: no quirk.
        val shortcut = solver.solve(lone(HostingMode.SHORTCUT), DisplayProfiles.COMPACT).panes.single()
        assertEquals(shortcut.boundsDp, shortcut.surfaceDp)
        // Another app in the same pane is untouched.
        val other = solver.solve(rowDoc(app("org.example.music")), DisplayProfiles.COMPACT).panes.single()
        assertEquals(other.boundsDp, other.surfaceDp)
    }

    @Test
    fun theSurfaceGetsItsOwnPixelsFromTheInsetRect() {
        val slot = LayoutSolver(compat).solve(lone(), DisplayProfiles.COMPACT).panes.single()
        assertEquals(1, slot.surfacePx.top)
        assertEquals(479, slot.surfacePx.bottom)
        assertEquals(slot.boundsPx.left, slot.surfacePx.left)
    }
}
