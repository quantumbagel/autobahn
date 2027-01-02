// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import android.content.Context
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.CarScrollTiming
import dev.quantumbagel.autobahn.car.CarUi
import dev.quantumbagel.autobahn.car.audio.CarAppSound
import dev.quantumbagel.autobahn.car.audio.CarMicrophone
import dev.quantumbagel.autobahn.car.audio.CarMicrophoneException
import dev.quantumbagel.autobahn.car.audio.CarReplyAudio
import dev.quantumbagel.autobahn.car.audio.CarSpeakers
import dev.quantumbagel.autobahn.car.audio.PhoneSound
import dev.quantumbagel.autobahn.car.audio.MicFrame
import dev.quantumbagel.autobahn.car.audio.PcmConverter
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.car.history.AttemptRecorder
import dev.quantumbagel.autobahn.car.history.CertificateDays
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.car.history.SetupFacts
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.identity.IdentityLookup
import dev.quantumbagel.autobahn.car.identity.ProjectionIdentitySource
import dev.quantumbagel.autobahn.car.input.CarFocusInput
import dev.quantumbagel.autobahn.car.input.CarInput
import dev.quantumbagel.autobahn.car.input.InputStats
import dev.quantumbagel.autobahn.car.input.KeyAction
import dev.quantumbagel.autobahn.car.input.KeyRouter
import dev.quantumbagel.autobahn.car.output.CarOutput
import dev.quantumbagel.autobahn.car.output.CarOutputOptions
import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.car.output.LocalCarTouch
import dev.quantumbagel.autobahn.car.output.OutputMarks
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.output.LoadChange
import dev.quantumbagel.autobahn.car.output.LoadGovernor
import dev.quantumbagel.autobahn.car.output.LoadReason
import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.output.VideoSink
import dev.quantumbagel.autobahn.car.output.VideoStats
import dev.quantumbagel.autobahn.car.usb.Explanation
import dev.quantumbagel.autobahn.car.usb.OtherHandler
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.car.usb.UsbObservation
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.CarStatus
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.VideoFormat
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.emptyFlow

/**
 * Coarse phase for the phone UI. [WAITING_FOR_CAR_SCREEN]: the session is up and healthy, but the car is showing its own
 * screen (reverse camera, radio, its home page) and has not switched to the phone, before the first picture or after
 * it took its screen back; Autobahn continues by itself when the car switches. Not a stall and not an error.
 */
enum class Phase {
    IDLE, WAITING_FOR_CAR, ASKING_PERMISSION, OPENING, CONNECTING, WAITING_FOR_CAR_SCREEN, PROJECTING, RECONNECTING,
    STOPPING, ENDED,
}

/** What the session start found in the identity vault (no secrets). */
enum class IdentityAtStart { NONE, EXPIRED, NOT_YET_VALID, UNREADABLE, OK, OK_EXPIRING_SOON }

