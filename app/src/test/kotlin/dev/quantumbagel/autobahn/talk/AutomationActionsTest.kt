// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.carlink.CarSignals
import dev.quantumbagel.autobahn.carlink.CarVehicleLink
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.drive.ReadingSupport
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.settings.ActionChoice
import dev.quantumbagel.autobahn.settings.AutomationChoices
import dev.quantumbagel.autobahn.settings.TriggerChoice
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.StandardSignals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationActionsTest {
    private class Ports : AutomationPorts {
        val asked = ArrayList<String>()
        var music: MediaKeyResult = MediaKeyResult.Sent
        var allowed: Boolean? = true
        var route: NavOutcome? = NavOutcome.Opened("Work", "Maps", placeOnly = false)
        var navigable: Boolean? = true
        var seen = true

        override suspend fun music(key: MediaKey) = music.also { asked += "$key" }
        override fun musicAllowed() = allowed
        override suspend fun navigate(place: String, display: TalkSurfaceKind?) = route.also { asked += "go $place" + display?.let { " on $it" }.orEmpty() }
        override fun canNavigate() = navigable
        override suspend fun notice(text: String) = seen.also { asked += "say $text" }
    }

    private val ports = Ports()
    private val layout = RecordingActionExecutor()
    private val text: (Int, List<Any>) -> String = { id, args -> "$id$args" }
    private val actions = AutomationActions(layout, ports, text)
    private val context = ActionContext(RunKey("r", "s", 1), "s", DrivingDecision.OffTrip, 0)

    private suspend fun run(command: String, vararg p: Pair<String, String>) =
        actions.execute(ActionSpec(command, mapOf(*p)), context, ActionPosition(context.runKey, 0, 1))

    @Test
    fun musicRoutesAndNoticesGoToTheirOwnersAndTheRestToTheLayout() = runTest {
        assertEquals(ActionResult.Done(), run("play_music"))
        assertTrue(run("navigate", "place" to "Work") is ActionResult.Done)
        run("navigate", "place" to "Work", "display" to "phone")
        assertEquals(ActionResult.Done(), run("show_notice", "text" to " Bring the charger "))
        assertEquals(listOf("PLAY", "go Work", "go Work on PHONE", "say Bring the charger"), ports.asked)
        run("switch_screen", "name" to "Weekend")
        assertEquals("switch_screen", layout.calls.single().action.command)
    }

    @Test
    fun whatDidNotHappenIsSaid() = runTest {
        ports.music = MediaKeyResult.NothingPlaying
        assertTrue(run("play_music") is ActionResult.Failed)
        assertEquals("nothing plays, which is what was asked", ActionResult.Done(), run("pause_music"))
        ports.music = MediaKeyResult.NeedsAccess
        assertEquals(ActionResult.Failed("${R.string.action_music_access}[]"), run("pause_music"))
        ports.music = MediaKeyResult.Silent
        assertEquals("the last player did not start", ActionResult.Failed("${R.string.music_silent}[]"), run("play_music"))
        ports.route = NavOutcome.Waiting("Work")
        assertEquals("a running route", ActionResult.Partial("${R.string.action_route_waits}[Work]"), run("navigate", "place" to "Work"))
        ports.route = NavOutcome.Failed("Work", "No app took it.")
        assertEquals(ActionResult.Failed("No app took it."), run("navigate", "place" to "Work"))
        ports.route = NavOutcome.Opened("Work", "Maps", placeOnly = true)
        assertTrue("shown, no route", run("navigate", "place" to "Work") is ActionResult.Partial)
        ports.seen = false
        assertEquals(ActionResult.Failed("${R.string.action_notice_nowhere}[]"), run("show_notice", "text" to "Hello"))
    }

    @Test
    fun whatCannotRunHereIsRefusedBeforeApproval() {
        fun check(command: String, vararg p: Pair<String, String>) = actions.check(ActionSpec(command, mapOf(*p)))
        assertTrue(check("play_music") is ActionCheck.Note)
        assertEquals(ActionCheck.Fine, check("navigate", "place" to "Work"))
        assertTrue(check("navigate") is ActionCheck.Refused)
        assertTrue(check("show_notice", "text" to " ") is ActionCheck.Refused)
        ports.allowed = false
        ports.navigable = false
        assertTrue(check("pause_music") is ActionCheck.Refused)
        assertTrue(check("navigate", "place" to "Work") is ActionCheck.Refused)
        ports.allowed = null
        assertEquals("not known yet is not a no", ActionCheck.Fine, check("pause_music"))
    }

    @Test
    fun layoutThemeAndFullScreenGoThroughTheEditor() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val trail = LayoutTrail()
        val editor = ScreenEditorActionExecutor({ trail.previous }) {
            DashboardHost(f.controller.editor!!, f.registry, { f.state.profile })
        }
        suspend fun act(command: String, vararg p: Pair<String, String>): ActionResult = editor.execute(
            ActionSpec(command, mapOf(*p)), context, ActionPosition(RunKey("r", "s", n++), 0, 1),
        ).also { runCurrent(); trail.seen(f.state.document!!.activeScreen) }

        assertTrue("nothing before this one", act("previous_screen") is ActionResult.Failed)
        f.send(EditIntent.SaveAs("Work"))
        runCurrent()
        trail.seen(f.state.document!!.activeScreen)
        f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        trail.seen(f.state.document!!.activeScreen)
        assertEquals(ActionResult.Done("Layout changed."), act("previous_screen"))
        assertEquals("Work", f.state.document!!.activeScreen)
        act("previous_screen")
        assertEquals("and back again", "Weekend", f.state.document!!.activeScreen)

        assertEquals(ActionResult.Done("Theme changed."), act("set_theme", "mode" to "night"))
        assertEquals(ThemeMode.NIGHT, f.state.document!!.theme.mode)
        assertTrue((act("set_theme", "mode" to "night") as ActionResult.Done).detail.contains("already"))

        assertTrue("not on the layout", act("full_screen", "package" to "com.example.music") is ActionResult.Failed)
        val music = PaneContent.App("com.example.music", HostingMode.SHORTCUT, "Music")
        f.send(EditIntent.ChooseContent(PaneId("p1"), music))
        runCurrent()
        act("full_screen", "package" to "com.example.music")
        assertEquals(PaneId("p1"), f.state.document!!.fullscreen)
        act("exit_full_screen")
        assertNull(f.state.document!!.fullscreen)
        assertEquals(ActionCheck.Fine, editor.check(ActionSpec("switch_screen", mapOf("name" to "work"))))
        assertTrue(editor.check(ActionSpec("switch_screen", mapOf("name" to "Gone"))) is ActionCheck.Refused)
        assertTrue(editor.check(ActionSpec("launch_missiles")) is ActionCheck.Refused)
    }

    private var n = 1

    @Test
    fun whereAnotherCarHasBeenIsNotWhereThisOneGoesBackTo() {
        val trail = LayoutTrail()
        trail.seen("Work", of = "a")
        trail.seen("Weekend", of = "a")
        assertEquals("Work", trail.previous)
        trail.seen("Trip", of = "b")
        assertNull(trail.previous)
        trail.seen(null, of = "b")
        trail.seen("Work", of = "b")
        assertEquals("one without a name is no stop", "Trip", trail.previous)
    }

    @Test
    fun theEditorAsksForADisplayOnlyWhereThereAreTwoAndAutomaticNamesNone() {
        val layout = ActionChoice.SWITCH_LAYOUT.start()
        assertTrue(AutomationChoices.asksDisplay(layout, usesCar = true))
        assertFalse(AutomationChoices.asksDisplay(layout, usesCar = false))
        for (choice in listOf(ActionChoice.PLAY, ActionChoice.NAVIGATE)) {
            assertFalse("$choice", AutomationChoices.asksDisplay(choice.start(), usesCar = true))
        }
        val onCar = AutomationChoices.on(layout, TalkSurfaceKind.CAR)
        assertEquals(TalkSurfaceKind.CAR, DisplayActionExecutor.displayOf(onCar))
        assertTrue("it names one, so it can be changed", AutomationChoices.asksDisplay(onCar, usesCar = false))
        assertEquals(TalkSurfaceKind.PHONE, DisplayActionExecutor.displayOf(AutomationChoices.on(onCar, TalkSurfaceKind.PHONE)))
        assertEquals("the default is Automatic", layout, AutomationChoices.on(onCar, AutomationChoices.displays.first()))
    }

    @Test
    fun aReadingIsRefusedOrExplainedByWhatCarsCanSend() {
        val clock = ManualClock(1_000)
        val registry = SignalRegistry.standard()
        val monitor = DrivingMonitor(SignalStore(registry, clock), clock)
        val support = ReadingSupport(registry, monitor::view, text)
        assertTrue(support.check(Signals.FUEL_RANGE) is ActionCheck.Refused)
        assertEquals(ActionCheck.Fine, support.check(Signals.SPEED))
        val unsure = support.check(Signals.FUEL_LEVEL) as ActionCheck.Note
        assertTrue(unsure.what, unsure.what.startsWith("${R.string.reading_not_every_car}"))
        val link = CarVehicleLink({ monitor }, "car", clock).also { it.up() }
        link.onSensorEvent(
            SensorChannelEvent.Unavailable(SensorType.FUEL, SensorUnavailableReason.NOT_OFFERED, atMs = clock.nowMs()),
        )
        val no = support.check(Signals.FUEL_LEVEL) as ActionCheck.Note
        assertTrue(no.what, no.what.startsWith("${R.string.reading_not_this_car}"))

        // Every standard signal is either mapped from a car's message or said never to come.
        val asked = SensorType.REQUEST_ORDER.flatMap(CarSignals::readingsOf).toSet() +
                setOf(Signals.SPEED, Signals.GEAR, Signals.PARKING_BRAKE, Signals.DRIVING_RESTRICTED)
        assertEquals(StandardSignals.descriptors.map { it.id }.toSet(), asked + ReadingSupport.NEVER)
        assertTrue((asked intersect ReadingSupport.NEVER).isEmpty())
    }

    @Test
    fun everyChoiceTheEditorOffersIsOneThisBuildHandles() {
        for (choice in ActionChoice.entries) {
            assertEquals(choice, ActionChoice.of(choice.start()))
            val check = AutomationActions(ScreenEditorActionExecutor { error("no editor yet") }, ports, text).check(choice.start())
            assertTrue("$choice: $check", (check as? ActionCheck.Refused)?.why != "That action isn't supported here.")
        }
        for (choice in TriggerChoice.entries) assertEquals(choice, TriggerChoice.of(choice.start()))
        for (t in AutomationChoices.templates) assertTrue(t.draft.trigger != null && t.draft.actions.isNotEmpty())
        assertNull(ActionChoice.of(ActionSpec("from_a_newer_build")))
    }
}
