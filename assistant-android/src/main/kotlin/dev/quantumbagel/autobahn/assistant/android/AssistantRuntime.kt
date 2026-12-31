// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.settings.ModelPageAction
import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.audio.RoutedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechPreferences
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.control.AssistedAppControl
import dev.quantumbagel.autobahn.assistant.android.control.ControlReasons
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidAppCatalog
import dev.quantumbagel.autobahn.assistant.android.ports.PermissionRequester
import dev.quantumbagel.autobahn.assistant.port.AutobahnPort
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidMediaCatalog
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.WhatToSay
import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.AppWindowsTools
import dev.quantumbagel.autobahn.assistant.android.ports.ClockToday
import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.PageFetcher
import dev.quantumbagel.autobahn.assistant.android.ports.OpenPlaces
import dev.quantumbagel.autobahn.assistant.android.ports.SearchServices
import dev.quantumbagel.autobahn.assistant.android.ports.WebPages
import dev.quantumbagel.autobahn.assistant.android.ports.WeatherServices
import dev.quantumbagel.autobahn.assistant.android.ports.clientName
import dev.quantumbagel.autobahn.assistant.android.settings.SearchCheck
import dev.quantumbagel.autobahn.assistant.android.settings.SearchKind
import dev.quantumbagel.autobahn.assistant.port.PageOpener
import dev.quantumbagel.autobahn.assistant.port.ParkedCarPort
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.PlacesResponse
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAcceptance
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.PackageSource
import dev.quantumbagel.autobahn.assistant.android.ports.ResolvedComponent
import dev.quantumbagel.autobahn.assistant.android.ports.PollingOutcomeWatcher
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTester
import dev.quantumbagel.autobahn.assistant.android.provider.checkToolCalling
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.VaultChatProvider
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsUiState
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsController
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SystemScreens
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkController
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.android.ui.TalkUiState
import dev.quantumbagel.autobahn.assistant.android.ui.UiConfirmationPort
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.dashboard.ModeSwitch
import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.dashboard.WindowApps
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.android.journal.JournalFiles
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.workflow.InMemoryWorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.MetricsSnapshot
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.CallsPort
import dev.quantumbagel.autobahn.assistant.port.ContactsPort
import dev.quantumbagel.autobahn.assistant.port.MessagesPort
import dev.quantumbagel.autobahn.assistant.port.PeoplePorts
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.RailNavigator
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.TextingPort
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.reasoningEffort
import dev.quantumbagel.autobahn.assistant.rail.RailCommands
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tools.AutomationHost
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.arrange.SetMemory
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.pane.PaneRuntime
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the app hands the assistant. Every lambda is read when needed, so the app can supply things that appear later
 * (the editor once Home has opened its store, the car seam once a car is connected).
 */
