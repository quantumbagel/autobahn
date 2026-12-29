// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.app.InternalProblems
import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.RecoveryAction
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.panes.AppDisplay
import dev.quantumbagel.autobahn.panes.AppPaneControl
import dev.quantumbagel.autobahn.panes.AppPaneTracker
import dev.quantumbagel.autobahn.panes.PaneReport
import dev.quantumbagel.autobahn.core.edit.DisplayScreens
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.edit.Stage
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.screen.changedFrom
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.drive.EditGate
import dev.quantumbagel.autobahn.drive.InteractionPolicy
import dev.quantumbagel.autobahn.drive.vehicleDrivingCheck
import dev.quantumbagel.autobahn.prefs.AppPrefs
import dev.quantumbagel.autobahn.render.RenderModelMapper
import dev.quantumbagel.autobahn.talk.OutcomeReports
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import java.io.IOException
import java.util.UUID
import kotlin.math.floor

/**
 * Home's state holder: one immutable state per display out ([state] for the phone, [carState] for the car), [HomeIntent]s
 * in. It owns no layout logic: every change becomes an `EditRequest` to the `:core` [ScreenEditor] of the display it is
 * for and the result is rendered; taps on tiles go through `:core`'s [HeadlessDashboard]. [interactions] checks human
 * requests against the device's one [monitor] and preference.
 *
 * **Two displays.** The phone and the connected car have a current layout each ([DisplayScreens]), and a sheet, edit mode
 * and notice each. An intent is about the display it came from ([OnDisplay] for the car's). Two things on the phone are
 * about the car's layout all the same: edit mode while it arranges for the connected car, and [ForCar].
 *
 * Startup order ([start]): read the saved screens from [openStore] and publish them, then start
 * [optionalServices]. Nothing optional, no vehicle data and no provider is on that path.
 *
 * The editors are not thread-safe, so every intent is handled in order on [worker] (one thread at a time).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeController(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val io: CoroutineDispatcher,
    private val openStore: () -> OpenedStore,
    private val registry: TileRegistry,
    private val compat: CompatProfiles,
    private val monitor: DrivingMonitor,
    private val prefs: AppPrefs,
    private val clock: Clock,
    private val capability: CapabilityCheck,
    private val launchable: LaunchableApps,
    initialProfile: DisplayProfile,
    private val defaults: () -> ScreenDocument = { DefaultScreens.builtIn() },
    private val optionalServices: List<OptionalService> = emptyList(),
    newRequestId: () -> String = { UUID.randomUUID().toString() },
    /** The connected car's picture at this moment, or null. Asked again for every edit the phone makes for it. */
    private val carDisplay: () -> DisplayProfile? = { null },
    /** The displays of the cars that have connected before: Home says when a layout gets too small for one. */
    private val knownCarDisplays: () -> List<DisplayProfile> = { emptyList() },
    /** True while a simulated drive or the debug bench feeds [monitor], so Home can say so. */
    private val simulated: StateFlow<Boolean> = MutableStateFlow(false),
    /** Real app panes between `:core`'s pane runtime and `:windows`; confined to [worker] like the editor. */
    private val appPanes: AppPaneTracker = AppPaneTracker(clock),
    /** Back and focus into a composed app pane. */
    private val appControl: AppPaneControl = AppPaneControl.NONE,
    internal val interactions: InteractionPolicy = InteractionPolicy({ monitor }),
    /** Something Home does for as long as it runs failed; it goes on. Null: only the person is told. */
    private val failed: ((Throwable) -> Unit)? = null,
) {
    /**
     * The assistant's side of the rail: Talk opens it (with [onCar] when the press came from the car's display), and
     * pane taps update its selection. Without a hook Talk shows the "Assistant is off" sheet.
     */
    interface TalkHook {
        fun talk(onCar: Boolean)

        /** [pane] is a window of the layout on the car ([onCar]) or on the phone; the two use the same ids. */
        fun paneTapped(pane: PaneId, onCar: Boolean) {}

        /** The person touched an app pane: automated control of it stops, the selection stays. */
        fun manualTakeover(pane: PaneId, onCar: Boolean) {}

        /**
         * Back or Home on the rail while Talk may be open on that surface ([onCar]: the car display): closes it and
         * says whether it was open. Closing releases the microphone, as Talk's own Close does.
         */
        fun close(onCar: Boolean): Boolean = false
    }

    @Volatile
    var talkHook: TalkHook? = null

    /** The car's display while an intent from it is handled (see [OnDisplay]); null for the phone. */
    private var fromDisplay: DisplayProfile? = null

    /**
     * True while an intent that came from the car's display is handled ([OnDisplay]). A sheet or edit mode opened then
     * belongs to the car display and is drawn only there; one opened from the phone is drawn only on the phone. (Not
     * the same as [fromDisplay], which is also set while the phone arranges for a car preset.)
     */
    @Volatile
    var fromCar = false
        private set
    private val translator = IntentTranslator(newRequestId)
    private val nextRequestId = newRequestId
    private val intents = Channel<HomeIntent>(Channel.UNLIMITED)
    private val effectFlow = MutableSharedFlow<HomeEffect>(extraBufferCapacity = 8)
    private val phoneUi = MutableStateFlow(HomeUiState(profile = initialProfile))
    private val carUi = MutableStateFlow(HomeUiState(profile = initialProfile))
    private val runningApps = MutableStateFlow<Map<Int, Int>>(emptyMap())

    /** The display the person is at: what an intent opens, closes and says belongs there. */
    private val here: MutableStateFlow<HomeUiState> get() = if (fromCar) carUi else phoneUi

    /** What both displays show alike. */
    private inline fun everywhere(change: (HomeUiState) -> HomeUiState) {
        phoneUi.update(change)
        carUi.update(change)
    }

    /** The connected car's display and its own current layout. */
    private class CarScreen(val key: String, var display: DisplayProfile, val editor: ScreenEditor, val followed: Job)

    private var car: CarScreen? = null
    private val solver = LayoutSolver(compat)
    private lateinit var screens: DisplayScreens

    @Volatile
    private var profile: DisplayProfile = initialProfile

    /** This device's own display (or the forced preset), which every edit must fit even while another is planned on. */
    @Volatile
    private var deviceProfile: DisplayProfile = initialProfile

    /** What the phone's edit mode arranges for. Changed only by what the person does, never by the car ([arrangeFor]). */
    private var arrangeTarget: ArrangeTarget = ArrangeTarget.THIS_PHONE

    /** The connected car's display as it was when [ArrangeTarget.CONNECTED_CAR] was picked; null for other targets. */
    private var arrangeCar: DisplayProfile? = null
    private var started = false

    // Notices are made on the worker and, for an internal problem, on whatever thread failed.
    private val noticeIds = java.util.concurrent.atomic.AtomicLong()

    /** What the phone's Home draws. */
    val state: StateFlow<HomeUiState> = phoneUi.asStateFlow()

    /** What the car display draws. Its document is null while no car is connected. */
    val carState: StateFlow<HomeUiState> = carUi.asStateFlow()

    fun stateOn(onCar: Boolean): StateFlow<HomeUiState> = if (onCar) carState else state

    /** Every app that has a window in the layout of either display: its `:windows` id and attempt. */
    val apps: StateFlow<Map<Int, Int>> = runningApps.asStateFlow()

    val effects: SharedFlow<HomeEffect> = effectFlow.asSharedFlow()

    /**
     * `:core`'s editor of the phone's layout, once the saved screens are read. It is not thread-safe: use it only from
     * coroutines on [editorDispatcher] (the assistant and the automation engine do).
     */
    @Volatile
    var editor: ScreenEditor? = null
        private set

    /** The editor of the connected car's layout; null while there is none. The same rules as for [editor]. */
    @Volatile
    var carEditor: ScreenEditor? = null
        private set

    val editorDispatcher: CoroutineDispatcher get() = worker

    fun onIntent(intent: HomeIntent) {
        intents.trySend(intent)
    }

    /**
     * The headless path for another host: `:core`'s dashboard on the phone's live layout (temporary changes included),
     * hit-tested on [display]. A tap through it runs the same tile handlers and the same counter state as a tap on the phone.
     */
    fun headlessFor(display: DisplayProfile): HeadlessDashboard =
        HeadlessDashboard(checkNotNull(editor) { "Home is not ready" }, registry, display, compat)

    /** Idempotent. Publishes the saved layout first, then starts the optional services. */
    fun start() {
        if (started) return
        started = true
        scope.launch(worker) {
            val opened = openStore()
            val editor = editorOn(opened.store, { profile }, ::fitProfiles)
            this@HomeController.editor = editor
            screens = DisplayScreens(editor, opened.store, opened.cars, clock) { _, store, look ->
                editorOn(store, ::carProfile, { listOf(carProfile()) }, look)
            }
            everywhere { it.copy(ready = true) }
            phoneUi.update { it.copy(storeNotice = opened.problem?.let(::storeNotice)) }
            sync()
            // Beside the loop below: whatever fails here, input goes on.
            optionalServices.forEach { service -> guarded { service.start(scope) } }
            launchKept(report) { observeDriving() }
            // Every accepted edit, whoever submitted it (the assistant, an automation, a temporary preview), is
            // published by the editor itself; this collector runs on the same worker as the edits.
            launchKept(report) { editor.snapshots.collectKept { sync() } }
            for (intent in intents) {
                // One bad intent must not stop the loop: Home, the rail and Back keep working.
                try {
                    handle(shownEditor(), intent)
                } catch (e: IllegalArgumentException) {
                    notice(Notice(nextId(), NoticeKind.REJECTED_REQUEST, detail = e.message))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Handling an intent suspends nowhere, so this one leaked out of something it called.
                    ensureActive()
                    failed(e)
                } catch (e: IllegalStateException) {
                    notice(Notice(nextId(), NoticeKind.REJECTED_REQUEST, detail = e.message))
                } catch (e: Throwable) {
                    // Anything else (a platform call that threw, a class that is missing) must not end the loop either.
                    failed(e)
                }
            }
        }
    }

    private inline fun guarded(work: () -> Unit) = try {
        work()
    } catch (e: Exception) {
        failed(e)
    }

    private fun failed(e: Throwable) = failed?.invoke(e) ?: reportProblem(InternalProblems.kindOf(e))

    /** What runs beside the intent loop reports here and goes on. */
    private val report = CoroutineExceptionHandler { _, e -> failed(e) }

    private fun editorOn(
        store: ScreenStore, display: () -> DisplayProfile, fit: () -> List<DisplayProfile>, look: (() -> ThemeRef)? = null,
    ) = ScreenEditor(
        store = store,
        registry = registry,
        clock = clock,
        activeProfile = display,
        driving = vehicleDrivingCheck(monitor),
        capability = capability,
        fitProfiles = fit,
        compat = compat,
        defaults = defaults,
        look = look,
    )

    /** The display the car's layout is planned on: the one its intent came from, else the car's as it is now. */
    private fun carProfile(): DisplayProfile = fromDisplay ?: car?.display ?: opening ?: profile

    /** The display of the car whose layout is being opened. */
    private var opening: DisplayProfile? = null

    /** The layout on the display the intent being handled came from. */
    private fun shownEditor(): ScreenEditor =
        (if (fromCar || arrangeTarget == ArrangeTarget.CONNECTED_CAR) car?.editor else null) ?: checkNotNull(editor)

    private fun displayOf(editor: ScreenEditor): AppDisplay = AppDisplay.of(onCar = editor === car?.editor)

    private fun editorOf(on: AppDisplay): ScreenEditor? = if (on == AppDisplay.CAR) car?.editor else editor

    /**
     * Opens the layout of the car that connected, or goes on with it after a dropped link or a change of size. The phone's
     * is not touched. A car that never had a layout of its own starts with the saved one it is to open with, else with the
     * phone's where that fits its display.
     */
    private fun openCar(to: CarScreenIntent.Connected) {
        val open = car
        if (open != null && open.key == to.key) {
            open.display = to.display
            carUi.update { it.copy(profile = to.display) }
            return sync()
        }
        closeCar()
        val phone = checkNotNull(editor)
        val first = {
            val live = phone.live
            val saved = to.first.firstNotNullOfOrNull { name ->
                phone.namedScreenLayouts.firstOrNull { ScreenNames.same(it.name, name) }
            }
            when {
                saved != null && live.activeScreen?.let { ScreenNames.same(it, saved.name) } != true ->
                    live.copy(layout = saved.layout, activeScreen = saved.name)

                saved == null && phone.liveProblems(listOf(to.display)).any { it.code != ProblemCode.RAIL_CROWDED } ->
                    live.copy(layout = defaults().layout, activeScreen = null)

                else -> live
            }.let { doc ->
                // A tablet's rail may hold more than this one.
                val room = solver.solve(doc, to.display).rail.pinLimit
                doc.copy(rail = doc.rail.copy(shortcuts = doc.rail.shortcuts.take(room)))
            }
        }
        opening = to.display
        var failed: String? = null
        val editor = try {
            screens.open(to.key, to.mode, first = first)
        } catch (e: Exception) {
            // Without a layout the car display would stay empty: whatever is wrong with this car's, it gets one for now.
            failed = e.message ?: e.javaClass.simpleName
            if (e is IOException) screens.open(to.key, to.mode, kept = false, first = first) else {
                failed(e)
                screens.open(to.key, to.mode, kept = false) {
                    phone.live.copy(layout = defaults().layout, activeScreen = null)
                }
            }
        } finally {
            opening = null
        }
        carEditor = editor
        val followed = scope.launchKept(worker + report) { editor.snapshots.collectKept { sync() } }
        car = CarScreen(to.key, to.display, editor, followed)
        carUi.update { shared(it).copy(profile = to.display, carKey = to.key, sheetOnCar = true, editingOnCar = true) }
        val problem = failed?.let(StoreProblem::Unavailable)
            ?: screens.recovered(to.key)?.let { StoreProblem.Recovered("${it.problem}. Opened ${it.recoveredFrom} instead.") }
        if (problem != null) say(storeNotice(problem), onCar = true)
        sync()
    }

    /**
     * Day or night on one display alone, for an automation ([DisplayScreens.setMode]); what was refused, or null when it is
     * so. Call on [editorDispatcher].
     */
    fun setMode(onCar: Boolean, mode: ThemeMode, requestId: String): EditResult.Rejected? {
        val key = if (onCar) checkNotNull(car) { "no car is connected" }.key else null
        return screens.setMode(key, mode, requestId).also { sync() }
    }

    /** What a display has when nothing is open on it: only what both share. */
    private fun shared(ui: HomeUiState) = HomeUiState(
        profile = ui.profile, ready = ui.ready, savedScreens = ui.savedScreens, drive = ui.drive,
        pinCandidates = ui.pinCandidates, appInteraction = ui.appInteraction, appWindowsOn = ui.appWindowsOn,
        appsOnCar = ui.appsOnCar,
    )

    /** The car is gone. Its layout is kept for the next time as it was, and nothing on the phone changes. */
    private fun closeCar() {
        val open = car ?: return
        open.followed.cancel()
        // Even when its layout cannot be kept, a car that is gone draws nothing and takes no edits.
        guarded {
            // A drag the phone had not finished is not something to keep.
            if (arrangeTarget == ArrangeTarget.CONNECTED_CAR && open.editor.hasUnsavedChanges) {
                screens.submit(open.key, translator.request(EditIntent.Undo, open.editor.live.revision, EditSource.SYSTEM))
            }
            screens.close(open.key)
        }
        car = null
        carEditor = null
        closing.remove(AppDisplay.CAR)?.wait?.cancel()
        appPanes.clearFocus(AppDisplay.CAR)
        carUi.update(::shared)
        sync()
    }

    /**
     * Something failed that nobody caught (the application scope's handler calls this from any thread). [kind] is the
     * failure's class name only, never its message: the notice says that something failed and that Home keeps working.
     */
    fun reportProblem(kind: String) {
        val notice = Notice(nextId(), NoticeKind.INTERNAL_PROBLEM, detail = kind)
        everywhere { it.copy(notice = notice) }
    }

    /** Publishes the driving decision for the status text. It closes nothing and refuses nothing. */
    private suspend fun observeDriving() {
        combine(monitor.decision, simulated) { d, sim -> d to sim }.collectKept { (decision, sim) ->
            everywhere {
                it.copy(drive = DriveStatus(decision.restricted, decision.sentence, sim), appInteraction = true)
            }
        }
    }

    /** [editor] is the layout on the display [intent] came from ([shownEditor]). */
    private fun handle(editor: ScreenEditor, intent: HomeIntent) {
        val on = displayOf(editor)
        // Arranging for a car: the pane gestures and edits from the phone are planned on that car's display, exactly as
        // if they came from its screen. Rail taps are not geometry, and Talk from them must stay on the phone.
        val arrangeOn = arrangeProfile()
        if (arrangeOn != null && fromDisplay == null && (intent is EditIntent || intent is SurfaceIntent) &&
            intent !is SurfaceIntent.RailTapped && intent !is SurfaceIntent.RailLongPressed
        ) {
            if ((arrangesWindows(intent) || layoutGone()) && declineLostCar()) {
                // The end of a drag that is not kept: its preview must not be saved by Done later.
                if (intent == SurfaceIntent.DividerReleased && editor.hasUnsavedChanges) edit(editor, EditIntent.Undo, null)
                return
            }
            return withDisplay(arrangeOn) { handle(editor, intent) }
        }
        when (intent) {
            is OnDisplay -> {
                // The editor, the tap path and the drag scale all read [profile]; for this one intent it is the
                // display the intent came from. Intents are handled one at a time on [worker], so nothing else sees it.
                // A display change or another wrapper inside would leak past the restore, so those are refused.
                val inner = intent.intent
                if (inner is OnDisplay || inner is ShellIntent.ProfileChanged) return
                // What the phone arranges for is the phone's to choose.
                if (inner is ShellIntent.ArrangeFor || inner is ShellIntent.EditCar || inner is ForCar) return
                // Without its layout the car display draws nothing that could be touched.
                val shown = car ?: return
                fromCar = true
                try {
                    withDisplay(intent.display) { handle(shown.editor, inner) }
                } finally {
                    fromCar = false
                }
            }

            is ForCar -> {
                val shown = car ?: return declined(CAR_GONE)
                withDisplay(shown.display) { handle(shown.editor, intent.edit) }
            }

            is CarScreenIntent.Connected -> openCar(intent)
            CarScreenIntent.Gone -> closeCar()
            is CarScreenIntent.Forget -> if (car?.key != intent.key) screens.forget(intent.key)

            is ShellIntent.ArrangeFor -> if (state.value.editingOn(onCar = false)) {
                when {
                    intent.target != ArrangeTarget.CONNECTED_CAR -> arrangeFor(intent.target)
                    connectedCar() == null -> declined(CAR_GONE)
                    carUi.value.editing -> declined(EDITING_ON_CAR)
                    else -> arrangeFor(intent.target)
                }
                sync()
            }

            is ShellIntent.EditCar -> ifPermitted(Capability.DETAILED_LAYOUT_EDITING) {
                val car = connectedCar()
                when {
                    car == null -> declined(CAR_GONE)
                    !car.sameSize(intent.display) -> declined(CAR_CHANGED)
                    carUi.value.editing -> declined(EDITING_ON_CAR)
                    enterEdit() -> {
                        arrangeFor(ArrangeTarget.CONNECTED_CAR, car)
                        sync()
                    }
                }
            }

            is ShellIntent.OwnArrangement -> ifPermitted(Capability.DETAILED_LAYOUT_EDITING) {
                if (declineLostCar()) return
                val shape = (arrangeProfile() ?: deviceProfile).shape
                if (shape != DisplayShape.WIDE) {
                    val root = if (intent.own) editor.live.layout.storedArrangementFor(shape) else null
                    edit(editor, EditIntent.SetShapeArrangement(shape, root), NoticeKind.CHANGED)
                }
            }

            ShellIntent.Back -> back(editor)
            ShellIntent.ReturnHome -> home(editor, allowLauncher = false)

            is SurfaceIntent.AppPaneTouched -> {
                // Keyboard focus follows the touch; `:windows`' pane view sends the one focus request of the gesture
                // itself (a second one from here doubled every focus move and every declined-input report).
                appPanes.touched(intent.pane, on)
                publishFocus()
                talkHook?.manualTakeover(intent.pane, fromCar)
            }

            is SurfaceIntent.AppPaneButton -> when (intent.action) {
                AppPaneAction.OPEN_ON_PHONE -> appPanes.slots(on)[intent.pane]?.let {
                    ifPermitted(Capability.ARBITRARY_APP_INTERACTION, NoticeKind.LAUNCH_BLOCKED) {
                        if (appPanes.leftToPhone(intent.pane, on)) publishApps()
                        effectFlow.tryEmit(HomeEffect.LaunchApp(it.content.packageName, it.label))
                    }
                }

                AppPaneAction.INSTALL -> appPanes.slots(on)[intent.pane]?.let {
                    effectFlow.tryEmit(HomeEffect.InstallApp(it.content.packageName, it.label))
                }

                AppPaneAction.CHOOSE -> openSheet(Sheet.ContentPicker(intent.pane))

                // `:windows` asks the interaction gate for this Back too; a refusal comes back as a declined-input hint.
                AppPaneAction.BACK -> appPanes.slots(on)[intent.pane]?.let { appControl.back(it.number) }

                AppPaneAction.RETRY -> retryApp(editor, intent.pane)
            }

            is AppPaneIntent.Event -> {
                report(appPanes.onEvent(intent.event))
                publishApps()
            }

            // No new generation: `:windows` hands the same attempt from view to view and the app keeps its state.
            is AppPaneIntent.Host -> {
                everywhere { it.copy(appsOnCar = intent.onCar) }
                if (!declineLostCar()) publishArranging()
            }

            is AppPaneIntent.Notice -> when (val n = intent.notice) {
                is PaneNotice.Retrying -> appPanes.running(n.paneId)?.let { app ->
                    val retrying = Notice(nextId(), NoticeKind.PANE_RETRYING, subject = app.label, detail = n.reason)
                    for (display in AppDisplay.entries) {
                        if (appPanes.slots(display).values.any { it.number == n.paneId }) {
                            say(retrying, onCar = display == AppDisplay.CAR)
                        }
                    }
                }

                // Handovers, hand-backs and ignored misuse need no word from Home: the views say where the app is.
                else -> Unit
            }

            is AppPaneIntent.Mode -> {
                everywhere { it.copy(appWindowsOn = intent.on) }
                if (intent.on && appPanes.modeTurnedOn()) publishApps()
            }

            is AppPaneIntent.PhoneOpened -> appPanes.toRepair(intent.settled).forEach { (display, pane) ->
                val layout = editorOf(display) ?: return@forEach
                if (appPanes.hasFailed(pane, display)) retryApp(layout, pane)
                else if (appPanes.again(pane, display)) publishApps()
            }

            AppPaneIntent.PhoneLocked -> declined(UNLOCK_PHONE)

            // `:core` does not wait for a window nobody can see, so a retry of the minimized one would count as appeared
            // without the app ever starting. Restoring it reports the failure again, with a Retry that is waited for.
            is AppPaneIntent.Retry -> layoutOf(intent.requestId)?.let { layout ->
                if (layout.live.layout.isMinimized(intent.pane)) declined(RETRY_MINIMIZED)
                else retryFor(layout, intent.requestId, intent.pane)
            }

            is AppPaneIntent.Restore -> layoutOf(intent.requestId)?.let { layout ->
                val request = layout.restoreRequest(intent.requestId, nextRequestId(), EditSource.TOUCH) ?: return
                when (val r = screens.submit(carKeyOf(layout), request)) {
                    is EditResult.Rejected -> notice(RejectionPresenter.present(nextId(), r))
                    is EditResult.Committed -> notice(Notice(nextId(), NoticeKind.RESTORED))
                }
                sync()
            }

            is ShellIntent.ProfileChanged -> {
                profile = intent.profile
                deviceProfile = intent.profile
                phoneUi.update { it.copy(profile = intent.profile) }
                publishDisplayProblems()
                publishArranging()
            }

            ShellIntent.EnterEdit, is SurfaceIntent.WindowMenu -> ifPermitted(Capability.DETAILED_LAYOUT_EDITING) {
                if (enterEdit()) publishArranging()
            }

            ShellIntent.ExitEdit -> if (here.value.editing) exitEdit(editor)
            is ShellIntent.OpenSheet -> openSheet(intent.sheet)
            is ShellIntent.OpenApp -> {
                railAppTapped(
                    editor,
                    RailItem.App(dev.quantumbagel.autobahn.core.screen.Shortcut(intent.packageName, intent.label)),
                )
            }

            is ShellIntent.LaunchOnPhone -> launchOnPhone(intent.packageName, intent.label)

            ShellIntent.CloseSheet -> closeSheets()
            is ShellIntent.AppsChanged -> everywhere {
                if (it.pinCandidates == null) it else it.copy(pinCandidates = intent.apps)
            }

            is ShellIntent.DismissNotice -> here.update { s ->
                s.copy(
                    notice = s.notice?.takeIf { it.id != intent.id },
                    storeNotice = s.storeNotice?.takeIf { it.id != intent.id },
                )
            }

            is SurfaceIntent.RailTapped -> railTapped(editor, intent.item)
            is SurfaceIntent.RailLongPressed -> if (intent.item == RailItem.Home) railTapped(editor, RailItem.Talk)
            is SurfaceIntent.PaneTapped -> paneTapped(editor, intent)
            is SurfaceIntent.PaneLongPressed -> openSheet(Sheet.ContentPicker(intent.pane))
            is SurfaceIntent.PaneControl -> paneControl(editor, intent)
            // The drag is in the dp of the drawn split, which is the split the editor plans on: one solver resolves both.
            is SurfaceIntent.DividerDragged -> edit(editor, EditIntent.Resize(intent.divider, intent.deltaDp), null)

            SurfaceIntent.DividerReleased ->
                if (editor.hasUnsavedChanges) edit(editor, EditIntent.Save, NoticeKind.CHANGED)

            is SystemEdit -> {
                // Only a switch that leaves changes behind says so: their Undo has to be offered.
                val left = (intent.edit as? EditIntent.SwitchTo)?.let { leftBehind(editor) }
                val r = edit(
                    editor, intent.edit, success = NoticeKind.SWITCHED.takeIf { left != null }, subject(intent.edit),
                    source = EditSource.SYSTEM, announceRejection = false,
                )
                // Nobody asked for this switch just now, so without a word the car would simply show another layout.
                if (r is EditResult.Rejected && intent.edit is EditIntent.SwitchTo && r.stage != Stage.DRIVING) {
                    notice(Notice(nextId(), NoticeKind.SWITCH_REFUSED, subject(intent.edit), r.reason))
                }
                intent.onResult?.invoke(r)
            }

            is EditIntent -> {
                // The other display may have taken the name since the last frame. Only Update replaces a saved layout.
                if (intent is EditIntent.SaveAs && here.value.namedScreens.hasLayoutNamed(intent.name)) {
                    if (here.value.sheet == Sheet.Screens) openSheet(Sheet.SaveAs)
                    return
                }
                if (intent is EditIntent.ChooseContent && appPanes.isRetry(intent.pane, intent.content, on)) {
                    // The same app again in a window where it failed: nothing to change, so try it again.
                    closeSheets()
                    return retryApp(editor, intent.pane)
                }
                val windowsBefore = editor.live.layout.panes.map { it.id }.toSet()
                val result = edit(editor, intent, successKind(intent), subject(intent))
                val finishSheet = when (intent) {
                    is EditIntent.Pin -> here.value.sheet != Sheet.PinPicker
                    is EditIntent.ChooseContent, is EditIntent.UseLayout, is EditIntent.RestorePane, is EditIntent.SaveAs -> true
                    else -> false
                }
                if (finishSheet && result is EditResult.Committed) closeSheets()
                // A new window is empty: go straight on to choosing what it shows.
                if (intent == EditIntent.AddWindow && result is EditResult.Committed) {
                    editor.live.layout.panes.firstOrNull { it.id !in windowsBefore }
                        ?.let { openSheet(Sheet.ContentPicker(it.id)) }
                }
            }
        }
    }

    /** One step out: the sheet, else a swap in progress, else edit mode, else full screen; otherwise nothing. */
    private fun back(editor: ScreenEditor) {
        // Talk is the topmost thing on its surface: Back closes it first.
        if (talkHook?.close(fromCar) == true) return
        val s = here.value
        val focusedApp = s.focusedApp?.let { s.appPanes[it] }
        when {
            s.sheetParents.isNotEmpty() -> openSheet(s.sheetParents.last(), s.sheetParents.dropLast(1))
            s.sheet != null -> closeSheets()
            // The app in the focused pane gets Back first (it decides what Back means inside itself).
            focusedApp != null && !s.editing && s.swapSource == null -> appControl.back(focusedApp.number)
            s.swapSource != null && s.editing -> here.update { it.copy(swapSource = null) }
            s.editing -> exitEdit(editor)
            editor.live.fullscreen != null -> edit(editor, EditIntent.ExitFullscreen, null)
        }
    }

    private fun successKind(intent: EditIntent): NoticeKind? = when (intent) {
        is EditIntent.ChooseContent, is EditIntent.SwapPanes, is EditIntent.ClosePane, is EditIntent.Pin,
        is EditIntent.Unpin, is EditIntent.SetDock, EditIntent.UseDefaultDock, EditIntent.AddWindow,
        is EditIntent.DockPane, is EditIntent.MinimizePane, is EditIntent.RestorePane, is EditIntent.MoveDivider,
        is EditIntent.BalanceDivider -> NoticeKind.CHANGED

        // You see these happen, and the edge has their Undo.
        is EditIntent.Arrange, is EditIntent.VisitSet, is EditIntent.NewSet, is EditIntent.CloseSet, is EditIntent.MoveSet,
        is EditIntent.CloseApp, is EditIntent.TakeBack -> null

        is EditIntent.SetShapeArrangement -> NoticeKind.CHANGED
        is EditIntent.UseLayout -> NoticeKind.CHANGED.takeIf { intent.announce }
        is EditIntent.RenameScreen -> NoticeKind.RENAMED
        is EditIntent.DeleteScreen -> NoticeKind.DELETED

        EditIntent.Undo -> NoticeKind.UNDONE
        EditIntent.Save -> NoticeKind.SAVED
        is EditIntent.SaveAs -> NoticeKind.SAVED_AS
        is EditIntent.SwitchTo -> NoticeKind.SWITCHED
        is EditIntent.UpdateScreen -> NoticeKind.UPDATED
        is EditIntent.RevertScreen -> NoticeKind.REVERTED
        is EditIntent.RestoreSaved -> NoticeKind.UNDONE
        EditIntent.Reset -> NoticeKind.RESET
        is EditIntent.Fullscreen, EditIntent.ExitFullscreen, is EditIntent.SetTheme, is EditIntent.Resize -> null
    }

    private fun subject(intent: EditIntent): String? = when (intent) {
        is EditIntent.SaveAs -> intent.name.trim()
        is EditIntent.SwitchTo -> intent.name.trim()
        is EditIntent.UpdateScreen -> intent.name
        is EditIntent.RevertScreen -> intent.name
        is EditIntent.RenameScreen -> intent.to.trim()
        is EditIntent.DeleteScreen -> intent.name.trim()
        else -> null
    }

    /** What a switch away from the live layout loses ([Notice.left]); null when a saved layout has all of it. */
    private fun leftBehind(editor: ScreenEditor): String? {
        val live = editor.live
        val saved = editor.namedScreenLayouts
        if (saved.any { it.layout.restored() == live.layout.restored() }) return null
        return live.changedFrom(saved)?.name.orEmpty()
    }

    private fun home(editor: ScreenEditor, allowLauncher: Boolean) {
        clearFocus()
        val s = here.value
        val talkClosed = talkHook?.close(fromCar) == true
        val sheetHere = s.sheet != null
        val editingHere = s.editing
        val fullscreen = editor.live.fullscreen != null
        if (sheetHere) closeSheets()
        if (editingHere) exitEdit(editor)
        if (fullscreen) edit(editor, EditIntent.ExitFullscreen, null)
        if (allowLauncher && !talkClosed && !sheetHere && !editingHere && !fullscreen) openSheet(Sheet.HomeMenu)
    }

    private fun railTapped(editor: ScreenEditor, item: RailItem) {
        when (item) {
            RailItem.Home -> home(editor, allowLauncher = true)

            // The rail's Back is the same one step as the phone's Back and the car's BACK key.
            RailItem.Back -> back(editor)

            RailItem.Talk -> {
                val hook = talkHook
                if (hook == null) {
                    openSheet(Sheet.AssistantOff)
                } else {
                    // Talk takes the place of a sheet open on the same display: never two panels over each other.
                    closeSheets()
                    hook.talk(fromCar)
                }
            }

            is RailItem.App ->
                if (here.value.editing) {
                    if (!layoutGone() || !declineLostCar()) edit(editor, EditIntent.Unpin(item.id), NoticeKind.CHANGED)
                } else {
                    railAppTapped(editor, item)
                }
        }
    }

    /**
     * A pinned app, outside edit mode. It opens where the person is looking:
     *  - in the minimized window: that window is restored;
     *  - already in a window: that window fills the screen (and a second tap puts the layout back);
     *  - apps can run in windows: the layout is shown as a map to choose the window it opens in;
     *  - otherwise on the phone it opens as its own app, and on the car display it asks first, because the app would
     *    open on the phone and not on the display being touched.
     * Each step asks the driving policy again when it acts.
     */
    private fun railAppTapped(editor: ScreenEditor, item: RailItem.App) {
        val pkg = item.shortcut.packageName
        val label = RenderModelMapper.railLabel(item)
        val live = editor.live
        val window = live.layout.panes.firstOrNull { p ->
            (p.content as? PaneContent.App)?.let { it.packageName == pkg && it.mode == HostingMode.EMBEDDED } == true
        }?.id
        when {
            window != null -> ifPermitted(Capability.ARBITRARY_APP_INTERACTION, NoticeKind.LAUNCH_BLOCKED) {
                closeSheets()
                when {
                    live.layout.isMinimized(window) -> edit(editor, EditIntent.RestorePane(window), NoticeKind.CHANGED)
                    appPanes.hasFailed(window, displayOf(editor)) -> retryApp(editor, window)
                    window == live.fullscreen -> edit(editor, EditIntent.ExitFullscreen, null)
                    else -> edit(editor, EditIntent.Fullscreen(window), null)
                }
            }

            // Even with one window, replacing it and opening a temporary window are different choices.
            here.value.appWindowsOn -> openSheet(Sheet.PlaceApp(pkg, label))

            fromCar -> openSheet(Sheet.OpenOnPhone(pkg, label))

            else -> launchOnPhone(pkg, label)
        }
    }

    /** Opening another app is arbitrary app interaction, checked again at launch. */
    private fun launchOnPhone(packageName: String, label: String) {
        ifPermitted(Capability.ARBITRARY_APP_INTERACTION, NoticeKind.LAUNCH_BLOCKED) {
            closeSheets()
            effectFlow.tryEmit(HomeEffect.LaunchApp(packageName, label))
        }
    }

    private fun paneTapped(editor: ScreenEditor, tap: SurfaceIntent.PaneTapped) {
        talkHook?.paneTapped(tap.pane, fromCar)
        clearFocus()
        val s = here.value
        val editingHere = s.editing
        val source = s.swapSource
        if (source != null) {
            here.update { it.copy(swapSource = null) }
            if (source != tap.pane) edit(editor, EditIntent.SwapPanes(source, tap.pane), NoticeKind.CHANGED)
            return
        }
        if (editingHere) {
            openSheet(Sheet.ContentPicker(tap.pane))
            return
        }
        val result = tapThroughCore(editor, tap)
        if (result is TapResult.OtherPane && result.content == PaneContent.Empty) {
            openSheet(Sheet.ContentPicker(result.pane))
        }
    }

    /** The tap at its exact display pixel, through `:core`'s hit-testing and the tile's own tap handler. */
    private fun tapThroughCore(editor: ScreenEditor, tap: SurfaceIntent.PaneTapped): TapResult {
        val display = profile
        val headless = HeadlessDashboard(editor, registry, display, compat)
        val slot = headless.layout().pane(tap.pane) ?: return TapResult.Outside
        val density = display.density
        val px = slot.boundsPx
        val x = floor((slot.boundsDp.x + tap.xDp) * density).toInt().coerceIn(px.left, maxOf(px.left, px.right - 1))
        val y = floor((slot.boundsDp.y + tap.yDp) * density).toInt().coerceIn(px.top, maxOf(px.top, px.bottom - 1))
        return headless.tap(x, y)
    }

    private fun paneControl(editor: ScreenEditor, control: SurfaceIntent.PaneControl) {
        when (control.action) {
            PaneAction.REPLACE -> openSheet(Sheet.ContentPicker(control.pane))
            PaneAction.SETTINGS -> openSheet(Sheet.TileSettings(control.pane))
            PaneAction.SWAP -> ifPermitted(Capability.DETAILED_LAYOUT_EDITING) {
                here.update { it.copy(swapSource = control.pane) }
            }

            PaneAction.FULLSCREEN -> edit(editor, EditIntent.Fullscreen(control.pane), null)
            PaneAction.RESTORE -> edit(editor, EditIntent.ExitFullscreen, null)
            PaneAction.CLOSE -> edit(editor, EditIntent.ClosePane(control.pane), NoticeKind.CHANGED)
        }
    }

    private fun closeSheets() = here.update { it.withoutSheets() }

    private fun openSheet(sheet: Sheet, parents: List<Sheet> = here.value.parentsFor(sheet)) {
        val needs = when (sheet) {
            is Sheet.ContentPicker, is Sheet.PickerApps, is Sheet.TileSettings, Sheet.PinPicker, is Sheet.PlaceApp,
            Sheet.EditingFor, Sheet.EditTools -> Capability.DETAILED_LAYOUT_EDITING

            is Sheet.OpenOnPhone, Sheet.RecentApps, is Sheet.WindowOptions -> Capability.ARBITRARY_APP_INTERACTION
            Sheet.SaveAs, is Sheet.RenameLayout, Sheet.Destination -> Capability.TEXT_ENTRY
            else -> null
        }
        if (needs != null) {
            val blocked = if (sheet is Sheet.OpenOnPhone) NoticeKind.LAUNCH_BLOCKED else NoticeKind.EDITING_BLOCKED
            ifPermitted(needs, blocked) { showSheet(sheet, parents) }
        } else {
            showSheet(sheet, parents)
        }
    }

    private fun showSheet(sheet: Sheet, parents: List<Sheet>) {
        here.update { it.copy(sheet = sheet, sheetParents = parents, sheetOnCar = fromCar) }
        val listsApps = sheet == Sheet.PinPicker || sheet is Sheet.ContentPicker || sheet is Sheet.PickerApps ||
            sheet == Sheet.HomeMenu
        if (listsApps && here.value.pinCandidates == null) listApps()
    }

    private fun listApps() {
        scope.launch(io) {
            val apps = runCatching { launchable.list() }.getOrDefault(emptyList())
            everywhere { s -> s.copy(pinCandidates = apps.sortedBy { it.label.lowercase() }) }
        }
    }

    /** Edit mode on the display this intent came from. The car's waits while the phone is arranging the car's layout. */
    private fun enterEdit(): Boolean {
        if (fromCar && phoneUi.value.editing && arrangeTarget == ArrangeTarget.CONNECTED_CAR) {
            declined(EDITING_ON_PHONE)
            return false
        }
        here.update { it.withoutSheets().copy(editing = true, editingOnCar = fromCar) }
        return true
    }

    private fun exitEdit(editor: ScreenEditor) {
        if (editor.hasUnsavedChanges) edit(editor, EditIntent.Save, NoticeKind.CHANGED)
        if (!fromCar) arrangeFor(ArrangeTarget.THIS_PHONE)
        here.update { it.copy(editing = false, swapSource = null, arranging = Arranging()) }
        sync()
    }

    /** Runs [block] with [display] as the display edits are planned, hit-tested and scaled on. */
    private inline fun withDisplay(display: DisplayProfile, block: () -> Unit) {
        // Intents are handled one at a time on [worker], so nothing else sees the temporary profile.
        val phone = profile
        val from = fromDisplay
        profile = display
        fromDisplay = display
        try {
            block()
        } finally {
            profile = phone
            fromDisplay = from
        }
    }

    /** The connected car's picture as it is now, once its layout is open. */
    private fun connectedCar(): DisplayProfile? = carDisplay()?.takeIf { car != null }

    private fun arrangeFor(target: ArrangeTarget, car: DisplayProfile? = connectedCar()) {
        arrangeTarget = target
        arrangeCar = car.takeIf { target == ArrangeTarget.CONNECTED_CAR }
    }

    /** Whether [intent] is about windows where they are on the display it was made on, not about the layout as a whole. */
    private fun arrangesWindows(intent: HomeIntent): Boolean = when (intent) {
        is SurfaceIntent, is EditIntent.ChooseContent, is EditIntent.ClosePane, EditIntent.AddWindow,
        is EditIntent.Resize -> true

        else -> false
    }

    /**
     * True, with a notice, when the phone arranges for a car display that is gone or has another size now. What was done
     * on its picture is then dropped, also when it was already on its way; the target stays, so nothing that follows is
     * planned on this phone instead.
     */
    private fun declineLostCar(): Boolean {
        val picked = arrangeCar?.takeIf { !fromCar } ?: return false
        val car = connectedCar()
        if (car != null && car.sameSize(picked)) return false
        declined(if (car == null) CAR_GONE else CAR_CHANGED)
        publishArranging()
        return true
    }

    /** The phone arranges the layout of a car that has gone, and the layout with it: no edit can reach it. */
    private fun layoutGone(): Boolean = !fromCar && arrangeTarget == ArrangeTarget.CONNECTED_CAR && car == null

    private fun arrangeProfile(): DisplayProfile? = if (fromCar) null else when (arrangeTarget) {
        ArrangeTarget.THIS_PHONE -> null
        ArrangeTarget.CONNECTED_CAR -> arrangeCar
        ArrangeTarget.WIDE_CAR, ArrangeTarget.COMPACT_CAR -> CAR_TARGETS.getValue(arrangeTarget)
    }

    /** What [Arranging] says for the current target and the live screen. */
    private fun arranging(layout: ScreenLayout, editor: ScreenEditor?, before: Arranging): Arranging {
        val car = when (arrangeTarget) {
            ArrangeTarget.THIS_PHONE -> null
            ArrangeTarget.CONNECTED_CAR -> arrangeCar
            ArrangeTarget.WIDE_CAR, ArrangeTarget.COMPACT_CAR -> CAR_TARGETS.getValue(arrangeTarget)
        }
        val display = car ?: deviceProfile
        val shape = display.shape
        val own = when (shape) {
            DisplayShape.WIDE -> true
            DisplayShape.COMPACT_LANDSCAPE -> layout.compact != null
            DisplayShape.PORTRAIT -> layout.portrait != null
        }
        val sharesWith = when {
            own -> null
            shape == DisplayShape.PORTRAIT && layout.compact != null -> DisplayShape.COMPACT_LANDSCAPE
            else -> DisplayShape.WIDE
        }
        val problems = if (editor == null) before.problems else problemsOn(editor, display)
        return Arranging(arrangeTarget, car, shape, own, sharesWith, problems, connectedCar())
    }

    private fun publishArranging() {
        val editor = if (arrangeTarget == ArrangeTarget.CONNECTED_CAR) car?.editor else editor
        phoneUi.update { s ->
            // The layout of a car that went stays drawn as it was.
            val layout = (editor?.live ?: s.document)?.layout
            if (!s.editing || layout == null) s else s.copy(arranging = arranging(layout, editor, s.arranging))
        }
    }

    private inline fun ifPermitted(
        capability: Capability,
        blocked: NoticeKind = NoticeKind.EDITING_BLOCKED,
        then: () -> Unit,
    ) {
        when (val gate = interactions.check(capability)) {
            EditGate.Open -> then()
            is EditGate.Closed -> notice(Notice(nextId(), blocked, detail = gate.message))
        }
    }

    /** Submits one request and renders the result: the new layout, or the stage's reason. */
    private fun edit(
        editor: ScreenEditor,
        intent: EditIntent,
        success: NoticeKind?,
        subject: String? = null,
        source: EditSource = EditSource.TOUCH,
        announceRejection: Boolean = true,
    ): EditResult {
        val tightBefore = if (success == null) TooSmall() else tooSmallOn(editor)
        val left = if (intent is EditIntent.SwitchTo) leftBehind(editor) else null
        val replaced = (intent as? EditIntent.UpdateScreen)?.let { update ->
            editor.namedScreenLayouts.firstOrNull { ScreenNames.same(it.name, update.name) }
        }
        val car = carKeyOf(editor)
        val before = editor.live
        val result = screens.submit(car, translator.request(intent, before.revision, source))
        if (result is EditResult.Committed) offerUndo(editor, intent, before)
        when (result) {
            is EditResult.Rejected -> if (announceRejection) {
                // A drag produces many requests; say a repeated reason once (the same kind with the same sentence).
                val n = RejectionPresenter.present(nextId(), result)
                val last = here.value.notice
                if (last?.kind != n.kind || last.detail != n.detail) notice(n)
            }

            is EditResult.Committed -> {
                // Own tiles and shortcut placeholders are drawn by this process in the same frame as the layout; they
                // cannot fail to attach, and no host would ever report them.
                result.affectedPanes.filter { OutcomeReports.drawnHere(editor.live.layout.content(it)) }
                    .forEach { editor.report(result.requestId, it, PaneObservation.Appeared) }
                // App panes appear only when `:windows` shows their app: the outcome waits for the pane's reports.
                if (awaitAppPanes(editor, result.requestId, result.affectedPanes)) watchOutcome(
                    editor,
                    result.requestId
                )
                if (success != null) {
                    val undo = replaced?.let { EditIntent.RestoreSaved(it.name, it.layout) } ?: EditIntent.Undo
                    val tight = tooSmallOn(editor)
                    notice(
                        Notice(
                            nextId(), success, subject, offerUndo = success.undoable && screens.undoAvailable(car),
                            tooSmallOn = tight.presets - tightBefore.presets,
                            tooSmallFor = (tight.cars - tightBefore.cars).firstOrNull(),
                            // Said on the phone about the car's layout, Undo is about that layout too.
                            undo = if (car != null && !fromCar) ForCar(undo) else undo,
                            left = left,
                            revision = editor.live.revision,
                        ),
                    )
                }
            }
        }
        sync()
        return result
    }

    /** What was closed on a display and goes on out of sight, and the wait for the end of its Undo. */
    private class Closing(val panes: List<Pane>, val wait: Job)

    private val closing = HashMap<AppDisplay, Closing>()

    /**
     * The edge offers Undo for what has opened, closed or changed place, for a few seconds. An app that was closed is kept until then, so
     * that it comes back as it was.
     */
    private fun offerUndo(editor: ScreenEditor, intent: EditIntent, before: ScreenDocument) {
        val on = displayOf(editor)
        val now = editor.live
        closing.remove(on)?.wait?.cancel()
        val changed = intent is ArrangeIntent && intent !is EditIntent.TakeBack && intent !is EditIntent.VisitSet &&
                before.allSets.map { it.id to it.layout.arrangementFor(profile.shape).places() } !=
                now.allSets.map { it.id to it.layout.arrangementFor(profile.shape).places() }
        val offer = if (changed) UndoOffer(before.revision, now.revision) else null
        (if (on == AppDisplay.CAR) carUi else phoneUi).update { it.copy(offer = offer) }
        if (offer == null) return
        val open = now.openPanes.map { it.id }.toSet()
        closing[on] = Closing(before.openPanes.filter { it.id !in open }, scope.launch(worker) {
            delay(UNDO_MILLIS)
            closing.remove(on)
            (if (on == AppDisplay.CAR) carUi else phoneUi).update { it.copy(offer = null) }
            sync()
        })
    }

    /** Which window is where, whatever its size. */
    private fun LayoutNode.places(): Any = when (this) {
        is LayoutNode.Leaf -> pane
        is LayoutNode.Split -> axis to children.map { it.places() }
    }

    private fun carKeyOf(editor: ScreenEditor): String? = car?.takeIf { it.editor === editor }?.key

    /** The layout the edit [requestId] was made in. */
    private fun layoutOf(requestId: String): ScreenEditor? =
        listOfNotNull(editor, car?.editor).firstOrNull { it.outcome(requestId) != null }

    private fun report(reports: List<PaneReport>) =
        reports.forEach { editorOf(it.on)?.report(it.requestId, it.pane, it.observation) }

    /**
     * App panes among [panes] that [requestId] put on screen are reported for it as `:windows` shows them (the
     * assistant's outcome watcher calls this too). Returns whether there were any. Call on the editor's worker. A window
     * whose app cannot run here says so itself, so it has appeared and there is nothing to wait for.
     */
    fun awaitAppPanes(editor: ScreenEditor, requestId: String, panes: Collection<PaneId>): Boolean {
        val (apps, kept) = panes
            .filter { (editor.live.layout.content(it) as? PaneContent.App)?.mode == HostingMode.EMBEDDED }
            .partition { capability.check(editor.live.layout.content(it)!!) == CapabilityVerdict.Supported }
        kept.forEach { editor.report(requestId, it, PaneObservation.Appeared) }
        if (apps.isEmpty()) return false
        sync()
        report(appPanes.awaiting(requestId, apps, displayOf(editor)))
        return true
    }

    /** Saved, but an app did not appear: say so, with Retry and Restore. */
    private fun watchOutcome(editor: ScreenEditor, requestId: String) {
        val onCar = fromCar
        scope.launch(worker) {
            val outcome = editor.awaitOutcome(requestId) as? EditOutcome.PaneFailed ?: return@launch
            val failure = outcome.failures.firstOrNull() ?: return@launch
            val slot = appPanes.slots(displayOf(editor))[failure.pane]
            val canRestore = outcome.actions.any { it is RecoveryAction.Restore }
            say(
                Notice(
                    nextId(), NoticeKind.PANE_FAILED, subject = slot?.label, detail = failure.reason,
                    recovery = PaneRecovery(requestId, failure.pane, canRestore, slot?.failure),
                ),
                onCar,
            )
        }
    }

    /** Try again for the edit [requestId] that put the app in [pane]: its outcome is awaited once more. */
    private fun retryFor(editor: ScreenEditor, requestId: String, pane: PaneId): Boolean {
        if (editor.retry(requestId, pane) == null) return false
        appPanes.retry(requestId, pane, displayOf(editor))
        everywhere { it.copy(notice = it.notice?.takeIf { n -> n.recovery?.requestId != requestId }) }
        publishApps()
        watchOutcome(editor, requestId)
        return true
    }

    /** Try again in the window itself. The edit that offers a retry of the same window, if any, is retried with it. */
    private fun retryApp(editor: ScreenEditor, pane: PaneId) {
        if (!appPanes.hasFailed(pane, displayOf(editor))) return
        val offered = here.value.notice?.recovery?.takeIf { it.pane == pane && layoutOf(it.requestId) === editor }
        if (offered != null && retryFor(editor, offered.requestId, pane)) return
        if (!appPanes.again(pane, displayOf(editor))) return
        if (offered != null) here.update { it.copy(notice = null) }
        publishApps()
    }

    /** The layout the phone draws: its own, or the car's while it arranges that. */
    private fun shownOnPhone(): AppDisplay = AppDisplay.of(onCar = arrangeTarget == ArrangeTarget.CONNECTED_CAR)

    private fun publishApps() {
        val shown = shownOnPhone()
        val gone = shown == AppDisplay.CAR && car == null
        phoneUi.update {
            it.copy(
                appPanes = if (gone) it.appPanes else appPanes.slots(shown),
                appsElsewhere = if (shown == AppDisplay.CAR) null else appPanes.shared,
            )
        }
        carUi.update { it.copy(appPanes = appPanes.slots(AppDisplay.CAR)) }
        runningApps.value = appPanes.runningApps
        publishFocus()
    }

    private fun publishFocus() {
        phoneUi.update { it.copy(focusedApp = appPanes.focused(AppDisplay.PHONE).takeIf { shownOnPhone() == AppDisplay.PHONE }) }
        carUi.update { it.copy(focusedApp = appPanes.focused(AppDisplay.CAR)) }
    }

    private fun clearFocus() {
        appPanes.clearFocus(AppDisplay.of(fromCar))
        publishFocus()
    }

    /** Publishes both layouts, whichever of them changed. */
    private fun sync() {
        val phone = editor ?: return
        val car = car
        follow(phone, AppDisplay.PHONE)
        follow(car?.editor, AppDisplay.CAR)
        everywhere { it.copy(savedScreens = phone.namedScreenLayouts) }
        if (car != null) publish(carUi, car.editor)
        // While the car that is arranged here is gone, its layout stays drawn as it was.
        if (shownOnPhone() == AppDisplay.PHONE) publish(phoneUi, phone) else if (car != null) publish(phoneUi, car.editor)
        else phoneUi.update { it.copy(undoAvailable = false, unsaved = false) }
        publishApps()
        publishDisplayProblems()
        publishArranging()
    }

    private fun follow(editor: ScreenEditor?, on: AppDisplay) {
        val live = editor?.live
        appPanes.follow(live, on, closing[on]?.panes.orEmpty())
        // Back and the keyboard must not go to an app nobody can see.
        val focused = appPanes.focused(on) ?: return
        val full = live?.fullscreen
        val shown = live?.layout?.shownPanes.orEmpty().any { it.id == focused }
        if (!shown || (full != null && focused != full)) appPanes.clearFocus(on)
    }

    private fun publish(ui: MutableStateFlow<HomeUiState>, editor: ScreenEditor) {
        val live = editor.live
        ui.update { s ->
            s.copy(
                document = live,
                undoAvailable = screens.undoAvailable(carKeyOf(editor)),
                unsaved = editor.hasUnsavedChanges,
                swapSource = s.swapSource?.takeIf { live.layout.content(it) != null && !live.layout.isMinimized(it) },
            )
        }
    }

    private fun publishDisplayProblems() {
        val problems = problemsOn(editor ?: return, deviceProfile)
        if (problems != state.value.displayProblems) phoneUi.update { it.copy(displayProblems = problems) }
    }

    /** The live screen's fit problems on [display]. */
    private fun problemsOn(editor: ScreenEditor, display: DisplayProfile): List<String> =
        editor.liveProblems(listOf(display)).map { it.detail }

    /** Displays a layout is too small on, besides the one it is for. */
    private class TooSmall(val presets: Set<ArrangeTarget> = emptySet(), val cars: List<String> = emptyList())

    /**
     * The car presets and the person's own cars the phone's layout is too small on, leaving out those an edit has to fit
     * anyway. It is not shown there unless it is saved and opened there, so this is said once and stops nothing. The
     * layout of a car is for that car alone.
     */
    private fun tooSmallOn(editor: ScreenEditor): TooSmall {
        if (carKeyOf(editor) != null) return TooSmall()
        val required = fitProfiles()
        fun small(display: DisplayProfile) =
            required.none { it.sameSize(display) } && editor.liveProblems(listOf(display)).isNotEmpty()
        return TooSmall(CAR_TARGETS.filterValues(::small).keys, knownCarDisplays().filter(::small).map { it.name })
    }

    /** Said on the display the intent being handled came from. */
    private fun notice(notice: Notice) = say(notice, fromCar)

    private fun say(notice: Notice, onCar: Boolean) {
        (if (onCar) carUi else phoneUi).update { it.copy(notice = notice) }
    }

    /** Something asked for with a car key did nothing, and why, in the person's words. */
    fun explain(reason: String) = say(
        Notice(nextId(), NoticeKind.REJECTED_REQUEST, detail = reason), onCar = carUi.value.document != null,
    )

    /** Says [text] on one display, or, as an automation's notice, on every one that shows the dashboard. */
    fun tell(text: String, onCar: Boolean? = null) {
        val notice = Notice(nextId(), NoticeKind.MESSAGE, detail = text)
        if (onCar == null) everywhere { it.copy(notice = notice) } else say(notice, onCar)
    }

    /** Nothing was changed, and why. The same reason is not repeated while it is still shown. */
    private fun declined(reason: String) {
        val last = here.value.notice
        if (last?.kind != NoticeKind.REJECTED_REQUEST || last.detail != reason) {
            notice(Notice(nextId(), NoticeKind.REJECTED_REQUEST, detail = reason))
        }
    }

    private fun storeNotice(problem: StoreProblem): Notice = when (problem) {
        is StoreProblem.Recovered -> Notice(nextId(), NoticeKind.STORE_RECOVERED, detail = problem.detail)
        is StoreProblem.Unavailable -> Notice(nextId(), NoticeKind.STORE_UNAVAILABLE, detail = problem.detail)
    }

    private fun nextId(): Long = noticeIds.incrementAndGet()

    /**
     * The displays the phone's layout must fit: this device and, while the phone arranges for one, a car preset. A backup is
     * judged by them too. A car's layout must fit that car.
     */
    fun fitProfiles(): List<DisplayProfile> = listOfNotNull(
        deviceProfile, arrangeProfile().takeIf { arrangeTarget != ArrangeTarget.CONNECTED_CAR },
    ).distinctBy { Triple(it.widthPx, it.heightPx, it.densityDpi) }

    companion object {
        /** How long the edge offers Undo. */
        const val UNDO_MILLIS: Long = 5_000

        /** `:core`'s car presets: they can be arranged for, and an edit that makes a layout too small for one says so. */
        val CAR_TARGETS: Map<ArrangeTarget, DisplayProfile> =
            mapOf(ArrangeTarget.WIDE_CAR to DisplayProfiles.WIDE_CAR, ArrangeTarget.COMPACT_CAR to DisplayProfiles.COMPACT)

        // Whole sentences, as `:core` and `:vehicle` word theirs.
        internal const val CAR_GONE = "Your car display isn't connected. Reconnect it to keep editing."
        internal const val CAR_CHANGED = "Your car display changed size. Choose it again to keep editing."
        internal const val EDITING_ON_CAR = "Finish editing on your car display first."
        internal const val EDITING_ON_PHONE = "Finish editing on your phone first."
        internal const val UNLOCK_PHONE = "Unlock your phone to open this app here."
        internal const val RETRY_MINIMIZED = "That window is minimized. Restore it first."
    }
}
