// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.live.LiveConversation
import dev.quantumbagel.autobahn.assistant.android.live.TalkWire
import dev.quantumbagel.autobahn.assistant.android.live.TurnTranscriber
import dev.quantumbagel.autobahn.assistant.android.live.DuplexUnavailable
import dev.quantumbagel.autobahn.assistant.android.live.connectGeminiDuplex
import dev.quantumbagel.autobahn.assistant.android.live.connectRealtime
import dev.quantumbagel.autobahn.assistant.android.provider.ProviderTarget
import dev.quantumbagel.autobahn.assistant.android.settings.DuplexProvider
import dev.quantumbagel.autobahn.assistant.android.settings.duplexConfigured
import kotlinx.serialization.json.JsonObject
import dev.quantumbagel.autobahn.assistant.android.live.liveInstruction
import dev.quantumbagel.autobahn.assistant.android.live.SessionActions
import dev.quantumbagel.autobahn.assistant.android.live.connectGemini
import dev.quantumbagel.autobahn.assistant.android.settings.liveConfigured
import dev.quantumbagel.autobahn.assistant.android.settings.ModelPageAction
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.audio.RoutedAudioPort
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.control.AssistedAppControl
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidAppCatalog
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidMediaCatalog
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.AppWindowsTools
import dev.quantumbagel.autobahn.assistant.android.ports.ClockToday
import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.SearchServices
import dev.quantumbagel.autobahn.assistant.android.settings.SearchCheck
import dev.quantumbagel.autobahn.assistant.android.settings.SearchKind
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
import dev.quantumbagel.autobahn.assistant.dashboard.ModeSwitch
import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.workflow.InMemoryWorkflowStore
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.MetricsSnapshot
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.RailNavigator
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.rail.RailCommands
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.tools.AutomationHost
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.pane.PaneRuntime
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** The places the person keeps, for "go to work", also while the model cannot be reached. It gets their names at most. */
    val savedPlaces: SavedPlacesPort? = null,
    /** The player the wheel's playback keys are for, for "pause" and "next" without an app's name. */
    val player: PlayerPort? = null,
    /** The phone's lock, which hides every app in a window and holds back what would open on the phone. */
    val phoneLock: PhoneLockPort = PhoneLockPort { null },
    /** Vehicle signals the registry knows by name, but that no car reports here. */
    val unreadable: Set<SignalId> = emptySet(),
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
        "places_search",
        "places_compare",
        "place_hours",
        "installed_apps",
        "media_search",
        "media_control",
        "navigate",
        "vehicle_reading",
        "layout_describe",
        "layout_place",
        "layout_resize",
        "layout_swap",
        "layout_close",
        "layout_fullscreen",
        "screen_save",
        "screen_switch",
        "screen_delete",
        "layout_undo",
        "screen_rename",
        "layout_dock",
        "layout_minimize",
        "rail_pin",
        "rail_position",
        "theme_set",
        "layout_reset",
        "layout_recover",
        "app_action",
        "automation_propose",
        "automation_list",
        "automation_explain",
        "automation_pause",
        "automation_delete",
        "automation_dry_run",
        "remember_preference",
        "forget_preference",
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

    fun preferences(): PreferenceStore

    fun workflowStore(): WorkflowStore = InMemoryWorkflowStore()

    fun access(): SpecialAccessControls

    fun screens(): SystemScreens

    fun http(): HttpPort

    fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort

    fun livePcm(permission: () -> MicPermissionRequester?, car: CarAudioSeam?): LivePcm? = null

    /** Null unless this exact route can capture with echo cancellation while playing. */
    fun duplexPcm(permission: () -> MicPermissionRequester?, car: CarAudioSeam?): LivePcm? = null

    fun turnTranscriber(): TurnTranscriber? = null

    fun carAudio(seam: CarAudioSeam, permission: () -> MicPermissionRequester?, scope: CoroutineScope): ManagedAudioPort

    fun voices(): List<String>

    fun packages(): PackageSource

    fun mediaGateway(): MediaBrowserGateway

    /** Notification-access media sessions; only consulted when the person opted in. */
    fun activeSessions(): ActiveSessions

    /** The phone certainly has no network that carries anything now. In doubt it has one. */
    fun offline(): Boolean = false

    fun intents(): IntentLauncher

    fun accessibility(): A11yHost?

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

    /** Talk's sounds on the phone, or through [car]. All of them are one owner: one sound at a time. */
    fun sounds(car: CarAudioSeam?): TalkSounds = TalkSounds.NONE
}