class AssistantDeps(
    /**
     * `:core`'s editor of the display the person asks from, read at every use; null until Home has opened it. The session
     * only edits through it. Say [AssistantRuntime.onDisplayChanged] when it becomes another one.
     */
    val editor: () -> ScreenEditor?,
    val tiles: TileRegistry,
    val profile: () -> DisplayProfile,
    val monitor: DrivingMonitor,
    val rail: RailNavigator,
    val panes: PaneRuntime? = null,
    val outcomes: OutcomeWatcher = PollingOutcomeWatcher(),
    val automation: AutomationHost? = null,
    val appLabel: (String) -> String? = { null },
    /** Shows a failed pane again for Retry; null when the host has no such hook (Retry by voice then says so). */
    val showAgain: ((PaneId, PaneContent) -> Unit)? = null,
    /** The pane the person last focused, for "it", "smaller" without a pane; default: the pane runtime's focus. */
    val focus: (() -> PaneId?)? = null,
    val displayMode: () -> DisplayMode = { DisplayMode.LOCAL },
    /** Shows the RECORD_AUDIO prompt; null while no phone Activity is in front. */
    val micPermission: () -> MicPermissionRequester? = { null },
    /** The car's microphone and reply audio, when a car is connected and the car module provides them. */
    val carAudio: () -> CarAudioSeam? = { null },
    /** Whether Talk right now should use the car's audio rather than the phone's. */
    val useCarAudio: () -> Boolean = { false },
    /**
     * Whether the microphone may open now: the app's Talk surface, which shows the microphone indicator, is open and on
     * screen. Read on the runtime's dispatcher at every step that could open capture. The default (always) suits a host
     * whose Talk surface is always visible while the runtime lives.
     */
    val captureAllowed: () -> Boolean = { true },
    /**
     * Whatever else of the host's listens or speaks gives way to Talk; returns once its microphone is closed. Called before
     * every capture. The other way round it is [AssistantRuntime.quiet].
     */
    val freeMicrophone: suspend () -> Unit = {},
    /** The phone rings: no sound of Autobahn's over it. Read for every sound, on any thread. */
    val ringing: () -> Boolean = { false },
    /** It rings, or a call goes on: the sound is the call's, and Talk only listens then. Read as [ringing] is. */
    val calling: () -> Boolean = ringing,
    val clock: Clock = Clock.SYSTEM,
    /**
     * Whether apps can run inside panes now (Autobahn's App windows mode), read at every tool call. The default is a
     * host without that mode, which keeps the earlier behaviour.
     */
    val appPaneHosting: AppPaneHosting = AppPaneHosting.NONE,
    /**
     * The app's own assistant tools, added to the same registry as the built-in ones (`ToolRegistry.with`), so they pass
     * the same deterministic gate and appear in the tool declarations; nothing in the session or prompt changes. They are
     * registered only while the assistant is on. A name that is a built-in tool's ([BuiltInToolNames]), a duplicate, or
     * an invalid tool is refused here, when the deps are built, with an [IllegalArgumentException] naming it.
     */
    val extraTools: List<Tool> = emptyList(),
    /** The host's own list of launchable apps, read on the runtime's dispatcher; null asks the package manager. */
    val launcherApps: (() -> List<ResolvedComponent>)? = null,
    /** The units the person reads the car's values in, read at every tool call. */
    val units: () -> UnitSystem = { UnitSystem.METRIC },
    /** Which display [editor] is of, in words that follow "on"; null while there is only one. */
    val display: () -> String? = { null },
    /** Changes day or night on that display alone; null: as an edit of its layout. */
    val modeSwitch: () -> ModeSwitch? = { null },
    /** Whether an editor's display is still there, for "undo that" after the car is gone. */
    val isOpen: (ScreenEditor) -> Boolean = { true },
    /** What that display remembers of its sets, shared with the host's own way to put apps there. Null: the assistant's own. */
    val setMemory: (() -> SetMemory)? = null,
    /** The apps in that display's windows; null when they can't be reached. */
    val windowApps: () -> WindowApps? = { null },
    /** A tool has edited a display, see [DashboardHost.edited]. */
    val edited: (ScreenEditor, ScreenDocument, Boolean) -> Unit = { _, _, _ -> },
    /** The places the person keeps, for "go to work", also while the model cannot be reached. It gets their names at most. */
    val savedPlaces: SavedPlacesPort? = null,
    /** Shows a web page in a browser window on the display that asked; null: pages can only be read. */
    val pageOpener: PageOpener? = null,
    /** Messages in the phone's notifications, and its calls: the app has the notification access for them. */
    val messages: MessagesPort? = null,
    val calls: CallsPort? = null,
    /** The route a map app runs, and which app takes the next one. */
    val route: RoutePort? = null,
    /** Where the person is, looked up only when a request needs it. */
    val here: HerePort? = null,
    val parked: ParkedCarPort? = null,
    /** The person reads 20:05, not 8:05 PM. */
    val hour24: () -> Boolean = { true },
    /** The player the wheel's playback keys are for, for "pause" and "next" without an app's name. */
    val player: PlayerPort? = null,
    /** The phone's lock, which hides every app in a window and holds back what would open on the phone. */
    val phoneLock: PhoneLockPort = PhoneLockPort { null },
    /** A question that waits can't be answered where it was asked any more: that phone is locked, and it isn't open in the car. */
    val questionLost: () -> Boolean = { false },
    /** The timers, reminders and lists. They are the host's, because they ring with the assistant off too. */
    val day: Day? = null,
    /** Vehicle signals the registry knows by name, but that no car reports here. */
    val unreadable: Set<SignalId> = emptySet(),
    /** Asks Android for permissions where the person is now; null in the car, and while no phone Activity is in front. */
    val permissions: () -> PermissionRequester? = { null },
    /** The phone's volume, Do Not Disturb, flashlight and brightness; null leaves their tool out. */
    val phoneControls: PhoneControlsPort? = null,
    /** The host's own settings, alerts, connection and pages. */
    val autobahn: AutobahnPort? = null,
    /** What the host's own features need from Android: a row each on "Ready for the car". */
    val needs: List<CarNeed> = emptyList(),
    /** The host's version. The weather services are told which app asks. */
    val version: String = "dev",
    /** Hears what happens, step by step, while the person records it. The host tells it of what comes by itself: timers, automations. */
    val journal: Journal = Journal(),
) {
    init {
        val clash = extraTools.map { it.name }.filter { it in BuiltInToolNames.ALL }
        require(clash.isEmpty()) {
            "extra assistant tool names collide with built-in tools: ${clash.joinToString()}; choose another name"
        }
        // Name shape, unique names, parameters: the registry's own checks, run now rather than at switch-on.
        ToolRegistry.of(extraTools)
    }
}

/**
 * The app in [pane], for assisted control. Null while the window is minimized: it is still attached, but not there to
 * operate. The app's grants are kept for when it is restored.
 */
internal fun ScreenEditor.shownApp(pane: PaneId): PaneContent.App? =
    live.layout.shownPanes.firstOrNull { it.id == pane }?.content as? PaneContent.App

/** Every tool name `:assistant`'s `StandardTools.registry` can register (pinned by a test against the real registry). */
object BuiltInToolNames {
    val ALL: Set<String> = setOf(
        "web_search",
        "web_read",
        "web_open",
        "places_search",
        "places_compare",
        "place_hours",
        "installed_apps",
        "media_search",
        "media_control",
        "navigate",
        "vehicle_reading",
        "windows_describe",
        "window_place",
        "window_change",
        "window_close",
        "window_app",
        "sets",
        "layout_open",
        "layout_manage",
        "autobahn",
        "undo",
        "app_action",
        "calendar_read",
        "calendar_change",
        "phone_control",
        "automation_propose",
        "automation_list",
        "automation_change",
        "remember_preference",
        "forget_preference",
        "timer",
        "reminder",
        "wake_alarm",
        "list",
        "messages_read",
        "message_reply",
        "message_send",
        "message_handle",
        "call_start",
        "call_control",
        "contact_name",
        "route_status",
        "route_change",
        "map_app",
        "saved_places",
        "place_keep",
        "parked_car",
        "weather",
    )

