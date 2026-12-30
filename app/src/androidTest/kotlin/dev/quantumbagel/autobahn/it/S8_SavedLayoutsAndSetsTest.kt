// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.swapped
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenario 8: a saved layout keeps an arrangement for the wide car, the compact car and this device under its one name, and opens
 * as a set. The set that was on screen before is one press away.
 */
@RunWith(AndroidJUnit4::class)
class S8_SavedLayoutsAndSetsTest {
    private val name = "S8"
    private val c get() = Device.container.controller
    private val layout get() = Device.home.document!!.layout

    @Test
    fun namedLayoutsKeepAnArrangementForEachDisplayAndOpenAsSets() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        Device.reset()

        // The wide car has its own arrangement always, and the default screen has one for the compact car. A swap in one leaves
        // the other as it is.
        val wideBefore = layout.wide.leaves()
        val compactBefore = layout.compact!!.leaves()
        c.onIntent(EditIntent.SetShapeArrangement(DisplayShape.WIDE, layout.wide.swapped(wideBefore[0], wideBefore[1])))
        Device.await("swapped on the wide arrangement") { layout.wide.leaves() != wideBefore }
        val wideAfter = layout.wide.leaves()
        assertEquals("the compact arrangement is untouched", compactBefore, layout.compact?.leaves())
        c.onIntent(
            EditIntent.SetShapeArrangement(
                DisplayShape.COMPACT_LANDSCAPE, layout.compact!!.swapped(compactBefore.first(), compactBefore.last()),
            ),
        )
        Device.await("swapped on the compact arrangement") { layout.compact!!.leaves() != compactBefore }
        val compactAfter = layout.compact!!.leaves()
        assertEquals("the wide arrangement is untouched", wideAfter, layout.wide.leaves())
        c.onIntent(EditIntent.SaveAs("Two cars"))
        Device.await("saved") { Device.home.document!!.activeScreen == "Two cars" }
        val saved = layout
        observe(name, "saved wide / compact", "${saved.wide.leaves()} / ${saved.compact?.leaves()}")

        // Another layout, then back: every arrangement comes back under the one name, for each display.
        Device.reset()
        c.onIntent(EditIntent.SaveAs("Plain"))
        Device.await("Plain") { Device.home.document!!.activeScreen == "Plain" }
        val plain = layout
        assertNotEquals(saved, plain)
        c.onIntent(EditIntent.SwitchTo("Two cars"))
        Device.await("switched back") { Device.home.document!!.activeScreen == "Two cars" }
        assertEquals(saved, layout)
        for (display in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT, Device.home.profile)) {
            val problems = Device.container.fitValidator.validate(Device.home.document!!, listOf(display))
            val solved = Device.container.solver.solve(Device.home.document!!, display)
            observe(name, "${display.name} solves", "${solved.panes.map { it.id.value }} problems=$problems")
            assertTrue("fits ${display.name}: $problems", problems.isEmpty())
        }
        // Each car shows its own order, the one arranged for it, after the switch.
        val wideIds =
            Device.container.solver.solve(Device.home.document!!, DisplayProfiles.WIDE_CAR).panes.map { it.id }
        val compactIds =
            Device.container.solver.solve(Device.home.document!!, DisplayProfiles.COMPACT).panes.map { it.id }
        assertEquals(wideAfter, wideIds)
        assertEquals(compactAfter, compactIds)

        // It opened as a set, so what was on screen is still there: on the edge, and as a picture among the sets.
        val last = Device.string(R.string.edge_last)
        Device.tapNode(last)
        Device.await("the last set") { layout == plain }
        Device.tapNode(last)
        Device.await("and back") { layout == saved }
        Device.openApps()
        // Both sets have the same three windows. The one on screen says so besides.
        val picture = Device.awaitStill(Device.string(R.string.sets_more, Device.string(R.string.test_tile_first), 2))
        Device.tap(picture.exactCenterX(), picture.exactCenterY())
        Device.await("the other set, from its picture") { layout == plain }
        Device.awaitDashboard()
        scenario.close()
    }
}
