// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.home.ArrangeTarget
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.it.Device.observe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenario 8: "Arrange for" the wide car, the compact car and this phone, with named screens switched across them;
 * and the "does not fit this display" notice on the phone (a developer-forced portrait preset).
 */
@RunWith(AndroidJUnit4::class)
class S8_ArrangeAndFitTest {
    private val name = "S8"
    private val c get() = Device.container.controller

    @org.junit.After
    fun cleanUp() {
        Device.developer.forceProfile(null)
        c.onIntent(ShellIntent.ExitEdit)
    }

    /** The displays a layout can be edited for: Displays, behind Edit tools on the rail or in the edit bar. */
    private fun openDisplays() {
        if (Device.home.sheet == Sheet.EditingFor) return
        observe(name, "edit mode texts", Device.texts())
        Device.tapEditTool(R.string.edit_for)
        Device.await("the displays sheet") { Device.home.sheet == Sheet.EditingFor }
    }

    @Test
    fun t1_arrangeForEachTargetAndSwitchNamedScreensAcrossThem() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        Device.await("default") { Device.home.document!!.activeScreen == null }
        c.onIntent(ShellIntent.EnterEdit)
        Device.await("edit mode") { Device.home.editing }

        // The wide car: its own arrangement always. Edits from the phone are planned on it.
        openDisplays()
        Device.scrollToAndTap(activity, Device.string(R.string.arrange_wide_car))
        Device.await("arranging for the wide car") { Device.home.arranging.target == ArrangeTarget.WIDE_CAR }
        val wide = Device.home.arranging
        observe(name, "wide car", "${wide.profile?.name} shape=${wide.shape} own=${wide.own} problems=${wide.problems}")
        assertEquals(DisplayProfiles.WIDE_CAR, wide.profile)
        assertEquals(DisplayShape.WIDE, wide.shape)
        Device.scrollTo(activity, Device.string(R.string.arrange_wide_own))
        val wideBefore = Device.home.document!!.layout.wide.leaves()
        val compactBefore = Device.home.document!!.layout.compact?.leaves()
        // A swap changes only the arrangement being arranged.
        c.onIntent(EditIntent.SwapPanes(wideBefore[0], wideBefore[1]))
        Device.await("swapped on the wide arrangement") { Device.home.document!!.layout.wide.leaves() != wideBefore }
        val wideAfter = Device.home.document!!.layout.wide.leaves()
        assertEquals(
            "the compact arrangement is untouched",
            compactBefore,
            Device.home.document!!.layout.compact?.leaves()
        )

        // The compact car: give it its own arrangement, then change only it.
        openDisplays()
        Device.scrollToAndTap(activity, Device.string(R.string.arrange_compact_car))
        Device.await("arranging for the compact car") { Device.home.arranging.target == ArrangeTarget.COMPACT_CAR }
        val compact = Device.home.arranging
        observe(
            name,
            "compact car",
            "${compact.profile?.name} shape=${compact.shape} own=${compact.own} sharesWith=${compact.sharesWith}"
        )
        assertEquals(DisplayShape.COMPACT_LANDSCAPE, compact.shape)
        if (!compact.own) {
            Device.scrollToAndTap(activity, Device.string(R.string.arrange_make_own))
            Device.await("compact has its own") { Device.home.arranging.own }
        }
        val compactOwn = Device.home.document!!.layout.compact!!.leaves()
        c.onIntent(EditIntent.SwapPanes(compactOwn.first(), compactOwn.last()))
        Device.await("swapped on the compact arrangement") { Device.home.document!!.layout.compact!!.leaves() != compactOwn }
        val compactAfter = Device.home.document!!.layout.compact!!.leaves()
        assertEquals("the wide arrangement is untouched", wideAfter, Device.home.document!!.layout.wide.leaves())

        // This phone: back to its own display.
        openDisplays()
        Device.scrollToAndTap(activity, Device.string(R.string.arrange_phone))
        Device.await("arranging for this phone") { Device.home.arranging.target == ArrangeTarget.THIS_PHONE }
        assertNull(Device.home.arranging.profile)
        c.onIntent(EditIntent.SaveAs("Two cars"))
        Device.await("saved") { Device.home.document!!.activeScreen == "Two cars" }
        val saved = Device.home.document!!.layout
        observe(name, "saved wide / compact", "${saved.wide.leaves()} / ${saved.compact?.leaves()}")