    /** What those can bring in ([Tool.holds]), known also while the assistant is off. Pinned by a test like the names. */
    val PRIVATE_DATA: Set<PrivateData> = setOf(
        PrivateData.LISTS_AND_REMINDERS, PrivateData.PLACES_AND_ROUTE, PrivateData.LOCATION, PrivateData.NOW_PLAYING, PrivateData.MESSAGES, PrivateData.CALLS_AND_CONTACTS, PrivateData.CALENDAR,
    )
}

/**
 * Everything Android-specific the runtime creates. [AndroidAssistantPlatform] is the real one; tests count calls.
 * Settings, vaults and the preference file are opened at once (local files only); every other method is called only
 * when the person has switched the assistant on, or presses a button that needs it.
 */
interface AssistantPlatform {
    val ownPackage: String
    val poster: Poster

    fun settings(): KeyValueStore

    fun vault(field: CredentialField): CredentialVault

    /** Destroys the key kept as [name] for a voice service Autobahn no longer has, without opening it. True once it is verified gone. */
    fun removeOldKey(name: String): Boolean = true

    fun preferences(): PreferenceStore

    fun workflowStore(): WorkflowStore = InMemoryWorkflowStore()

    /** Where [PeopleBook] keeps what it learned. */
    fun peopleStore(): PreferenceStore = InMemoryPreferenceStore()

    /** Where [WayBook] keeps the ways through apps that worked. */
    fun wayStore(): PreferenceStore = InMemoryPreferenceStore()

    /** The version of an app that is installed. 0 where that can't be told. */
    fun appVersion(packageName: String): Long = 0

    /** The phone's contacts; null where there are none to ask. */
    fun contacts(): ContactsPort? = null

    fun texting(): TextingPort? = null

    fun access(): SpecialAccessControls

    fun screens(): SystemScreens

    fun http(): HttpPort

    /** Where recordings go; null: there are none. [facts] is what each one says first. Makes nothing until something is written. */
    fun recordings(facts: () -> Map<String, Any?>): JournalFiles? = null

    /** The app's version and the phone, for the first line of a recording. */
    fun about(): Map<String, Any?> = emptyMap()

    /** Fetches web pages for the person. A platform that doesn't say has no web. */
    fun pages(): PageFetcher = PageFetcher { throw java.net.UnknownHostException() }

    fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort

    fun carAudio(seam: CarAudioSeam, permission: () -> MicPermissionRequester?, scope: CoroutineScope): ManagedAudioPort

    fun voices(): List<String>

    fun packages(): PackageSource

    fun mediaGateway(): MediaBrowserGateway

    /** Notification-access media sessions; only consulted when the person opted in. */
    fun activeSessions(): ActiveSessions

    /** The phone certainly has no network that carries anything now. In doubt it has one. */
    fun offline(): Boolean = false

    fun intents(): IntentLauncher

    /** The phone's calendars; null leaves their tools out. [ask] as in [AssistantDeps.permissions]. */
    fun calendar(ask: () -> PermissionRequester?): CalendarPort? = null

    fun accessibility(): A11yHost?

    /** Why there is no [accessibility], in a sentence for the person. */
    fun accessibilityMissing(): String = ControlReasons.SERVICE_NOT_ENABLED

    fun listenAccessibility(listener: ((A11yEvent) -> Unit)?)

    /**
     * The packages whose events the accessibility service should report (those with the control grant). Kept by the
     * platform across service connections; the default applies them to the service connected now, if any.
     */
    fun watchAccessibility(packages: Set<String>) {
        accessibility()?.restrictEventsTo(packages)
    }

    /**
     * The runtime hands over the poster of its serialized dispatcher before it builds anything: ports created after
     * this deliver their events through [poster] = that one. The default keeps the platform's own poster.
     */
    fun bindPoster(poster: Poster) = Unit

    /** As [bindPoster], for Talk's sounds: where they are played from and whether the person wants them now. */
    fun bindSounds(scope: CoroutineScope, on: () -> Boolean) = Unit

    /** As [bindPoster], for the recognizers: what each is told as it starts to listen. */
    fun bindSpeech(wanted: () -> SpeechPreferences) = Unit

    /** As [bindPoster], for the sound during a call. */
    fun bindCalls(calling: () -> Boolean) = Unit

    /** The languages the phone's recognizers offer, as language tags. Empty: they don't say. */
    suspend fun speechLanguages(): List<String> = emptyList()

    /** Talk's sounds on the phone, or through [car]. All of them are one owner: one sound at a time. */
    fun sounds(car: CarAudioSeam?): TalkSounds = TalkSounds.NONE
}

/** The microphone doesn't wait longer than this for the names of the kept places. */
private const val NAMES_MS = 300L

/** A longer name isn't said in full. */
private const val MAX_NAME = 40

/** The live assistant: built when switched on, closed when switched off. */
private class Live(
    val session: AssistantSession,
    val talk: TalkController,
    val audio: ManagedAudioPort,
    val media: AndroidMediaCatalog,
    val control: AssistedAppControl,
    val rail: RailCommands,
)

