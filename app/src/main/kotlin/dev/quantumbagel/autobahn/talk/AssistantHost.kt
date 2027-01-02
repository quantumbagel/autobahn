// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.kept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.awaitOpened
import java.time.LocalDateTime
import java.util.Locale
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.assistant.android.AssistantDeps
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntime
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.ports.CallbackRailNavigator
import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.ResolvedComponent
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed
import dev.quantumbagel.autobahn.assistant.android.settings.isSetUp
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.dashboard.WindowApps
import dev.quantumbagel.autobahn.assistant.port.PageOpening
import dev.quantumbagel.autobahn.assistant.port.CallsPort
import dev.quantumbagel.autobahn.assistant.port.MessagesPort
import dev.quantumbagel.autobahn.assistant.android.ports.PermissionRequester
import dev.quantumbagel.autobahn.assistant.port.AutobahnPort
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.ClockPort
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.tools.SimpleAutomationHost
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.RanPress
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppDisplay
import dev.quantumbagel.autobahn.panes.PhoneLock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.BootClock
import dev.quantumbagel.autobahn.vehicle.automation.LedgerOpen
import dev.quantumbagel.autobahn.vehicle.automation.FileRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RunLedger
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.automation.UnusableRule
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.drive.ReadingSupport
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import dev.quantumbagel.autobahn.web.PhonePageOpener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Which surface opened Talk, so confirmations and controls appear where the request came from. */
enum class TalkSurfaceKind { PHONE, CAR }

/**
 * Everything the assistant needs from the app, built once. With the assistant off (its default) the runtime creates
 * nothing network- or microphone-related; Talk then shows its explained off state.
 *
 * Threading: the runtime, the automation engine and the editor all run in [editorScope] (the editor's single worker).
 *
 * Building it reads no file and creates no runtime (it may be built on the main thread at app start). The automation
 * stores (rules and run ledger) are opened once, on first use of [engine] ([start] does that on the editor's worker as
 * soon as Home has published its saved screens), and [runtime] is created on first use, which [start]'s policy
 * collector makes on the worker. Both are thread-safe single-flight `lazy` values, so a change asked for while the
 * stores are still unread waits for them and is applied to the stored rules.
 *
 * @param create builds the runtime; the app passes `AssistantAndroid.create`, tests a fake platform.
 */
