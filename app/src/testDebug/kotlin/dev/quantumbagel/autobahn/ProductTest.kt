// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class, TestingOnly::class)

package dev.quantumbagel.autobahn

import dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry
import dev.quantumbagel.autobahn.assistant.android.ui.ConversationEntry
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.banners.BannerSlot
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.service.LinkSignals
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.carlink.CarCoordinator
import dev.quantumbagel.autobahn.carlink.CarLinkBridge
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.carlink.CarSource
import dev.quantumbagel.autobahn.carlink.InMemoryCarPreferenceStore
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SensorTimeline
import dev.quantumbagel.autobahn.headunit.SimIdentity
import dev.quantumbagel.autobahn.headunit.SimStage
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeEffect
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Storage
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import dev.quantumbagel.autobahn.panes.AppPanePresenter
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import dev.quantumbagel.autobahn.panes.CoverAction
import dev.quantumbagel.autobahn.panes.WindowCovers
import dev.quantumbagel.autobahn.panes.WindowSituation
import dev.quantumbagel.autobahn.talk.RigPhone
import dev.quantumbagel.autobahn.talk.TalkRig
import dev.quantumbagel.autobahn.ui.openChoices
import dev.quantumbagel.autobahn.vehicle.automation.RunStatus
import dev.quantumbagel.autobahn.day.DayEvents
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path

/**
 * Autobahn put together: the real Home, layouts on disk, assistant, automations and car link, with a simulated car that
 * speaks the real protocol. Only Android, the car and the language model are stand-ins.
 */
class ProductTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun anAutomationAskedForOnceRunsOnTheDriveAndIsStillThereAfterARestart() = runTest {
        val dir = temp.root.toPath()
        val cars = InMemoryCarPreferenceStore()
        val app = App(this, dir, cars)
        app.home.send(EditIntent.SaveAs("Every day"))
        app.after(100)

        // Asking for it isn't enough: nothing is on until the exact rule was approved.
        app.model.calls += "automation_propose" to
                """{"name":"Music when parked","trigger":"became_parked","action":"open_app","app":"Music"}"""
        app.talk.host.onTalkIntent(TalkIntent.Send("Open Music whenever I park"))
        app.after(500)
        val question = checkNotNull(app.talk.runtime.talk.value.confirmation) { "the rule was not shown for approval" }
        assertTrue(app.talk.host.engine.rules().isEmpty())
        app.talk.host.onTalkIntent(TalkIntent.Answer(question.id, approved = true))
        app.after(500)
        val rule = app.talk.host.engine.rules().single()
        assertTrue(rule.isApproved)

        // The car gets a layout of its own, and driving, a stop at a light and connecting while parked don't count as parking.
        app.plugIn()
        assertEquals(CarLinkPhase.CONNECTED, app.car.state.value.phase)
        app.home.sendOnCar(EditIntent.SaveAs("In the car"))
        app.drive {
            parked(from = 0, to = 2_000)
            moving(from = 2_500, to = 6_000)
            stopped(from = 6_500, to = 9_000)
        }
        assertTrue(app.talk.host.engine.history(rule.id).isEmpty())
        assertFalse(app.phoneShowsMusic)

        app.drive { parked(from = 0, to = 6_000) }
        assertTrue(app.home.localMonitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertEquals(1, app.talk.host.engine.history(rule.id).size)
        val run = app.talk.host.engine.history(rule.id).single()
        // The window is there; without Android nothing draws the app in it, and the run says so.
        assertEquals(run.toString(), RunStatus.EXECUTED_REDUCED, run.status)
        assertTrue("Music opened on the phone, where it was asked for", app.phoneShowsMusic)

        app.unplug()
        assertEquals(CarLinkPhase.NONE, app.car.state.value.phase)
        val phone = app.home.state.document!!

        val restarted = App(this, dir, cars)
        assertEquals(phone.layout, restarted.home.state.document!!.layout)
        assertTrue("Every day" in restarted.home.state.namedScreens)
        assertTrue(restarted.talk.host.engine.rule(rule.id)!!.isApproved)
        restarted.plugIn()
        assertEquals("In the car", restarted.home.onCar.document!!.activeScreen)
    }

