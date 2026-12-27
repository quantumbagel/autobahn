// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.graphics.TransformOrigin
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.panes.AppPaneContext
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowHandlesTest {
    private val mapper = RenderModelMapper(LayoutSolver())
    private val id = PaneId("p2")
    private val music = PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")
    private val doc = DefaultScreens.builtIn().let { it.copy(layout = it.layout.withContent(id, music)) }

    @Test
    fun onlyCropTowardAnOutsideEdgeNotIntoAnotherSurface() {
        val content = RectDp(112.0, 0.0, 1168.0, 800.0)
        val inner = RectDp(340.0, 255.0, 380.0, 360.0)
        assertNull(previewCropOrigin(inner, content, horizontal = true))
        assertNull(previewCropOrigin(inner, content, horizontal = false))
        assertEquals(TransformOrigin(1f, 0f), previewCropOrigin(inner.copy(x = 112.0), content, true))
        assertEquals(TransformOrigin(0f, 0f), previewCropOrigin(inner.copy(x = 900.0), content, true))
        assertEquals(TransformOrigin(0f, 1f), previewCropOrigin(inner.copy(y = 0.0), content, false))
        assertEquals(TransformOrigin(0f, 0f), previewCropOrigin(inner.copy(y = 440.0), content, false))
    }

    @Test
    fun spareRailActionsCanNeverCoverTheStatusPinsOrBack() {
        fun RectDp.overlaps(r: RectDp) = x < r.right - 0.01 && right > r.x + 0.01 && y < r.bottom - 0.01 && bottom > r.y + 0.01
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) for (count in 0..3) {
            val pins = List(count) { Shortcut("org.example.app$it", "App $it") }
            val start = doc.copy(rail = doc.rail.copy(autoDock = false, dock = dock, shortcuts = pins))
            val rail = mapper.build(start, profile).rail
            val extras = rail.shortcutsRoom(Dash.TARGET.value)
            assertTrue(extras.size <= 2)
            for (extra in extras) {
                assertFalse(rail.clock.overlaps(extra))
                assertFalse(rail.items.any { it.bounds.overlaps(extra) })
                assertTrue(minOf(extra.height, extra.width) >= Dash.TARGET.value)
            }
            val back = rail.items.first { it.item == RailItem.Back }.bounds
            assertTrue(rail.shortcutsRoom((back.width + back.height).toFloat()).isEmpty())
        }
    }

    @Test
    fun onlyTheVisibleLocalAttemptGetsControls() {
        val model = mapper.build(doc, DisplayProfiles.WIDE_CAR)
        val pane = model.pane(id)!!
        val slot = AppPaneSlot(id, 1, 3, music, PaneState.INTERACTIVE, null)
        val apps = AppPaneContext(mapOf(id to slot), modeOn = true, interactionAllowed = true, liveHere = true)
        assertEquals(3, apps.handleGeneration(pane))
        assertNull(apps.handleGeneration(pane.copy(kind = PaneKind.Empty)))
        assertNull(apps.handleGeneration(pane.copy(kind = PaneKind.App("other", "Music"))))
        assertNull(apps.copy(slots = emptyMap()).handleGeneration(pane))
        assertNull(apps.copy(elsewhere = setOf(id)).handleGeneration(pane))
        assertNull(apps.copy(liveHere = false).handleGeneration(pane))
        assertNull(apps.copy(interactionAllowed = false).handleGeneration(pane))
        assertNull(apps.copy(modeOn = false).handleGeneration(pane))
        fun generation(s: AppPaneSlot) = apps.copy(slots = mapOf(id to s)).handleGeneration(pane)
        assertEquals(4, generation(slot.copy(generation = 4, state = PaneState.VISIBLE)))
        assertNull(generation(slot.copy(covered = AppLeftReason.DENIED_SURFACE)))
        assertNull(generation(slot.copy(protected = true)))
        assertNull(generation(slot.copy(state = PaneState.FAILED)))
        assertNull(generation(slot.copy(state = PaneState.SUSPENDED)))
    }

    @Test
    fun handlesStayInsideTheWindowAndOutsideEveryRailAndGripEvenWhenTheRailIsRevealedOverAnApp() {
        fun RectDp.overlaps(r: RectDp) = x < r.right && right > r.x && y < r.bottom && bottom > r.y
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            val start = doc.copy(rail = doc.rail.copy(autoDock = false, dock = dock))
            val split = mapper.build(start, profile)
            val full = mapper.build(start.copy(fullscreen = id), profile)
            for (model in listOf(split, full, full.immersiveApp())) for (target in listOf(Dash.TARGET, Dash.CAR_TARGET)) {
                val pane = model.pane(id)!!
                val b = pane.bounds
                val handle = model.handleBounds(pane, target, 1f)
                val info = "${profile.name} $dock $target $b: $handle"
                if (b.width >= 280 && b.height >= 200) assertNotNull(info, handle)
                if (handle == null) continue
                assertTrue(info, handle.x >= b.x && handle.right <= b.right && handle.y >= b.y)
                assertTrue(info, handle.bottom <= b.y + b.height / 2)
                assertFalse(info, handle.overlaps(model.rail.bounds))
                val size = gripDp(target, 1f, editing = false)
                assertTrue(info, model.dividers.none { handle.overlaps(it.bounds.centred(size, size)) })
            }
        }
    }

    @Test
    fun noInvisibleTargetsWhenHiddenOrTooSmallForTheHostTouchSize() {
        val model = mapper.build(doc, DisplayProfiles.WIDE_CAR)
        val pane = model.pane(id)!!
        assertNull(model.copy(hidden = listOf(id)).handleBounds(pane, Dash.TARGET, 1f))
        assertNull(model.handleBounds(pane.copy(bounds = RectDp(0.0, -500.0, 500.0, 500.0)), Dash.TARGET, 1f))
        assertNull(model.handleBounds(pane, Dash.TARGET, 10f))
        val scaled = model.handleBounds(pane, Dash.TARGET, 1.5f)!!
        assertEquals(48.0, scaled.height / 1.5, 0.01)
    }
}
