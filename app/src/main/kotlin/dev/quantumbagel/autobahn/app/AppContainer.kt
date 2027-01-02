// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import android.app.Application
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import android.text.format.DateFormat
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.AssistantAndroid
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechPreferences
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.assistant.android.control.ServiceLink
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidIntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidMediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapHost
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.banners.AssistantCalls
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.banners.BannerReach
import dev.quantumbagel.autobahn.banners.ProjectionSpeaker
import dev.quantumbagel.autobahn.banners.ShadeMessages
import dev.quantumbagel.autobahn.banners.Urgency
import dev.quantumbagel.autobahn.banners.SpokenMessages
import dev.quantumbagel.autobahn.banners.TalkActivity
import dev.quantumbagel.autobahn.banners.VoiceTurn
import dev.quantumbagel.autobahn.banners.androidMessageEar
import dev.quantumbagel.autobahn.banners.androidMessageVoice
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.banners.phoneCalls
import dev.quantumbagel.autobahn.banners.talkActivity
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.CarUi
import dev.quantumbagel.autobahn.car.identity.AndroidIdentityVault
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.IdentityVault
import dev.quantumbagel.autobahn.car.input.CarKeyListener
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.car.input.TalkEvent
import dev.quantumbagel.autobahn.car.output.CarScreen
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.service.CarAudioFormats
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.carlink.CarCoordinator
import dev.quantumbagel.autobahn.carlink.CarKeyIntents
import dev.quantumbagel.autobahn.carlink.CarLinkBridge
import dev.quantumbagel.autobahn.carlink.CarLinkListener
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarMediaKeys
import dev.quantumbagel.autobahn.carlink.CarPictures
import dev.quantumbagel.autobahn.carlink.CarSource
import dev.quantumbagel.autobahn.carlink.CarsWhileLocked
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.carlink.SessionIds
import dev.quantumbagel.autobahn.carlink.SharedPreferencesPictureStore
import dev.quantumbagel.autobahn.carlink.SharedPreferencesSessionCounter
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.carlink.carLoad
import dev.quantumbagel.autobahn.clock.ClockFormat
import dev.quantumbagel.autobahn.clock.ClockService
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.display.CarDisplays
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.SharedPreferencesCarDisplayStore
import dev.quantumbagel.autobahn.drive.ElapsedRealtimeClock
import dev.quantumbagel.autobahn.drive.GearSettings
import dev.quantumbagel.autobahn.drive.LazyGearDeliveryStore
import dev.quantumbagel.autobahn.drive.VehicleFeed
import dev.quantumbagel.autobahn.home.AppCapabilityCheck
import dev.quantumbagel.autobahn.home.AppList
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.CapabilityMessages
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.InstalledPackages
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.OpenedStore
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Storage
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.media.AndroidMediaSessions
import dev.quantumbagel.autobahn.media.AndroidPhoneSound
import dev.quantumbagel.autobahn.media.AppSound
import dev.quantumbagel.autobahn.media.ConnectMusic
import dev.quantumbagel.autobahn.media.LastMusic
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.MediaFeed
import dev.quantumbagel.autobahn.media.MusicPreferences
import dev.quantumbagel.autobahn.media.MusicResume
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.Transport
import dev.quantumbagel.autobahn.home.HomeApp
import dev.quantumbagel.autobahn.panes.AppDisplay
import dev.quantumbagel.autobahn.panes.AppPaneControllers
import dev.quantumbagel.autobahn.panes.AppPaneTracker
import dev.quantumbagel.autobahn.panes.CarWhileLocked
import dev.quantumbagel.autobahn.panes.HelperSays
import dev.quantumbagel.autobahn.panes.KeptApps
import dev.quantumbagel.autobahn.panes.PlaybackWindows
import dev.quantumbagel.autobahn.panes.pauseWhenHidden
import dev.quantumbagel.autobahn.panes.MissingAppWindow
import dev.quantumbagel.autobahn.panes.PhoneLock
import dev.quantumbagel.autobahn.panes.PhoneLockWatch
import dev.quantumbagel.autobahn.panes.WindowTurnOn
import dev.quantumbagel.autobahn.panes.WindowsAppPanes
import dev.quantumbagel.autobahn.onboarding.setupNeeds
import dev.quantumbagel.autobahn.places.AndroidHere
import dev.quantumbagel.autobahn.places.AppRoutes
import dev.quantumbagel.autobahn.places.FilePlaces
import dev.quantumbagel.autobahn.places.LocationAccess
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.places.PlacesService
import dev.quantumbagel.autobahn.places.RouteNotices
import dev.quantumbagel.autobahn.places.RouteWindows
import dev.quantumbagel.autobahn.places.SharedPreferencesMapChoice
import dev.quantumbagel.autobahn.places.ShownWindows
import dev.quantumbagel.autobahn.places.among
import dev.quantumbagel.autobahn.places.pinName
import dev.quantumbagel.autobahn.places.routeAhead
import dev.quantumbagel.autobahn.places.shownWindows
import dev.quantumbagel.autobahn.prefs.AppPreferences
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.DashboardEnvironment
import dev.quantumbagel.autobahn.render.DeskPlans
import dev.quantumbagel.autobahn.render.RailTalk
import dev.quantumbagel.autobahn.render.OwnTile
import dev.quantumbagel.autobahn.render.RenderModelMapper
import dev.quantumbagel.autobahn.render.key
import dev.quantumbagel.autobahn.talk.AppWindowsHosting
import dev.quantumbagel.autobahn.talk.AssistantHost
import dev.quantumbagel.autobahn.talk.AutomationPorts
import dev.quantumbagel.autobahn.talk.RunLines
import dev.quantumbagel.autobahn.talk.CarAudioBridge
import dev.quantumbagel.autobahn.talk.CarAudioLink
import dev.quantumbagel.autobahn.talk.KeptPlaces
import dev.quantumbagel.autobahn.talk.KeysPlayer
import dev.quantumbagel.autobahn.talk.OwnAutobahn
import dev.quantumbagel.autobahn.talk.PhoneClock
import dev.quantumbagel.autobahn.talk.PhoneControls
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.assistant.android.ports.PermissionRequester
import dev.quantumbagel.autobahn.assistant.port.PhoneSurroundings
import dev.quantumbagel.autobahn.carlink.CarStatusFeed
import dev.quantumbagel.autobahn.talk.WindowHand
import dev.quantumbagel.autobahn.talk.WindowPictures
import dev.quantumbagel.autobahn.theme.AndroidImages
import dev.quantumbagel.autobahn.ui.AndroidPhone
import dev.quantumbagel.autobahn.ui.CarDashboard
import dev.quantumbagel.autobahn.ui.CarPictureHost
import dev.quantumbagel.autobahn.ui.PhonePages
import dev.quantumbagel.autobahn.ui.Workspace
import dev.quantumbagel.autobahn.ui.appVersion
import dev.quantumbagel.autobahn.ui.onEdge
import dev.quantumbagel.autobahn.vehicle.automation.BootClock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.FileGearDeliveryStore
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryResolver
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import dev.quantumbagel.autobahn.web.PageWindows
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.WindowHost
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuClient
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuController
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The application-scoped object graph, built by hand. Construction does no I/O: the screen store is opened by the
 * controller on a worker thread, and optional services start only after the saved layout is published.
 *
 * The car: [carUi] is what `:car` composes on the car screen (the same dashboard at the car's profile); [car] follows
 * the link ([carSources]) into the device's driving monitor and remembers per-car preferences; [identityVault] holds
 * the projection identity. [installCar] hands all of it to `:car` from `Application.onCreate`.
 */
class AppContainer(
    private val context: Context,
    val recovery: Recovery,
    /** Windows of its own that a debug build brings for its tests. */
    testTiles: List<OwnTile>,
    developerFactory: (AppContainer) -> DeveloperTools?,
) {
    /**
     * Uncaught failures in the application scope (and every scope built on it: the editor's worker, the car link, the
     * assistant) are recorded as a non-sensitive notice instead of ending the process. Declared first: the scope uses it.
     */
    val problems: InternalProblems = InternalProblems(keep = ::keepProblem) { line -> android.util.Log.w("Autobahn", line) }
        .also { InternalProblems.process = it }

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + problems)

    private fun keepProblem(e: Throwable) {
        scope.launch(Dispatchers.IO) { recovery.carriedOn(e) }
    }

    /** After two failed starts: the built-in layout, and no assistant or app windows. */
    val safeStart: Boolean get() = recovery.safeStart

    /** Watches whether this start lasts, so that the next one knows. */
    fun watchStart() {
        scope.launch(Dispatchers.IO) {
            recovery.starts.running(RunningStart(android.os.Process.myPid(), System.currentTimeMillis()))
            recovery.settle()
        }
    }

    /** Leaves a safe start: Autobahn starts again, as usual. */
    fun startNormally() {
        scope.launch {
            if (withContext(Dispatchers.IO) { recovery.starts.startNormally() }) Recovery.restart(context)
            else controller.tell(context.getString(R.string.safe_start_not_stored), onCar = false)
        }
    }

    /** Runs [use] on the assistant unless this start leaves it out. */
    inline fun withAssistant(use: AssistantHost.() -> Unit) {
        if (!safeStart) assistant.use()
    }
    val clock: Clock = Clock.SYSTEM

    /** What the assistant does, and what Autobahn does by itself. Nobody hears it until the person records it in the assistant's settings. */
    private val journal = Journal(up = SystemClock::elapsedRealtime)

    /** Media sessions through `:assistant-android`'s notification-access consent; nothing is read at construction. */
    private val mediaSessions: AndroidMediaSessions by lazy { AndroidMediaSessions(context, lastMusic) }
    private val lastMusic = LastMusic(MusicPreferences { context.getSharedPreferences(MusicPreferences.FILE, Context.MODE_PRIVATE) })
    private val phoneSound by lazy { AndroidPhoneSound(context) }
    private val musicResume: MusicResume by lazy {
        MusicResume(
            mediaSessions, lastMusic, AndroidMediaBrowserGateway(context), { phoneSound.playKey() },
            mediaSessions::installedLabel, scope, Dispatchers.IO,
        )
    }

    /** Sends to the car's display ([onCar]) or the phone. Null while the car shows no picture. */
    private fun sender(onCar: Boolean): ((HomeIntent) -> Unit)? {
        if (!onCar) return controller::onIntent
        val display = car.state.value.profile ?: return null
        return { controller.onIntent(OnDisplay(display, it)) }
    }

    /** The windows Autobahn draws itself. All others are apps, and a stored one that is not among these is dropped. */
    private val ownTiles: List<OwnTile> = testTiles + listOfNotNull(SafeStart.tile(::startNormally) { phonePages.open(SettingsPage.REPORT) }.takeIf { safeStart })
    val tileRegistry: TileRegistry = TileRegistry.of(ownTiles.map { it.definition })
    val compat: CompatProfiles = CompatProfiles.builtIn()
    val solver: LayoutSolver = LayoutSolver(compat)
    val fitValidator: FitValidator = FitValidator(tileRegistry, solver)

    val signalRegistry: SignalRegistry = SignalRegistry.standard()

    /**
     * Per-car gear delivery (a person's setting and what was learned), in `:vehicle`'s file store. Opened on first use:
     * the monitor reads it only once a car has identified itself, so building the graph reads no file.
     */
    val gearStore: LazyGearDeliveryStore = LazyGearDeliveryStore {
        FileGearDeliveryStore.open(context.noBackupFilesDir.toPath().resolve(GEAR_DELIVERY_FILE))
    }

    /**
     * The one clock of the car path: the monitor, its signal store, the car link and the automation engine. `:car`
     * stamps head-unit messages on `SystemClock.elapsedRealtime()`, so this is that clock, not `:vehicle`'s
     * `System.nanoTime`-based `MonotonicClock` (which stops in deep sleep and would then disagree with every receipt time).
     */
    val vehicleClock: VehicleClock = ElapsedRealtimeClock

    /** This device's driving monitor. With no car session it decides off-trip; the car link feeds it. */
    val deviceMonitor: DrivingMonitor = DrivingMonitor(
        SignalStore(signalRegistry, vehicleClock),
        vehicleClock,
        gearDelivery = GearDeliveryResolver(gearStore),
    )

    /** The Car screen page's per-car gear setting and "Forget what was learned". */
    val gearSettings: GearSettings = GearSettings(deviceMonitor)

    /** True while a simulated drive or the debug bench feeds [deviceMonitor]; Home says so. */
    val vehicleSimulated: MutableStateFlow<Boolean> = MutableStateFlow(false)

    /** How far this device is with Autobahn. [preloadPrefs] reads it on a worker first thing in `Application.onCreate`. */
    val prefs: AppPreferences = AppPreferences { context.getSharedPreferences(AppPreferences.FILE, Context.MODE_PRIVATE) }

    /** Reads [prefs] on a worker. Called first in `Application.onCreate`. */
    fun preloadPrefs() {
        scope.launch(Dispatchers.IO) { prefs.preload() }
    }

    val clockService: ClockService = ClockService(clock) { clockFormat() }
    val vehicleFeed: VehicleFeed = VehicleFeed(deviceMonitor, vehicleSimulated)

    /** Read only while an edge is drawn. */
    private val appSound by lazy { AppSound(context, windows, carWhileLocked.state) { carSources.value.state.value.carMarks?.let { it.paired ?: it.bluetooth } } }
    val mediaFeed: MediaFeed by lazy { MediaFeed(mediaSessions, scope, Dispatchers.IO) }

    /** Play or pause, from the edge. */
    fun mediaTransport(session: MediaSession, transport: Transport, onCar: Boolean) {
        mediaKeys.press(session, transport, onCar) { result ->
            result.message(context.resources)?.let { controller.tell(it, onCar) }
        }
    }

    /**
     * Places, through the assistant library's `IntentNavigation` (public intents; the navigation app opens as its own
     * app). The list file is opened on the first load, on the service's worker.
     */
    val places: PlacesService by lazy {
        PlacesService(
            FilePlaces({ context.filesDir.toPath().resolve(PLACES_FILE) }),
            // The window is tried by the service, which knows the display that asked.
            IntentNavigation(AndroidIntentLauncher(context), {
                MapHost(guiding = ::routeApp, phoneAway = phoneLock::hidesApps, started = routeAhead::started)
            }),
            scope,
            Dispatchers.IO,
            window = { to, onCar, current ->
                // A window nobody looks at takes no route: with Autobahn behind another app the map opens as its own.
                if (onCar || micPermission != null) routeWindows.open(to, preview = false, onCar, current) else null
            },
            routing = { routeAhead.running.value != null },
            // Without a car by then, the phone is where the person can still be told.
            unheard = { place, onCar -> controller.tell(context.getString(R.string.places_failed, place), onCar && controller.carState.value.document != null) },
        )
    }

    /** The map app that has a route now. */
    private fun guidingApp(): String? = routeAhead.running.value

    private val mapChoice = SharedPreferencesMapChoice { context.getSharedPreferences(SharedPreferencesMapChoice.FILE, Context.MODE_PRIVATE) }

    /** A route goes to the app that guides already, for two of them talking at once help nobody. Else to the one the person chose. */
    private fun routeApp(): String? = guidingApp() ?: mapChoice.among(mapApps())?.packageName

    /** The map apps on this phone. Asks the package manager: call it on a worker. */
    private fun mapApps(): List<MapApp> = try {
        AndroidIntentLauncher(context).mapApps()
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun windowsOn(onCar: Boolean) = combine(controller.stateOn(onCar), phoneLock.on(onCar)) { ui, lock ->
        // Apps in windows neither draw nor start anything while the phone is locked, unless the car's may go on.
        if (lock == PhoneLock.OPEN) shownWindows(ui, onCar) else ShownWindows()
    }

    private fun showApp(pkg: String, onCar: Boolean) {
        sender(onCar)?.invoke(ShellIntent.OpenApp(pkg, apps.apps.value?.firstOrNull { it.packageName == pkg }?.label ?: pkg))
    }

    /** Web pages the assistant is asked to show, in a browser window on the phone. */
    private val pageWindows: PageWindows by lazy {
        PageWindows(
            windowsOn(onCar = false), { PageWindows.browsers(context) }, windows::displayOf, restore = { showApp(it.packageName, onCar = false) },
            start = { pkg, url, display -> PageWindows.start(context, pkg, url, display) }, main = Dispatchers.Main.immediate, io = Dispatchers.IO,
        )
    }

    /** "Go" in the window that shows a map, for an automation and the assistant alike. */
    private val routeWindows: RouteWindows by lazy {
        RouteWindows(
            shown = ::windowsOn,
            mapApps = ::mapApps,
            guiding = ::guidingApp,
            open = windows::openLink,
            restore = ::showApp,
            instead = { maps, onCar ->
                val here = onCar || (phoneWorkspace.dashboardShown.value && !projecting())
                if (!here || phoneLock.hidesApps(onCar)) null
                else maps.firstOrNull { it.packageName == guidingApp() } ?: mapChoice.among(maps) ?: usualMap(maps)
            },
            main = Dispatchers.Main.immediate,
            wanted = mapChoice::read,
            started = routeAhead::started,
        )
    }

    /** The windows a route could go to now, on the display it would open on. */
    private fun windowsForRoutes(): ShownWindows = projecting().let { onCar ->
        if (phoneLock.hidesApps(onCar)) ShownWindows() else shownWindows(controller.stateOn(onCar).value, onCar)
    }

    private fun projecting() = car.state.value.projecting

    /** The route that runs, for the assistant. */
    private val routes: AppRoutes by lazy {
        AppRoutes(
            routeAhead, ::mapApps, mapChoice, usual = { maps -> routeWindows.taker(windowsForRoutes(), maps) ?: usualMap(maps) },
            // A hidden next turn cannot confirm a route. Muted messages do not hide directions.
            sees = { bannerAccess.reach() != BannerReach.NONE && displayPreferences.profiles.value.none { (app, chosen) -> !chosen.showsOngoing && RouteNotices.known(app) } },
            hand = { packageName, link ->
                val window = windowsForRoutes().windows.firstOrNull { it.packageName == packageName && it.ready }
                when {
                    window != null -> withContext(Dispatchers.Main.immediate) { windows.openLink(window.number, window.generation, listOf(link)) != null }
                    projecting() || phoneLock.hidesApps() -> false
                    else -> AndroidIntentLauncher(context).launch(ViewIntent(link, packageName))
                }
            },
            main = Dispatchers.Main.immediate,
        )
    }
    private val bannerAccess by lazy { BannerAccess(context) }

    internal val locationAccess: LocationAccess = LocationAccess(context)

    /** Shows Android's question about the position; set by the activity while it is in front, null otherwise. */
    @Volatile
    var askLocation: (suspend () -> Boolean)? = null

    /** The one owner of where the phone is. */
    private val here: AndroidHere by lazy {
        AndroidHere(
            context, locationAccess, onScreen = { inSight.value }, inSession = { CarProjection.locating.value },
            // In the car nobody is asked: the phone is away.
            ask = { askLocation.takeUnless { projecting() } },
        )
    }

    /** Autobahn is in front on the phone: a permission may have come or gone meanwhile. */
    fun onInFront() {
        locationAccess.refresh()
        CarProjection.onInUse()
        controller.onIntent(AppPaneIntent.CameBack)
    }

    /** The map app Android would give a route to; else one that guides. */
    private fun usualMap(maps: List<MapApp>): MapApp? {
        val usual = AndroidIntentLauncher(context).handlerLabel(ViewIntent("google.navigation:q=0,0"))
        return maps.firstOrNull { it.label == usual } ?: maps.firstOrNull { it.guides } ?: maps.firstOrNull()
    }

    /** Units, per-app display settings and Home's bars. Reads its file on first use. */
    private val displayPreferences get() = DisplayPreferences.get(context)

    /** App windows mode (`:windows`). Getting it starts nothing: the mode stays Off until a companion connects. */
    val windows: WindowHost get() = WindowHost.get(context)

    /** The phone's lock, which stops apps in windows, on the car display too unless they may go on. Followed from [installAppWindows] on. */
    val phoneLock: PhoneLockWatch = PhoneLockWatch.of(context, windows.whileLocked)

    /** Which cars may be used while the phone is locked. Read by [installAppWindows], off the main thread. */
    val carsWhileLocked: CarsWhileLocked = CarsWhileLocked(
        CarsWhileLocked.Preferences { context.getSharedPreferences(CarsWhileLocked.FILE, Context.MODE_PRIVATE) },
        failed = { Log.w("Autobahn", "which cars may be used while the phone is locked: ${it.javaClass.simpleName}") },
    )

    /** The connected car, and whether it may be used now. Followed from [installAppWindows] on. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val carWhileLocked: CarWhileLocked by lazy {
        val guard = context.getSystemService(KeyguardManager::class.java)
        CarWhileLocked(
            carsWhileLocked, carSources.flatMapLatest { it.state }, overWireless = { WirelessProjection.state.value.active },
            phoneOpen = { guard?.isDeviceLocked == false },
            helper = combine(windows.mode, windows.lockWord) { mode, word -> HelperSays(mode is ModeState.On, word) },
            // Not offered: with it a phone can get stuck behind its lock screen (DECISIONS.md, "Locked phones").
            apps = flowOf(false),
        ) { may -> if (may == null) windows.carConnected(null) else windows.carConnected(CarScreen.DISPLAY_NAME, may) }
    }

    /** The phone's own screen shows Autobahn, or would if it were on. */
    val inSight = MutableStateFlow(false)

    val homeApp: HomeApp = HomeApp(context)
    private val phone = AndroidPhone(context, homeApp)

    /** Pages of the phone's settings asked for from outside them. */
    val phonePages: PhonePages = PhonePages()

    /** Turn on in a window and on the App windows page. Built when one of them is first drawn. */
    val windowTurnOn: WindowTurnOn by lazy {
        WindowTurnOn(
            ShizukuController(ShizukuClient(context), windows.guide.apkPath, scope), windows.mode, scope,
            choice = object : WindowTurnOn.Choice {
                override suspend fun keepOn() = prefs.state.filterNotNull().first().keepAppWindowsOn
                override fun setKeepOn(on: Boolean) {
                    prefs.update { it.copy(keepAppWindowsOn = on) }
                }

                override fun ran() = prefs.update { it.copy(appWindowsRan = true) }
            },
            stopHelper = windows::stopCompanion,
            openPage = { phonePages.open(SettingsPage.APP_WINDOWS) },
        )
    }

    /** App windows as the edit pipeline and the assistant both read it, live. */
    private val appWindowsHosting = AppWindowsHosting(
        home = { controller },
        askedOnCar = { assistant.display == TalkSurfaceKind.CAR },
        displayOf = { number, generation -> windows.displayOf(number, generation) },
        sendBack = { appPaneControls.back(it.number) },
        hand = object : WindowHand {
            override suspend fun tap(window: HostedWindow, x: Float, y: Float) = withContext(Dispatchers.Main.immediate) {
                windows.tap(window.number, window.generation, x, y)
            }

            override suspend fun hold(window: HostedWindow, at: Pair<Float, Float>, to: Pair<Float, Float>?) = withContext(Dispatchers.Main.immediate) {
                windows.hold(window.number, window.generation, at, to)
            }

            override suspend fun enter(window: HostedWindow) = withContext(Dispatchers.Main.immediate) {
                windows.enter(window.number, window.generation)
            }

            override suspend fun search(window: HostedWindow, words: String) = withContext(Dispatchers.Main.immediate) {
                windows.search(window.number, window.generation, words)
            }

            override suspend fun picture(window: HostedWindow) = withContext(Dispatchers.Main.immediate) {
                if (windows.displayOf(window.number, window.generation) != window.displayId) null
                else appPaneControls.showing(window.number)?.let { WindowPictures.of(it) }
            }

            // In any other app these keys can mean anything.
            override suspend fun addressBar(window: HostedWindow): Boolean {
                val app = listOf(false, true).firstNotNullOfOrNull { onCar ->
                    controller.stateOn(onCar).value.appPanes.values.firstOrNull { it.number == window.number }?.content?.packageName
                }
                if (withContext(Dispatchers.IO) { PageWindows.browsers(context) }.none { it.packageName == app }) return false
                return withContext(Dispatchers.Main.immediate) { windows.addressBar(window.number, window.generation) }
            }
        },
        mode = { if (safeStart) ModeState.Off else windows.mode.value },
    )

    /** The composed app panes' controllers, for Back and keyboard focus. */
    val appPaneControls: AppPaneControllers = AppPaneControllers()
    private var limitBackground = KeptApps.smallPhone(context)
    internal val sleepingApps by lazy {
        combine(apps.apps, displayPreferences.profiles, displayPreferences.pausedCategories) { installed, profiles, categories ->
            pauseWhenHidden(installed.orEmpty(), profiles, categories)
        }.stateIn(scope, SharingStarted.Eagerly, emptySet())
    }
    internal val phoneWorkspace = Workspace(this, car = false)
    internal val carWorkspace = Workspace(this, car = true)
    private fun workspace(onCar: Boolean) = if (onCar) carWorkspace else phoneWorkspace

    /** Apps' icons for the renderer, loaded on demand off the main thread. */
    val images: AndroidImages = AndroidImages(context)

    val environment: DashboardEnvironment = DashboardEnvironment(
        RenderModelMapper(solver),
        ownTiles,
        MissingAppWindow(
            { installed },
            WindowsAppPanes(
                appPaneControls,
                helper = { windowTurnOn },
                lock = phoneLock::on,
                hasWindow = { number, generation ->
                    controller.apps.value[number] == generation && !limitBackground
                },
                onEvent = { controller.onIntent(AppPaneIntent.Event(it)) },
                onNotice = { controller.onIntent(AppPaneIntent.Notice(it)) },
            ),
        ),
        images = images,
        railTalk = { railTalk() },
        plans = DeskPlans(solver, fitValidator),
    )

    /** What the microphone is doing, for Talk on the rail: read where the rail is drawn, on either display. */
    @androidx.compose.runtime.Composable
    private fun railTalk(): RailTalk {
        val a = assistant
        // A reply being said has the microphone too, and the rail is where that is seen.
        val dictating by spokenMessages.ear.microphone.collectAsStateWithLifecycle()
        if (dictating != null) return RailTalk.LISTENING
        val open by a.openOn.collectAsStateWithLifecycle()
        val waits by a.questionWaits.collectAsStateWithLifecycle()
        if (open == null) return if (waits) RailTalk.ASKING else RailTalk.IDLE
        val talk by a.runtime.talk.collectAsStateWithLifecycle()
        return onEdge(talk)
    }

    private val installed = InstalledPackages { pkg -> context.packageManager.getLaunchIntentForPackage(pkg) != null }

    /** The launchable apps, for Home, the settings and the assistant alike. Read when one of them first asks. */
    val apps: AppList = AppList(scope, Dispatchers.IO) { AppList.query(context) }

    private val messages = object : CapabilityMessages {
        override fun notInstalled(label: String) = context.getString(R.string.capability_not_installed, label)
        override fun needsAppWindows(label: String) = context.getString(R.string.capability_needs_app_windows, label)
    }

    /** What this build can show, live; the edit pipeline and the automations both ask it. */
    val capability: AppCapabilityCheck = AppCapabilityCheck(installed, messages, appWindowsHosting::on)

    /** The cars that have connected. Read on first use, off the main thread. */
    val carDisplays: CarDisplays = CarDisplays {
        SharedPreferencesCarDisplayStore(
            context.getSharedPreferences(SharedPreferencesCarDisplayStore.FILE, Context.MODE_PRIVATE),
        )
    }

    val controller: HomeController = HomeController(
        scope = scope,
        worker = Dispatchers.IO.limitedParallelism(1),
        io = Dispatchers.IO,
        openStore = {
            if (safeStart) OpenedStore(InMemoryScreenStore(SafeStart.layout(), clock), null)
            else Storage.open(context.filesDir.toPath().resolve(SCREENS_DIR), clock, ::defaultScreen)
        },
        registry = tileRegistry,
        compat = compat,
        clock = clock,
        capability = capability,
        initialProfile = deviceProfile(),
        defaults = { if (safeStart) SafeStart.layout() else defaultScreen() },
        optionalServices = listOf(clockService, vehicleFeed),
        appControl = appPaneControls,
        appPanes = AppPaneTracker(clock, appsHidden = phoneLock::hidesApps),
        failed = problems::record,
        undoMillis = {
            context.getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(
                HomeController.UNDO_MILLIS.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
            ).toLong()
        },
    )

    init {
        problems.sink = controller::reportProblem
    }

    /**
     * The clock follows a change of the time zone, the time, the 12/24-hour setting or the locale at once, also while Autobahn
     * stays in front (a car crossing a time zone); a resume refreshes it too. Called once from `Application.onCreate`;
     * registering reads no file.
     */
    fun installClockRefresh() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            // Also sent when the 12/24-hour setting changes.
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = clockService.refresh()
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Keeps [apps] and the icons current while apps are installed, updated and removed. Called once at start. */
    fun installAppList() {
        AppList.follow(context) { packageName ->
            installed.changed(packageName)
            images.forgetIcon(packageName)
            windows.appChanged(packageName)
            apps.changed { withAssistant { onPackagesChanged() } }
        }
    }

    /** Tells Home whenever App windows mode changes (panes start or fall back to their placeholder). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun installAppWindows() {
        if (safeStart) return
        scope.launchKept {
            windows.mode.collectKept { mode ->
                controller.onIntent(AppPaneIntent.Mode(mode is ModeState.On))
                if (mode !is ModeState.On && assistant.openOn.value != null) assistant.closeTalk()
            }
        }
        // An update can leave the accessibility service on without being connected. The helper mends that once it runs again.
        scope.launchKept(Dispatchers.IO) {
            val link = ServiceLink.of(context)
            suspend fun show() = withContext(Dispatchers.Main) { assistant.runtime.onSettingsIntent(SettingsIntent.Refresh) }
            link.mend {
                show()
                windows.mode.first { it is ModeState.On }
                link.state() == ServiceState.STUCK && windows.reconnectAccessibility(ServiceLink.component(context))
            }
            show()
        }
        scope.launchKept {
            // The apps of sets that aren't near sleep like any app in the background. Low memory ends that sooner.
            windows.paneDeadlines = windows.paneDeadlines.copy(keepMillis = ASLEEP_MS)
            controller.apps.collectKept { windows.keepOnly(it) }
        }
        // Suspending the display pauses a game. A background player can have a separate service, so address its own sessions too.
        scope.launchKept {
            val windows = combine(controller.state, controller.carState, phoneWorkspace.dashboardShown, carWorkspace.dashboardShown, PlaybackWindows.Companion::of)
            var before: Pair<PlaybackWindows, Set<String>>? = null
            windows.distinctUntilChanged().combine(sleepingApps) { shown, paused -> shown to paused }
                .collectKept { current ->
                    before?.let { (old, policy) ->
                        val pause = current.first.pausedSince(old, current.second, policy)
                        if (pause.isNotEmpty()) withContext(Dispatchers.IO) {
                            pause.forEach { mediaSessions.pauseAll(it) }
                            mediaFeed.refresh()
                        }
                    }
                    before = current
                }
        }
        val keptApps = KeptApps(
            combine(controller.apps, windows.keptOutOfSight) { apps, kept -> apps.isNotEmpty() || kept > 0 },
            KeptApps.lowMemory(context), Dispatchers.IO, lowRam = limitBackground,
        )
        scope.launchKept {
            combine(carLoad, keptApps.limited) { load, short -> load.fewerApps || short }
                .distinctUntilChanged().collectKept { limit ->
                    limitBackground = limit
                    for (display in AppDisplay.entries) controller.deskMemory(display).pictures.limited = limit
                    if (limit) windows.releaseKept()
                }
        }
        context.registerComponentCallbacks(keptApps.callbacks())
        scope.launchKept { keptApps.watch() }
        phoneLock.start(CoroutineScope(scope.coroutineContext + Dispatchers.Default))
        scope.launchKept { phoneLock.repairWindows(controller::onIntent) }
        scope.launchKept(Dispatchers.IO) { carsWhileLocked.load() }
        scope.launchKept { carWhileLocked.follow() }
        // For a car that shows nothing: whether it may, and how far its picture is. No word about which car it is.
        scope.launchKept {
            combine(carWhileLocked.state, carSources.flatMapLatest { it.state }.map { it.phase to it.surface.phase }.distinctUntilChanged()) { now, (link, picture) ->
                "car ${now.stay}: ${now.leave}, open ${now.open}${if (now.barred) ", barred" else ""}, link $link, picture $picture"
            }.distinctUntilChanged().collectKept { Log.i("Autobahn", it) }
        }
        scope.launchKept {
            carSources.flatMapLatest { it.state }.map { it.otherServices }.distinctUntilChanged().collectKept {
                if (it.isNotEmpty()) Log.i("Autobahn", "car offers services $it (8 turns, 9 what plays, 10 calls)")
            }
        }
        // Taken back in the middle of a session, such as by Lockdown: what was being said there ends too.
        scope.launchKept {
            carWhileLocked.state.map { it.open == true }.distinctUntilChanged().drop(1).collectKept { open ->
                if (!open) {
                    mediaKeys.interrupt()
                    withAssistant { endPrivateTalk(TalkSurfaceKind.CAR) }
                }
            }
        }
        // A car can stay open after the phone locks even though it may no longer read messages.
        scope.launchKept {
            combine(phoneLock.state, carWhileLocked.state) { lock, now -> (lock != PhoneLock.OPEN) to now.trusted }
                .distinctUntilChanged().collectKept { (locked, trusted) ->
                    if (locked) withAssistant {
                        endPrivateTalk(TalkSurfaceKind.PHONE)
                        if (!trusted) endPrivateTalk(TalkSurfaceKind.CAR)
                    }
                }
        }
        // The question is on the phone, for whoever has it in their hand.
        scope.launchKept {
            combine(carWhileLocked.state, phoneLock.state, inSight) { now, lock, here -> now.leave == Leave.ASK && now.open == true && lock == PhoneLock.OPEN && !here }
                .distinctUntilChanged().collectKept { if (it) phone.offerCarQuestion() else phone.forgetCarQuestion() }
        }
        // How apps looked last goes with them and with the lock, also while no desk is drawn.
        for (display in AppDisplay.entries) controller.deskMemory(display).pictures.let { pictures ->
            scope.launchKept {
                val onCar = display == AppDisplay.CAR
                phoneLock.on(onCar).collectKept { pictures.locked = it != PhoneLock.OPEN }
            }
            scope.launchKept {
                controller.stateOn(display == AppDisplay.CAR).map { ui ->
                    ui.document?.openPanes.orEmpty().filter { ui.appPanes[it.id]?.protected != true }.associate { it.id to it.content.key }
                }.distinctUntilChanged().collectKept { pictures.open = it }
            }
        }
        // Behind another app Android says nothing about the lock, and freezes Autobahn after 10 s. So the pictures go before that.
        scope.launchKept {
            inSight.collectLatest { here ->
                if (here) return@collectLatest
                withTimeoutOrNull(UNWATCHED_MS) { while (!phoneLock.hidesApps()) delay(LOOK_MS) }
                controller.deskMemory(AppDisplay.PHONE).pictures.clear()
            }
        }
        // The car picture's host reports its profile while it is composed: app panes run there meanwhile.
        scope.launchKept {
            car.state.map { it.profile }.distinctUntilChanged().collectKept { profile ->
                controller.onIntent(AppPaneIntent.Host(onCar = profile != null))
            }
        }
    }

    /** How each car's picture and touch are corrected, and the four-corner check. Opens nothing until read. */
    val carPictures: CarPictures = CarPictures(SharedPreferencesPictureStore(context))

    /** The projection identity. Opening it reads a file: call only off the main thread. */
    val identityVault: IdentityVault by lazy { AndroidIdentityVault.create(context) }

    /** The certificate a car needs, as it is stored. Null until it was read, for which the first look at this asks. */
    val certificate: StateFlow<IdentityStatus?> by lazy {
        flow { emitAll(identityVault.status) }.flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)
    }

    /** There is a certificate, in whatever state: this phone is for a car as well. Without one no car can connect. */
    val forCar: Boolean get() = certificate.value.let { it != null && it != IdentityStatus.None }

    /** Where the car link is read from; the debug bench can replace the USB service with itself. */
    val carSources: MutableStateFlow<CarSource> = MutableStateFlow(
        CarSource(
            context.getString(R.string.car_source_usb),
            CarProjection.state,
            CarProjection.timedSensors,
            CarProjection.lastHeardAtMs,
            simulated = false,
            lastCarDataAtMs = CarProjection.lastCarDataAtMs,
            sensorChannel = CarProjection.sensorChannelEvents,
            sensorStatus = CarProjection.sensorStatus,
        ),
    )

    /** What is held back now because the phone is warm or short of memory while it makes the car's picture. */
    internal val carLoad: StateFlow<Load> = carLoad(carSources, scope)

    /**
     * Car session ids, unique across attaches and process restarts: a counter in a private preferences file (read and
     * written on the car link's worker, when a session starts) plus a random tag.
     */
    private val sessionIds: SessionIds = run {
        val counter by lazy {
            SharedPreferencesSessionCounter(
                context.getSharedPreferences(SharedPreferencesSessionCounter.FILE, Context.MODE_PRIVATE),
            )
        }
        SessionIds.of({ counter.next() })
    }

    val car: CarCoordinator = CarCoordinator(
        scope = CoroutineScope(scope.coroutineContext + controller.editorDispatcher),
        sources = carSources,
        bridgeFactory = { listener -> CarLinkBridge({ deviceMonitor }, vehicleClock, listener, sessionIds) },
        home = controller.carState,
        send = controller::onIntent,
        listener = object : CarLinkListener {
            override fun onConnected(generation: Int) {
                // A car (real or bench) replaces a simulated drive: one source of vehicle data at a time, so a
                // simulation can never add its samples to a real car's session.
                developer?.onCarConnected()
                vehicleSimulated.value = carSources.value.simulated
            }

            override fun onDisconnected() {
                mediaKeys.interrupt()
                withAssistant { onCarDisconnected() }
                scope.launch {
                    carWorkspace.reset()
                    homeBanners.reconcile()
                }
            }

            override fun onReconnected() = withAssistant { onCarReconnected() }

            override fun onReleased() {
                vehicleSimulated.value = false
                scope.launch {
                    homeBanners.onlyCalls = false
                    carWorkspace.reset()
                    homeBanners.reconcile()
                }
                withAssistant {
                    // The car's Talk surface is gone with its picture.
                    if (openOn.value == TalkSurfaceKind.CAR) closeTalk()
                    onCarGone()
                }
            }
        },
    )

    /** Shows Android's microphone prompt; set by the activity while it is in front, null otherwise. */
    @Volatile
    var micPermission: MicPermissionRequester? = null

    /** The same for other permissions. Set and cleared with it. */
    @Volatile
    var permissions: PermissionRequester? = null

    private val carAudio = CarAudioBridge(
        object : CarAudioLink {
            override val formats get() = CarProjection.state.value.audioFormats ?: CarAudioFormats()

            override fun microphone() = CarProjection.openMicrophone().map { it.pcm }

            override fun canPlay(source: AudioConfig) = CarProjection.canPlayReply(source)

            override suspend fun play(pcm: kotlinx.coroutines.flow.Flow<ByteArray>, source: AudioConfig) = CarProjection.playReply(pcm, source)
        },
        scope,
    )

    /** What Talk's microphone and voice are doing. With Talk closed its runtime is not even asked for. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun talkActivity() = if (safeStart) flowOf(TalkActivity.NONE) else flow {
        emitAll(assistant.openOn.flatMapLatest { open ->
            if (open == null) flowOf(TalkActivity.NONE) else assistant.runtime.talk.map {
                // It says nothing more before somebody answers.
                if (it.confirmation != null && it.mic == MicState.THINKING) TalkActivity.NONE else talkActivity(it.mic)
            }
        })
    }.distinctUntilChanged()

    /** Talk's own sounds, for a dictated reply too: one owner, so none of them lands in speech. */
    private fun talkSounds(): TalkSounds = if (safeStart) TalkSounds.NONE else assistant.runtime.sounds()

    private fun speechPreferences() = if (safeStart) SpeechPreferences.NONE else assistant.runtime.speechPreferences()

    /**
     * Hears and answers messages by voice, through the car while it shows Autobahn, and says what Autobahn says by itself. Talk
     * and this never overlap.
     */
    internal val spokenMessages: SpokenMessages by lazy {
        val projecting = { car.state.value.projecting && !car.state.value.simulated }
        SpokenMessages(
            scope, homeBanners, VoiceTurn(talkActivity()) { withAssistant { quiet() } },
            androidMessageVoice(context, ::talkSounds, { ProjectionSpeaker.takeIf { projecting() && it.present } }),
            androidMessageEar(context, scope, projecting, ::talkSounds, ::speechPreferences) { micPermission.takeUnless { projecting() } },
            calls = calling, now = SystemClock::elapsedRealtime,
            journal = journal,
        )
    }

    /** The phone rings, or a call goes on. */
    private val calling get() = combine(phoneCalls.ringing, phoneCalls.going) { rings, goes -> rings != null || goes != null }

    /**
     * The assistant. Off by default: then nothing network- or microphone-related exists, and Talk explains why. It
     * runs on the editor's worker, with the device's driving monitor (the car link feeds it).
     */
    val assistant: AssistantHost by lazy {
        AssistantHost(
            editorScope = CoroutineScope(scope.coroutineContext + controller.editorDispatcher),
            controller = controller,
            registry = tileRegistry,
            monitor = deviceMonitor,
            signals = signalRegistry,
            vehicleClock = vehicleClock,
            clock = clock,
            car = car.state,
            carAudio = {
                car.state.value.let { if (!it.projecting) null else if (it.simulated) developer?.simulatedCarAudio else carAudio.seam() }
            },
            micPermission = { micPermission },
            // Resolved when the automation stores are opened, on a worker: getNoBackupFilesDir() checks the disk.
            dataDir = { context.noBackupFilesDir.toPath() },
            create = { s, deps -> AssistantAndroid.create(context, s, deps) },
            appPaneHosting = appWindowsHosting,
            capability = capability,
            // Release builds have no developer tools and never simulate, so this is always true there.
            automationsLive = { !vehicleSimulated.value || developer?.realAutomationsWhileSimulated == true },
            boot = ::bootClock,
            launcherApps = apps::list,
            units = {
                displayPreferences.units.value.units(Locale.getDefault()).copy(hour24 = DateFormat.is24HourFormat(context))
            },
            displayWords = {
                context.getString(if (it == TalkSurfaceKind.CAR) R.string.display_car else R.string.display_phone)
            },
            automationPorts = automationPorts,
            automationText = { id, args -> context.getString(id, *args.toTypedArray()) },
            // Android asks for longer where the person reads or presses more slowly.
            automationStaysMs = {
                context.getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(
                    RunLines.STAYS_MS.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
                ).toLong()
            },
            localTime = LocalDateTime::now,
            savedPlaces = KeptPlaces(places, { context.getString(pinName(it)) }, ::projecting),
            route = routes,
            here = here,
            player = KeysPlayer(lastMusic) { mediaKeys },
            permissions = { permissions },
            phoneControls = PhoneControls(context) {
                PhoneSurroundings(assistant.display == TalkSurfaceKind.CAR, phoneSound.awayFromPhone(), WirelessProjection.state.value.active)
            },
            clockApp = PhoneClock(context) {
                if (phoneLock.now(onCar = false) != PhoneLock.OPEN) R.string.clock_locked else if (!inSight.value) R.string.clock_behind else null
            },
            own = OwnAutobahn(
                context, scope, controller, phonePages, { assistant }, { carSources.value }, { carLoad.value },
            ),
            // Also where the display shows no calls, or the calling app doesn't say what its notification is.
            ringing = { assistantCalls.ringing != null },
            calling = { assistantCalls.ringing != null || assistantCalls.going != null },
            carSoundMixed = { appSound.flowing },
            messages = shadeMessages,
            calls = assistantCalls,
            freeMicrophone = { withContext(Dispatchers.Main.immediate) { spokenMessages.giveWay() } },
            phoneLock = { phoneLock.now(onCar = it == TalkSurfaceKind.CAR) },
            sayMicrophoneNotAllowed = {
                val words = context.getString(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_problem_needs_phone)
                scope.launch { spokenMessages.announcer.say(words, Urgency.PASSING) }
            },
            needs = setupNeeds(context, ::forCar) { assistant.runtime.settings.value.restrictedSettingsLikely },
            repliesByVoice = { bannerAccess.on && bannerAccess.shows == BannerDetail.TEXT },
            version = appVersion(context),
            journal = journal,
            openPage = { url, app -> pageWindows.open(url, app) },
        )
    }

    /** The messages in the phone's notifications, looked at when the person asks the assistant. */
    private val shadeMessages by lazy {
        ShadeMessages(context, homeBanners, trustedCar = {
            assistant.display == TalkSurfaceKind.CAR && projecting() && carWhileLocked.state.value.trusted && carAccess() != null
        })
    }

    private val assistantCalls by lazy {
        AssistantCalls(context, phoneCalls, shadeMessages) {
            inSight.value && !projecting() && assistant.openOn.value == TalkSurfaceKind.PHONE && phoneLock.now(onCar = false) == PhoneLock.OPEN
        }
    }

    /** Music and routes for automations, through the owners a person's own tap goes to. */
    private val automationPorts = object : AutomationPorts {
        override suspend fun music(key: MediaKey, current: () -> Boolean, late: (ConnectMusic?) -> Unit): MediaKeyResult? {
            val source = carSources.value
            val generation = source.state.value.generation.takeIf { car.state.value.phase != CarLinkPhase.NONE }
            fun valid() = current() && if (generation == null) car.state.value.phase == CarLinkPhase.NONE else
                carSources.value === source && source.state.value.generation == generation && car.state.value.phase == CarLinkPhase.CONNECTED
            val ready: (() -> Boolean)? = if (generation == null) null else ({
                appSound.flowing || phoneSound.routedToCar(source.state.value.carMarks?.let { it.paired ?: it.bluetooth })
            })
            return mediaKeys.automate(key, ::valid, phoneSound, ready, late)
        }

        override fun playingSession() = mediaKeys.playingSession()

        override suspend fun pauseSession(token: Any) = mediaKeys.pauseSession(token)

        override fun playing() = mediaSessions.read().sessions.any { it.playback == Playback.PLAYING }

        override fun musicAllowed() = mediaSessions.read().consent == MediaConsent.GRANTED

        override fun savedPlaceId(label: String): String? {
            val saved = places.state.value?.places ?: return null
            return saved.singleOrNull { place ->
                PlacesService.same(place.label, label) || place.alsoCalled.any { PlacesService.same(it, label) }
            }?.automationId
        }

        override fun savedPlaceName(id: String) = places.state.value?.places?.firstOrNull { it.automationId == id }?.label

        override suspend fun navigate(placeId: String, onCar: Boolean, current: () -> Boolean): NavOutcome? {
            val generation = carAccess()
            val editor = controller.carEditor
            return places.navigateSaved(placeId, onCar) {
                current() && if (onCar) generation != null && carAccess() == generation && editor != null && controller.carEditor === editor && projecting()
                else car.state.value.phase == CarLinkPhase.NONE
            }
        }

        override fun canNavigate(): Boolean = mapApps().isNotEmpty()
    }

    /**
     * This boot, for automation cooldowns across a reboot: Android's boot count (API 24+), the wall clock, and
     * [vehicleClock] (`elapsedRealtime`), which reads 0 at boot. An unknown boot count leaves the boot unknown.
     */
    private fun bootClock(): BootClock {
        val count = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
        } catch (e: Settings.SettingNotFoundException) {
            null
        }
        return BootClock(count?.let { "boot-$it" }, bootStartMs = 0, wall = System::currentTimeMillis)
    }

    init {
        if (!safeStart) scope.launchKept(controller.editorDispatcher) { car.state.collectKept(carDisplays::follow) }
        scope.launchKept {
            car.state.map { it.projecting }.distinctUntilChanged().collectKept { homeBanners.carSession = it }
        }
        scope.launchKept { carWhileLocked.state.map { it.trusted }.distinctUntilChanged().collectKept { homeBanners.carGoesOn = it } }
        // The phone rings: nothing of Autobahn's speaks or listens over it. Once a call, or a name that shows a moment later would
        // close the Talk that somebody has opened to say "answer".
        scope.launchKept {
            phoneCalls.ringing.map { it?.key }.distinctUntilChanged().filterNotNull().collectKept {
                spokenMessages.quiet()
                withAssistant { if (openOn.value != null) closeTalk() }
            }
        }
    }

    private fun talkSurface(onCar: Boolean) = if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE

    /** Connects rail Talk and pane taps to the assistant and starts it. Called once from `Application.onCreate`. */
    fun installAssistant() {
        if (safeStart) {
            controller.talkHook = object : HomeController.TalkHook {
                override fun talk(onCar: Boolean) = controller.tell(context.getString(R.string.safe_start_assistant), onCar)
            }
            return
        }
        places.load()
        val a = assistant
        MapHost.current = MapHost(
            guiding = ::routeApp,
            // During a car session the phone is away, whichever display Talk was opened on.
            window = { to, preview -> routeWindows.open(to, preview, onCar = projecting())?.response() },
            routeRunning = { routeAhead.running.value != null },
            phoneAway = phoneLock::hidesApps,
            inCar = ::projecting,
            started = routeAhead::started,
        )
        controller.talkHook = object : HomeController.TalkHook {
            override fun talk(onCar: Boolean) = a.openTalk(talkSurface(onCar))

            override fun paneTapped(pane: PaneId, onCar: Boolean) = a.onPaneTapped(pane, talkSurface(onCar))

            override fun manualTakeover(pane: PaneId, onCar: Boolean) = a.onManualTakeover(pane, talkSurface(onCar))

            override fun close(onCar: Boolean): Boolean {
                val surface = talkSurface(onCar)
                if (a.openOn.value != surface) return false
                a.closeTalk()
                return true
            }
        }
        a.start()
    }

    /** Never use the previous car's permission during a handoff. */
    private fun carAccess(): Int? {
        if (car.state.value.phase != CarLinkPhase.CONNECTED) return null
        val now = carWhileLocked.state.value
        return now.generation.takeIf { now.open == true && it == carSources.value.state.value.generation }
    }

    /** The steering wheel's playback keys, on the session the edge shows. */
    private val mediaKeys by lazy {
        CarMediaKeys(
            mediaSessions, { mediaFeed.state.value }, mediaFeed::refresh, scope, Dispatchers.IO.limitedParallelism(1),
            resume = musicResume::resume, carAccess = ::carAccess,
        ) {
            it.message(context.resources)?.let { words -> controller.tell(words, onCar = true) }
        }
    }

    /** What `:car` shows on the car screen and where its keys go. */
    val carUi: CarUi = CarUi(
        content = { CarPictureHost(this) { CarDashboard(this) } },
        keys = object : CarKeyListener {
            override fun onHome() {
                val generation = carAccess() ?: return
                carPictures.endCheck()
                scope.launch {
                    if (carAccess() != generation) return@launch
                    val key = car.state.value.profile?.let(CarKeyIntents::home) ?: return@launch
                    carWorkspace.route(key.intent) { controller.onIntent(key.copy(intent = it)) }
                }
            }

            override fun onBackUnhandled() {
                val generation = carAccess() ?: return
                scope.launch {
                    if (carAccess() != generation) return@launch
                    val key = car.state.value.profile?.let(CarKeyIntents::back) ?: return@launch
                    carWorkspace.route(key.intent) { controller.onIntent(key.copy(intent = it)) }
                }
            }

            override fun onMedia(key: MediaKey) = mediaKeys.press(key)

            override fun onTalk(event: TalkEvent) {
                val generation = carAccess() ?: return
                val profile = car.state.value.profile ?: return
                val key = CarKeyIntents.talk(profile, event) ?: return
                scope.launch {
                    if (carAccess() == generation && car.state.value.profile == profile) {
                        carWorkspace.route(key.intent) { controller.onIntent(key.copy(intent = it)) }
                    }
                }
            }
        },
    )

    /**
     * Hands the car screen to `:car`. Called from `Application.onCreate`, so it is in place again after process death
     * before the next cable attach. Does no I/O: the vault is opened only when a session asks for the identity.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun installCar() {
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        CarProjection.install(
            CarProjectionConfig(
                ui = carUi,
                session = CarProjectionConfig.DEFAULT_SESSION.copy(correctionFor = carPictures::forCar),
                identitySource = { withContext(Dispatchers.IO) { identityVault.loadForSession() } },
                openApp = open,
                onFailure = problems::record,
                locate = locationAccess.allowed,
                onPictureFailure = recovery::carriedOn,
                phoneSound = appSound,
                status = CarStatusFeed(
                    mediaFeed.state, routeAhead.turn, routeAhead.running, phoneCalls.ringing, phoneCalls.going,
                    open = combine(carWhileLocked.state, carSources.flatMapLatest { it.state }.map { it.generation }.distinctUntilChanged()) { now, generation ->
                        now.open == true && now.generation == generation
                    },
                    clockwise = carSources.flatMapLatest { it.state }.map { it.driverOnRight },
                    elapsed = SystemClock::elapsedRealtime,
                ).status(),
            ),
        )
        car.start()
        if (safeStart) return
        scope.launchKept(Dispatchers.Default) {
            locationAccess.refresh()
            // Earlier builds kept where the car was parked. Nothing could show or delete that any more.
            context.deleteSharedPreferences("parking")
        }
    }

    val developer: DeveloperTools? by lazy { developerFactory(this) }

    /** What a fresh install opens with, and Reset returns to: nothing. The acceptance tests start with windows they can press. */
    fun defaultScreen(): ScreenDocument = developer?.testLayout ?: DefaultScreens.empty()

    internal fun contentName(content: PaneContent, res: android.content.res.Resources): String = when (content) {
        is PaneContent.App -> content.label ?: content.packageName
        is PaneContent.Tile -> environment.tile(content.tileId)?.let { res.getString(it.title) }.orEmpty()
        else -> ""
    }

    fun deviceProfile(): DisplayProfile {
        val m = context.resources.displayMetrics
        return DisplayProfile(
            context.getString(R.string.profile_this_device),
            maxOf(1, m.widthPixels),
            maxOf(1, m.heightPixels),
            maxOf(1, m.densityDpi),
        )
    }

    private fun clockFormat() = ClockFormat(DateFormat.is24HourFormat(context), Locale.getDefault(), ZoneId.systemDefault())

    companion object {
        /** Under the app's private files directory; `:core`'s FileScreenStore owns everything inside. */
        const val SCREENS_DIR: String = "screens"

        /** How long an app of a set nobody looks at is kept asleep. After that it starts anew. */
        private const val ASLEEP_MS = 60 * 60_000L

        /** How long how the phone's apps looked is kept while another app is in front, and how often the lock is looked at meanwhile. */
        private const val UNWATCHED_MS = 5_000L
        private const val LOOK_MS = 250L

        /** The Places list (kept and gone to). */
        const val PLACES_FILE: String = "places/places.json"

        /** Under the no-backup directory: what was learned about a car belongs to this phone and that car. */
        const val GEAR_DELIVERY_FILE: String = "vehicle/gear-delivery.json"
    }
}