/** After Gemini could not be reached, Talk uses Android's recognizer at once for this long. */
private const val WITHOUT_LIVE_MS = 60_000L

/** A press that found Gemini out of reach within this time goes on without it, instead of asking for another press. */
private const val SAME_PRESS_MS = 5_000L

/** Protocol selection is independent: neither factory needs to know the other model. */
internal class AssistantProviders(
    transcriber: () -> TurnTranscriber? = { null },
    val duplex: (AssistantSettings, CredentialVault, String, List<JsonObject>, String?) -> TalkWire =
        { s, vault, instruction, tools, handle ->
            when (s.duplexProvider) {
                DuplexProvider.GEMINI -> connectGeminiDuplex(
                    vault, s.duplexModel, s.duplexVoice, instruction, tools, handle, transcriber(),
                )
                DuplexProvider.REALTIME -> connectRealtime(vault, s.duplexEndpoint, s.duplexModel, s.duplexVoice, instruction, tools)
                DuplexProvider.OFF -> throw DuplexUnavailable()
            }
        },
    val task: (HttpPort, () -> ProviderTarget?, CredentialVault) -> ModelProvider = ::VaultChatProvider,
)

private val AssistantSettings.duplex get() = duplexProvider != DuplexProvider.OFF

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
class AssistantRuntime internal constructor(
    private val platform: AssistantPlatform,
    scope: CoroutineScope,
    private val deps: AssistantDeps,
    private val providers: AssistantProviders = AssistantProviders(transcriber = platform::turnTranscriber),
    private val connectVoice: (CredentialVault, String, String, String, List<JsonObject>, String?) -> TalkWire,
) {
    constructor(platform: AssistantPlatform, scope: CoroutineScope, deps: AssistantDeps) :
            this(platform, scope, deps, connectVoice = ::connectGemini)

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
    private val off =
        MutableStateFlow(TalkUiState(availability = TalkAvailability.OFF))
    private val talkFlow = MutableStateFlow(off.value)
    private var live: Live? = null
    private var liveWatch: Job? = null
    private var conversation: LiveConversation? = null

    /** The last capture of a conversation that ended: its microphone is released a little later. */
    private var recorded: Job? = null

    // A rapid Stop, Talk, Stop can close another session before the first speaker has released focus.
    private val releasing = mutableSetOf<Job>()

    private suspend fun awaitAudioRelease() {
        releasing.toList().forEach { it.join() }
        releasing.removeAll { it.isCompleted }
    }

    /** Gemini could not be reached: Talk uses Android's recognizer, and says so, until this job ends. */
    private var withoutLive: Job? = null

    /** Clock time of the last press of Talk in Live mode. */
    private var pressedAt = 0L
    private var applied = store.state.value
    private var policyMuted = false
    private var permissions: AppPermissions? = null
    private var sharedHttp: HttpPort? = null
    private val search by lazy { SearchServices(http(), { store.state.value }, vaults, deps.clock) }

    /** The Talk surface's state, on or off. */
    val talk: StateFlow<TalkUiState> = talkFlow.asStateFlow()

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
        recognition = {
            live?.audio?.recognition ?: dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode.UNAVAILABLE
        },
        onChanged = ::apply,
        workflows = workflows,
        metrics = ::metrics,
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
        confined { apply(store.state.value) }
    }

    /**
     * Talk's sounds on the route Talk would use now, for whatever else opens the microphone or speaks (a dictated reply, a
     * message read aloud). None where the car offers no audio: they do not come from the phone instead. Any thread.
     */
    fun sounds(): TalkSounds =
        if (deps.useCarAudio()) deps.carAudio()?.let(platform::sounds) ?: TalkSounds.NONE else platform.sounds(null)

    fun onTalkIntent(intent: TalkIntent) = confined { talkIntent(intent) }

    /**
     * Something else of the host's listens or speaks next: if Talk listens, works on an answer or speaks, that is stopped as
     * by Stop, also when its press or its Close was not acted on yet. Returns once Talk's microphone is closed and [talk]
     * says so.
     */
    suspend fun quiet() = withContext(serial) {
        live?.let { l ->
            val state = l.talk.settled()
            if (state.mic !in TalkController.IDLE || (state.duplex && conversation != null)) talkIntent(TalkIntent.Stop)
            talkFlow.value = l.talk.settled()
        }
        (conversation?.recording ?: recorded)?.join()
        awaitAudioRelease()
    }

    private fun talkIntent(intent: TalkIntent) {
        val l = live
        if (l == null) {
            // Talk, Stop and End do nothing while off; the surface shows why. Closing it leaves no notice behind.
            val dismiss = intent == TalkIntent.DismissNotice || intent == TalkIntent.Close || intent == TalkIntent.Rest
            off.update { it.copy(notice = if (dismiss) null else TalkNotice.ASSISTANT_OFF) }
            talkFlow.value = off.value
            return
        }
        if (intent == TalkIntent.Talk && (store.state.value.duplex || store.state.value.geminiLive)) {
            // Duplex questions stay on screen, even if their original conversation is gone.
            if (l.session.pendingConfirmations > 0 && conversation == null) l.talk.onIntent(intent) else talkLive(l)
            return
        }
        if (l.session.pendingConfirmations > 0 && (intent is TalkIntent.Send || intent is TalkIntent.Pick)) {
            // The controller refuses queued input while a question waits. Closing Live first would cancel
            // that question and let the same input replace it instead.
            l.talk.onIntent(intent)
            return
        }
        when (intent) {
            TalkIntent.Stop, TalkIntent.End, TalkIntent.Close, TalkIntent.Rest, is TalkIntent.Send, is TalkIntent.Pick -> conversation?.close()
            else -> Unit
        }
        l.talk.onIntent(intent)
    }

    private fun talkLive(l: Live) {
        if (!deps.captureAllowed() || policyMuted) return
        pressedAt = deps.clock.nowMillis()
        conversation?.let { it.press(); return }
        val duplex = store.state.value.duplex
        if (!duplex && withoutLive != null) return talkWithoutLive(l)
        val configured = if (duplex) settings.value.duplexConfigured else settings.value.liveConfigured
        if (availability() != TalkAvailability.READY || !configured) {
            return l.talk.liveEnded(TalkNotice.LIVE_SETUP, null)
        }
        val settings = store.state.value
        val car = deps.useCarAudio()
        val seam =
            if (car) deps.carAudio() ?: return l.talk.liveEnded(null, AudioProblem.CAR_MICROPHONE_REFUSED) else null
        val pcm = runCatching {
            if (duplex) platform.duplexPcm(deps.micPermission, seam) else platform.livePcm(deps.micPermission, seam)
        }.getOrNull()
            ?: return l.talk.liveEnded(TalkNotice.LIVE_AUDIO, null)
        // A task an earlier conversation left running goes on.
        l.session.prepareLiveAudio()
        val actions = SessionActions(l.session, !duplex && settings.liveResearchAnswers)
        val key = vaults.getValue(if (duplex) CredentialField.DUPLEX_KEY else CredentialField.GEMINI_LIVE_KEY)
        lateinit var current: LiveConversation
        current = LiveConversation(
            scope, pcm,
            connect = { handle ->
                val instruction = liveInstruction(hereAndNow(), store.state.value.provider.verbosity, duplex)
                if (duplex) providers.duplex(settings, key, instruction, actions.declarations, handle)
                else connectVoice(key, settings.liveModel, settings.liveVoice, instruction, actions.declarations, handle)
            },
            actions = actions,
            allowed = {
                conversation === current && live === l && !policyMuted && deps.captureAllowed() &&
                        deps.useCarAudio() == car && key.isConfigured && availability() == TalkAvailability.READY
            },
            followUps = settings.liveFollowUps,
            state = l.talk::liveState,
            transcript = l.talk::liveText,
            ended = { notice, problem ->
                if (conversation === current) {
                    conversation = null
                    recorded = current.recording ?: recorded
                    pcm.released?.takeUnless { it.isCompleted }?.let { releasing.add(it) }
                    l.talk.liveEnded(notice, problem)
                    if (!duplex && notice == TalkNotice.LIVE_UNREACHABLE) {
                        goWithoutLive(l)
                        // Still the same press for the person; after a longer wait it takes another one.
                        if (deps.clock.nowMillis() - pressedAt <= SAME_PRESS_MS) talkWithoutLive(l) else pcm.failed()
                    }
                }
            },
            notify = l.talk::liveNotice,
            free = {
                awaitAudioRelease()
                deps.freeMicrophone()
            },
            duplex = duplex,
        )
        conversation = current
        current.start()
    }

    /** Android's recognizer and the task agent instead; the session runs simple commands itself if that is out of reach too. */
    private fun talkWithoutLive(l: Live) {
        l.talk.onIntent(TalkIntent.Talk)
        l.talk.liveNotice(TalkNotice.LIVE_UNREACHABLE)
    }

    private fun goWithoutLive(l: Live) {
        backToLive()
        // Before the microphone opens the surface says who hears it.
        l.talk.voiceMode(false)
        withoutLive = scope.launch {
            delay(WITHOUT_LIVE_MS)
            while (l.session.mic?.state?.value.let { it != null && it != MicState.OFF && it != MicState.ERROR }) delay(1_000)
            withoutLive = null
            val current = store.state.value
            l.talk.voiceMode(current.duplex || current.geminiLive, current.duplex)
        }
    }

    private fun backToLive() {
        withoutLive?.cancel()
        withoutLive = null
    }

    fun onSettingsIntent(intent: SettingsIntent) = confined {
        val action = (intent as? ModelPageAction)?.action ?: intent
        if (action is SettingsIntent.SetCredential || action is SettingsIntent.RemoveCredential) conversation?.close()
        // Previous requests and replies may quote a preference or screen text. Drop both conversation histories
        // before the change so an in-flight response cannot put it back on the next provider request.
        if (action is SettingsIntent.EditMemory || action is SettingsIntent.ForgetMemory ||
            action == SettingsIntent.ForgetAllMemory ||
            (action is SettingsIntent.SetGrant && !action.on && action.grant == Grant.SHARE_SCREEN)
        ) {
            conversation?.close()
            live?.talk?.onIntent(TalkIntent.End)
        }
        settingsController.onIntent(intent)
    }

    /** The car link dropped / came back. Reconnect reopens nothing. */
    fun onDisconnect() = confined {
        settingsController.cancelProbe()
        conversation?.close()
        live?.session?.onDisconnect()
    }

    /**
     * The Talk surface went off screen without being closed (rotation, the app in the background, the car showing its
     * own screen): a pending or open capture is released; the turn and the conversation stay. Nothing reopens it.
     */
    fun onTalkHidden() = confined {
        conversation?.close()
        live?.talk?.hidden()
        live?.session?.releaseCapture()
    }

    fun onReconnect() = confined { live?.session?.onReconnect() }

    /** A phone call, the driving policy or a setting forbids the microphone now. */
    fun setMicMutedByPolicy(muted: Boolean) = confined {
        policyMuted = muted
        if (muted) conversation?.close()
        live?.session?.mic?.setPolicyMuted(muted)
    }

    /** The app saw RECORD_AUDIO disappear (check on resume). */
    fun onMicPermissionRevoked() = confined {
        conversation?.close(problem = AudioProblem.PERMISSION_REVOKED)
        live?.audio?.onPermissionRevoked()
    }

    /** A tap on a pane by the person (also manual takeover of anything automated there). */
    fun onPaneTapped(pane: PaneId) = confined { live?.session?.tapPane(pane) }

    /**
     * The person touched, scrolled or typed in an app pane without choosing it: automated control bound to [pane] stops,
     * and the selection stays exactly as it was. Use [onPaneTapped] for a tap that selects the pane.
     */
    fun onManualTakeover(pane: PaneId) = confined { live?.session?.manualTakeover(pane) }

    /**
     * The next request comes from another display: [tapped] is the window last tapped there. A voice conversation ends with
     * the turn, or Talk pressed on the other display would only stop the one that was open on this.
     */
    fun onDisplayChanged(tapped: PaneId?) = confined {
        conversation?.close()
        live?.session?.displayChanged(tapped)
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
    val audioClosed: Boolean
        get() = conversation?.capturing != true && live?.audio?.captureClosed != false

    private fun availability(s: AssistantSettings = store.state.value): TalkAvailability = when {
        !s.enabled -> TalkAvailability.OFF
        s.provider.target() == null || !vaults.getValue(CredentialField.PROVIDER_KEY).isConfigured -> TalkAvailability.NEEDS_PROVIDER
        else -> TalkAvailability.READY
    }

    private fun apply(s: AssistantSettings) {
        val old = applied
        applied = s
        val taskChanged = s.provider.endpoint != old.provider.endpoint || s.provider.model != old.provider.model
        val duplexChanged = s.duplexProvider != old.duplexProvider || s.duplexEndpoint != old.duplexEndpoint ||
                s.duplexVoice != old.duplexVoice || s.duplexModel != old.duplexModel
        val legacyChanged = s.geminiLive != old.geminiLive || s.liveVoice != old.liveVoice ||
                s.liveModel != old.liveModel || s.liveFollowUps != old.liveFollowUps ||
                s.liveResearchAnswers != old.liveResearchAnswers
        if (taskChanged || s.provider.streaming != old.provider.streaming || duplexChanged || (!s.duplex && legacyChanged)) {
            conversation?.close()
            // Do not carry chat history or a pending action to a newly selected endpoint.
            if (taskChanged) live?.talk?.onIntent(TalkIntent.End)
            else live?.talk?.onIntent(TalkIntent.Stop)
        }
        if (!s.enabled) {
            stopLive()
            return
        }
        val l = live ?: startLive() ?: return
        if (s.geminiLive != old.geminiLive || s.duplexProvider != old.duplexProvider) backToLive()
        l.talk.voiceMode(s.duplex || (s.geminiLive && withoutLive == null), s.duplex)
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

    private fun chatProvider(): ModelProvider = providers.task(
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
        )
        val phone = platform.phoneAudio(deps.micPermission)
        val audio = RoutedAudioPort(
            phone,
            car = { deps.carAudio()?.let { seam -> carPort(seam) } },
            useCar = deps.useCarAudio,
            poster = confinedPoster,
            whenFree = { open ->
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    awaitAudioRelease()
                    deps.freeMicrophone()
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
        )
        platform.listenAccessibility { event -> confinedPoster.post { control.onEvent(event) } }
        val catalog = AndroidAppCatalog(
            platform.packages(), deps.displayMode, media, { control },
            { pkg, g -> perms.granted(pkg, g) }, platform.ownPackage, deps.clock,
            hosting = deps.appPaneHosting,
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
        )
        // One metrics object for the session and its tools, so app-action steps and handovers are counted (F-23).
        val metrics = AssistantMetrics()
        val standard =
            StandardTools.registry(
                ports, deps.clock, deps.monitor, dashboard, deps.automation, memory, metrics, units = deps.units,
                unreadable = deps.unreadable,
            )
        // A host with an App windows mode: say "off, turn it on" instead of a bare refusal (see AppWindowsTools).
        val registry = assemble(standard, deps.appPaneHosting, catalog, deps.extraTools)
        lateinit var talk: TalkController
        val confirmations = UiConfirmationPort { c ->
            talk.confirmationChanged(c)
            c?.let { conversation?.question(it.kind) }
        }
        val provider = chatProvider()
        val session = AssistantSession(
            provider, registry, deps.monitor, confirmations, deps.clock, scope, dashboard, catalog, deps.tiles, audio,
            perms, memory, metrics, media = media, now = ::hereAndNow, savedPlaces = deps.savedPlaces,
            player = deps.player, workflows = workflows,
            offline = { platform.offline() && store.state.value.provider.target()?.let { EndpointPolicy.onThisPhone(it.endpoint) } != true },
            asking = { store.state.value.asking },
        )
        session.addTurnListener { if (it.workflowNotice != null) settingsController.refresh() }
        sessionRef = session
        session.mic?.captureAllowed = {
            val s = store.state.value
            !s.duplex && (!s.geminiLive || withoutLive != null) && deps.captureAllowed()
        }
        if (policyMuted) session.mic?.setPolicyMuted(true)
        audio.events = { e -> session.mic?.onAudio(e) }
        talk = TalkController(
            session, confirmations, audio, scope,
            TalkUiState(
                availability = availability(),
                recognition = audio.recognition
            ),
            available = { availability() },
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
        conversation?.close()
        backToLive()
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