/**
 * The assembly. With the assistant off it holds settings and the Talk state "Assistant is off", and nothing else:
 * no HTTP port, no recognizer, no speech engine, no media connection, no accessibility listener. Switching on builds
 * one [AssistantSession] with the real ports; switching off ends it and releases everything.
 *
 * **Threading.** Every entry point may be called from any thread: it is posted, in call order, onto one serialized
 * dispatcher ([scope]'s dispatcher narrowed to parallelism 1), where the session, the microphone, the audio ports, the
 * Talk state and the editor calls all run; port events come back through the same dispatcher. Platform speech calls are
 * made on the main thread by the platform's wrappers. So the effect of a call is visible once that dispatcher ran it,
 * not when the call returns. Pass a scope whose dispatcher is the one `:core`'s editor runs on (it is not thread-safe).
 */
class AssistantRuntime(private val platform: AssistantPlatform, scope: CoroutineScope, private val deps: AssistantDeps) {
    private val serial: CoroutineDispatcher =
        (scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
            ?: Dispatchers.Default).limitedParallelism(1)

    /** The runtime's one confinement: everything below runs here. */
    private val scope: CoroutineScope = CoroutineScope(scope.coroutineContext + serial)

    private val confinedPoster = Poster { block -> this.scope.launch { block() } }

    private fun confined(block: () -> Unit) {
        scope.launch { block() }
    }

    private val store = AssistantSettingsStore(platform.settings())
    private val vaults = CredentialField.entries.associateWith { platform.vault(it) }
    private val memory = LongTermMemory(platform.preferences(), deps.clock)
    private val workflows = WorkflowBook(platform.workflowStore())
    private val people = PeopleBook(platform.peopleStore(), deps.clock)
    private val ways = WayBook(platform.wayStore(), deps.clock)
    private val off =
        MutableStateFlow(TalkUiState(availability = TalkAvailability.OFF, setUp = false))
    private val talkFlow = MutableStateFlow(off.value)
    private var live: Live? = null
    private var liveWatch: Job? = null
    private var applied = store.state.value
    private var policyMuted = false
    private var permissions: AppPermissions? = null
    private var sharedHttp: HttpPort? = null
    private val search by lazy { SearchServices(http(), { store.state.value }, vaults, deps.clock, OpenPlaces(::http, weather::find, deps.clock, clientName(deps.version))) }
    private val weather by lazy { WeatherServices(::http, deps.clock, clientName(deps.version)) }

    /** The Talk surface's state, on or off. */
    val talk: StateFlow<TalkUiState> = talkFlow.asStateFlow()

    private val journal = deps.journal
    private val recordings: JournalFiles? = platform.recordings(::facts)

    val settingsController = SettingsController(
        store = store,
        vaults = vaults,
        memory = memory,
        access = platform.access(),
        screens = platform.screens(),
        scope = this.scope,
        tester = ::testConnection,
        checkSearch = ::checkSearch,
        checkTools = { checkToolCalling(chatProvider()) },
        apps = { catalog()?.capabilities().orEmpty() },
        permissions = { permissions },
        voices = { if (live != null) platform.voices() else emptyList() },
        // Asking makes a recognizer, and there is none while the assistant is off.
        languages = { if (live != null) platform.speechLanguages() else null },
        recognition = {
            live?.audio?.recognition ?: dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode.UNAVAILABLE
        },
        onChanged = ::apply,
        workflows = workflows,
        people = people,
        ways = ways,
        metrics = ::metrics,
        privateData = BuiltInToolNames.PRIVATE_DATA + deps.extraTools.flatMap { it.holds },
        moreNeeds = deps.needs,
        recordings = recordings,
        sayings = { live?.session?.registry?.all?.let(WhatToSay::byTopic).orEmpty() },
        openPage = { page -> this.scope.launch { deps.autobahn?.open(page) } },
    )

    val settings: StateFlow<AssistantSettingsUiState> get() = settingsController.state

    /** The session while the assistant is on (for the rail's Talk and Stop, and the car link's disconnect). */
    val session: AssistantSession? get() = live?.session

    /** Home, Back, Stop and Talk for the rail; Stop and Talk do nothing while the assistant is off and are confined. */
    val rail: RailCommands get() = live?.rail ?: RailCommands(deps.rail, null)

    val isLive: Boolean get() = live != null

    init {
        platform.bindPoster(confinedPoster)
        platform.bindSounds(this.scope) { store.state.value.sounds && !deps.ringing() }
        platform.bindSpeech(::speechPreferences)
        platform.bindCalls(deps.calling)
        confined {
            apply(store.state.value)
            if (store.dropOldKeys(platform::removeOldKey)) settingsController.refresh()
        }
        recordings?.let { files ->
            // It ends by itself, and the page says why.
            this.scope.launch { files.problem.collect { if (it != null) settingsController.onIntent(SettingsIntent.SetRecording(false)) else settingsController.refresh() } }
        }
    }

    /**
     * Talk's sounds on the route Talk would use now, for whatever else opens the microphone or speaks (a dictated reply, a
     * message read aloud). None where the car offers no audio: they do not come from the phone instead. Any thread.
     */
    fun sounds(): TalkSounds =
        if (deps.useCarAudio()) deps.carAudio()?.let(platform::sounds) ?: TalkSounds.NONE else platform.sounds(null)

