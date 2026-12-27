// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.onboarding.previewColumns
import dev.quantumbagel.autobahn.onboarding.previewOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardPreviewTest {
    private val mapper = RenderModelMapper(LayoutSolver())
    private val doc = StarterLayouts.document(StarterLayout.CLOCK_MEDIA)
    private val first = doc.layout.panes.first().id

    @Test
    fun gridUsesRemainingWidthAndAllowsForLargerType() {
        assertEquals(1, previewColumns(312.dp, 1f, 3))
        assertEquals(2, previewColumns(560.dp, 1f, 3))
        assertEquals(3, previewColumns(776.dp, 1f, 3))
        assertEquals(2, previewColumns(776.dp, 1f, 4))
        assertEquals(1, previewColumns(560.dp, 1.5f, 3))
    }

    @Test
    fun fitUsesBothDimensionsWithoutStretching() {
        for (profile in DisplayProfiles.ALL) {
            val scale = profile.previewScale(228.dp, 144.dp)
            val width = profile.widthDp * scale
            val height = profile.heightDp * scale
            assertTrue(width <= 228.001 && height <= 144.001)
            assertTrue(width >= 227.999 || height >= 143.999)
        }
    }

    @Test
    fun keepAndReselectionPreserveFullscreenButReplacingTheLayoutDoesNot() {
        val live = doc.copy(activeScreen = "Weekend", fullscreen = first)
        assertSame(live, live.previewOf(null))
        assertSame(live, live.previewOf(doc.layout))
        val candidate = live.previewOf(StarterLayouts.layout(StarterLayout.MEDIA_VEHICLE))
        assertNull(candidate.fullscreen)
        assertNull(candidate.activeScreen)
        assertEquals(live.rail, candidate.rail)
        assertEquals(live.theme, candidate.theme)
        assertEquals(3, mapper.build(candidate, DisplayProfiles.WIDE_CAR).panes.size)
    }

    @Test
    fun onlyAFullscreenPinnedAppTakesTheIndexFromHome() {
        val pin = Shortcut("com.example.music")
        val layout = doc.layout.withContent(first, PaneContent.App(pin.packageName, HostingMode.EMBEDDED, "Music"))
        val pinned = doc.copy(layout = layout, rail = doc.rail.copy(shortcuts = listOf(pin)))
        for (profile in DisplayProfiles.ALL) {
            val dashboard = mapper.build(pinned, profile)
            assertEquals(RailItem.Home, dashboard.previewActiveItem())
            assertEquals(RailHome.APPS, dashboard.railHome())
            val front = pinned.copy(fullscreen = first)
            val expanded = mapper.build(front, profile)
            assertEquals(RailItem.App(pin), expanded.previewActiveItem())
            assertEquals(RailHome.DASHBOARD, expanded.railHome())
            assertEquals(dashboard.rail, expanded.rail)
            assertEquals(RailItem.Home, mapper.build(front.copy(rail = doc.rail), profile).previewActiveItem())
        }
    }
}
