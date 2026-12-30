// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.app.PendingIntent
import android.content.Context
import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.car.audio.CarMicrophoneException
import dev.quantumbagel.autobahn.car.audio.MicFrame
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.car.identity.ProjectionIdentitySource
import dev.quantumbagel.autobahn.car.input.CarKeyListener
import dev.quantumbagel.autobahn.car.output.CarOutputOptions
import dev.quantumbagel.autobahn.car.service.CarProjectionHost
import dev.quantumbagel.autobahn.car.service.CarProjectionService
import dev.quantumbagel.autobahn.car.service.ForegroundOutcome
import dev.quantumbagel.autobahn.car.service.LinkSignals
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfaceEvent
import dev.quantumbagel.autobahn.car.service.TimedSensorBatch
import dev.quantumbagel.autobahn.car.usb.CarPreflight
import dev.quantumbagel.autobahn.car.usb.PreflightLine
import dev.quantumbagel.autobahn.car.usb.UsbAccessoryPort
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.SessionTimeouts
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the car screen shows and who hears its keys. [content] is composed in the car presentation. */
class CarUi(
    val content: @Composable () -> Unit,
    val keys: CarKeyListener = object : CarKeyListener {},
)

class CarProjectionConfig(
    val ui: CarUi,
    val identitySource: ProjectionIdentitySource,
    val output: CarOutputOptions = CarOutputOptions(),
    /**
     * Defaults to [DEFAULT_SESSION]: `:link`'s defaults with the keepalive shortened to 0.5 s of silence, so that an idle
     * healthy link is heard from at least once a second and [CarProjection.liveness] can drive a link watchdog.
     */
    val session: SessionConfig = DEFAULT_SESSION,
    /** False = the user chose "This device": a car attach is ignored. Read on every attach. */
    val carModeEnabled: () -> Boolean = { true },
    /** What to do after a connection that was up drops; [ReconnectPolicy.NONE] ends it. */
    val reconnect: ReconnectPolicy = ReconnectPolicy.DEFAULT,
    /** Opened from the notification (for example the app's settings screen). */
    val openApp: PendingIntent? = null,
    /** Something of the car's failed that nothing else handles. It is only told; the rest of the session carries on. */
    val onFailure: (Throwable) -> Unit = {},
    /**
     * The person lets Autobahn see where the phone is, so a session may look also behind the lock ([CarProjection.locating]). Nothing
     * here ever looks.
     */
    val locate: StateFlow<Boolean> = MutableStateFlow(false),
    /** Drawing [CarUi.content] failed. Called on the main thread before it is drawn again, so its cause can be left out. */
    val onPictureFailure: (Throwable) -> Unit = {},
) {
    companion object {
        /** `:link`'s defaults, pinging after [SessionTimeouts.LIVENESS_KEEPALIVE_MILLIS] of silence instead of 10 s. */
        val DEFAULT_SESSION: SessionConfig = SessionConfig(timeouts = SessionTimeouts.withLivenessKeepalive())
    }
}

/**
 * The app's entry point. Call [install] from `Application.onCreate` (so it is in place again after process death, before
 * the next cable attach starts the service). Everything else is optional:
 *
 * ```
 * CarProjection.install(CarProjectionConfig(
 *     ui = CarUi(content = { Dashboard(…) }, keys = object : CarKeyListener {
 *         override fun onHome() = home.goHome()
 *         override fun onTalk(event: TalkEvent) = assistant.talk(event)
 *     }),
 *     identitySource = VaultIdentitySource(vault),
 * ))
 * CarProjection.state.collect { render(it) }          // phase, explanation, stats
 * CarProjection.lookForCar(context); CarProjection.stop(context)
 * CarProjection.playReply(pcm); CarProjection.openMicrophone().collect { … }
 * ```
 */
object CarProjection {
    @Volatile
    var config: CarProjectionConfig? = null
        private set

    private val _state = MutableStateFlow(ProjectionState())
    val state: StateFlow<ProjectionState> = _state.asStateFlow()

    /** What the running link feeds the app; the service's host and the debug bench both write to it. */
    internal val signals = LinkSignals()

    /**
     * The head unit's sensor batches (speed, gear, parking brake, driving status, night mode), for the driving policy.
     * Hot and **without replay**: you see batches that arrive after you subscribe, never an older one (a stored batch
     * would be taken for fresh). Collect it from app start, for the process's lifetime. Silent when no car is connected.
     */
    val sensors: SharedFlow<SensorBatch> get() = signals.sensors