/** Everything the phone UI shows about the car link. No content, places or identifiers. */
data class ProjectionState(
    val phase: Phase = Phase.IDLE,
    val link: LinkState = LinkState.Idle,
    val generation: Int = 0,
    val identity: IdentityAtStart? = null,
    /** That certificate was made on this phone (`IdentityVault.create`): a refusal then means something else. */
    val selfMadeCertificate: Boolean = false,
    /** From when until when it is valid, also when it no longer is. */
    val certificateDays: CertificateDays? = null,
    /** Set once the link ended: what happened and what to do. */
    val explanation: Explanation? = null,
    val outputFailure: String? = null,
    /**
     * Why this phone could not make the car's picture in the session that ended (typed: no Baseline encoder, a stream
     * that is not Baseline or not the car's size, an incomplete configuration, a start failure); null otherwise.
     */
    val outputProblem: OutputProblem? = null,
    val video: VideoStats = VideoStats(),
    val input: InputStats = InputStats(),
    val output: OutputMarks? = null,
    val microphoneOpen: Boolean = false,
    val replyPlaying: Boolean = false,
    val timeline: List<Pair<Mark, Long>> = emptyList(),
    val usb: List<UsbObservation> = emptyList(),
    val resources: CarResources.Snapshot = CarResources.snapshot(),
    val lastTeardown: TeardownReport? = null,
    /**
     * What the head unit said about itself in service discovery (make, model, year, head unit, software), set as soon as
     * discovery completes and cleared when the next attempt starts, so it describes the car of the latest session. Every
     * part may be missing; an empty identity means the car said nothing. Identifying: never log it at info level.
     */
    val carIdentity: HeadUnitIdentity? = null,
    /** What tells it from another car, set and cleared with [carIdentity]. */
    val carMarks: CarMarks? = null,
    /**
     * Where the latest session's car picture is, in order (starting, showing, releasing, **released**): see
     * [SurfacePhase]. `surface.isReleased` for generation [generation] is the positive "nothing of ours is on the car"
     * once that session has ended; it replaces inferring it from [resources].
     */
    val surface: SurfaceStatus = SurfaceStatus(),
    /**
     * The microphone format and the playback formats the head unit stated, set with [carIdentity] (before anything is
     * opened) and cleared with it. Null until discovery completes.
     */
    val audioFormats: CarAudioFormats? = null,
    /** The pictures and the touchscreen the head unit stated, set and cleared with [carIdentity]. */
    val pictureOffer: CarPictureOffer? = null,
    /** The head unit said that the driver sits on the right, set and cleared with [carIdentity]. */
    val driverOnRight: Boolean = false,
    /** The kinds of services the head unit has beyond picture, sound, touch and sensors, by their number. For the log. */
    val otherServices: List<Int> = emptyList(),
    /**
     * True while the session waits for the car to show Autobahn (the car shows its own screen; see
     * [Phase.WAITING_FOR_CAR_SCREEN]). No picture is encoded or sent meanwhile and car touches are ignored.
     */
    val waitingForCarScreen: Boolean = false,
    /** What Autobahn holds back now because the phone is warm or short of memory. */
    val load: Load = Load(),
    /** Every step of that since the latest attempt began, oldest first. */
    val loadChanges: List<LoadChange> = emptyList(),
    /** Match a refusal to the import used for this attempt, even after a replacement. */
    val certificateImportedAtMs: Long? = null,
)

private const val TIMING = "AutobahnTiming"

/**
 * Owns one phone's car link and, for each session, its output, input and audio, with structured concurrency: all of it
 * runs in this host's scope, each session's parts in a child job, and Stop, detach, failure or [close] release them in
 * [TeardownStep] order. Used by [CarProjectionService] over USB, and by the debug bench and the instrumented tests over
 * a simulated head unit (same code; only the [AccessoryPort] differs).
 *
 * [context] creates the car presentation: the service itself in production.
 */
