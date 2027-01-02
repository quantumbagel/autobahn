// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.IncomingCall
import dev.quantumbagel.autobahn.banners.phoneCalls
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.places.routeAhead
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        // The car starts with the phone's layout: three windows, without the app that is opened here.
        Device.reset()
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
    fun aWindowIsOpenedAndTheDashboardIsReachedByKeysAlone() {
        val phone = Device.home.document!!.layout

        turn(1)
        Device.await("the first key shows where the focus is") { focused() != null }

        // Apps on the edge, and there one that has no window yet.
        turnTo(APPS)
        press()
        Device.await("the apps") { appsShown() }
        turnTo(Device.CLOCK_LABEL, most = ALL_APPS)
        press()
        Device.await("Clock in a window") {
            Device.onCar.document!!.layout.panes.any { (it.content as? PaneContent.App)?.packageName == Device.CLOCK_APP }
        }
        Device.await("the apps have gone") { !appsShown() }
        Device.await("the focus is somewhere again") { focused() != null }

        // The place that opens the apps closes them. The focus is on the set one is in meanwhile.
        turnTo(APPS)
        press()
        Device.await("the apps again, focus in them") { appsShown() && focused() != null && focused() != APPS }
        Device.observe("S23", "the apps open on", focused())
        turnTo(Device.string(R.string.edge_close))
        press()
        Device.await("the bare dashboard, focus still on Apps") { !appsShown() && focused() == APPS }

        // So does Back, with the focus where it was.
        press()
        Device.await("the apps once more") { appsShown() }
        key(KeyCode.BACK)
        Device.await("the bare dashboard, focus back on Apps") { !appsShown() && focused() == APPS }
        assertEquals("the phone's own layout never changed hands", phone, Device.home.document!!.layout)
    }

    @Test
    fun aCallInterruptingARouteQuestionNeedsItsOwnPressAndBackLeavesTheRouteAlone() {
        turn(1)
        turnTo(APPS)
        val places = Device.container.places
        val keep = Device.string(R.string.route_keep)
        val hide = Device.string(R.string.call_hide)
        val noticeKey = "knob-test"
        fun question() = Device.onMain {
            Device.carNodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == keep } }
        }
        try {
            Device.onMain { routeAhead.update(noticeKey, "example.maps", null) }
            assertEquals(NavOutcome.Waiting("Library"), runBlocking { places.navigate("Library", onCar = true) })
            Device.await("the question took focus away from Apps") { question() && focused() == null }
            press()
            Device.await("the first press only lights Keep") { focused() == keep }

            // The call arrives with Center down. The repeated down and release mustn't reach Hide.
            runBlocking { sim.keyDownOnly(KeyCode.DPAD_CENTER) }
            Thread.sleep(150)
            Device.onMain { phoneCalls.ring(IncomingCall(noticeKey, "example.dialer", "Caller")) }
            Device.await("the call is on top") { Device.onCarDisplay(R.string.call_hide) && focused() == null }
            press()
            assertNull("the release didn't arm the call", focused())
            press()
            Device.await("a fresh press only lights Hide") { focused() == hide }
            key(KeyCode.BACK)
            Device.await("Back hides the call and leaves the question") { question() && focused() == null }
            press()
            Device.await("the question still needs its own press") { focused() == keep }
            press()
            Device.await("a second press keeps the route") { places.state.value?.instead == null && !question() }
            assertFalse("the interrupted app picker didn't open", appsShown())
        } finally {
            Device.onMain {
                phoneCalls.end(noticeKey)
                places.keepRoute()
                routeAhead.end(noticeKey)
            }
        }
    }

    @Test
    fun everyControlOfTheDashboardIsPassedInOneTurnOfTheKnob() {
        turn(1)
        Device.await("the focus somewhere") { focused() != null }
        val passed = LinkedHashSet<String>()
        repeat(60) {
            turn(1)
            passed += focused().orEmpty()
        }
        val titles = Device.onCar.document!!.layout.panes.size
        assertTrue("windows and edge are both in the order: $passed", passed.size >= titles + 2 && APPS in passed)
        // Backwards is the same order.
        turnTo(APPS)
        val next = run { turn(1); focused() }
        turn(-1)
        Device.await("one step back") { focused() == APPS }
        Device.observe("S23", "after Apps comes", next)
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

    private fun appsShown() = Device.onCarDisplay(R.string.sets_new)

    private fun turnTo(name: String, most: Int = 80) {
        val passed = ArrayList<String?>()
        repeat(most) {
            if (focused() == name) return
            passed += focused()
            turn(1)
        }
        throw AssertionError("\"$name\" has the focus: never, after passing $passed")
    }

    /** The name of what has the focus on the car display. Read inside this process: no service may look at that display. */
    private fun focused(): String? = Device.onMain {
        focusedNode()?.config?.let { c ->
            c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                ?: ""
        }
    }

    private fun focusedNode() = Device.carNodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private companion object {
        val APPS: String by lazy { Device.string(R.string.edge_apps) }

        /** The knob passes every app there is, and a device can have many. */
        const val ALL_APPS = 400
    }
}