    /**
     * Link liveness: fires for **every** message received from the head unit on any channel; the value is that session's
     * running message count. Cheap, conflated for a collector that is behind, hot, no replay. With
     * [CarProjectionConfig.DEFAULT_SESSION] an idle healthy link is heard at least every 0.5 s plus the head unit's reply
     * time, so reporting "alive" to a monitor every 2 s is safe. A head unit that answers no pings and sends nothing else
     * looks silent, which for a driving monitor is the safe direction.
     */
    val liveness: SharedFlow<Long> get() = signals.heard

    /**
     * Car-data liveness, separate from [liveness]: fires **only** for messages the head unit sends on its own on the
     * sensor channel (sensor batches, sensor error reports), never for ping answers, video acknowledgements or anything
     * else this side's traffic elicits. So a link whose pings are answered while car data has stopped shows [liveness]
     * ticking and this silent. Cars send sensors on change; read silence together with [sensorStatus]. Hot, no replay,
     * conflated; the value is that session's running count.
     */
    val carDataLiveness: SharedFlow<Long> get() = signals.carDataHeard

    /**
     * What the head unit did with each sensor type Autobahn asks for (driving status, speed, gear, parking brake, night
     * mode), as it happens: [SensorChannelEvent.Started], or [SensorChannelEvent.Unavailable] with a typed reason (not
     * offered, sensor channel refused, unanswered or closed mid-session, start rejected or unanswered within
     * `SessionTimeouts.sensorStart`, error reported). This is what tells "this car provides no gear" from "gear is
     * quiet". Hot, no replay.
     */
    val sensorChannelEvents: SharedFlow<SensorChannelEvent> get() = signals.sensorChannel

    /** The latest [sensorChannelEvents] entry per sensor type for the current session; empty without one. */
    val sensorStatus: StateFlow<Map<Int, SensorChannelEvent>> get() = signals.sensorStatus

    /**
     * [sensors] with each batch's receipt time: when the session's reader had the message, on
     * `SystemClock.elapsedRealtime()` (milliseconds since boot, CLOCK_BOOTTIME; see `LinkSignals.RECEIPT_CLOCK`). Stamp
     * samples with this, not with the time your worker processes them.
     */
    val timedSensors: SharedFlow<TimedSensorBatch> get() = signals.timedSensors

    /**
     * Receipt time of the latest message heard from the head unit (what [liveness] counts), same clock; null until the
     * first. Never goes backwards; a collector that is behind gets the newest time.
     */
    val lastHeardAtMs: StateFlow<Long?> get() = signals.lastHeardAtMs

    /** Receipt time of the latest car-data message (what [carDataLiveness] counts), same clock and rules. */
    val lastCarDataAtMs: StateFlow<Long?> get() = signals.lastCarDataAtMs

    private val _surfaceEvents = MutableSharedFlow<SurfaceEvent>(replay = 0, extraBufferCapacity = 64)

    /**
     * The car picture's lifecycle, in order, once per session: STARTING, SHOWING (if the picture came up), RELEASING, then
     * **RELEASED**, exactly once, after the session has ended and its presentation, virtual display and encoder are released
     * (also after a failure, a Stop, a detach or the service going away; a session that never built a picture gets just
     * RELEASED when it ends). Hot, no replay: subscribe at app start. `state.value.surface` always holds the newest
     * phase and is the reliable one; this flow is for reacting to each step.
     */
    val surfaceEvents: SharedFlow<SurfaceEvent> = _surfaceEvents.asSharedFlow()

    internal fun publishSurface(event: SurfaceEvent) {
        _surfaceEvents.tryEmit(event)
    }

    // The running service's host (it holds the service as its context). Set when the service creates it and cleared in
    // the service's onDestroy, so it never outlives the service.
    @Suppress("StaticFieldLeak")
    @Volatile
    private var host: CarProjectionHost? = null
    private var mirror: Job? = null

    /** For every scope of the car's: without it one failure would end the process, and with it Home. */
    internal val failures = CoroutineExceptionHandler { _, e ->
        android.util.Log.w("autobahn-car", "uncaught ${e.javaClass.simpleName}")
        runCatching { config?.onFailure?.invoke(e) }
    }

