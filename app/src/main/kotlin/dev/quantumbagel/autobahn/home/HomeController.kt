// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.app.InternalProblems
import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.DisplayScreens
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.RecoveryAction
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.edit.Stage
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.SetShelf
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.forDisplay
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.drive.EditGate
import dev.quantumbagel.autobahn.drive.InteractionPolicy
import dev.quantumbagel.autobahn.drive.vehicleDrivingCheck
import dev.quantumbagel.autobahn.panes.AppDisplay
import dev.quantumbagel.autobahn.panes.AppPaneControl
import dev.quantumbagel.autobahn.panes.AppPaneTracker
import dev.quantumbagel.autobahn.panes.PaneReport
import dev.quantumbagel.autobahn.prefs.AppPrefs
import dev.quantumbagel.autobahn.render.DeskMemory
import dev.quantumbagel.autobahn.render.DeskPlans
import dev.quantumbagel.autobahn.render.RenderModelMapper
import dev.quantumbagel.autobahn.talk.OutcomeReports
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import java.io.IOException
import java.util.UUID
import kotlin.math.floor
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

/**
 * Home's state holder: one immutable state per display out ([state] for the phone, [carState] for the car), [HomeIntent]s
 * in. It owns no layout logic: every change becomes an `EditRequest` to the `:core` [ScreenEditor] of the display it is
 * for and the result is rendered; taps on windows go through `:core`'s [HeadlessDashboard]. [interactions] checks human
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
    initialProfile: DisplayProfile,
    private val defaults: () -> ScreenDocument = { DefaultScreens.empty() },
    private val optionalServices: List<OptionalService> = emptyList(),
    newRequestId: () -> String = { UUID.randomUUID().toString() },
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
    private val fit = FitValidator(registry, solver)
    private val plans = DeskPlans(solver, fit)
    private val memories = AppDisplay.entries.associateWith { DeskMemory() }

    /** What the sets of display [on] remember, for whatever puts an app there. */
    fun deskMemory(on: AppDisplay): DeskMemory = memories.getValue(on)
    private lateinit var screens: DisplayScreens

    @Volatile
    private var profile: DisplayProfile = initialProfile

    /** This device's own display (or the forced preset), which every edit must fit even while another is planned on. */
    @Volatile
    private var deviceProfile: DisplayProfile = initialProfile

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
     * hit-tested on [display]. A tap through it is handled like one on the phone.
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
        (if (fromCar) car?.editor else null) ?: checkNotNull(editor)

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
                    live.copy(layout = saved.layout, activeScreen = saved.name, sets = SetShelf())

                saved != null -> live
                // A set that has no room there could not be gone to.
                else -> live.forDisplay { layout ->
                    fit.validate(live.copy(layout = layout, fullscreen = null, sets = SetShelf()), listOf(to.display)).none { it.code != ProblemCode.RAIL_CROWDED }
                } ?: live.copy(layout = defaults().layout, activeScreen = null, sets = SetShelf())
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
                    phone.live.copy(layout = defaults().layout, activeScreen = null, sets = SetShelf())
                }
            }
        } finally {
            opening = null
        }
        carEditor = editor
        val followed = scope.launchKept(worker + report) { editor.snapshots.collectKept { sync() } }
        car = CarScreen(to.key, to.display, editor, followed)
        carUi.update { shared(it).copy(profile = to.display, carKey = to.key, sheetOnCar = true) }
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
        appInteraction = ui.appInteraction, appWindowsOn = ui.appWindowsOn,
        appsOnCar = ui.appsOnCar,
    )

    /** The car is gone. Its layout is kept for the next time as it was, and nothing on the phone changes. */
    private fun closeCar() {
        val open = car ?: return
        open.followed.cancel()
        // Even when its layout cannot be kept, a car that is gone draws nothing and takes no edits.
        guarded {
            screens.close(open.key)
        }
        car = null
        carEditor = null
        closing.remove(AppDisplay.CAR)?.wait?.cancel()
        touched.remove(AppDisplay.CAR)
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
        when (intent) {
            is OnDisplay -> {
                // The editor, the tap path and the drag scale all read [profile]; for this one intent it is the
                // display the intent came from. Intents are handled one at a time on [worker], so nothing else sees it.
                // A display change or another wrapper inside would leak past the restore, so those are refused.
                val inner = intent.intent
                if (inner is OnDisplay || inner is ShellIntent.ProfileChanged) return
                if (inner is ForCar) return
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

            ShellIntent.Back -> back(editor)
            ShellIntent.ReturnHome -> home(editor, allowLauncher = false)

            is SurfaceIntent.AppPaneTouched -> {
                // Keyboard focus follows the touch; `:windows`' pane view sends the one focus request of the gesture
                // itself (a second one from here doubled every focus move and every declined-input report).
                if (appPanes.touched(intent.pane, on)) touched[on] = touched[on].orEmpty() - intent.pane + intent.pane
                publishFocus()
                talkHook?.manualTakeover(intent.pane, fromCar)
            }

            is SurfaceIntent.AppPaneButton -> when (intent.action) {
                AppPaneAction.OPEN_ON_PHONE -> ifPermitted(Capability.ARBITRARY_APP_INTERACTION, NoticeKind.LAUNCH_BLOCKED) {
                    openOnPhone(editor, intent.pane)
                }

                AppPaneAction.INSTALL -> appPanes.slots(on)[intent.pane]?.let {
                    effectFlow.tryEmit(HomeEffect.InstallApp(it.content.packageName, it.label))
                }

                AppPaneAction.CLOSE -> edit(editor, EditIntent.CloseApp(intent.pane), null)

                // `:windows` asks the interaction gate for this Back too; a refusal comes back as a declined-input hint.
                AppPaneAction.BACK -> goBack(editor, intent.pane)

                AppPaneAction.RETRY -> retryApp(editor, intent.pane)
            }

            is AppPaneIntent.Event -> {
                report(appPanes.onEvent(intent.event))
                publishApps()
            }

            // No new generation: `:windows` hands the same attempt from view to view and the app keeps its state.
            is AppPaneIntent.Host -> {
                everywhere { it.copy(appsOnCar = intent.onCar) }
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

            is AppPaneIntent.PhoneOpened -> appPanes.toRepair(intent.settled, intent.onCarOnly).forEach { (display, pane) ->
                val layout = editorOf(display) ?: return@forEach
                if (appPanes.hasFailed(pane, display)) retryApp(layout, pane)
                else if (appPanes.again(pane, display)) publishApps()
            }

            AppPaneIntent.PhoneLocked -> declined(UNLOCK_PHONE)

            is AppPaneIntent.Retry -> layoutOf(intent.requestId)?.let { layout ->
                retryFor(layout, intent.requestId, intent.pane)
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
            }

            is ShellIntent.OpenSheet -> openSheet(intent.sheet)
            is ShellIntent.OpenApp -> {
                openApp(editor, intent.packageName, intent.label)
            }

            is ShellIntent.LaunchOnPhone -> launchOnPhone(intent.packageName, intent.label)

            ShellIntent.CloseSheet -> closeSheets()
            is ShellIntent.DismissNotice -> here.update { s ->
                s.copy(
                    notice = s.notice?.takeIf { it.id != intent.id },
                    storeNotice = s.storeNotice?.takeIf { it.id != intent.id },
                )
            }

            is SurfaceIntent.RailTapped -> railTapped(editor, intent.item)
            is SurfaceIntent.PaneTapped -> paneTapped(editor, intent)
            is SystemEdit -> {
                val r = edit(editor, intent.edit, success = null, subject(intent.edit), source = EditSource.SYSTEM, announceRejection = false)
                // Nobody asked for this switch just now, so without a word the car would simply show another layout.
                if (r is EditResult.Rejected && intent.edit is EditIntent.SwitchTo && r.stage != Stage.DRIVING) {
                    notice(Notice(nextId(), NoticeKind.SWITCH_REFUSED, subject(intent.edit), r.reason))
                }
                intent.onResult?.invoke(r)
            }

            is EditIntent -> {
                // The other display may have taken the name since the last frame. Only Update replaces a saved layout.
                if (intent is EditIntent.SaveAs && here.value.namedScreens.hasLayoutNamed(intent.name)) {
                    return
                }
                if (intent is EditIntent.ChooseContent && appPanes.isRetry(intent.pane, intent.content, on)) {
                    // The same app again in a window where it failed: nothing to change, so try it again.
                    closeSheets()
                    return retryApp(editor, intent.pane)
                }
                edit(editor, intent, successKind(intent), subject(intent))
            }
        }
    }

    /** One step out: Talk, a question, else into the app that was touched last. */
    private fun back(editor: ScreenEditor) {
        // Talk is the topmost thing on its surface: Back closes it first.
        if (talkHook?.close(fromCar) == true) return
        val s = here.value
        val focusedApp = s.focusedApp?.let { s.appPanes[it] }
        when {
            s.sheet != null -> closeSheets()
            // The app decides what Back means inside itself.
            focusedApp != null -> appControl.back(focusedApp.number)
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

    private fun home(editor: ScreenEditor, allowLauncher: Boolean) {
        clearFocus()
        val s = here.value
        val talkClosed = talkHook?.close(fromCar) == true
        val sheetHere = s.sheet != null
        if (sheetHere) closeSheets()
        if (editor.live.fullscreen != null) edit(editor, EditIntent.ExitFullscreen, null)
        if (allowLauncher && !talkClosed && !sheetHere) openSheet(Sheet.HomeMenu)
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

            is RailItem.App -> openApp(editor, item.shortcut.packageName, RenderModelMapper.railLabel(item))
        }
    }

    /**
     * To an app wherever it is: here, in the set that has it, or, if none has, beside what is on screen. While apps can't run in windows it
     * opens on the phone; from the car display that is asked first, because it isn't the display being touched.
     */
    private fun openApp(editor: ScreenEditor, pkg: String, label: String) {
        when {
            here.value.appWindowsOn -> ifPermitted(Capability.ARBITRARY_APP_INTERACTION, NoticeKind.LAUNCH_BLOCKED) {
                closeSheets()
                val app = PaneContent.App(pkg, HostingMode.EMBEDDED, label)
                val open = editor.live.layout.panes.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }?.id
                if (open != null && appPanes.hasFailed(open, displayOf(editor))) return retryApp(editor, open)
                plans.going(editor.live, app, profile, deskMemory(displayOf(editor)))?.let { edit(editor, it, null) }
            }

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
        if ((tapThroughCore(editor, tap) as? TapResult.OtherPane)?.content == PaneContent.Empty) openSheet(Sheet.HomeMenu)
    }

    /** The tap at its exact display pixel, through `:core`'s hit-testing and the window's own tap handler. */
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

    private fun closeSheets() = here.update { it.copy(sheet = null) }

    private fun openSheet(sheet: Sheet) {
        val show = { here.update { it.copy(sheet = sheet, sheetOnCar = fromCar) } }
        when (sheet) {
            is Sheet.OpenOnPhone -> ifPermitted(Capability.ARBITRARY_APP_INTERACTION, NoticeKind.LAUNCH_BLOCKED) { show() }
            Sheet.HomeMenu, Sheet.AssistantOff -> show()
        }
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
        val car = carKeyOf(editor)
        val before = editor.live
        val result = screens.submit(car, translator.request(intent, before.revision, source))
        if (result is EditResult.Committed) {
            edited(editor, before, intent is ArrangeIntent && intent !is EditIntent.TakeBack && intent !is EditIntent.VisitSet)
        }
        when (result) {
            is EditResult.Rejected -> if (announceRejection) {
                // A drag produces many requests; say a repeated reason once (the same kind with the same sentence).
                val n = RejectionPresenter.present(nextId(), result)
                val last = here.value.notice
                if (last?.kind != n.kind || last.detail != n.detail) notice(n)
            }

            is EditResult.Committed -> {
                // Own windows and shortcut placeholders are drawn by this process in the same frame as the layout; they
                // cannot fail to attach, and no host would ever report them.
                result.affectedPanes.filter { OutcomeReports.drawnHere(editor.live.layout.content(it)) }
                    .forEach { editor.report(result.requestId, it, PaneObservation.Appeared) }
                // App panes appear only when `:windows` shows their app: the outcome waits for the pane's reports.
                if (awaitAppPanes(editor, result.requestId, result.affectedPanes)) watchOutcome(
                    editor,
                    result.requestId
                )
                if (success != null) notice(
                    Notice(
                        nextId(), success, subject, offerUndo = success.undoable && screens.undoAvailable(car),
                        // Said on the phone about the car's layout, Undo is about that layout too.
                        undo = if (car != null && !fromCar) ForCar(EditIntent.Undo) else EditIntent.Undo,
                        revision = editor.live.revision,
                    ),
                )
            }
        }
        sync()
        return result
    }

    /** What was closed on a display and goes on out of sight, and the wait for the end of its Undo. */
    private class Closing(val panes: List<Pane>, val wait: Job)

    private val closing = HashMap<AppDisplay, Closing>()

    /** The open apps that were touched on each display, the latest last. */
    private val touched = HashMap<AppDisplay, List<PaneId>>()

    /**
     * [editor]'s display was edited, by a hand or by the assistant, and looked like [before]. The edge offers Undo for what has opened, closed
     * or changed place, for a few seconds, if the edit is one to take back ([undoable]). An app that was closed is kept until then, so that
     * it comes back as it was. Call it right after the edit, on the editor's worker.
     */
    fun edited(editor: ScreenEditor, before: ScreenDocument, undoable: Boolean) {
        val on = displayOf(editor)
        val now = editor.live
        val shape = (if (on == AppDisplay.CAR) carProfile() else profile).shape
        closing.remove(on)?.wait?.cancel()
        val changed = undoable && before.allSets.map { it.id to it.layout.arrangementFor(shape).places() } !=
                now.allSets.map { it.id to it.layout.arrangementFor(shape).places() }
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

    /**
     * A new attempt for the app in [pane] of [editor]'s layout, for an edit the assistant awaits once more: then
     * [awaitAppPanes] reports how it went. An app that came after that edit had given up on it goes on as it is. Call on the
     * editor's worker.
     */
    fun showAgain(editor: ScreenEditor, pane: PaneId) {
        val on = displayOf(editor)
        if (appPanes.slots(on)[pane]?.state == PaneState.INTERACTIVE || !appPanes.again(pane, on)) return
        // What was said of the attempt before is over.
        everywhere { it.copy(notice = it.notice?.takeIf { n -> n.recovery?.pane != pane || layoutOf(n.recovery.requestId) !== editor }) }
        publishApps()
    }

    /** Back in the app of [pane], as the window's own button does it. False when none runs there. Call on the editor's worker. */
    fun goBack(editor: ScreenEditor, pane: PaneId): Boolean {
        val slot = appPanes.slots(displayOf(editor))[pane]?.takeIf { it.state != PaneState.FAILED } ?: return false
        appControl.back(slot.number)
        return true
    }

    /** The app of [pane] as a normal app on the phone, as the window's own button does it. False when there is none. Call on the editor's worker. */
    fun openOnPhone(editor: ScreenEditor, pane: PaneId): Boolean {
        val on = displayOf(editor)
        val slot = appPanes.slots(on)[pane] ?: return false
        if (appPanes.leftToPhone(pane, on)) publishApps()
        return effectFlow.tryEmit(HomeEffect.LaunchApp(slot.content.packageName, slot.label))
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

    private fun publishApps() {
        phoneUi.update { it.copy(appPanes = appPanes.slots(AppDisplay.PHONE), appsElsewhere = appPanes.shared) }
        carUi.update { it.copy(appPanes = appPanes.slots(AppDisplay.CAR)) }
        runningApps.value = appPanes.runningApps
        publishFocus()
    }

    private fun publishFocus() {
        phoneUi.update { it.copy(focusedApp = appPanes.focused(AppDisplay.PHONE)) }
        carUi.update { it.copy(focusedApp = appPanes.focused(AppDisplay.CAR)) }
    }

    private fun clearFocus() {
        touched.remove(AppDisplay.of(fromCar))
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
        publish(phoneUi, phone)
        publishApps()
    }

    private fun follow(editor: ScreenEditor?, on: AppDisplay) {
        val live = editor?.live
        appPanes.follow(live, on, closing[on]?.panes.orEmpty())
        val shown = live?.layout?.shownPanes.orEmpty().map { it.id }.filter { live?.fullscreen == null || it == live.fullscreen }
        // Back and the keyboard must not go to an app nobody can see.
        if (appPanes.focused(on).let { it != null && it !in shown }) appPanes.clearFocus(on)
        // Where it is seen again, they go to the one touched last there. The other display's app keeps them.
        touched[on] = touched[on].orEmpty().filter { id -> live?.openPanes.orEmpty().any { it.id == id } }
        if (AppDisplay.entries.all { appPanes.focused(it) == null }) touched[on]?.lastOrNull { it in shown }?.let { appPanes.touched(it, on) }
    }

    private fun publish(ui: MutableStateFlow<HomeUiState>, editor: ScreenEditor) {
        val live = editor.live
        ui.update { s ->
            s.copy(
                document = live,
                undoAvailable = screens.undoAvailable(carKeyOf(editor)),
                unsaved = editor.hasUnsavedChanges,
            )
        }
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

    /** The displays the phone's layout must fit, and a backup with it. A car's layout must fit that car. */
    fun fitProfiles(): List<DisplayProfile> = listOf(deviceProfile)

    companion object {
        /** How long Undo can be had. The edge offers it for as long to the knob, and for less to a finger, which is quicker. */
        const val UNDO_MILLIS: Long = 8_000

        // Whole sentences, as `:core` and `:vehicle` word theirs.
        internal const val CAR_GONE = "Your car display isn't connected."
        internal const val UNLOCK_PHONE = "Unlock your phone to open this app here."
    }
}
