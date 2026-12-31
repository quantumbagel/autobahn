// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.lastSet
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
 * Scenario 8: a set keeps an arrangement for the wide car, the compact car and this device. The set that was on screen before is
 * one press away.
 */
@RunWith(AndroidJUnit4::class)
class S8_SetsTest {
    private val name = "S8"
    private val c get() = Device.container.controller
    private val layout get() = Device.home.document!!.layout

    @Test
    fun setsKeepAnArrangementForEachDisplay() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        Device.reset()

        // The wide car has its own arrangement always, and the default screen has one for the compact car. A swap in one leaves
        // the other as it is.
        val wideBefore = layout.wide.leaves()
        val compactBefore = layout.compact!!.leaves()
        c.onIntent(EditIntent.UseLayout(layout.copy(wide = layout.wide.swapped(wideBefore[0], wideBefore[1]))))
        Device.await("swapped on the wide arrangement") { layout.wide.leaves() != wideBefore }
        val wideAfter = layout.wide.leaves()
        assertEquals("the compact arrangement is untouched", compactBefore, layout.compact?.leaves())
        c.onIntent(EditIntent.UseLayout(layout.copy(compact = layout.compact!!.swapped(compactBefore.first(), compactBefore.last()))))
        Device.await("swapped on the compact arrangement") { layout.compact!!.leaves() != compactBefore }
        val compactAfter = layout.compact!!.leaves()
        assertEquals("the wide arrangement is untouched", wideAfter, layout.wide.leaves())
        val arranged = layout
        observe(name, "arranged wide / compact", "${arranged.wide.leaves()} / ${arranged.compact?.leaves()}")

        // Another set, then back: every arrangement comes back, for each display.
        c.onIntent(EditIntent.NewSet(Device.clock))
        Device.await("a set of its own for Clock") { Device.home.document!!.sets.others.isNotEmpty() }
        val other = layout
        assertNotEquals(arranged, other)
        c.onIntent(EditIntent.VisitSet(Device.home.document!!.lastSet!!.id))
        Device.await("back in the first set") { layout == arranged }
        for (display in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT, Device.home.profile)) {
            val problems = Device.container.fitValidator.validate(Device.home.document!!, listOf(display))
            val solved = Device.container.solver.solve(Device.home.document!!, display)
            observe(name, "${display.name} solves", "${solved.panes.map { it.id.value }} problems=$problems")
            assertTrue("fits ${display.name}: $problems", problems.isEmpty())
        }
        // Each car shows its own order, the one arranged for it, after that.
        val wideIds =
            Device.container.solver.solve(Device.home.document!!, DisplayProfiles.WIDE_CAR).panes.map { it.id }
        val compactIds =
            Device.container.solver.solve(Device.home.document!!, DisplayProfiles.COMPACT).panes.map { it.id }
        assertEquals(wideAfter, wideIds)
        assertEquals(compactAfter, compactIds)

        // The other set is on the edge, and a picture among the sets.
        val last = Device.string(R.string.edge_last)
        Device.tapNode(last)
        Device.await("the last set") { layout == other }
        Device.tapNode(last)
        Device.await("and back") { layout == arranged }
        Device.tapNode(last)
        Device.await("the last set again") { layout == other }
        Device.openApps()
        val picture = Device.awaitStill(Device.string(R.string.sets_more, Device.string(R.string.test_tile_first), 2))
        Device.tap(picture.exactCenterX(), picture.exactCenterY())
        Device.await("the first set, from its picture") { layout == arranged }
        Device.awaitDashboard()
        scenario.close()
    }
}