    @Test
    fun aCarUnpluggedAtAnyPointOfTheStartLeavesThePhoneAloneAndConnectsTheNextTime() = runTest {
        val app = App(this, temp.root.toPath(), InMemoryCarPreferenceStore())
        val before: ScreenDocument = app.home.state.document!!
        for (stage in SimStage.entries) {
            app.plugIn(HeadUnitFaults(silentFrom = stage))
            app.unplug()
            assertEquals("$stage", CarLinkPhase.NONE, app.car.state.value.phase)
            assertEquals("$stage", before, app.home.state.document)
            assertFalse("$stage", app.talk.capturing)
        }
        app.plugIn()
        assertEquals(CarLinkPhase.CONNECTED, app.car.state.value.phase)
        assertTrue(app.home.onCar.ready)
    }

    @Test
    fun anAppThatFailedOnTheCarIsStartedAgainThereByVoice() = runTest {
        val app = App(this, temp.root.toPath(), InMemoryCarPreferenceStore())
        app.plugIn()
        app.home.sendOnCar(SurfaceIntent.RailTapped(RailItem.Talk))
        app.after(100)

        app.ask("Open Music", "window_place" to """{"app":"app:$MUSIC"}""")
        val failed = app.musicOnCar
        app.musicIs(HostState.Failed("gone"))
        assertTrue(app.report, "You can try again" in app.report)

        app.ask("Try again", "window_app" to """{"action":"retry"}""")
        assertEquals("the same window", failed.number, app.musicOnCar.number)
        assertTrue("a new attempt", app.musicOnCar.generation > failed.generation)
        app.musicIs(HostState.FrameSeen(3), HostState.AppConfirmed(3, "$MUSIC/.Main"), HostState.Interactive(3, "$MUSIC/.Main"))
        assertTrue(app.report, "Every window appeared" in app.report)
        assertFalse(app.phoneShowsMusic)
    }

    /** What the assistant did in the car can be taken back on the car's own edge, as after a tap. The phone has no part in it. */
    @Test
    fun whatIsAskedInTheCarChangesTheCarAloneAndItsEdgeOffersUndo() = runTest {
        val app = App(this, temp.root.toPath(), InMemoryCarPreferenceStore())
        app.plugIn()
        app.home.sendOnCar(SurfaceIntent.RailTapped(RailItem.Talk))
        app.after(100)
        val phone = app.home.state.document!!
        app.ask("Open Music", "window_place" to """{"app":"app:$MUSIC"}""")
        app.musicIs(HostState.FrameSeen(3), HostState.AppConfirmed(3, "$MUSIC/.Main"), HostState.Interactive(3, "$MUSIC/.Main"))
        assertTrue(app.report, "on your car display" in app.report)
        val running = app.musicOnCar
        assertEquals("the phone stays as it is", phone, app.home.state.document)
        assertTrue(app.home.onCar.offer != null && app.home.state.offer == null)

        // Closed by voice it goes on until Undo has gone, and comes back as it was.
        app.ask("Close Music", "window_close" to """{"window":"Music"}""")
        assertTrue(app.home.onCar.document!!.openPanes.none { (it.content as? PaneContent.App)?.packageName == MUSIC })
        assertEquals(running.generation, app.home.controller.apps.value[running.number])
        app.home.sendOnCar(EditIntent.TakeBack(app.home.onCar.offer!!))
        app.after(100)
        assertEquals("the very same one", running.number to running.generation, app.musicOnCar.let { it.number to it.generation })

        app.ask("Go back in Music", "window_app" to """{"action":"back","window":"Music"}""")
        assertEquals("back ${running.number}", app.home.appCalls.last())
    }

    /** Understood without the model, and brought by the car itself. */
    @Test
    fun aReminderAskedForInTheCarComesWhenItParksAndNotAtALight() = runTest {
        val app = App(this, temp.root.toPath(), InMemoryCarPreferenceStore())
        app.plugIn()
        app.home.sendOnCar(SurfaceIntent.RailTapped(RailItem.Talk))
        app.after(100)
        app.talk.host.onTalkIntent(TalkIntent.Send("Remind me to buy milk when I park"))
        app.after(500)
        val day = app.talk.day
        val told = ArrayList<String>()
        backgroundScope.launch {
            DayEvents(day.book, app.home.localMonitor, StandardTestDispatcher(testScheduler), { true }) { told += it.map(day::words) }.follow()
        }
        app.drive {
            parked(from = 0, to = 2_000)
            moving(from = 2_500, to = 6_000)
            stopped(from = 6_500, to = 9_000)
        }
        assertEquals(emptyList<String>(), told)
        app.drive { parked(from = 0, to = 6_000) }
        assertEquals(listOf("Reminder: Buy milk."), told)
        assertEquals("it is no automation", 0, app.talk.host.engine.rules().size)
        app.talk.host.onTalkIntent(TalkIntent.Send("Done"))
        app.after(500)
        assertEquals(0, day.book.view().reminders.size)
    }

