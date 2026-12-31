// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.util.Locale
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayList
import dev.quantumbagel.autobahn.assistant.day.DayState
import dev.quantumbagel.autobahn.assistant.day.KeptFile
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.Moment
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WebPage
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.rail.RailCommands
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tools.AppActionBounds
import dev.quantumbagel.autobahn.assistant.tools.SimpleAutomationHost
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.DrivingVerdict
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.pane.PaneRuntime
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.capabilityAnswer
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Path
import java.time.DayOfWeek

/** The synthetic corpora a rig is built from (JSON texts in the [FixtureCorpus] formats). */
class RigCorpus(
    val web: String = """{"pages":[]}""",
    val places: String = """{"places":[]}""",
    val apps: String = """{"apps":[]}""",
    val media: String = """{"catalogs":[]}""",
    val appUis: String = """{"apps":[]}""",
)

/** Screens from content descriptors: `tile:<id>`, `app:<package>` (hosted in its best mode), `empty`. */
object Screens {
    fun content(descriptor: String, apps: FakeAppCatalog? = null): PaneContent = when {
        descriptor.startsWith("tile:") -> PaneContent.Tile(descriptor.removePrefix("tile:"))
        descriptor.startsWith("app:") -> {
            val pkg = descriptor.removePrefix("app:")
            val app = apps?.installed()?.firstOrNull { it.packageName == pkg }
            val mode = app?.let { dev.quantumbagel.autobahn.assistant.select.ReferenceResolver.bestMode(it) }
                ?: HostingMode.SYSTEM_SPLIT
            PaneContent.App(pkg, mode, app?.label)
        }

        else -> PaneContent.Empty
    }

    /** Panes `p1`… side by side (or stacked when [axis] is a column). */
    fun row(descriptors: List<String>, apps: FakeAppCatalog? = null, axis: Axis = Axis.ROW): ScreenDocument {
        val panes = descriptors.mapIndexed { i, d -> Pane(PaneId("p${i + 1}"), content(d, apps)) }
        val root = if (panes.size == 1) LayoutNode.Leaf(panes[0].id) else LayoutNode.Split(
            axis,
            panes.map { LayoutNode.Leaf(it.id) })
        return ScreenDocument(revision = 1, layout = ScreenLayout(panes, root))
    }
}

/** The app's own automation actions beside those of the layout: here they are carried out and do nothing. */
private class AppActions(private val layout: ActionExecutor) : ActionExecutor by layout {
    private val own = mapOf("play_music" to "play music", "pause_music" to "pause the music", "navigate" to "go to", "show_notice" to "show")

    override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult =
        if (action.command in own) ActionResult.Done() else layout.execute(action, context)

    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult =
        if (action.command in own) ActionResult.Done() else layout.execute(action, context, position)

    override fun check(action: ActionSpec): ActionCheck = if (action.command in own) ActionCheck.Fine else layout.check(action)

    override fun describe(action: ActionSpec): String =
        own[action.command]?.let { listOfNotNull(it, action.parameters["place"] ?: action.parameters["text"]).joinToString(" ") } ?: layout.describe(action)
}

/**
 * The whole assistant wired to fakes: a real [ScreenEditor] (in memory or file-backed), a real `:vehicle` monitor and
 * automation engine, the standard tools, and an [AssistantSession]. [now] is the single time source for both `:core`
 * and `:vehicle` (tests pass the coroutine test scheduler's virtual time).
 */
