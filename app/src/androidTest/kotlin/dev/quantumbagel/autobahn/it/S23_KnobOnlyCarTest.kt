// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.link.message.KeyCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scenario 23: the car display with a knob and no touchscreen, on the simulated head unit with the real dashboard.
 * Everything is found by turning until its name has the focus, so a control that cannot be reached fails the test. A
 * simulated receiver, not a car.
 */
@RunWith(AndroidJUnit4::class)
class S23_KnobOnlyCarTest {
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var sim: SimulatedHeadUnit

    @Before
    fun connect() {
        scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready }
        Device.forgetCarLayouts()
        val bench = Device.developer.bench
        assertTrue("bench starts (no USB car)", bench.connect(HeadUnitProfile.WIDE_NO_TOUCH))
        Device.await("car picture showing", 30_000) {
            Device.container.car.state.value.profile != null &&
                    bench.active!!.host.state.value.surface.phase == SurfacePhase.SHOWING && Device.onCar.document != null
        }
        sim = bench.active!!.sim!!
    }

    @After
    fun disconnect() {
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        scenario?.close()
    }

    @Test
    fun musicIsOpenedALayoutIsChangedAndHomeIsReachedByKeysAlone() {
        val window = Device.onCar.document!!.layout.panes.first { it.content != PaneContent.Tile(BuiltInTiles.MEDIA) }.id

        turn(1)
        Device.await("the first key shows the focus on Home") { focused() == HOME }

        // The window's menu, by holding the knob on it.
        turnUntil("a window has the focus") { Device.onCar.document != null && focused() !in setOf(HOME, null) && onAWindow() }
        hold()
        Device.await("the window's menu") { Device.onCar.editing && focused() == Device.string(R.string.pane_replace) }

        // Music in that window.
        press()
        Device.await("the picker") { Device.onCar.sheet is Sheet.ContentPicker }
        val changed = (Device.onCar.sheet as Sheet.ContentPicker).pane
        turnTo(Device.string(R.string.tile_media))
        press()
        Device.await("Music in the window") {
            (Device.onCar.document!!.layout.panes.first { it.id == changed }.content as? PaneContent.Tile)?.tileId == BuiltInTiles.MEDIA
        }
        Device.observe("S23", "window with Music", changed == window)

        // That was the layout's change; now out of edit mode, with the rail's own button.
        Device.await("the focus is somewhere again") { focused() != null }
        turnTo(Device.string(R.string.action_done))
        press()
        Device.await("edit mode closed") { !Device.onCar.editing }

        // Home opens the apps, and Back returns to the bare dashboard with the focus where it was.
        turnTo(HOME)
        press()
        Device.await("the apps") { Device.onCar.sheet == Sheet.HomeMenu && focused() !in setOf(HOME, null) }
        key(KeyCode.BACK)
        Device.await("the bare dashboard, focus back on Home") { Device.onCar.sheet == null && focused() == HOME }
        assertEquals("the phone's own layout never changed hands", false, Device.home.editing)
    }

    @Test
    fun everyControlOfTheDashboardIsPassedInOneTurnOfTheKnob() {
        turn(1)
        Device.await("the focus on Home") { focused() == HOME }
        val passed = LinkedHashSet<String>()
        repeat(60) {
            turn(1)
            passed += focused().orEmpty()
        }
        val titles = Device.onCar.document!!.layout.panes.size
        assertTrue("windows and rail are both in the order: $passed", passed.size >= titles + 2 && HOME in passed)
        // Backwards is the same order.
        turnUntil("Home again") { focused() == HOME }
        val next = run { turn(1); focused() }
        turn(-1)
        Device.await("one step back") { focused() == HOME }
        Device.observe("S23", "after Home comes", next)
    }

    private fun turn(steps: Int) {
        runBlocking { sim.turn(steps) }
        Thread.sleep(150)
    }

    private fun key(code: Int, holdMillis: Long = 80) {
        runBlocking { sim.key(code, holdMillis) }
        Thread.sleep(150)
    }

    private fun press() = key(KeyCode.DPAD_CENTER)

    private fun hold() = key(KeyCode.DPAD_CENTER, holdMillis = 1_000)

    private fun turnTo(name: String) = turnUntil("\"$name\" has the focus") { focused() == name }

    private fun turnUntil(what: String, found: () -> Boolean) {
        val passed = ArrayList<String?>()
        repeat(80) {
            if (found()) return
            passed += focused()
            turn(1)
        }
        throw AssertionError("$what: never, after passing $passed")
    }

    private fun onAWindow(): Boolean {
        val size = Device.container.car.state.value.profile!!
        val solved = Device.container.solver.solve(Device.onCar.document!!, size)
        val at = Device.onMain { focusedNode()?.boundsInRoot } ?: return false
        return solved.panes.any { p ->
            p.boundsPx.left <= at.left + 1 && p.boundsPx.top <= at.top + 1 &&
                    p.boundsPx.right >= at.right - 1 && p.boundsPx.bottom >= at.bottom - 1
        }
    }

    /** The name of what has the focus on the car display. Read inside this process: no service may look at that display. */
    private fun focused(): String? = Device.onMain {
        focusedNode()?.config?.let { c ->
            c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                ?: ""
        }
    }

    private fun focusedNode() = WindowInspector.getGlobalWindowViews()
        .filter { it.display != null && it.display.displayId != Display.DEFAULT_DISPLAY }
        .firstNotNullOfOrNull(::composeRoot)
        ?.semanticsOwner?.getAllSemanticsNodes(mergingEnabled = true)
        ?.lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun composeRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        val group = view as? ViewGroup ?: return null
        return (0 until group.childCount).firstNotNullOfOrNull { composeRoot(group.getChildAt(it)) }
    }

    private companion object {
        val HOME: String by lazy { Device.string(R.string.rail_home) }
    }
}
