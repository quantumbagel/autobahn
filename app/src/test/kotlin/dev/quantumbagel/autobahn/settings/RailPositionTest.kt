// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.render.RenderModelMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rail position choices, and that the miniature is the solver's geometry on the right display. */
class RailPositionTest {
    private val mapper = RenderModelMapper(LayoutSolver())
    private val doc = StarterLayouts.document(StarterLayout.CLOCK_MEDIA)

    private fun ScreenDocument.at(position: DockPosition?) = copy(
        rail = if (position == null) rail.copy(autoDock = true) else rail.copy(dock = position, autoDock = false),
    )

    @Test
    fun automaticComesFirstAndExactlyOneChoiceIsEverSelected() {
        assertEquals(listOf(null) + DockPosition.entries, RAIL_POSITIONS)
        // While automatic, the edge an older reader would show is not a second selected row.
        for (dock in DockPosition.entries) assertNull(RailConfig(dock = dock, autoDock = true).position)
        for (position in RAIL_POSITIONS) {
            assertEquals(listOf(position), RAIL_POSITIONS.filter { it == doc.at(position).rail.position })
        }
        assertEquals(RAIL_POSITIONS.size, RAIL_POSITIONS.map { railPositionLabel(it) }.toSet().size)
    }

    @Test
    fun aChoiceSendsTheSameEditAsBefore() {
        assertEquals(EditIntent.UseDefaultDock, railIntent(null))
        for (dock in DockPosition.entries) assertEquals(EditIntent.SetDock(dock), railIntent(dock))
    }

    @Test
    fun theMiniatureDrawsTheRailOnTheChosenEdgeOfEveryDisplay() {
        for (profile in DisplayProfiles.ALL) for (position in RAIL_POSITIONS) {
            val model = mapper.build(doc.at(position), profile)
            val expected = position ?: DockPosition.defaultFor(profile.shape)
            val name = "$position on ${profile.name}"
            assertEquals(name, expected, model.rail.dock)
            val rail = model.rail.bounds
            when (expected) {
                DockPosition.START -> assertEquals(name, 0.0, rail.x, 0.01)
                DockPosition.END -> assertEquals(name, profile.widthDp, rail.right, 0.01)
                DockPosition.TOP -> assertEquals(name, 0.0, rail.y, 0.01)
                DockPosition.BOTTOM -> assertEquals(name, profile.heightDp, rail.bottom, 0.01)
            }
        }
    }

    @Test
    fun theMiniatureStaysSmallAndInsideItsRoom() {
        for (profile in DisplayProfiles.ALL) for (room in listOf(220.dp, 312.dp, 592.dp)) {
            val scale = profile.miniatureScale(room)
            assertTrue(scale > 0f)
            assertTrue(profile.widthDp * scale <= minOf(room.value, 320f) + 0.01)
            assertTrue(profile.heightDp * scale <= (if (profile.isPortrait) 216 else 160) + 0.01)
        }
    }

    @Test
    fun theMiniatureIsOfTheDisplayInUse() {
        val phone = DisplayProfiles.PORTRAIT_PHONE
        val connected = DisplayProfiles.COMPACT
        assertEquals(phone, miniatureProfile(car = false, device = phone, connected = connected))
        assertEquals(connected, miniatureProfile(car = true, device = phone, connected = connected))
        assertEquals(DisplayProfiles.WIDE_CAR, miniatureProfile(car = true, device = phone, connected = null))
    }

    @Test
    fun theLayoutValueIsASavedNameOrNothing() {
        assertEquals("Weekend", savedLayoutName("weekend", listOf("Daily", "Weekend")))
        assertNull(savedLayoutName("Deleted", listOf("Daily")))
        assertNull(savedLayoutName(null, listOf("Daily")))
    }
}