    /** The names Talk may hear next, as they were when its microphone was last asked for. */
    @Volatile
    private var names: List<String> = emptyList()

    /** What a recognizer is told before it listens, for whatever else of the host's opens one too. Any thread. */
    fun speechPreferences() = SpeechPreferences(store.state.value.speechLanguage, names)

    /**
     * What is open, what they call people, saved layouts, kept places, and the apps in those layouts: what somebody arranged they also ask for. In that
     * order, because the list is short. It stays on the phone ([SpeechPreferences.names]).
     */
    private suspend fun likelyNames(): List<String> {
        val editor = deps.editor() ?: return emptyList()
        val labels = catalogRef?.installed().orEmpty().associate { it.packageName to it.label }
        fun apps(panes: List<Pane>) =
            panes.mapNotNull { p -> (p.content as? PaneContent.App)?.let { labels[it.packageName] ?: it.label } }
        val places = withTimeoutOrNull(NAMES_MS) { deps.savedPlaces?.list() }.orEmpty()
        val names = runCatching { people.names() }.getOrDefault(emptyList()).flatMap { listOf(it.called, it.name) }
        val all = apps(editor.live.openPanes) + names + editor.namedScreens + places.flatMap { listOf(it.name.substringBefore(',')) + it.also } +
                apps(editor.namedScreenLayouts.flatMap { it.layout.panes })
        return all.map { it.trim() }.filter { it.length in 2..MAX_NAME }.distinctBy { it.lowercase() }.take(SpeechPreferences.MOST_NAMES)
    }

    fun onTalkIntent(intent: TalkIntent) = confined { talkIntent(intent) }

    /**
     * Something else of the host's listens or speaks next: if Talk listens, works on an answer or speaks, that is stopped as
     * by Stop, also when its press or its Close was not acted on yet. Returns once Talk's microphone is closed and [talk]
     * says so.
     */
    suspend fun quiet() {
        withContext(serial) {
            val l = live ?: return@withContext
            // A question that waits makes no sound, and is not what the person stopped.
            if (l.talk.settled().mic !in TalkController.IDLE && !l.session.leaveQuestion()) talkIntent(TalkIntent.Stop)
            talkFlow.value = l.talk.settled()
        }
    }

    /** What the settings are, without a key and without a word that somebody typed there. */
    private fun told(s: AssistantSettings) = mapOf(
        "enabled" to s.enabled, "service" to host(s.provider.endpoint), "model" to s.provider.model, "effort" to reasoningEffort(s.provider.model),
        "streaming" to s.provider.streaming, "answers" to s.provider.verbosity, "voice" to s.provider.voice, "speech_language" to s.speechLanguage,
        "web_search" to s.webMode, "places_search" to s.placesMode, "asks" to mapOf("everything" to s.asking.everything, "chosen" to s.asking.byKind.mapKeys { it.key.name.lowercase() }),
        "stays_on_phone" to s.onPhone, "media_access" to s.mediaAccessOptIn, "assisted_control" to s.assistedControlOptIn, "talk_sounds" to s.sounds,
        "listens_after_questions" to s.listenAfterQuestions, "apps" to s.grants, "apps_taken_back" to s.withdrawn,
    )

    private fun host(address: String) = runCatching { java.net.URI(address.trim()).host }.getOrNull()

    /** The first line of a recording. Read on the thread that writes it. */
    private fun facts(): Map<String, Any?> {
        val access = settingsController.state.value
        return platform.about() + mapOf(
            "display" to (deps.display() ?: "your phone"), "car_audio" to deps.useCarAudio(), "language" to Locale.getDefault().toLanguageTag(),
            "settings" to told(store.state.value), "provider_key" to vaults.getValue(CredentialField.PROVIDER_KEY).isConfigured,
            "access" to access.needs.associate { it.need.id to it.step }, "restricted_settings_likely" to access.restrictedSettingsLikely,
            "offline" to platform.offline(),
        )
    }

    /** Starts or ends the recording as the person chose, and notes what else they changed. */
    private fun record(s: AssistantSettings, old: AssistantSettings) {
        val files = recordings ?: return
        if (journal.on && s != old) journal.note(Noted.SETTINGS) { told(s) }
        if (s.record == journal.on) return
        if (s.record) {
            files.again()
            files.follow(journal)
        }
        journal.to(files.takeIf { s.record })
    }

    private fun talkIntent(intent: TalkIntent) {
        journal.note(Noted.PRESSED) {
            mapOf("control" to intent.javaClass.simpleName.lowercase(), "approved" to (intent as? TalkIntent.Answer)?.approved, "display" to (deps.display() ?: "your phone"))
        }
        val l = live
        if (l == null) {
            // Talk, Stop and End do nothing while off; the surface shows why. Closing it leaves no notice behind.
            val dismiss = intent == TalkIntent.DismissNotice || intent == TalkIntent.Close || intent == TalkIntent.Rest
            off.update { it.copy(notice = if (dismiss) null else TalkNotice.ASSISTANT_OFF) }
            talkFlow.value = off.value
            return
        }
        l.talk.onIntent(intent)
    }