    @Test
    fun aQuestionLeftOpenOnThePhoneIsAnsweredInTheCarAndStillAboutThePhone() = runTest {
        val app = App(this, temp.root.toPath(), InMemoryCarPreferenceStore())
        val host = app.talk.host
        app.plugIn()
        app.home.sendOnCar(EditIntent.ChooseContent(PaneId("p1"), PaneContent.App(MUSIC, HostingMode.EMBEDDED, "Music")))
        app.home.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty), SurfaceIntent.RailTapped(RailItem.Talk))
        app.after(100)
        val phone = app.home.state.document!!.layout
        val car = app.home.onCar.document!!.layout
        app.ask("Start all over", "sets" to """{"action":"close_everything"}""")
        val question = app.talk.runtime.talk.value.confirmation!!
        assertTrue(question.whatWillHappen, "on your phone" in question.whatWillHappen)

        host.closeTalk()
        app.after(40_000)
        assertTrue("the edge shows that something waits", host.questionWaits.value)
        assertFalse("nothing listens for it", app.talk.capturing)
        app.home.sendOnCar(SurfaceIntent.RailTapped(RailItem.Talk))
        app.after(40_000)
        assertEquals("the same question, and the time to read it", question, app.talk.runtime.talk.value.confirmation)
        assertEquals("nothing happened yet", phone, app.home.state.document!!.layout)
        host.onTalkIntent(TalkIntent.Answer(question.id, approved = true))
        app.after(300)
        assertNotEquals("the phone starts over", phone, app.home.state.document!!.layout)
        assertEquals("the car keeps its windows", car, app.home.onCar.document!!.layout)

        // The next request is the car's again.
        app.ask("Start all over", "sets" to """{"action":"close_everything"}""")
        assertTrue("on your car display" in app.talk.runtime.talk.value.confirmation!!.whatWillHappen)
        app.unplug()
        host.onCarDisconnected()
        app.after(100)
        assertNull(app.talk.runtime.talk.value.confirmation)
        val told = app.talk.runtime.talk.value.entries.last() as ConversationEntry.Reply
        assertEquals("You hadn't answered yet, so that wasn't done.", told.text)
    }

    /** The phone is put away in the car, so nothing there may open on its screen: no window's button, no app, no notification. */
    @Test
    fun nothingPressedInTheCarOpensAnythingOnThePhone() = runTest {
        val app = App(this, temp.root.toPath(), InMemoryCarPreferenceStore())
        val opened = mutableListOf<HomeEffect>()
        backgroundScope.launch { app.home.controller.effects.collect { opened += it } }
        app.plugIn()
        app.home.sendOnCar(EditIntent.ChooseContent(PaneId("p1"), PaneContent.App(MUSIC, HostingMode.EMBEDDED, "Music")))
        app.after(100)
        app.musicIs(HostState.Failed("gone"))

        // Whatever a window has to say instead of its app, it can be closed there.
        val window = AppPanePresenter.render(PaneId("p1"), MUSIC, "Music", app.home.onCar.appContext(onPhone = false), true)
        val says = listOf(
            window, window.copy(protected = true), window.copy(failed = false, protected = true),
            window.copy(failure = PaneFailure.PROTECTED), window.copy(failure = PaneFailure.ASKS_FIRST),
        ).map { WindowCovers.of(it, WindowSituation(ModeState.On("1", emptySet()), onPhone = false)) } +
                listOf(ModeState.Off, ModeState.Lost(LostReason.CompanionStopped("ended")), ModeState.Unsupported("old")).map {
                    WindowCovers.of(window.copy(show = AppPaneShow.OFF), WindowSituation(it, onPhone = false))
                }
        for (cover in says) {
            val buttons = listOfNotNull(cover!!.action, cover.secondAction)
            assertTrue("$cover", CoverAction.CLOSE in buttons && (buttons - CAR_BUTTONS).isEmpty())
        }
        for (action in AppPaneAction.entries - AppPaneAction.CLOSE) app.home.sendOnCar(SurfaceIntent.AppPaneButton(PaneId("p1"), action))
        app.after(100)

        app.home.send(AppPaneIntent.Mode(false))
        app.home.sendOnCar(ShellIntent.OpenApp(MUSIC, "Music"))
        app.after(100)
        assertNull("nothing is asked", app.home.onCar.sheet)
        assertEquals("App windows is off. Start it on your phone.", app.home.onCar.notice?.detail)

        // A notification that can't be opened in the car waits in the list. One that was opened leaves it.
        for (on in listOf(true, false)) for (open in listOf(true, false)) {
            assertTrue(openChoices(car = true, appsOnCar = true, windowsOn = on, hasWindow = open).none { it.target == BannerTarget.PHONE })
        }
        var opens = false
        val alerts = BannerSlot(backgroundScope).apply { attach(restricted = false) }
        alerts.post("1", MUSIC, previews = true, open = { opens }) { "New song" }
        fun press() = alerts.consume(alerts.history.value.single(), fromHistory = true)!!.open!!(3)
        assertFalse(press())
        app.after(100)
        assertEquals("New song", alerts.history.value.single().preview)
        opens = true
        assertTrue(press())
        app.after(100)
        assertTrue(alerts.history.value.isEmpty())

        assertEquals(emptyList<HomeEffect>(), opened)
        app.home.send(ShellIntent.OpenApp(MUSIC, "Music"))
        app.after(100)
        assertEquals("on the phone itself it opens", listOf(HomeEffect.LaunchApp(MUSIC, "Music")), opened)
    }
}