        // Another screen, then back: every arrangement comes back under the one name, on each target.
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.SaveAs("Plain"))
        Device.await("Plain") { Device.home.document!!.activeScreen == "Plain" }
        assertNotEquals(saved, Device.home.document!!.layout)
        c.onIntent(EditIntent.SwitchTo("Two cars"))
        Device.await("switched back") { Device.home.document!!.activeScreen == "Two cars" }
        assertEquals(saved, Device.home.document!!.layout)
        for (target in listOf(ArrangeTarget.WIDE_CAR, ArrangeTarget.COMPACT_CAR, ArrangeTarget.THIS_PHONE)) {
            c.onIntent(ShellIntent.ArrangeFor(target))
            Device.await("arranging for $target") { Device.home.arranging.target == target }
            val p = Device.home.arranging.profile ?: Device.home.profile
            val solved = Device.container.solver.solve(Device.home.document!!, p)
            observe(
                name,
                "$target solves",
                "${p.name}: ${solved.panes.map { it.id.value }} problems=${Device.home.arranging.problems}"
            )
            assertTrue("fits $target: ${Device.home.arranging.problems}", Device.home.arranging.problems.isEmpty())
        }
        // Each car shows its own order, the one arranged for it, after the switch.
        val wideIds =
            Device.container.solver.solve(Device.home.document!!, DisplayProfiles.WIDE_CAR).panes.map { it.id }
        val compactIds =
            Device.container.solver.solve(Device.home.document!!, DisplayProfiles.COMPACT).panes.map { it.id }
        assertEquals(wideAfter, wideIds)
        assertEquals(compactAfter, compactIds)
        scenario.close()
    }

    @Test
    fun t2_aScreenThatDoesNotFitThisDisplaySaysSoAndOffersEdit() {
        // The scenario's premise is "fine for this landscape display": in portrait the all-in-a-row arrangement is the
        // device's own and legitimately does not fit. The test never rotates the device.
        org.junit.Assume.assumeTrue("needs the device held in landscape (it is in portrait)", Device.isLandscape)
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        c.onIntent(EditIntent.Reset)
        Device.await("default") { Device.home.document!!.activeScreen == null }
        // A portrait arrangement of every pane side by side: fine for this landscape phone and both cars (they do not
        // use it), far too narrow for a portrait phone.
        val panes = Device.home.document!!.layout.panes.map { LayoutNode.Leaf(it.id) }
        c.onIntent(EditIntent.SetShapeArrangement(DisplayShape.PORTRAIT, LayoutNode.Split(Axis.ROW, panes)))
        Device.await("portrait arrangement set") { Device.home.document!!.layout.portrait?.leaves()?.size == panes.size }
        assertTrue("fits here", Device.home.displayProblems.isEmpty())

        Device.developer.forceProfile(DisplayProfiles.PORTRAIT_PHONE)
        Device.await("problems on the portrait preset") { Device.home.displayProblems.isNotEmpty() }
        val prefix = Device.string(R.string.display_too_small, "\u0000").substringBefore("\u0000")
        Device.await("the notice is on screen") { Device.texts().any { it.startsWith(prefix) } }
        val shown = Device.texts().first { it.startsWith(prefix) }
        observe(name, "does not fit notice", shown)
        Device.awaitNode(Device.string(R.string.display_too_small_edit))

        // The car picture's notice reads the same validator on the car's profile (CarDashboard): for a car whose
        // picture the screen fits, there is none.
        val carProblems =
            Device.container.fitValidator.validate(Device.home.document!!, listOf(DisplayProfiles.WIDE_CAR))
        observe(name, "fit problems on the wide car", carProblems.map { it.detail })
        assertTrue(carProblems.isEmpty())
        Device.developer.forceProfile(null)
        Device.await("back on this device") { Device.home.displayProblems.isEmpty() }
        scenario.close()
    }
}