    fun onSettingsIntent(intent: SettingsIntent) = confined {
        val action = (intent as? ModelPageAction)?.action ?: intent
        // Previous requests and replies may quote a preference, screen text or what stays on the phone now. Drop the conversation
        // before the change so an in-flight response cannot put it back on the next provider request.
        if (action is SettingsIntent.EditMemory || action is SettingsIntent.ForgetMemory ||
            action == SettingsIntent.ForgetAllMemory ||
            (action is SettingsIntent.SetGrant && !action.on && action.grant == Grant.SHARE_SCREEN) ||
            (action is SettingsIntent.SetSharing && !action.on)
        ) live?.talk?.onIntent(TalkIntent.End)
        settingsController.onIntent(intent)
    }

    /** The car link dropped / came back. Reconnect reopens nothing. */
    fun onDisconnect() = confined {
        journal.note(Noted.PRESSED) { mapOf("control" to "car_disconnected") }
        settingsController.cancelProbe()
        live?.session?.onDisconnect()
    }

    /**
     * The Talk surface went off screen without being closed (rotation, the app in the background, the car showing its
     * own screen): a pending or open capture is released; the turn and the conversation stay. Nothing reopens it.
     */
    fun onTalkHidden() = confined {
        journal.note(Noted.PRESSED) { mapOf("control" to "talk_went_off_screen") }
        live?.talk?.hidden()
        live?.session?.releaseCapture()
    }

    fun onReconnect() = confined {
        journal.note(Noted.PRESSED) { mapOf("control" to "car_reconnected") }
        live?.session?.onReconnect()
    }

    /** A phone call, the driving policy or a setting forbids the microphone now. */
    fun setMicMutedByPolicy(muted: Boolean) = confined {
        policyMuted = muted
        live?.session?.mic?.setPolicyMuted(muted)
    }

    /** The app saw RECORD_AUDIO disappear (check on resume). */
    fun onMicPermissionRevoked() = confined {
        live?.audio?.onPermissionRevoked()
    }

    /** A tap on a pane by the person (also manual takeover of anything automated there). */
    fun onPaneTapped(pane: PaneId) = confined {
        touched(pane, "window_chosen")
        live?.session?.tapPane(pane)
    }

    /** Autobahn's own window saw it, so it was a finger, a mouse or the car's knob, and nothing the app did by itself. */
    private fun touched(pane: PaneId, signal: String) = journal.note(Noted.TOUCH) {
        mapOf("by" to "autobahns_window", "signal" to signal, "window" to pane.value, "counts" to true, "display" to deps.display())
    }

    /**
     * The person touched, scrolled or typed in an app pane without choosing it: automated control bound to [pane] stops,
     * and the selection stays exactly as it was. Use [onPaneTapped] for a tap that selects the pane.
     */
    fun onManualTakeover(pane: PaneId) = confined {
        touched(pane, "pointer_down")
        live?.session?.manualTakeover(pane)
    }

    /**
     * The next request may come from another display. [switch] decides that in turn with the intents, so that a Stop sent just
     * before counts: it is told whether a question waits, and returns true if it went to the other display. [tapped] is the window
     * last tapped there.
     */
    fun onDisplayChanged(tapped: () -> PaneId?, switch: (questionWaits: Boolean) -> Boolean) = confined {
        if (switch(live?.talk?.state?.value?.confirmation != null)) live?.session?.displayChanged(tapped())
    }

    /** An app was installed, updated or removed: the next question about apps is answered from a new list. */
    fun onPackagesChanged() = confined { catalogRef?.refresh() }

    fun metrics(): MetricsSnapshot? = live?.session?.metrics?.snapshot()

    /** Home has opened its editor: if the assistant is on, the session can be built now. */
    fun onEditorReady() = confined { apply(store.state.value) }

    /** Releases everything (on the runtime's dispatcher, like every other entry). */
    fun close() = confined {
        settingsController.cancelProbe()
        stopLive()
    }

    /** True when the live audio port, if any, has no capture open or armed (for checks and tests). */
    val audioClosed: Boolean get() = live?.audio?.captureClosed != false

    private fun setUp(s: AssistantSettings) = s.provider.target() != null && vaults.getValue(CredentialField.PROVIDER_KEY).isConfigured

    private fun availability(s: AssistantSettings = store.state.value): TalkAvailability = when {
        !s.enabled -> TalkAvailability.OFF
        !setUp(s) -> TalkAvailability.NEEDS_PROVIDER
        else -> TalkAvailability.READY
    }

    private fun apply(s: AssistantSettings) {
        val old = applied
        applied = s
        record(s, old)
        val taskChanged = s.provider.endpoint != old.provider.endpoint || s.provider.model != old.provider.model
        // Do not carry chat history or a pending action to a newly selected endpoint.
        if (taskChanged) live?.talk?.onIntent(TalkIntent.End)
        else if (s.provider.streaming != old.provider.streaming) live?.talk?.onIntent(TalkIntent.Stop)
        if (!s.enabled) {
            stopLive()
            return
        }
        val l = live ?: startLive() ?: return
        l.session.localFirst = true
        l.session.settings = s.provider.reply
        l.talk.refresh()
    }

    /** Read when it is needed: the person travels, and changes their phone's language. */
    private fun hereAndNow() =
        HereAndNow(Instant.ofEpochMilli(deps.clock.nowMillis()).atZone(ZoneId.systemDefault()), Locale.getDefault())

    private fun http(): HttpPort = sharedHttp ?: platform.http().also { sharedHttp = it }