private const val MUSIC = "com.example.music"

/** What a window on the car display may offer. */
private val CAR_BUTTONS = setOf(CoverAction.TRY_AGAIN, CoverAction.BACK, CoverAction.CLOSE)

/** One process of the app on [dir]; another one on the same directory is the app after a restart. */
private class App(private val scope: TestScope, dir: Path, cars: InMemoryCarPreferenceStore) {
    val home = HomeFixture(
        scope,
        openStore = { Storage.open(dir.resolve("screens"), Clock { 1_000L }, TestTiles.registry(), TestTiles::screen) },
        appWindowsOn = true,
    )
    val model = ScriptedModel()
    val talk = TalkRig(
        scope, dir, tickMs = 250, home = home,
        phone = RigPhone(
            packages = listOf(PackageEntry(MUSIC, "Music", launchable = true, mediaBrowserService = false)),
            displayOf = { number, _ -> number },
            model = model,
        ),
    )

    private val clock = MonotonicClock { scope.testScheduler.currentTime }
    private val projection = MutableStateFlow(ProjectionState())
    private val signals = LinkSignals()
    private var faults = HeadUnitFaults()
    private var sim: SimulatedHeadUnit? = null

    private val link = LinkController(
        scope.backgroundScope,
        object : AccessoryPort {
            override suspend fun requestPermission() = true
            override suspend fun open(): LinkTransport {
                val wire = MemoryLink.pair()
                sim = SimulatedHeadUnit(wire.headUnit, HeadUnitProfile.WIDE, faults, clock, headUnit).also { it.start(scope.backgroundScope) }
                return wire.phone
            }
        },
        { phone }, CarProjectionConfig.DEFAULT_SESSION, clock, ReconnectPolicy.NONE,
        onMessageReceived = signals::onHeard, onCarData = signals::onCarData, receipts = signals,
    )
    val car = CarCoordinator(
        scope = scope.backgroundScope,
        sources = MutableStateFlow(
            CarSource(
                "test", projection, signals.timedSensors, signals.lastHeardAtMs, simulated = false,
                lastCarDataAtMs = signals.lastCarDataAtMs, sensorChannel = signals.sensorChannel, sensorStatus = signals.sensorStatus,
            ),
        ),
        bridgeFactory = { listener -> CarLinkBridge({ home.localMonitor }, home.vehicleClock, listener) },
        preferences = CarPreferences(cars),
        home = home.controller.carState,
        send = home.controller::onIntent,
    )