class AssistantHost(
    private val editorScope: CoroutineScope,
    private val controller: HomeController,
    private val registry: TileRegistry,
    private val monitor: DrivingMonitor,
    private val signals: SignalRegistry,
    private val vehicleClock: VehicleClock,
    private val clock: Clock,
    private val car: StateFlow<CarStatus>,
    private val carAudio: () -> CarAudioSeam?,
    private val micPermission: () -> MicPermissionRequester?,
    /** Where the automation files live; read only when the stores are opened (it may create the directory). */
    private val dataDir: () -> Path,
    private val create: (CoroutineScope, AssistantDeps) -> AssistantRuntime,
    private val tickMs: Long = 250,
    /** App windows mode, read live by the assistant's catalog and tools ([AppWindowsHosting] in the app). */
    private val appPaneHosting: AppPaneHosting = AppPaneHosting.NONE,
    /** The edit pipeline's capability check (Home's), for an automation that opens an app. */
    private val capability: CapabilityCheck = CapabilityCheck.OWN_CONTENT_ONLY,
    /**
     * False while approved automations must not be carried out: in debug builds, while a simulated drive or the bench
     * feeds the monitor, unless the developer allows it (the engine does not step at all then). Always true in a release
     * build.
     */
    private val automationsLive: () -> Boolean = { true },
    /** This boot and the wall clock for the run ledger's cooldowns across reboots; the app passes Android's boot count. */
    private val boot: () -> BootClock = { BootClock.UNKNOWN },
    /** Home's list of launchable apps, which the assistant's catalog uses too; null lets it ask by itself. */
    private val launcherApps: (() -> List<LaunchableApp>)? = null,
    /** The automation stores' file I/O; tests pass a counting or failing one. */
    private val files: StoreFiles = StoreFiles.SYSTEM,
    /** The units the person reads the car's values in, for the assistant and the automations' words. */
    private val units: () -> Units = { Units(UnitSystem.METRIC, Locale.getDefault()) },
    /** The phone and the car display in words that follow "on" (from strings). */
    private val displayWords: (TalkSurfaceKind) -> String = {
        if (it == TalkSurfaceKind.CAR) "your car display" else "your phone"
    },
    /** Music and navigation for automations. */
    automationPorts: AutomationPorts = NoAutomationPorts,
    /** A string of the app's by its id, for what automations say. */
    automationText: (Int, List<Any>) -> String = { id, args -> "$id $args" },
    /** How long the line about an automation that ran stays. */
    automationStaysMs: () -> Long = { RunLines.STAYS_MS },
    /** The local date and time, for the triggers and conditions about it. */
    private val localTime: () -> LocalDateTime? = { null },
    /** How often it is looked at while no car is connected. */
    private val awayTickMs: Long = 15_000,
    /** The person's kept places, gone to as their own tap on one does. */
    private val savedPlaces: SavedPlacesPort? = null,
    /** The route a map app runs, where the phone is and where the car stands. */
    private val route: RoutePort? = null,
    private val here: HerePort? = null,
    /** The player their playback keys are for. */
    private val player: PlayerPort? = null,
    /** The phone rings: Talk makes no sound over it. */
    private val ringing: () -> Boolean = { false },
    /** It rings, or a call goes on: Talk listens then and says nothing. */
    private val calling: () -> Boolean = ringing,
    private val carSoundMixed: () -> Boolean = { false },
    /** Messages in the phone's notifications, and its calls, for when the person asks. */
    private val messages: MessagesPort? = null,
    private val calls: CallsPort? = null,
    /** Whatever else of the app's listens or speaks gives way to Talk; returns once its microphone is closed. */
    private val freeMicrophone: suspend () -> Unit = {},
    /** The phone's lock at this moment, as the windows of that display feel it. */
    private val phoneLock: (TalkSurfaceKind) -> PhoneLock = { PhoneLock.OPEN },
    /** Asks Android for permissions on the phone's own screen; null while Autobahn isn't in front there. */
    private val permissions: () -> PermissionRequester? = { null },
    private val phoneControls: PhoneControlsPort? = null,
    private val clockApp: ClockPort? = null,
    /** Autobahn's own settings, alerts, connection and pages, for the assistant. */
    private val own: AutobahnPort? = null,
    /** What the app's own features need from Android, for the page Setup. */
    private val needs: List<CarNeed> = emptyList(),
    /** Messages can be answered by voice with the assistant off as well. */
    private val repliesByVoice: () -> Boolean = { false },
    private val version: String = "dev",
    /** Talk was pressed in the car, and Android doesn't let Autobahn use the microphone: says so, and where that can be allowed later. */
    private val sayMicrophoneNotAllowed: () -> Unit = {},
    /** Shows a web page in a browser window on the phone; null where there is no such window. */
    private val openPage: (suspend (String, String?) -> PageOpening)? = null,
    /** Hears what happens while the person records it. */
    private val journal: Journal = Journal(),
) {
    private val opened = MutableStateFlow<TalkSurfaceKind?>(null)
    private val talkEnabled = MutableStateFlow(false)
    private val talkOffered = MutableStateFlow(false)
    private val rules by lazy { RuleFile(dataDir().resolve("automations/rules.json"), files) }
    private val automationsUi = MutableStateFlow(AutomationsUi())

    /** Where Talk was last opened from, or null when it is closed. */
    val openOn: StateFlow<TalkSurfaceKind?> = opened.asStateFlow()

    /** Show shortcuts without forcing the runtime to start on the UI thread. */
    val enabled: StateFlow<Boolean> = talkEnabled.asStateFlow()

    /** Talk has a place on the phone's edge: also until the assistant has worked once, because there somebody finds it. It says so then, and leads there. */
    val offered: StateFlow<Boolean> = talkOffered.asStateFlow()

    /** Talk has a question that nobody answered yet, also while it is closed. As [enabled], it starts nothing. */
    val questionWaits: StateFlow<Boolean> get() = waits
    private val waits = MutableStateFlow(false)

    val automations: StateFlow<AutomationsUi> = automationsUi.asStateFlow()

    private val watcher = TileOutcomeWatcher { editor, id, panes -> controller.awaitAppPanes(editor, id, panes) }

    /**
     * The display Talk was last opened on: what the assistant changes, also after Talk was closed. It is the phone again
     * once the car is gone.
     */
    @Volatile
    private var asked = TalkSurfaceKind.PHONE
    val display: TalkSurfaceKind get() = asked

    /** The window last tapped on each display, for "that one" when Talk is opened there next. */
    private val tapped = ConcurrentHashMap<TalkSurfaceKind, PaneId>()

    private fun editorOn(display: TalkSurfaceKind): ScreenEditor? =
        if (display == TalkSurfaceKind.CAR) controller.carEditor else controller.editor

    /** The layout the assistant changes. */
    private fun askedEditor(): ScreenEditor? = editorOn(asked) ?: controller.editor

    /** Said only while there are two displays to tell apart. */
    private fun displayName(display: TalkSurfaceKind): String? =
        if (controller.carEditor == null) null else displayWords(display)

    /** The display asked from as it is now: the phone, once the car is gone. */
    private fun askedNow(): TalkSurfaceKind = if (editorOn(asked) == null) TalkSurfaceKind.PHONE else asked

    /** Each display for the automations that run on it. */
    private val displays: Map<TalkSurfaceKind, DashboardHost> = TalkSurfaceKind.entries.associateWith { display ->
        val onCar = display == TalkSurfaceKind.CAR
        DashboardHost(
            { checkNotNull(editorOn(display)) { "Home has not opened its editor" } }, registry, { profileOf(display) }, outcomes = watcher,
            focus = { controller.stateOn(onCar).value.focusedApp },
            showAgain = { pane, _ -> editorOn(display)?.let { controller.showAgain(it, pane) } },
            display = { displayName(display) },
            isOpen = ::isOpen, lock = lockOn { display },
            memory = { controller.deskMemory(AppDisplay.of(onCar)) }, apps = { windowAppsOn(display) }, edited = controller::edited,
        )
    }

    private fun isOpen(editor: ScreenEditor) = editor === controller.editor || editor === controller.carEditor

    /** Apps can go on in the car while the phone is locked. That opens them there, and leaves the phone as locked as it is. */
    private fun lockOn(display: () -> TalkSurfaceKind) = PhoneLockPort {
        when (phoneLock(display())) {
            PhoneLock.OPEN -> null
            PhoneLock.LOCKED -> PhoneAway.LOCKED
            PhoneLock.ASLEEP -> PhoneAway.ASLEEP
        }
    }

    /** The buttons of the app windows on [display]. The assistant runs on the editor's worker, as they need. */
    private fun windowAppsOn(display: TalkSurfaceKind): WindowApps? = editorOn(display)?.let { editor ->
        val state = controller.stateOn(display == TalkSurfaceKind.CAR)
        object : WindowApps {
            override fun failed(): Set<PaneId> = state.value.appPanes.filterValues { it.state == PaneState.FAILED }.keys

            override suspend fun retry(pane: PaneId): PaneObservation? {
                controller.showAgain(editor, pane)
                val slot = withTimeoutOrNull(ScreenEditor.OUTCOME_TIMEOUT_MILLIS) {
                    state.map { it.appPanes[pane] }.first { it == null || it.state == PaneState.INTERACTIVE || it.state == PaneState.FAILED }
                }
                return when (slot?.state) {
                    PaneState.INTERACTIVE -> PaneObservation.Appeared
                    PaneState.FAILED -> PaneObservation.Failed(slot.reason ?: "It didn't appear.")
                    else -> null
                }
            }

            override fun back(pane: PaneId): Boolean = controller.goBack(editor, pane)
        }
    }

    /** The view may read the conversation only after the previous display's session has been cleared. */
    private val ready = MutableStateFlow<TalkSurfaceKind?>(null)
    val conversationOn = ready.asStateFlow()

    private fun askFrom(display: TalkSurfaceKind) {
        if (ready.value != display) ready.value = null
        runtime.onDisplayChanged({ tapped[display] }, ready = { ready.value = display }) {
            (asked != display).also { if (it) asked = display }
        }
    }

    private fun executorOn(display: TalkSurfaceKind) = ScreenEditorActionExecutor(capability) { displays.getValue(display) }

    private val readings = ReadingSupport(signals, monitor::view, automationText)

    /** A rule that needs no car is on, so the engine is also stepped without one. */
    private val watchedAway = MutableStateFlow(false)

    private fun watchAway(rules: List<AutomationRule>) {
        watchedAway.value = rules.any { it.isActive && !it.trigger.needsCar && it.trigger != Trigger.CarDisconnected }
    }

    /** A rule about the car leaving runs before its layout is put away, and is about what is left: the phone. */
    private fun automationsOnCar() = controller.carEditor != null && car.value.phase != CarLinkPhase.NONE

    private val lines = RunLines(
        editorScope, controller, car, ::automationsOnCar, automationPorts, automationText, units,
        retry = { onCar, pane -> windowAppsOn(if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)?.retry(pane) }, staysMs = automationStaysMs, changed = ::refreshAutomationsIfShown,
    )

    // Keep the display that received the trigger, even while the car is still connecting.
    private val executor = lines.watching(
        AutomationActions(
            DisplayActionExecutor(
                phone = executorOn(TalkSurfaceKind.PHONE), car = executorOn(TalkSurfaceKind.CAR), carConnected = ::automationsOnCar,
                awaitCar = car::awaitOpened, carWords = { displayWords(TalkSurfaceKind.CAR) },
            ),
            automationPorts, automationText, journal,
        ),
    )

    // An unreadable ledger is kept aside (never deleted) and the loss recorded: every rule then waits one cooldown.
    private val ledgerOpen by lazy {
        FileRunLedger.open(dataDir().resolve("automations/ledger.json"), vehicleClock, files, boot = boot())
    }
    private val ledgerProblem by lazy {
        (ledgerOpen as? LedgerOpen.Recovered)?.let { RunHistoryProblem(it.problem, it.keptAs?.fileName?.toString()) }
    }

    private val ruleLoad by lazy { rules.load() }

    /**
     * The automation engine, built on first use from the stored rules and ledger (both read then, on the caller's
     * thread: [start] makes that the editor's worker). It writes every change before it takes effect; a save that
     * throws is a typed RuleChange.NotSaved.
     */
    val engine: AutomationEngine by lazy {
        val ledger: RunLedger = ledgerOpen.ledger
        watchAway(ruleLoad.rules)
        AutomationEngine(signals, monitor, ledger, executor, vehicleClock, ruleLoad.rules, localTime, readings::check) {
            // A stricter change holds even when it can't be stored; stepping once too often then does nothing.
            rules.save(it)
            watchAway(it)
        }
    }

    private val automationModel by lazy { AutomationsModel(engine, signals, rules, executor, units) }

    /** Created on first use: [start]'s policy collector does that on the editor's worker, after Home is published. */
    val runtime: AssistantRuntime by lazy { newRuntime() }

    private fun newRuntime(): AssistantRuntime = create(
        editorScope,
        AssistantDeps(
            editor = ::askedEditor,
            tiles = registry,
            profile = ::activeProfile,
            monitor = monitor,
            rail = CallbackRailNavigator(
                onHome = { sendAsked(SurfaceIntent.RailTapped(RailItem.Home)) },
                onBack = { sendAsked(ShellIntent.Back) },
            ),
            outcomes = watcher,
            // Home's own focus (the app pane last touched), so "make it smaller" has a pane without a tap on Talk.
            focus = { controller.stateOn(asked == TalkSurfaceKind.CAR).value.focusedApp },
            // Home's own new attempt, in the layout whose edit is awaited again. The session runs on the editor's worker too.
            showAgain = { pane, _ -> askedEditor()?.let { controller.showAgain(it, pane) } },
            automation = SimpleAutomationHost({ engine }, signals, units),
            micPermission = micPermission,
            carAudio = carAudio,
            useCarAudio = { useCarAudio() },
            captureAllowed = ::captureAllowed,
            freeMicrophone = freeMicrophone,
            clock = clock,
            appPaneHosting = appPaneHosting,
            launcherApps = launcherApps?.let { apps -> { apps().map { ResolvedComponent(it.packageName, it.label) } } },
            units = { units().system },
            display = { displayName(asked) },
            isOpen = ::isOpen,
            setMemory = { controller.deskMemory(AppDisplay.of(askedNow() == TalkSurfaceKind.CAR)) },
            windowApps = { windowAppsOn(askedNow()) },
            edited = controller::edited,
            savedPlaces = savedPlaces,
            pageOpener = openPage?.let { open ->
                PhonePageOpener({ asked == TalkSurfaceKind.CAR }, { (onScreen.value[TalkSurfaceKind.PHONE] ?: 0) > 0 }, open)
            },
            route = route,
            here = here,
            hour24 = { units().hour24 },
            player = player,
            ringing = ringing,
            calling = calling,
            carSoundMixed = carSoundMixed,
            messages = messages,
            calls = calls,
            phoneLock = lockOn { asked },
            // The phone's own screen. A question asked in the car stays there, also where apps don't show behind the lock.
            questionLost = {
                asked == TalkSurfaceKind.PHONE && opened.value != TalkSurfaceKind.CAR && phoneLock(TalkSurfaceKind.PHONE) != PhoneLock.OPEN
            },
            unreadable = ReadingSupport.NEVER,
            // In the car nobody has the phone in hand to answer on it.
            permissions = { permissions().takeIf { asked == TalkSurfaceKind.PHONE } },
            phoneControls = phoneControls,
            clockApp = clockApp,
            autobahn = own,
            needs = needs,
            repliesByVoice = repliesByVoice,
            version = version,
            journal = journal,
        ),
    )

    /** An app was installed, updated or removed. */
    fun onPackagesChanged() {
        editorScope.launch { runtime.onPackagesChanged() }
    }

    /** The microphone Talk uses now, for the Talk surface to say so. */
    fun microphone(): TalkMicrophone = TalkPolicy.microphone(useCarAudio())

    // A missing receiver audio channel must never turn a car session into a phone recording.
    private fun useCarAudio(): Boolean = car.value.let { it.projecting && (!it.simulated || carAudio() != null) }

    private fun activeProfile() = profileOf(asked)

    private fun profileOf(display: TalkSurfaceKind) =
        car.value.profile?.takeIf { display == TalkSurfaceKind.CAR } ?: controller.state.value.profile

    /** Home or Back on the display the person asked from. */
    private fun sendAsked(intent: HomeIntent) {
        val onCar = car.value.profile?.takeIf { asked == TalkSurfaceKind.CAR }
        controller.onIntent(if (onCar == null) intent else OnDisplay(onCar, intent))
    }

    /** Starts following the car link, the editor and the engine's clock. Call once. None of them ends another. */
    fun start() {
        editorScope.launchKept {
            runtime.settings.collectKept {
                talkEnabled.value = it.settings.enabled
                talkOffered.value = it.settings.enabled || !it.isSetUp
            }
        }
        editorScope.launchKept {
            runtime.talk.collectKept { waits.value = it.confirmation != null }
        }
        editorScope.launchKept {
            runtime.talk.map { it.mic == MicState.ERROR && it.micProblem == AudioProblem.PERMISSION_NEEDS_PHONE }.distinctUntilChanged().collectKept {
                if (it && asked == TalkSurfaceKind.CAR && !microphoneSaid) {
                    microphoneSaid = true
                    sayMicrophoneNotAllowed()
                }
            }
        }
        editorScope.launchKept {
            // Link loss is a microphone safeguard, not a driving preference.
            monitor.decision.collectKept { runtime.setMicMutedByPolicy(TalkPolicy.micMuted(it)) }
        }
        editorScope.launchKept {
            controller.state.first { it.ready }
            // Automations do not need the assistant to have started.
            kept { runtime.onEditorReady() }
            refreshAutomations()
            runEngine()
        }
    }

    /** Said once for a connection; after that Talk only shows it. */
    @Volatile
    private var microphoneSaid = false

    /**
     * The engine's clock. In a car session it wakes every [tickMs] and steps only while an approved, unpaused rule
     * exists. One step is still taken when the last active rule goes inactive and when the session ends, so every
     * trigger is reset exactly as continuous ticking reset it, and a rule about the car leaving runs. With no session
     * (`OffTrip`) the engine is stepped every [awayTickMs] while a rule about the time of day is on; otherwise it
     * is not stepped at all and this waits, without polling, for a car or such a rule. The first step of a session is at
     * once. Each action still rechecks the driving policy when it runs (`AutomationEngine.execute`); keeping the decision
     * fresh while a link is up is `CarCoordinator`'s 0.5 s refresh, not this.
     */
    private suspend fun runEngine() {
        var stepped = false
        while (currentCoroutineContext().isActive) {
            if (monitor.decision.value is DrivingDecision.OffTrip) {
                val watched = watchedAway.value
                if ((stepped || watched) && automationsLive()) {
                    kept { runAutomations() }
                    refreshAutomationsIfShown()
                }
                stepped = false
                val change = combine(monitor.decision, watchedAway) { d, w -> d !is DrivingDecision.OffTrip || w != watched }
                if (watched) withTimeoutOrNull(awayTickMs) { change.first { it } } else change.first { it }
                continue
            }
            // A simulated drive must not carry out real automations (unless the developer chose so).
            if (automationsLive()) {
                if (engine.rules().any { it.isActive }) {
                    kept { runAutomations() }
                    stepped = true
                } else if (stepped) {
                    kept { engine.step() }
                    stepped = false
                }
            }
            delay(tickMs)
        }
    }

    /** One look at every trigger. What fired runs at once and is told on its display. */
    private suspend fun runAutomations() {
        for (run in engine.step().pending) lines.tell(run, engine.rule(run.key.ruleId)) { engine.execute(run) }
    }

    /** A button beside the line about an automation that ran. */
    fun onRanPress(id: Long, what: RanPress) = lines.press(id, what)

    fun onRanVisible(id: Long, visible: Boolean) = lines.visible(id, visible)

    /** Rail Talk, the car's voice key, or the Talk sheet: opens Talk on [surface] and starts listening if it can. */
    fun openTalk(surface: TalkSurfaceKind) {
        askFrom(surface)
        opened.value = surface
        runtime.onTalkIntent(TalkIntent.Talk)
    }

    /** Opens Talk on the phone with [words] in its text field, or only with what can be said. It doesn't listen until somebody presses Talk. */
    fun writeTalk(words: String) {
        askFrom(TalkSurfaceKind.PHONE)
        opened.value = TalkSurfaceKind.PHONE
        runtime.onTalkIntent(TalkIntent.Write(words))
    }

    /** A lock or trust change also clears closed questions and the last spoken answer. */
    fun endPrivateTalk(surface: TalkSurfaceKind) {
        if (opened.value == surface || opened.value == null && asked == surface) {
            ready.value = null
            opened.value = null
            runtime.onTalkIntent(TalkIntent.End)
        }
    }

    /**
     * The way Talk is closed: its Close control, Back on the phone, the car's Back key, the car surface going away.
     * Close is Stop: the running turn is cancelled, a spoken reply stops, capture is released, the conversation stays. A
     * question that waits may be resumed on the same display.
     * Talk is marked closed first, so from then on nothing can open the microphone ([captureAllowed]).
     */
    fun closeTalk() {
        opened.value = null
        runtime.onTalkIntent(TalkIntent.Close)
    }

    /** Talk closes by itself, because what was asked is done: as [closeTalk], but a recording says that nobody pressed anything. */
    fun restTalk() {
        opened.value = null
        runtime.onTalkIntent(TalkIntent.Rest)
    }

    /** How many Talk hosts of each surface are attached and on screen. */
    private val onScreen = MutableStateFlow<Map<TalkSurfaceKind, Int>>(emptyMap())

    /**
     * A Talk host for [surface] came on screen or went off it: the phone's activity started or stopped (rotation,
     * recreation, the app sent to the background), the car started or stopped showing Autobahn's picture. Going off
     * screen while Talk is open there releases capture (the turn and the conversation stay; Talk stays open), and
     * coming back reopens nothing: listening needs a new Talk.
     */
    fun onSurfaceShown(surface: TalkSurfaceKind, shown: Boolean) {
        val now =
            onScreen.updateAndGet { m -> m + (surface to ((m[surface] ?: 0) + if (shown) 1 else -1).coerceAtLeast(0)) }
        if (!shown && (now[surface] ?: 0) == 0 && opened.value == surface) runtime.onTalkHidden()
    }

    /** Whether [surface] can show Talk now. The car's can a little after its picture is up. */
    internal fun isOnScreen(surface: TalkSurfaceKind): Boolean = (onScreen.value[surface] ?: 0) > 0

    /** Capture may open only while Talk is open on a surface that is on screen, so its indicator can be seen. */
    private fun captureAllowed(): Boolean = opened.value?.let(::isOnScreen) == true

    fun onTalkIntent(intent: TalkIntent) {
        runtime.onTalkIntent(intent)
    }

    /** Something else of the app's listens or speaks next: returns once Talk does neither ([AssistantRuntime.quiet]). */
    suspend fun quiet() = runtime.quiet()

    /** A pane tap by the person on that display: the assistant's selection follows it there. */
    fun onPaneTapped(pane: PaneId, display: TalkSurfaceKind = TalkSurfaceKind.PHONE) {
        tapped[display] = pane
        if (display == asked) runtime.onPaneTapped(pane)
    }

    /** A touch inside an app pane: the assistant stops controlling it, and its selection stays as it was. */
    fun onManualTakeover(pane: PaneId, display: TalkSurfaceKind = TalkSurfaceKind.PHONE) {
        if (display == asked) runtime.onManualTakeover(pane)
    }

    fun onCarDisconnected() = runtime.onDisconnect()

    /** The session is over and the car's layout with it. */
    fun onCarGone() {
        microphoneSaid = false
        tapped.remove(TalkSurfaceKind.CAR)
        askFrom(TalkSurfaceKind.PHONE)
    }

    /** Reconnect reopens nothing: the microphone stays closed until the next Talk. */
    fun onCarReconnected() = runtime.onReconnect()

    /** Rebuilds the page's state on the engine's worker (the engine is not thread-safe; this may be called from any thread). */
    fun refreshAutomations() {
        editorScope.launch { automationsUi.value = automationModel.snapshot(pageState()) }
    }

    fun onAutomationIntent(intent: AutomationIntent) {
        editorScope.launch {
            automationsUi.value = automationModel.onIntent(intent, pageState())
        }
    }

    /** A run without a car changes what the page says about its rule; in a car the page is opened anew. */
    private fun refreshAutomationsIfShown() {
        if (automationsUi.subscriptionCount.value > 0) automationsUi.value = automationModel.snapshot(pageState())
    }

    /** The page's state with what was found when the files were read. */
    private fun pageState() =
        automationsUi.value.copy(loading = false, rulesFile = ruleLoad.problem, runHistory = ledgerProblem)
}

sealed interface AutomationIntent {
    /** The switch of a rule that is off. [fingerprint] is of the preview beside it, and only that is turned on. */
    data class TurnOn(val id: String, val fingerprint: String) : AutomationIntent

    data class Pause(val id: String) : AutomationIntent

    data class Delete(val id: String) : AutomationIntent

    /** Opens the editor on a new automation, prefilled from [template]. */
    data class New(val template: RuleDraft = RuleDraft()) : AutomationIntent

    data class Edit(val id: String) : AutomationIntent

    data class ChangeDraft(val draft: RuleDraft) : AutomationIntent

    /** Stores what the editor shows and turns it on, exactly as it is with [fingerprint]. */
    data class SaveDraft(val fingerprint: String) : AutomationIntent

    data object DiscardDraft : AutomationIntent

    /** Deletes an automation that this version can't use. */
    data class Forget(val rule: UnusableRule) : AutomationIntent

    /** Retry after a pause or delete that is in effect but was not saved: store the rules as they are now. */
    data object SaveAgain : AutomationIntent
}