class AssistantRig(
    val now: () -> Long,
    scope: CoroutineScope,
    corpus: RigCorpus = RigCorpus(),
    initialScreen: (FakeAppCatalog) -> ScreenDocument = { Screens.row(listOf("tile:clock", "tile:media"), it) },
    storeDir: Path? = null,
    var profile: DisplayProfile = DisplayProfiles.WIDE_CAR,
    val provider: ModelProvider = ScriptedProvider(),
    val confirmations: ScriptedConfirmations = ScriptedConfirmations(),
    today: DayOfWeek = DayOfWeek.SATURDAY,
    extraTools: List<Tool> = emptyList(),
    val audio: FakeAudio = FakeAudio(),
    preferences: PreferenceStore = InMemoryPreferenceStore(),
    limits: SessionLimits = SessionLimits(),
    appActionBounds: AppActionBounds = AppActionBounds(),
    val units: Units = Units(UnitSystem.METRIC, Locale.ROOT),
    /** The automation editor on the screen the person talks from; null: there is none. */
    /** What a rule's action says about the display it was asked for on. */
    actionPlace: Map<String, String> = emptyMap(),
    savedPlaces: List<SavedPlace> = emptyList(),
    /** The windows Autobahn draws itself. The app has none; tests have some that need no app. */
    val tiles: TileRegistry = TestTiles.registry(),
    /** What a reset goes back to. */
    private val defaultScreen: List<String> = listOf("tile:clock", "tile:media"),
    /** The person's date, time and language, as the app tells the model; null: it isn't told. */
    hereAndNow: () -> HereAndNow? = { null },
    cautiousInApps: Boolean = true,
    /** The files of the timers, reminders and lists. A second rig on the same ones is the app after a restart. */
    val dayFiles: MemoryFiles = MemoryFiles(),
    /** The ways through apps that worked. Null, as nearly everywhere here: every request goes to the model. */
    val ways: WayBook? = null,
) {
    /** The phone is locked or its screen is off; null: apps can show. */
    var phoneAway: PhoneAway? = null

    /** What the person chose in "When to ask". */
    var asking = AskingChoices()

    /** What they keep on the phone. */
    var kept: Set<PrivateData> = emptySet()

    /** The phone has no network. */
    var offline = false
    val clock: Clock = Clock { now() }
    val vehicleClock: VehicleClock = VehicleClock { now() }
    val signals: SignalRegistry = SignalRegistry.standard()
    val signalStore = SignalStore(signals, vehicleClock)
    val monitor = DrivingMonitor(signalStore, vehicleClock)
    val apps = FakeAppCatalog(FixtureCorpus.apps(corpus.apps))
    val paneRuntime = PaneRuntime(clock)
    val paneHost = SimulatedPaneHost({ apps.installed().map { it.packageName }.toSet() }, paneRuntime) { pkg ->
        apps.installed().firstOrNull { it.packageName == pkg }?.label ?: pkg
    }
    private val first = initialScreen(apps)
    val screenStore: ScreenStore =
        storeDir?.let { FileScreenStore.open(it, clock, tiles) { first } } ?: InMemoryScreenStore(first, clock)

    /** Hosting modes the device supports per app; an app not installed is left to fail visibly when shown. */
    private val capability = CapabilityCheck { content ->
        val app = (content as? PaneContent.App)?.let { c ->
            apps.installed().firstOrNull { it.packageName == c.packageName } to c
        }
        when {
            app == null || app.first == null -> CapabilityVerdict.Supported
            app.second.mode == HostingMode.SHORTCUT || app.second.mode in app.first!!.hostingModes -> CapabilityVerdict.Supported
            else -> CapabilityVerdict.Unsupported("${app.first!!.label} cannot be shown that way on this phone.")
        }
    }

    /** The editor's driving check as `:app` wires it: `:vehicle`'s policy answers, from a fresh evaluation. */
    private val driving = DrivingCheck {
        val answer = monitor.capabilityAnswer(Capability.DETAILED_LAYOUT_EDITING)
        if (answer.allowed) DrivingVerdict.Allowed else DrivingVerdict.Restricted(answer.message)
    }
    val editor = ScreenEditor(
        screenStore, tiles, clock, { profile }, driving, capability, defaults = { Screens.row(defaultScreen) },
    )
    private val labels = { pkg: String -> apps.installed().firstOrNull { it.packageName == pkg }?.label }

    /** The car's own windows and sets, while a car is connected. */
    var car: ScreenEditor? = null
        private set

    /** The display the person asks from. */
    private var onCar = false

    /** What the tools said of their edits to the display that has an edge: whether Undo may be offered. */
    val offers = ArrayList<Boolean>()
    val windowApps = FakeWindowApps()
    val dashboard: DashboardHost = DashboardHost(
        { car?.takeIf { onCar } ?: editor }, tiles, { profile }, paneRuntime, paneHost, labels,
        showAgain = paneHost::show,
        display = { if (car == null) null else if (onCar) "your car display" else "your phone" },
        isOpen = { it === editor || it === car },
        lock = { phoneAway },
        apps = { windowApps },
        edited = { _, _, undoable -> offers += undoable },
    )

    fun connectCar(screen: List<String> = listOf("empty")) {
        car = ScreenEditor(
            InMemoryScreenStore(Screens.row(screen, apps), clock), tiles, clock, { profile }, driving, capability, defaults = { Screens.row(defaultScreen) },
        )
    }

    /** Talk is opened on the car's display, or on the phone again. */
    fun askFrom(car: Boolean) {
        onCar = car
        session.displayChanged(null)
    }

    fun disconnectCar() {
        car = null
        askFrom(car = false)
    }
    val web = FakeWebSearch(FixtureCorpus.web(corpus.web), clock)
    val pages = FakeWebPages()
    val opener = FakePageOpener()

    /** A page that a search finds and that can be read. Its [text] has a paragraph in every line. */
    fun publish(url: String, title: String, snippet: String, atMs: Long?, text: String) {
        web.pages.add(0, WebHit(title, url, snippet, atMs))
        pages.pages[url] = WebPage(url, title, null, text.lines().map { it.trim() }.filter { it.isNotEmpty() }, atMs)
    }
    val places = FakePlaces(FixtureCorpus.places(corpus.places), clock)
    val media = FakeMediaCatalog(FixtureCorpus.media(corpus.media), clock)
    val navigation = FakeNavigation()
    val savedPlaces = FakeSavedPlaces(savedPlaces, navigation)
    val route = FakeRoute(navigation)
    val here = FakeHere()
    val parked = FakeParkedCar()
    val weather = FakeWeather(clock)
    val player = FakePlayer(media, apps).also { p -> apps.usual = { kind -> if (kind == AppKind.MUSIC) p.last() else if (kind == AppKind.MAPS) route.app()?.packageName else null } }
    val control = FakeAppControl(
        FixtureCorpus.appUis(corpus.appUis),
        embedded = { (editor.live.layout.content(it) as? PaneContent.App)?.mode == HostingMode.EMBEDDED },
    ) { pane ->
        (editor.live.layout.content(pane) as? PaneContent.App)?.packageName
    }.also { c ->
        c.clock = clock
        c.onPlay = { app, title -> media.app(app)?.playback = PlaybackState(PlaybackStatus.PLAYING, title = title) }
        windowApps.onBack = c::back
    }
    val calendar = FakeCalendar()
    val phone = FakePhoneControls()
    val own = FakeAutobahn()
    val today = FixedToday(today)
    val phoneDay = FakeDayPhone()

    /** The phone's clocks are the rig's: they went on since it was started at 0. */
    val day: Day = Day(
        DayBook(KeptFile(Path.of("day/time.json"), DayState.serializer(), DayState(), dayFiles), ::moment, phoneDay),
        ListBook(KeptFile(Path.of("day/lists.json"), ListSerializer(DayList.serializer()), emptyList(), dayFiles), now), ::moment, phoneDay, phoneDay,
    )

    private fun moment() = Moment(now() + phoneDay.clockOffMs, now(), phoneDay.boot, phoneDay.zone)
    val people = FakePeople(clock)
    val peopleBook = PeopleBook(clock = clock)
    val ledger = InMemoryRunLedger()
    val executor: ActionExecutor = AppActions(ScreenEditorActionExecutor { dashboard })
    var engine: AutomationEngine = AutomationEngine(signals, monitor, ledger, executor, vehicleClock)
    val automation = SimpleAutomationHost(
        { engine }, signals, executor, place = { actionPlace },
    ) { units }
    val metrics = AssistantMetrics(Journal(now, now))
    val permissions = AppPermissions()
    val memory = LongTermMemory(preferences, clock)
    val registry = StandardTools.registry(
        StandardPorts(web, places, apps, media, navigation, control, this.today, player, this.savedPlaces, day, pages, opener, people.ports, calendar, phone, own, route, here, parked, weather),
        clock, monitor, dashboard, automation, memory, metrics, appActionBounds, { units.system },
        // As in the app: no car's message carries these.
        unreadable = setOf(Signals.IGNITION, Signals.FUEL_RANGE, Signals.BATTERY_LEVEL),
        peopleBook = peopleBook, cautiousInApps = cautiousInApps, ways = ways ?: WayBook(),
    ).withAll(extraTools)
    val session = AssistantSession(
        provider, registry, monitor, confirmations, clock, scope, dashboard, apps, tiles, audio,
        permissions, memory, metrics, limits = limits, media = media, now = hereAndNow, savedPlaces = this.savedPlaces,
        player = player, offline = { offline }, asking = { asking }, sharing = { kept }, day = day, ways = ways,
    )
    val navigator = FakeRailNavigator()
    val rail = RailCommands(navigator, session)

    init {
        // The panes of the first screen are on screen and interactive, as a renderer would make them.
        editor.live.layout.panes.forEach { p ->
            val pkg = (p.content as? PaneContent.App)?.packageName
            if (pkg == null || apps.installed().any { it.packageName == pkg }) paneHost.show(p.id, p.content)
        }
    }

    /** As the switches in settings do it. */
    fun grant(packageName: String, vararg grants: Grant) =
        (grants.toList() + listOf(Grant.CONFIRMED).filter { Grant.CONTROL in grants }).forEach { permissions.grant(packageName, it) }

    private fun sample(id: SignalId, value: SignalValue) =
        monitor.onSample(SignalSample(id, value, SignalSource.headUnit(), now()))

    /** Connected and in verified Park (fresh trusted gear Park, brake on, speed zero), as of now. */
    fun park(sessionId: String = "car-1") {
        if (monitor.linkState.sessionId != sessionId) monitor.onLink(LinkEvent.LinkUp(sessionId))
        sample(Signals.GEAR, SignalValue.Gear(GearPosition.PARK))
        sample(Signals.PARKING_BRAKE, SignalValue.Flag(true))
        sample(Signals.SPEED, SignalValue.Numeric(0.0, SignalUnit.KM_PER_H))
    }

    /** Connected and moving. */
    fun drive(kmh: Double = 50.0, sessionId: String = "car-1") {
        if (monitor.linkState.sessionId != sessionId) monitor.onLink(LinkEvent.LinkUp(sessionId))
        sample(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE))
        sample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H))
    }

    fun reading(id: SignalId, value: SignalValue) = sample(id, value)
}