    init {
        home.vehicleClock.set(scope.testScheduler.currentTime)
        talk.ready()
        home.send(AppPaneIntent.Mode(true))
        car.start()
        scope.backgroundScope.launch { car.state.collect { talk.car.value = it } }
        // What the projection service does with the link: it says where the car's picture is, and at which size.
        scope.backgroundScope.launch {
            link.state.collect { state ->
                projection.update {
                    when (state) {
                        is LinkState.Opening -> ProjectionState(link = state, generation = it.generation + 1)
                        is LinkState.Ended -> it.copy(link = state, surface = SurfaceStatus(it.generation, SurfacePhase.RELEASED, 2))
                        else -> it.copy(link = state)
                    }
                }
                if (state is LinkState.Ended) show(null)
            }
        }
        scope.backgroundScope.launch {
            link.events.collect { event ->
                signals.onEvent(event)
                if (event is CarEvent.ServicesDiscovered) projection.update { it.copy(carIdentity = event.services.identity) }
                if (event is CarEvent.VideoReady) {
                    projection.update { it.copy(surface = SurfaceStatus(it.generation, SurfacePhase.SHOWING, 1)) }
                    show(DisplayProfile("car", event.format.uiSize.width, event.format.uiSize.height, event.format.densityDpi))
                }
            }
        }
        after(100)
    }

    private fun show(display: DisplayProfile?) {
        home.car = display
        car.onCarProfile(display)
    }

    val phoneShowsMusic: Boolean
        get() = home.state.document!!.layout.panes.any { (it.content as? PaneContent.App)?.packageName == MUSIC }

    val musicOnCar: AppPaneSlot get() = home.onCar.appPanes.values.single { it.content.packageName == MUSIC }

    /** What the window that shows Music on the car reports. */
    fun musicIs(vararg states: HostState) {
        for (s in states) home.send(AppPaneIntent.Event(PaneEvent.StateChanged(musicOnCar.number, musicOnCar.generation, s)))
        after(200)
    }

    /** One request, for which the model makes [call]. */
    fun ask(words: String, call: Pair<String, String>) {
        model.calls += call
        talk.host.onTalkIntent(TalkIntent.Send(words))
        after(300)
    }

    /** What code saw the last request do. */
    val report: String
        get() = talk.runtime.talk.value.entries.filterIsInstance<ConversationEntry.Reply>().lastOrNull()?.report.toString()

    fun plugIn(with: HeadUnitFaults = HeadUnitFaults()) {
        faults = with
        link.accessoryAttached(permitted = true)
        after(1_000)
    }

    fun unplug() {
        sim?.unplug()
        link.detached()
        after(1_000)
    }

    /** The car's own sensor messages, over the link. */
    fun drive(script: DriveScript.() -> Unit) {
        val timeline = SensorTimeline.build { DriveScript(this).script() }
        scope.backgroundScope.launch { sim!!.replay(timeline) }
        after(timeline.entries.last().atMillis + 500)
    }

    /** Time passes for everything at once: the link, the car's readings and the automations. */
    fun after(millis: Long) {
        repeat((millis / STEP_MS).toInt()) {
            home.vehicleClock.set(scope.testScheduler.currentTime + STEP_MS)
            scope.advanceTimeBy(STEP_MS)
            scope.runCurrent()
            talk.step()
        }
    }

    private companion object {
        const val STEP_MS = 50L
        val headUnit = SimIdentity.create()
        val phone = ThrowawayIdentity.generate(commonName = "Autobahn product test (not for cars)").let {
            (IdentityImporter().fromPem(it.certificatePem(), it.privateKeyPem()) as IdentityResult.Ok).identity
        }
    }
}

private class DriveScript(private val timeline: SensorTimeline.Builder) {
    fun parked(from: Long, to: Long) = every(from, to) { timeline.at(it, speedKmh = 0.0, gear = SensorBatch.GEAR_PARK) }
    fun moving(from: Long, to: Long) = every(from, to) { timeline.at(it, speedKmh = 50.0, gear = SensorBatch.GEAR_DRIVE) }
    fun stopped(from: Long, to: Long) = every(from, to) { timeline.at(it, speedKmh = 0.0, gear = SensorBatch.GEAR_DRIVE) }

    private fun every(from: Long, to: Long, reading: (Long) -> Unit) = (from..to step 500).forEach(reading)
}

/** Answers each turn with the next of [calls], then with a sentence. */
private class ScriptedModel : HttpPort {
    val calls = ArrayDeque<Pair<String, String>>()

    override suspend fun post(request: HttpRequest) = HttpResponse(200, """{"choices":[{"message":{"content":"Done."}}]}""")

    override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
        val call = calls.removeFirstOrNull()
        if (call == null) {
            onLine("""data: {"choices":[{"delta":{"content":"Done."}}]}""")
        } else {
            val function = """{"name":"${call.first}","arguments":${JsonPrimitive(call.second)}}"""
            onLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":$function}]}}]}""")
            onLine("""data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")
        }
        onLine("data: [DONE]")
        return 200
    }
}