class CarProjectionHost(
    private val context: Context,
    parent: CoroutineScope,
    private val port: AccessoryPort,
    private val identitySource: ProjectionIdentitySource,
    private val ui: CarUi,
    private val options: CarOutputOptions = CarOutputOptions(),
    sessionConfig: SessionConfig = CarProjectionConfig.DEFAULT_SESSION,
    /** Every receipt time is on this clock: `SystemClock.elapsedRealtime()` unless a test injects another. */
    private val clock: MonotonicClock = ELAPSED_REALTIME,
    reconnect: ReconnectPolicy = ReconnectPolicy.NONE,
    private val wake: WakeHold? = null,
    private val otherHandlers: () -> List<OtherHandler> = { emptyList() },
    /** Null: nothing is watched and nothing held back (tests). */
    private val loadSignals: LoadSignals? = null,
    /** Where sensor batches and "heard" signals go; the service passes `CarProjection`'s, so the app sees them. */
    private val signals: LinkSignals = LinkSignals(),
    /** Tracks the phases of each session's car picture; the service passes one that also publishes to `CarProjection`. */
    private val lifecycle: SurfaceLifecycle = SurfaceLifecycle(),
    /** Where each attempt is recorded; none for the bench and tests. */
    private val history: ConnectionHistory? = null,
    /** The wireless setup behind the running attempt, for its record. */
    setup: () -> SetupFacts? = { null },
    /** The address of the paired device a wireless session was set up with. */
    private val paired: () -> String? = { null },
    /** The sound of the phone's apps, if it can be played in the car. */
    private val phoneSound: PhoneSound? = null,
    private val status: Flow<CarStatus> = emptyFlow(),
) {
    private val hostJob = SupervisorJob(parent.coroutineContext[Job])
    private val scope =
        CoroutineScope(parent.coroutineContext + hostJob + Dispatchers.Default + CoroutineName("car-host"))

    // Enter the reducer before touching the vault. Stop/detach must also own the interval spent
    // decrypting, and no identity is needed while Android is still waiting for USB consent.
    private val sessionPort = object : AccessoryPort by port {
        override suspend fun open(): LinkTransport? {
            prepareIdentity()
            currentCoroutineContext().ensureActive()
            return port.open()
        }

        override suspend fun reopen(): LinkTransport? {
            prepareIdentity()
            currentCoroutineContext().ensureActive()
            return port.reopen()
        }
    }
    val link: LinkController =
        hostLinkController(scope, sessionPort, identity = { identity }, sessionConfig, clock, reconnect, signals)

    private val _state = MutableStateFlow(ProjectionState())
    val state: StateFlow<ProjectionState> = _state.asStateFlow()

    /** Sensor batches from the car (speed, gear, …), hot and without replay; see [LinkSignals.sensors]. */
    val sensors: SharedFlow<SensorBatch> get() = signals.sensors

    /** Fires for every message heard from the head unit; see [LinkSignals.heard]. */
    val liveness: SharedFlow<Long> get() = signals.heard

    /** Per-sensor started / unavailable events; see [LinkSignals.sensorChannel]. */
    val sensorChannelEvents: SharedFlow<SensorChannelEvent> get() = signals.sensorChannel

    /** The latest of those per sensor type in the current session; see [LinkSignals.sensorStatus]. */
    val sensorStatus: StateFlow<Map<Int, SensorChannelEvent>> get() = signals.sensorStatus

    /** Sensor batches with their receipt time; see [LinkSignals.timedSensors]. */
    val timedSensors: SharedFlow<TimedSensorBatch> get() = signals.timedSensors

    /** Receipt time of the latest message heard; see [LinkSignals.lastHeardAtMs]. */
    val lastHeardAtMs: StateFlow<Long?> get() = signals.lastHeardAtMs

    /** Receipt time of the latest car-data message; see [LinkSignals.lastCarDataAtMs]. */
    val lastCarDataAtMs: StateFlow<Long?> get() = signals.lastCarDataAtMs

    /**
     * The car picture's phases in order, once per session: [SurfacePhase.STARTING], [SurfacePhase.SHOWING] (when the
     * picture is up), [SurfacePhase.RELEASING], then [SurfacePhase.RELEASED] exactly once after the session ended and
     * everything is released. Hot, no replay; [ProjectionState.surface] holds the newest.
     */
    val surfaceEvents: SharedFlow<SurfaceEvent> get() = lifecycle.events

    private val usbLog = CopyOnWriteArrayList<UsbObservation>()
    private val identityLock = Any()
    private val partsLock = Mutex()
    private val keys = KeyRouter({ clock.nowMillis() })

    private val recorder = history?.let { h ->
        val over = if (port.handoff == Mark.WIRELESS_HANDOFF) Transport.WIRELESS else Transport.USB
        // Not in this host's scope: the last attempt is recorded while the host is being closed.
        val others = { runCatching { otherHandlers() }.getOrDefault(emptyList()).map { it.packageName }.distinct() }
        AttemptRecorder(over, clock, setup = setup, otherApps = others) { record -> CarProjection.processScope.launch(Dispatchers.IO) { h.add(record) } }
    }

    // The class and place only: an exception's text may quote what the app was showing.
    private val guard = EventGuard { what, e ->
        android.util.Log.w("autobahn-car", "$what failed: ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull()}")
        CarProjection.config?.onFailure?.invoke(e)
    }

    @Volatile
    private var identity: ProjectionIdentity? = null

    @Volatile
    private var services: ServiceDiscoveryResponse? = null

    private val governor = LoadGovernor(clock::nowMillis)

    @Volatile
    private var parts: Parts? = null

    private inner class Parts(val session: CarSession, format: VideoFormat) {
        val job = SupervisorJob(hostJob)
        val scope = CoroutineScope(
            Dispatchers.Default + job + CoroutineName("car-session-${session.generation}") + CarProjection.failures,
        )
        val output = CarOutput(
            context, format,
            { CompositionLocalProvider(LocalCarTouch provides session::useTouch) { ui.content() } },
            { ui.keys.onBackUnhandled() }, options,
            VideoSink(session::offerVideo), session.timeline, clock,
        )
        val input = CarInput(session.timeline) { output.screen }
        val focus = CarFocusInput { output.screen }
        private val speakers = CarSpeakers()
        val reply = CarReplyAudio(session, scope, audioFormat(), speakers)
        val sound = CarAppSound(session, scope, audioFormat(), phoneSound, speakers, reply.playing)
        val mic = CarMicrophone(session)
        val surface = SessionSurface(session.generation, lifecycle)
        val teardown get() = surface.teardown

        /** The car shows our picture (false after it took its screen back); touches are ignored while false. */
        @Volatile
        var carShowing: Boolean = true
    }

    private val stateJob: Job

    init {
        scope.launch(CoroutineName("car-host-events")) {
            link.events.collect { e ->
                guard.run("handling ${e.javaClass.simpleName}", { failure -> recover(e, failure) }) { onEvent(e) }
            }
        }
        stateJob = scope.launch(CoroutineName("car-host-state")) {
            link.state.collect { st ->
                // Whatever fails around it, the app must see the state the link is in.
                val publishAnyway: suspend (Exception) -> Unit = {
                    _state.update { it.copy(phase = phaseOf(st, it.waitingForCarScreen), link = st) }
                }
                guard.run("following the link", publishAnyway) { onLinkState(st) }
            }
        }
        scope.launch(CoroutineName("car-host-surface")) {
            lifecycle.status.collect { s -> _state.update { it.copy(surface = s) } }
        }
        scope.launch(CoroutineName("car-host-car-screen")) {
            awaitingCarScreen(link.session).collect { w ->
                _state.update { it.copy(waitingForCarScreen = w, phase = phaseOf(it.link, w)) }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------- entry points

    /** Record a USB step (the service and the port call this). */
    fun observe(o: UsbObservation) {
        synchronized(usbLog) {
            usbLog += o
            // Bounded: repeated attach intents while live must not grow it (or the copy below) without end.
            while (usbLog.size > USB_LOG_MAX) usbLog.removeAt(0)
        }
        _state.update { it.copy(usb = usbLog.toList()) }
    }

    /** A new attempt begins (attach intent or user scan): forget the previous attempt's USB steps. */
    fun newAttempt() {
        if (!link.state.value.isLive) usbLog.clear()
    }

    /** Android delivered the accessory ([permitted]: we already hold USB permission for it). */
    fun accessoryAttached(permitted: Boolean): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        link.accessoryAttached(permitted)
    }

    /** The user said a car is connected but Android offered nothing: wait for an attach, else end with L01. */
    fun carExpected(): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        link.carExpected()
    }

    fun stop() = link.stop()

    fun detached() {
        observe(UsbObservation.DetachBroadcast)
        link.detached()
    }

    /** Ends everything and stops accepting events. Returns when every part is released. */
    suspend fun close() {
        val generation = link.generation
        link.close()
        endParts()
        // The session's own Ended event may not be handled before this host's scope is cancelled below.
        lifecycle.sessionEnded(generation)
        hostJob.cancel()
        // The state collector may be gone before it saw the end.
        withContext(NonCancellable) { stateJob.join() }
        val end = link.session.value?.result?.takeIf { it.isCompleted }?.await() ?: Diagnosis(DiagnosisCode.DETACHED)
        recorder?.finish(end, link.session.value, link.timeline, _state.value)
        wake?.release(this)
        dropIdentity()
        _state.update { it.afterHostClose(lifecycle.status.value) }
    }

    // ----------------------------------------------------------------------------------------------------------- audio

    val replyFormat: AudioConfig? get() = audioFormat()

    /** Sends reply PCM (in [replyFormat]) to the car. Interrupts a reply already playing. */
    suspend fun playReply(pcm: Flow<ByteArray>): ReplyOutcome = parts?.reply?.play(pcm) ?: ReplyOutcome.NoSession

    suspend fun playReply(pcm: ByteArray): ReplyOutcome = parts?.reply?.play(pcm) ?: ReplyOutcome.NoSession

    /**
     * Plays a reply given in [source] (16-bit PCM, mono or stereo, any rate), converted to [replyFormat] when it differs.
     * Refused, with nothing sent, when it cannot be converted ([canPlayReply]).
     */
    suspend fun playReply(pcm: ByteArray, source: AudioConfig): ReplyOutcome =
        parts?.reply?.play(pcm, source) ?: ReplyOutcome.NoSession

    suspend fun playReply(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome =
        parts?.reply?.play(pcm, source) ?: ReplyOutcome.NoSession

    /** Whether a reply in [source] can be played into the car: it has a media sink and the formats convert or match. */
    fun canPlayReply(source: AudioConfig): Boolean {
        val f = audioFormat() ?: return false
        return source == f || PcmConverter.canConvert(source, f)
    }

    /** The car's microphone; see [CarMicrophone.open]. Fails at once when no session is projecting. */
    fun openMicrophone(): Flow<MicFrame> = flow {
        val p = parts ?: throw CarMicrophoneException(MicrophoneResult.SessionEnded)
        emitAll(p.mic.open())
    }

    /** For tests and diagnostics: the current session, if any. */
    val currentSession: CarSession? get() = link.session.value

    val currentTimeline: LinkTimeline get() = link.timeline

    /** For tests: whether a session's parts exist. */
    val hasParts: Boolean get() = parts != null

    /** For tests and diagnostics: coroutines alive under this host (the link's own loops included). */
    val liveCoroutines: Int get() = count(hostJob)

    private fun count(j: Job): Int = j.children.sumOf { 1 + count(it) }

    /**
     * For tests and diagnostics: every coroutine counted by [liveCoroutines], as its [CoroutineName] (inherited from the
     * parent when it has none of its own) and its kind, indented by depth. Names only; nothing about the car or the user.
     */
    fun liveCoroutineNames(): List<String> = ArrayList<String>().also { names(hostJob, 0, it) }

    private fun names(j: Job, depth: Int, into: MutableList<String>) {
        for (c in j.children) {
            val name = (c as? CoroutineScope)?.coroutineContext?.get(CoroutineName)?.name ?: "-"
            into += "  ".repeat(depth) + name + " (" + c::class.java.simpleName + ")"
            names(c, depth + 1, into)
        }
    }

    // -------------------------------------------------------------------------------------------------------- internals

    private suspend fun prepareIdentity() {
        val owner = currentCoroutineContext()
        owner.ensureActive()
        // Never lose a returned identity to prompt cancellation on the IO -> caller dispatch.
        val lookup = runCatching { withContext(NonCancellable) { identitySource.identityForSession() } }
            .getOrElse { IdentityLookup.Unreadable(dev.quantumbagel.autobahn.car.identity.UnreadableReason.STORAGE_ERROR) }
        synchronized(identityLock) {
            val loaded = (lookup as? IdentityLookup.Ok)?.identity
            if (!owner.isActive) {
                loaded?.destroy()
                owner.ensureActive()
            }
            identity?.destroy()
            identity = loaded
        }
        val kind = when (lookup) {
            IdentityLookup.None -> IdentityAtStart.NONE
            is IdentityLookup.Expired -> IdentityAtStart.EXPIRED
            is IdentityLookup.NotYetValid -> IdentityAtStart.NOT_YET_VALID
            is IdentityLookup.Unreadable -> IdentityAtStart.UNREADABLE
            is IdentityLookup.Ok -> if (lookup.expiringSoon) IdentityAtStart.OK_EXPIRING_SOON else IdentityAtStart.OK
        }
        _state.update {
            val metadata = when (lookup) {
                is IdentityLookup.Ok -> lookup.metadata
                is IdentityLookup.Expired -> lookup.metadata
                is IdentityLookup.NotYetValid -> lookup.metadata
                IdentityLookup.None, is IdentityLookup.Unreadable -> null
            }
            val selfMade = lookup is IdentityLookup.Ok && lookup.metadata.madeHere
            it.copy(
                identity = kind, selfMadeCertificate = selfMade, certificateDays = metadata?.let(CertificateDays::of),
                certificateImportedAtMs = metadata?.importedAt?.toEpochMilli(), explanation = null, outputFailure = null, outputProblem = null,
            ).forgettingTheLastCar()
        }
    }

    private fun dropIdentity() = synchronized(identityLock) {
        identity?.destroy()
        identity = null
    }

    private fun audioFormat(): AudioConfig? =
        services?.services?.firstOrNull { it.mediaSink?.isMediaAudio == true }?.mediaSink?.audioConfigs?.firstOrNull()

    private suspend fun onEvent(e: CarEvent) {
        when (e) {
            is CarEvent.ServicesDiscovered -> {
                signals.onEvent(e)
                services = e.services
                val certificate = link.session.value?.peerFingerprint
                _state.update { it.discovered(e.services, certificate, paired()) }
            }

            is CarEvent.VideoReady -> {
                keys.reset()
                val accepted = link.session.value?.videoChoices.orEmpty()
                _state.update { it.copy(pictureOffer = it.pictureOffer?.accepting(accepted)) }
                startParts(e.format)
            }

            CarEvent.KeyframeRequested -> parts?.output?.requestKeyframe()
            // The car shows its own screen: cancel an open gesture, ignore touches, stop drawing into the encoder.
            CarEvent.VideoFocusLost -> parts?.let { p ->
                keys.reset()
                p.carShowing = false
                withContext(Dispatchers.Main) {
                    p.input.cancel()
                    p.focus.cancel()
                    p.output.setCarShowing(false)
                }
            }

            // Back on the car: drawing resumes; the KeyframeRequested that follows makes the next frames the codec
            // configuration and a sync frame.
            CarEvent.VideoFocusGained -> parts?.let { p ->
                withContext(Dispatchers.Main) { p.output.setCarShowing(true) }
                p.carShowing = true
            }

            is CarEvent.Touch -> {
                val p = parts?.takeIf { it.carShowing }
                val timing = CarScrollTiming.active
                val receivedNs = timing?.received(p != null) ?: 0L
                if (p != null) withContext(Dispatchers.Main) { p.input.onTouch(e, timing, receivedNs) }
            }
            is CarEvent.Key -> onKey(e)
            is CarEvent.Turn -> parts?.takeIf { it.carShowing }?.let { p ->
                withContext(Dispatchers.Main) { p.focus.onTurn(e.steps) }
            }
            is CarEvent.MicrophoneAudio, is CarEvent.MicrophoneClosed -> parts?.mic?.deliver(e)
            is CarEvent.AudioFocus -> parts?.let { p ->
                p.reply.onFocusChange(e.gained)
                p.sound.onFocusChange(e.gained)
            }
            is CarEvent.Sensors, is CarEvent.SensorChannel -> signals.onEvent(e)
            // The car closed its input: whatever is held down now is never let go of.
            is CarEvent.Hint -> if (e.hint.cause?.what == Cause.What.INPUT_NOT_BOUND) parts?.let { p ->
                keys.reset()
                withContext(Dispatchers.Main) {
                    p.input.cancel()
                    p.focus.cancel()
                }
            }
            is CarEvent.Ended -> {
                keys.reset()
                signals.onEvent(e)
                val generation = parts?.session?.generation ?: link.session.value?.generation
                parts?.mic?.deliver(e)
                endParts()
                // After the teardown (if there was a picture): the phase RELEASED needs both.
                generation?.let { lifecycle.sessionEnded(it) }
            }

            else -> Unit
        }
    }

    /** Handling [e] failed: leave nothing half-done, and end the session rather than leave a dead picture on it. */
    private suspend fun recover(e: CarEvent, failure: Exception) {
        when (recoveryFor(e)) {
            EventRecovery.CONTINUE -> Unit
            EventRecovery.CANCEL_GESTURE -> parts?.let { p -> withContext(Dispatchers.Main) { p.input.cancel() } }
            EventRecovery.END_PICTURE -> link.session.value?.let { pictureFailed(it, parts?.output, failure) }
            EventRecovery.RELEASE -> {
                endParts()
                link.session.value?.let { lifecycle.sessionEnded(it.generation) }
            }
        }
    }

    /** The picture cannot go on: say why, then end the session with a goodbye. */
    private fun pictureFailed(session: CarSession, output: CarOutput?, failure: Throwable) {
        // A session that already ended has its own reason, and this failure is most likely its consequence.
        if (session.result.isCompleted || session !== link.session.value) return
        val problem = OutputProblem.of(failure, output?.marks?.encoderName)
        _state.update { it.copy(outputFailure = "The car picture failed: ${failure.message}", outputProblem = problem) }
        link.stop()
    }

    private suspend fun onKey(e: CarEvent.Key) {
        val action = keys.route(e) ?: return
        withContext(Dispatchers.Main) {
            when (action) {
                KeyAction.Back -> {
                    val screen = parts?.output?.screen?.takeIf { it.isShowing }
                    if (screen != null) screen.back() else ui.keys.onBackUnhandled()
                }

                KeyAction.Home -> ui.keys.onHome()
                is KeyAction.Talk -> ui.keys.onTalk(action.event)
                is KeyAction.Media -> ui.keys.onMedia(action.key)
                is KeyAction.Focus -> parts?.takeIf { it.carShowing }?.focus?.onKey(action.keycode, action.down)
                is KeyAction.Other -> ui.keys.onOtherKey(action.key, action.keycode, action.down)
            }
        }
    }

    private suspend fun onLinkState(st: LinkState) {
        // From the first step of a connection, not only once a picture flows.
        if (st.isLive) wake?.acquire(this)
        try {
            follow(st)
        } finally {
            if (!st.isLive) wake?.release(this)
        }
    }

    private suspend fun follow(st: LinkState) {
        // An ended state enables retry and handover. Never publish it while the previous
        // display, microphone or reply still owns resources, even if the event collector lags.
        if (st is LinkState.Ended || st is LinkState.Reconnecting) endParts()
        recorder?.follow(st, link.session.value, link.timeline, _state.value)
        if (st is LinkState.Ended) {
            lifecycle.sessionEnded(link.generation)
            signals.onEvent(CarEvent.Ended(st.diagnosis))
            dropIdentity()
        }
        val marks = link.timeline.recorded()
        val explanation = (st as? LinkState.Ended)?.let {
            val now = _state.value
            val step = brokenStep(it.diagnosis, it.attempts, marks.any { (mark, _) -> mark == Mark.FIRST_FRAME_ACKNOWLEDGED }, now.outputProblem)
            explainEnd(it, now.outputProblem, port.handoff == Mark.WIRELESS_HANDOFF, now.selfMadeCertificate, step, now.identity) { d -> explain(d, step, now.identity) }
        }
        _state.update {
            // Video focus can change while this is published, so the phase is derived from the state it is written to.
            it.copy(
                // The marks go with the state: whether a picture had come decides how its end is told.
                phase = phaseOf(st, it.waitingForCarScreen), link = st, generation = link.generation, timeline = marks,
                explanation = explanation ?: if (st.isLive) null else it.explanation,
            )
        }
        publish()
    }

    private fun explain(d: Diagnosis, step: ConnectionStep?, identity: IdentityAtStart?): Explanation =
        UsbExplainer.explain(d, usbLog.toList(), if (d.code == DiagnosisCode.ACCESSORY_NOT_OFFERED) {
            runCatching { otherHandlers() }.getOrDefault(emptyList()).map { it.label }.distinct()
        } else emptyList(), step, identity)

    private suspend fun startParts(format: VideoFormat) {
        val session = link.session.value ?: return
        partsLock.withLock {
            if (session.result.isCompleted || !link.state.value.isLive || session !== link.session.value) return
            parts?.let { old ->
                parts = null
                old.surface.release()
                old.job.cancel()
            }
            val p = Parts(session, format)
            // The previous pump may have drained more pictures after its input was cancelled.
            CarScrollTiming.active?.boundary()
            parts = p
            val held = governor.resume()
            p.output.setSlower(held.pictureSlower)
            if (held != Load()) noteLoad(LoadChange(clock.nowMillis(), if (held.appsSlower) LoadReason.HEAT else LoadReason.MEMORY, held))
            p.surface.begin()
            p.teardown.addOutput(p.output)
            p.teardown.add(TeardownStep.INPUT) {
                withContext(Dispatchers.Main) {
                    p.input.cancel()
                    p.focus.cancel()
                }
            }
            p.teardown.add(TeardownStep.MICROPHONE) { p.mic.close() }
            p.teardown.add(TeardownStep.REPLY_AUDIO) {
                p.sound.close()
                p.reply.close()
            }
            p.sound.start()
            p.scope.launch { status.collect(session::showStatus) }
            // adb shell setprop log.tag.AutobahnTiming DEBUG, before the car connects. Numbers only.
            if (Log.isLoggable(TIMING, Log.DEBUG)) p.scope.launch {
                while (true) {
                    CarScrollTiming.start()
                    delay(15_000)
                    val sound = "sound: ${session.soundSoFar}, left out ${p.sound.leftOut}"
                    val made = p.output.marks.let { "picture: ${it.encoderFps} fps, ${it.bitrate} bit/s, ${session.videoOnTheWay} of ${session.videoWindow} on the way" }
                    "${CarScrollTiming.snapshotText()}\n$made\n$sound".lines().filter { it.isNotBlank() }.forEach { Log.d(TIMING, it) }
                }
            }
            wake?.let { w ->
                w.acquire(p)
                p.teardown.add(TeardownStep.WAKE_LOCK) { w.release(p) }
            }
            p.output.launch(
                p.scope,
                onFailure = { failure -> pictureFailed(session, p.output, failure) },
                onReady = { p.surface.shown() },
            )
            p.scope.launch {
                while (isActive) {
                    delay(BITRATE_LOOK_MILLIS)
                    guard.run("following how fast the car draws") {
                        val worst = p.session.takeVideoAckDelay()
                        CarScrollTiming.active?.confirmed(worst)
                        p.output.onAckDelay(worst)
                    }
                }
            }
            loadSignals?.let { signals ->
                // One governor for the host: a reconnect does not make the phone any cooler.
                p.scope.launch {
                    watchLoad(signals, governor) { change ->
                        guard.run("holding back") {
                            noteLoad(change)
                            p.output.setSlower(change.load.pictureSlower)
                        }
                    }
                }
            }
            p.scope.launch {
                while (isActive) {
                    CarScrollTiming.active?.sampleAck(p.session.videoAcknowledged)
                    publish()
                    delay(250)
                }
            }
        }
    }

    private fun noteLoad(change: LoadChange) = _state.update {
        it.copy(load = change.load, loadChanges = (it.loadChanges + change).takeLast(LOAD_CHANGES_MAX))
    }

    private suspend fun endParts() {
        partsLock.withLock {
            val p = parts ?: return
            parts = null
            val report = p.surface.release()
            p.job.cancel()
            // Nothing is held back without a picture; the governor remembers for the next one.
            _state.update { it.copy(lastTeardown = report, load = Load()) }
        }
        publish()
    }

    private fun publish() {
        val p = parts
        _state.update {
            it.copy(
                video = p?.output?.stats() ?: it.video,
                input = p?.input?.stats() ?: it.input,
                output = p?.output?.marks ?: it.output,
                microphoneOpen = p?.session?.microphoneOpen?.value ?: false,
                replyPlaying = p?.reply?.playing?.value ?: false,
                timeline = link.timeline.recorded(),
                resources = CarResources.snapshot(),
                generation = link.generation,
            )
        }
    }
}

/** Destruction can cancel the state collector before it sees Detached. Never leave a phantom
 * live owner in the phone UI, or overwrite a more specific diagnosis already published. */
internal fun ProjectionState.afterHostClose(finalSurface: SurfaceStatus): ProjectionState {
    val final = copy(surface = finalSurface, microphoneOpen = false, replyPlaying = false, waitingForCarScreen = false)
    if (!link.isLive) return final
    val detached = Diagnosis(DiagnosisCode.DETACHED)
    return final.copy(
        link = LinkState.Ended(detached), phase = Phase.ENDED,
        explanation = UsbExplainer.explain(detached, emptyList()),
    )
}

private const val BITRATE_LOOK_MILLIS: Long = 1_000

/** Most steps down and up one attempt records. */
private const val LOAD_CHANGES_MAX: Int = 32

/** Most USB steps kept for the explanation (the newest win). */
internal const val USB_LOG_MAX: Int = 64

/** `SystemClock.elapsedRealtime()`: the clock of the host's sessions, so receipt times are on it ([LinkSignals.RECEIPT_CLOCK]). */
val ELAPSED_REALTIME: MonotonicClock = MonotonicClock { android.os.SystemClock.elapsedRealtime() }