    private suspend fun checkSearch(kind: SearchKind): SearchCheck {
        val start = System.nanoTime()
        fun result(count: Int, reason: String? = null) =
            SearchCheck(kind, count, (System.nanoTime() - start) / 1_000_000, reason)
        return when (kind) {
            SearchKind.WEB -> when (val r = search.web.search(kind.sample, 1)) {
                is WebSearchResponse.Results -> result(r.hits.size)
                is WebSearchResponse.Unavailable -> result(0, r.reason)
            }

            SearchKind.PLACES -> when (val r = search.places.search(kind.sample, null, 1)) {
                is PlacesResponse.Results -> result(r.places.size)
                is PlacesResponse.Unavailable -> result(0, r.reason)
            }
        }
    }

    private fun chatProvider(): ModelProvider = VaultChatProvider(
        http(), { store.state.value.provider.target() }, vaults.getValue(CredentialField.PROVIDER_KEY),
    )

    private suspend fun testConnection(): ConnectionTestResult =
        ConnectionTester(http()).test(
            store.state.value.provider.target(),
            vaults.getValue(CredentialField.PROVIDER_KEY)
        )

    private var catalogRef: AndroidAppCatalog? = null

    private fun catalog(): AndroidAppCatalog? {
        val l = live
        catalogRef?.let { return it }
        val acceptance = l?.media ?: MediaAcceptance { null }
        val control: AppControlPort =
            l?.control ?: dev.quantumbagel.autobahn.assistant.android.control.UnavailableAppControl()
        return AndroidAppCatalog(
            platform.packages(), deps.displayMode, acceptance, { control },
            { pkg, g -> store.state.value.granted(pkg, g) }, platform.ownPackage, deps.clock,
            hosting = deps.appPaneHosting,
        ).also { if (l != null) catalogRef = it }
    }