    /** Outlives the service's own scope so teardown always completes. */
    internal val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + failures)

    fun install(config: CarProjectionConfig) {
        this.config = config
    }

    fun carModeAllowed(): Boolean = config?.carModeEnabled?.invoke() ?: false

    /**
     * "Look for a connected car": for when Android handed the attach to another app or the event was missed. A start
     * Android refuses is returned (and shown in [state] as an explanation), never thrown.
     */
    fun lookForCar(context: Context): ForegroundOutcome = CarProjectionService.startScan(context)

    /**
     * The pre-flight check for the Car screen page, before the first drive and when "Look for a connected car" found
     * nothing: whether a car is plugged in and Autobahn may use it, and which other apps (Google's Android Auto above
     * all) may be Android's default for the car, each with a code (L01-L03 family, null when nothing is wrong) and what
     * to do. Reads `UsbManager` and package metadata only, no special access; call off the main thread.
     */
    fun preflight(context: Context): List<PreflightLine> = CarPreflight.check(UsbAccessoryPort.preflight(context))

    private val _cableOffered = MutableStateFlow(false)

    /** A car was plugged in while the wireless connection runs: offer [switchToCable]. False once it is used or gone. */
    val cableOffered: StateFlow<Boolean> = _cableOffered.asStateFlow()

    internal fun offerCable(offered: Boolean) {
        _cableOffered.value = offered
    }

    private val _locating = MutableStateFlow(false)

    /** The running session may look up where the phone is, also while the phone is locked. */
    val locating: StateFlow<Boolean> = _locating.asStateFlow()

    internal fun noteLocating(on: Boolean) {
        _locating.value = on
    }

    private val _inUse = MutableStateFlow(0)

    /** Counts how often Autobahn came to the front of the phone. */
    internal val inUse: StateFlow<Int> = _inUse.asStateFlow()

    /** Autobahn is in front on the phone: what Android refuses a session that began behind the lock, it may allow now. */
    fun onInUse() = _inUse.update { it + 1 }

    /** Says goodbye on the wireless connection and goes on over the cable. */
    fun switchToCable(context: Context): ForegroundOutcome = CarProjectionService.switchToCable(context)

    /** The phone UI's Stop. Safe when nothing runs. */
    fun stop(context: Context) = CarProjectionService.stop(context)

    val replyFormat: AudioConfig? get() = host?.replyFormat

    /** PCM already in [replyFormat]; use the overload with a source format for any other 16-bit PCM. */
    suspend fun playReply(pcm: ByteArray): ReplyOutcome = host?.playReply(pcm) ?: ReplyOutcome.NoSession

    suspend fun playReply(pcm: Flow<ByteArray>): ReplyOutcome = host?.playReply(pcm) ?: ReplyOutcome.NoSession

    /**
     * Plays a reply that is in [source] (16-bit PCM, mono or stereo, any sample rate), converting it to [replyFormat] when it
     * differs (linear-interpolation resampling and channel mixing: good for speech, not hi-fi; see `PcmConverter`). A reply
     * already in [replyFormat] is sent untouched. [ReplyOutcome.Refused] (nothing sent) when [source] cannot be converted;
     * ask [canPlayReply] first.
     */
    suspend fun playReply(pcm: ByteArray, source: AudioConfig): ReplyOutcome =
        host?.playReply(pcm, source) ?: ReplyOutcome.NoSession

    suspend fun playReply(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome =
        host?.playReply(pcm, source) ?: ReplyOutcome.NoSession

    /** Whether a reply in [source] can be played into the connected car (it has a media sink and the formats convert or match). */
    fun canPlayReply(source: AudioConfig): Boolean = host?.canPlayReply(source) ?: false

    fun openMicrophone(): Flow<MicFrame> = flow {
        val h = host ?: throw CarMicrophoneException(MicrophoneResult.SessionEnded)
        emitAll(h.openMicrophone())
    }

    /**
     * Android refused to start the service or put it in the foreground, so no session began: say why in [state] (the
     * explanation an ended link would carry). A running host's next state replaces it.
     */
    internal fun noteStartRefused(refused: ForegroundOutcome.Refused) {
        _state.value = _state.value.copy(explanation = UsbExplainer.foregroundRefused(refused.reason))
    }

    @Synchronized
    internal fun attach(h: CarProjectionHost) {
        host = h
        mirror?.cancel()
        _state.value = h.state.value
        mirror = processScope.launch {
            h.state.collect { next ->
                synchronized(this@CarProjection) { if (host === h) _state.value = next }
            }
        }
    }

    /** Called when the host is closed. Its final state (the session's last phase included) is copied before mirroring stops. */
    @Synchronized
    internal fun detach(h: CarProjectionHost) {
        if (host !== h) return
        _state.value = h.state.value
        host = null
        mirror?.cancel()
        mirror = null
    }
}
