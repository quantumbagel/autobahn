// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.theme.Dash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditActionBoundsTest {
    private val mapper = RenderModelMapper(LayoutSolver())
    private val doc = DefaultScreens.builtIn()
    private val target = Dash.CAR_TARGET.value.toDouble()

    @Test
    fun oneRowStaysClearOfEveryRailAndEditBarEvenForSmallCells() {
        val small = DisplayProfile("Small phone", 320, 568, 160)
        for (profile in DisplayProfiles.ALL + small) {
            for (dock in DockPosition.entries) {
                val model = mapper.build(doc.copy(rail = doc.rail.copy(autoDock = false, dock = dock)), profile)
                val bar = EditBarInset(dock == DockPosition.BOTTOM, if (profile.isPortrait) 92f else 108f)
                for (pane in model.panes) {
                    val row = editActionBounds(model, pane.bounds, bar, 1f, profile.widthDp.dp, profile.heightDp.dp)
                    val info = "${profile.name}, $dock, ${pane.id}: $row"
                    assertEquals(info, target, row.height, 0.01)
                    assertEquals(info, minOf(4 * target, model.content.width), row.width, 0.01)
                    assertTrue(info, row.x >= model.content.x - 0.01 && row.right <= model.content.right + 0.01)
                    assertTrue(info, row.y >= model.content.y && row.bottom <= model.content.bottom + 0.01)
                    assertTrue(info, if (bar.atTop) row.y >= bar.heightDp else row.bottom <= profile.heightDp - bar.heightDp + 0.01)
                }
            }
        }
    }

    @Test
    fun shortWindowKeepsATapTargetAndDividerStepsFitOnShortDisplays() {
        val phone = DisplayProfile("Small phone", 320, 568, 160)
        val portrait = mapper.build(doc, phone)
        val first = portrait.panes.first().bounds
        val row = editActionBounds(portrait, first, EditBarInset(true, 92f), 1f, 320.dp, 568.dp)
        assertTrue(row.y >= first.bottom)

        val landscape = mapper.build(doc, DisplayProfile("Short display", 640, 300, 160))
        for (divider in landscape.dividers) {
            val steps = editActionBounds(landscape, divider.bounds, EditBarInset(false, 108f), 1f, 640.dp, 300.dp, 2)
            assertEquals(2 * target, steps.width, 0.01)
            assertTrue(steps.y >= 0 && steps.bottom <= 300 - 108)
        }
    }

    @Test
    fun carPresetOnPhoneUsesLetterboxRatherThanCoveringOrScalingThePreviewControls() {
        val model = mapper.build(doc, DisplayProfiles.WIDE_CAR)
        val scale = 360f / model.widthDp.toFloat()
        val bar = EditBarInset(false, 92f / scale)
        val row = editActionBounds(model, model.panes.last().bounds, bar, scale, 360.dp, 720.dp)
        assertEquals(target, row.height, 0.01)
        assertEquals(4 * target, row.width, 0.01)
        assertTrue(row.y >= (720 + model.heightDp * scale) / 2)
        assertTrue(row.bottom <= 720 - 92)
        assertTrue(row.x >= model.rail.bounds.right * scale)
    }
}