    private fun startLive(): Live? {
        val editor = deps.editor() ?: return null
        // Grants are read from and written to the settings store by AppPermissions itself.
        val perms = AppPermissions(store.grantStore).also { permissions = it }
        fun current(): ScreenEditor = deps.editor() ?: editor
        val dashboard = DashboardHost(
            ::current,
            deps.tiles,
            deps.profile,
            deps.panes,
            deps.outcomes,
            deps.appLabel,
            focus = deps.focus ?: { deps.panes?.focused },
            showAgain = deps.showAgain,
            display = deps.display,
            modeSwitch = deps.modeSwitch,
            isOpen = deps.isOpen,
            lock = deps.phoneLock,
            memory = deps.setMemory ?: SetMemory().let { { it } },
            apps = deps.windowApps,
            edited = deps.edited,
        )
        val phone = platform.phoneAudio(deps.micPermission)
        val audio = RoutedAudioPort(
            phone,
            car = { deps.carAudio()?.let { seam -> carPort(seam) } },
            useCar = deps.useCarAudio,
            poster = confinedPoster,
            whenFree = { open ->
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    deps.freeMicrophone()
                    names = try {
                        likelyNames()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Without them it still hears.
                        emptyList()
                    }
                    open()
                }
            },
        )
        val media = AndroidMediaCatalog(
            platform.mediaGateway(),
            sessions = OptInSessions({ store.state.value.mediaAccessOptIn }, platform::activeSessions),
            clock = deps.clock,
        )
        var sessionRef: AssistantSession? = null
        val control = AssistedAppControl(
            host = platform::accessibility,
            optedIn = { store.state.value.assistedControlOptIn },
            grants = perms,
            paneApp = { pane -> current().shownApp(pane) },
            clock = deps.clock,
            hosting = deps.appPaneHosting,
            onTakeover = { pkg ->
                val pane =
                    current().live.layout.panes.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }?.id
                // A touch in the app is a takeover, not a choice: the selection must not move.
                if (pane != null) sessionRef?.manualTakeover(pane)
            },
            watch = platform::watchAccessibility,
            journal = journal,
            missing = platform::accessibilityMissing,
        )
        platform.listenAccessibility { event -> confinedPoster.post { control.onEvent(event) } }
        val catalog = AndroidAppCatalog(
            platform.packages(), deps.displayMode, media, { control },
            { pkg, g -> perms.granted(pkg, g) }, platform.ownPackage, deps.clock,
            hosting = deps.appPaneHosting, versionOf = platform::appVersion,
            usual = { kind ->
                when (kind) {
                    AppKind.MUSIC -> deps.player?.last()
                    AppKind.MAPS -> deps.route?.app()?.packageName
                    else -> null
                }
            },
        )
        catalogRef = catalog
        val ports = StandardPorts(
            web = search.web,
            places = search.places,
            apps = catalog,
            media = media,
            navigation = IntentNavigation(platform.intents(), deps.displayMode),
            control = control,
            today = ClockToday(deps.clock),
            player = deps.player,
            savedPlaces = deps.savedPlaces,
            day = deps.day,
            pages = WebPages(platform.pages(), elsewhere = search::extract),
            opener = deps.pageOpener,
            people = PeoplePorts(deps.messages, platform.texting(), deps.calls, platform.contacts()),
            calendar = platform.calendar(deps.permissions),
            phone = deps.phoneControls,
            autobahn = deps.autobahn,
            language = Locale::getDefault,
            route = deps.route,
            here = deps.here,
            parked = deps.parked,
            weather = weather,
        )
        // One metrics object for the session and its tools, so app-action steps and handovers are counted (F-23).
        val metrics = AssistantMetrics(journal)
        val standard =
            StandardTools.registry(
                ports, deps.clock, deps.monitor, dashboard, deps.automation, memory, metrics, units = deps.units,
                unreadable = deps.unreadable, peopleBook = people, hour24 = deps.hour24,
                // Not in the beta (DECISIONS.md, 30 December 2026). Before the release: the open points about it, and then without this line.
                cautiousInApps = false, ways = ways,
            )
        // A host with an App windows mode: say "off, turn it on" instead of a bare refusal (see AppWindowsTools).
        val registry = assemble(standard, deps.appPaneHosting, catalog, deps.extraTools)
        lateinit var talk: TalkController
        val confirmations = UiConfirmationPort(lost = deps.questionLost) { c ->
            talk.confirmationChanged(c)
        }
        val provider = chatProvider()
        val session = AssistantSession(
            provider, registry, deps.monitor, confirmations, deps.clock, scope, dashboard, catalog, deps.tiles, audio,
            perms, memory, metrics, media = media, now = ::hereAndNow, savedPlaces = deps.savedPlaces,
            player = deps.player, workflows = workflows,
            offline = { platform.offline() && store.state.value.provider.target()?.let { EndpointPolicy.onThisPhone(it.endpoint) } != true },
            asking = { store.state.value.asking }, sharing = { store.state.value.onPhone },
            day = deps.day, ways = ways,
        )
        session.addTurnListener {
            val first = it.status == TurnStatus.COMPLETED && !store.state.value.asked
            if (first) store.update { s -> s.copy(asked = true) }
            if (it.workflowCommand || first) settingsController.refresh()
        }
        sessionRef = session
        session.mic?.captureAllowed = deps.captureAllowed
        session.mic?.listensAfterQuestions = { store.state.value.listenAfterQuestions }
        if (policyMuted) session.mic?.setPolicyMuted(true)
        audio.events = { e -> session.mic?.onAudio(e) }
        talk = TalkController(
            session, confirmations, audio, scope,
            TalkUiState(
                availability = availability(),
                recognition = audio.recognition
            ),
            available = { availability() },
            day = deps.day,
            firstTime = { !store.state.value.asked },
        )
        val rail = RailCommands(
            deps.rail, session, ::confined,
            onTalk = { if (live?.session === session) talkIntent(TalkIntent.Talk) },
            onStop = { if (live?.session === session) talkIntent(TalkIntent.Stop) },
        )
        val l = Live(session, talk, audio, media, control, rail)
        live = l
        liveWatch = scope.launch {
            launch { talk.state.collect { talkFlow.value = it } }
            // An app can be allowed in the conversation too, not only on the settings page: the service hears of it here.
            store.state.map { it.grants }.distinctUntilChanged().collect { grants ->
                control.watchedPackages(grants.filterValues { Grant.CONTROL in it }.keys)
                settingsController.refresh()
            }
        }
        return l
    }

    private var carPortRef: Pair<CarAudioSeam, ManagedAudioPort>? = null

    companion object {
        /** The registry the session uses: the built-ins, App windows' decoration when the host has the mode, the app's tools. */
        fun assemble(
            standard: ToolRegistry,
            hosting: AppPaneHosting,
            catalog: AndroidAppCatalog,
            extra: List<Tool>
        ): ToolRegistry {
            val base =
                if (hosting === AppPaneHosting.NONE) standard else AppWindowsTools.adapt(standard, hosting, catalog)
            return base.withAll(extra)
        }
    }

    private fun carPort(seam: CarAudioSeam): ManagedAudioPort {
        carPortRef?.takeIf { it.first === seam }?.let { return it.second }
        carPortRef?.second?.close()
        return platform.carAudio(seam, deps.micPermission, scope).also {
            it.events = { e -> live?.session?.mic?.onAudio(e) }
            carPortRef = seam to it
        }
    }

    private fun stopLive() {
        off.update { it.copy(setUp = setUp(store.state.value)) }
        val l = live ?: run {
            talkFlow.value = off.value
            return
        }
        live = null
        l.session.close()
        l.talk.close()
        l.audio.close()
        l.media.close()
        platform.listenAccessibility(null)
        liveWatch?.cancel()
        carPortRef?.second?.close()
        carPortRef = null
        catalogRef = null
        permissions = null
        talkFlow.value = off.value.copy(notice = null)
    }
}

/** Notification-access sessions only after the person opted in in Autobahn (and Android granted it). */
internal class OptInSessions(private val optedIn: () -> Boolean, private val sessions: () -> ActiveSessions) :
    ActiveSessions {
    override fun accessGranted(): Boolean = optedIn() && sessions().accessGranted()

    override fun playback(packageName: String) = if (accessGranted()) sessions().playback(packageName) else null

    override fun control(
        packageName: String,
        action: dev.quantumbagel.autobahn.assistant.port.MediaAction,
        itemId: String?
    ) =
        if (accessGranted()) sessions().control(packageName, action, itemId) else null

    override fun playsFromSearch(packageName: String) = accessGranted() && sessions().playsFromSearch(packageName)

    override fun playFromSearch(packageName: String, query: String) =
        if (accessGranted()) sessions().playFromSearch(packageName, query) else null
}
