// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.geometry.TouchMapper
import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.message.AudioFocusRequest
import dev.quantumbagel.autobahn.link.message.AuthComplete
import dev.quantumbagel.autobahn.link.message.ByeByeRequest
import dev.quantumbagel.autobahn.link.message.CONTROL_CHANNEL
import dev.quantumbagel.autobahn.link.message.CarStatus
import dev.quantumbagel.autobahn.link.message.ChannelOpenRequest
import dev.quantumbagel.autobahn.link.message.ChannelOpenResponse
import dev.quantumbagel.autobahn.link.message.CodecConfig
import dev.quantumbagel.autobahn.link.message.CodecType
import dev.quantumbagel.autobahn.link.message.ControlId
import dev.quantumbagel.autobahn.link.message.EmptyMessage
import dev.quantumbagel.autobahn.link.message.EncapsulatedSsl
import dev.quantumbagel.autobahn.link.message.InputId
import dev.quantumbagel.autobahn.link.message.InputReport
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.KeyBindingRequest
import dev.quantumbagel.autobahn.link.message.KeyBindingResponse
import dev.quantumbagel.autobahn.link.message.LinkMessage
import dev.quantumbagel.autobahn.link.message.MediaAck
import dev.quantumbagel.autobahn.link.message.MediaConfig
import dev.quantumbagel.autobahn.link.message.MediaData
import dev.quantumbagel.autobahn.link.message.MediaId
import dev.quantumbagel.autobahn.link.message.MediaSetup
import dev.quantumbagel.autobahn.link.message.MediaSinkService
import dev.quantumbagel.autobahn.link.message.MediaStart
import dev.quantumbagel.autobahn.link.message.MicrophoneRequest
import dev.quantumbagel.autobahn.link.message.MicrophoneResponse
import dev.quantumbagel.autobahn.link.message.NavFocus
import dev.quantumbagel.autobahn.link.message.PingRequest
import dev.quantumbagel.autobahn.link.message.PingResponse
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorError
import dev.quantumbagel.autobahn.link.message.SensorId
import dev.quantumbagel.autobahn.link.message.SensorStartRequest
import dev.quantumbagel.autobahn.link.message.SensorStartResponse
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryRequest
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.message.VersionRequest
import dev.quantumbagel.autobahn.link.message.VersionResponse
import dev.quantumbagel.autobahn.link.message.VideoFocusNotification
import dev.quantumbagel.autobahn.link.message.VideoFrameRate
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.secure.SecureChannel
import dev.quantumbagel.autobahn.link.secure.SecureChannelException
import dev.quantumbagel.autobahn.link.secure.SecureChannels
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkEvent
import dev.quantumbagel.autobahn.link.state.LinkMachine
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import dev.quantumbagel.autobahn.link.wire.RawMessage
import dev.quantumbagel.autobahn.link.wire.WireError
import dev.quantumbagel.autobahn.link.wire.toBlob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone side of one projection session over one open transport.
 *
 * Sequence: version exchange → TLS handshake (phone is the server) → auth complete → service discovery → channel
 * opens (display, input, media audio, microphone, sensors) → display setup/config/start/focus → input binding →
 * streaming. One engine coroutine owns all protocol state; a reader coroutine feeds it; the public methods talk to it
 * through a queue. Everything runs in the scope given to [start] and stops with it.
 *
 * Guarantees: the microphone is closed when the session ends for any reason and is never opened by the session
 * itself; nothing is emitted after [CarEvent.Ended]; a detach always ends the session as DETACHED.
 */
class CarSession(
    private val transport: LinkTransport,
    private val identity: ProjectionIdentity?,
    private val config: SessionConfig = SessionConfig(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    val timeline: LinkTimeline = LinkTimeline(clock),
    val generation: Int = 1,
    /**
     * Called by the reader with the new [messagesReceived] count for every message received, before the engine sees it.
     * It must not block or suspend (a `tryEmit` into a dropping buffer is the intended use). Unlike collecting
     * [messagesReceived], it needs no coroutine of the caller's, so nothing of the caller's outlives the session.
     */
    private val onMessageReceived: ((Long) -> Unit)? = null,
    /** Receipt times of every message and of car data, as they are stamped (see [ReceiptListener]). */
    private val receipts: ReceiptListener? = null,
) {
    // ------------------------------------------------------------------------------------------------ public surface

    private val machine = LinkMachine(ReconnectPolicy.NONE)
    private val _state = MutableStateFlow<LinkState>(LinkState.Connecting(SessionStage.AWAITING_VERSION))
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val eventChannel = Channel<CarEvent>(Channel.UNLIMITED)
    private val pendingEvents = java.util.concurrent.atomic.AtomicInteger()

    /**
     * Events of this session, for one collector, ending with [CarEvent.Ended]. At most [QueueLimits.pendingEvents]
     * wait for the collector; past that, events are dropped and counted ([IgnoredCounts.eventsDropped]), never queued.
     */
    val events: Flow<CarEvent> = eventChannel.receiveAsFlow().onEach { if (it !is CarEvent.Ended) pendingEvents.decrementAndGet() }

    private val ended = CompletableDeferred<Diagnosis>()

    /** Completes with the final diagnosis. */
    val result: Deferred<Diagnosis> get() = ended

    private val _micOpen = MutableStateFlow(false)
    val microphoneOpen: StateFlow<Boolean> = _micOpen.asStateFlow()

    private val _awaitingFocus = MutableStateFlow(false)

    /**
     * True while the phone has started video and the car is not showing it: before the car first grants video focus
     * (it may be showing its reverse camera or its own screen, for minutes) and after it takes focus away. The session
     * waits without a deadline, keeps the link alive and sends no picture; [CarEvent.VideoReady] or
     * [CarEvent.VideoFocusGained] (with [CarEvent.KeyframeRequested]) follows when the car switches to the phone.
     * False before the video start and once the session has ended.
     */
    val awaitingVideoFocus: StateFlow<Boolean> = _awaitingFocus.asStateFlow()

    private val _ignored = MutableStateFlow(IgnoredCounts())
    val ignored: StateFlow<IgnoredCounts> = _ignored.asStateFlow()

    private val _received = MutableStateFlow(0L)

    /**
     * How many messages this session has received from the head unit, on any channel (control, display, input, audio,
     * microphone, sensors; also pings, acknowledgements and messages that are then ignored). It is bumped by the reader
     * the moment a message is complete, before the engine looks at it, so it keeps counting while the engine is busy
     * (up to [QueueLimits.inboxMessages] messages ahead of it).
     * Cheap (one atomic store per message) and conflated like any [StateFlow]: a collector is woken for the newest
     * count, so "something was heard" is `messagesReceived.collect { … }`.
     *
     * This is a liveness signal only while the head unit talks. Video acknowledgements and sensor batches arrive on
     * their own; on an otherwise idle link the head unit hears from us only through the keepalive, so the interval
     * [SessionTimeouts.keepaliveSilence] bounds the quiet spells (10 s by default; [SessionTimeouts.withLivenessKeepalive]
     * for under a second). A head unit that answers no pings (and sends nothing else) cannot be told from a dead one by
     * this; the session does not drop such a unit for silence.
     */
    val messagesReceived: StateFlow<Long> = _received.asStateFlow()

    private var receivedCount = 0L

    /**
     * The receipt time of the latest message from the head unit (any channel), on this session's clock; null before
     * the first. Stamped by the reader when the message is whole, before the engine sees it. Never goes backwards.
     */
    @Volatile
    private var lastReceivedAt: Long? = null

    private val _lastCarDataAt = MutableStateFlow<Long?>(null)

    /** The receipt time of the latest car-data message ([carDataCount]), on this session's clock; null before. */
    val lastCarDataAtMs: StateFlow<Long?> = _lastCarDataAt.asStateFlow()

    /**
     * Car-data liveness: how many messages the head unit sent on its own on the sensor channel (sensor batches and
     * sensor error reports). Unlike [messagesReceived] it never moves for ping answers, video or audio
     * acknowledgements, channel-open or sensor-start answers, or anything else this side's traffic elicits: on a link
     * whose pings are answered but whose car data has stopped, [messagesReceived] keeps ticking and this does not.
     * A car reports sensors when they change, so a parked car may be quiet here for long spells; read silence together
     * with [SensorChannelEvent] (a [SensorChannelEvent.Started] sensor that is quiet is unchanged).
     */
    private var carDataCount = 0L

    /** The furthest step this session has come to; still there after the end. */
    val reachedStage: SessionStage get() = stage

    /** Ids, sizes and times of this session's messages, never their contents. */
    val trace: MessageTrace = MessageTrace()

    /** What the car asked for and offered so far. */
    @Volatile
    var facts: SessionFacts = SessionFacts()
        private set

    @Volatile
    var videoFormat: VideoFormat? = null
        private set

    /** Every format the car accepts and this side can send; [videoFormat] is one of them. Empty before it is chosen. */
    @Volatile
    var videoChoices: List<VideoFormat> = emptyList()
        private set

    @Volatile
    var peerFingerprint: String? = null
        private set

    @Volatile
    var videoMessagesSent: Long = 0
        private set

    @Volatile
    var videoAcknowledged: Long = 0
        private set

    /** How often a finger went down on the car's screen, and how often a key did or the knob was turned. */
    @Volatile
    var touches: Int = 0
        private set

    @Volatile
    var keyPresses: Int = 0
        private set

    @Volatile
    var microphoneUse: MicrophoneUse = MicrophoneUse()
        private set

    private val ackDelays = AckDelays(clock)

    /**
     * The longest the car took to confirm a picture since this was last asked, with one that still waits counted as it
     * stands; null when none was under way. For whoever sets the bitrate: one caller.
     */
    fun takeVideoAckDelay(): Long? = ackDelays.take()

    /** How many pictures the car lets be on their way, and how many are. For the log. */
    val videoWindow: Int get() = videoGate.value.window
    val videoOnTheWay: Int get() = videoGate.value.unacked

    /** How often acknowledgements stopped for [SessionTimeouts.videoAck] and a fresh keyframe was asked for. */
    @Volatile
    var acknowledgementGaps: Int = 0
        private set

    /**
     * Video acknowledgements whose session number was not the one the phone's start named (they count all the same;
     * this is for diagnostics: no real head unit's numbering is known).
     */
    @Volatile
    var videoAcksForOtherSession: Long = 0
        private set

    /** Launches the session in [scope]; the session ends when the scope is cancelled. */
    fun start(scope: CoroutineScope): Job = scope.launch(CoroutineName("car-session-$generation")) { run() }

    /** Runs the session to its end and returns why it ended. */
    suspend fun run(): Diagnosis {
        check(!running) { "a session runs once" }
        running = true
        try {
            coroutineScope {
                val reader = launch(CoroutineName("car-session-$generation-reader")) { readLoop() }
                // A cancelled engine can be in a write, which only closing the link ends ([MessageIo.send]).
                val closer = launch(CoroutineName("car-session-$generation-closer")) {
                    try {
                        awaitCancellation()
                    } finally {
                        io.close()
                    }
                }
                try {
                    engine()
                } finally {
                    io.close()
                    reader.cancel()
                    closer.cancel()
                }
            }
        } catch (e: CancellationException) {
            finishNow(Diagnosis(DiagnosisCode.STOPPED_BY_USER, stage, "cancelled"))
            throw e
        }
        return ended.await()
    }

    /** Orderly shutdown: goodbye (if the session got that far), a bounded wait for the answer, then close. */
    suspend fun stop(): Diagnosis {
        if (!running) {
            finishNow(Diagnosis(DiagnosisCode.STOPPED_BY_USER, stage, "stopped before start"))
        } else {
            inbox.trySend(Input.Stop)
        }
        return ended.await()
    }

    /** USB detach (or the app learned the car is gone): ends at once as DETACHED, whatever else is happening. */
    fun detached() {
        detachRequested = true
        transport.close()
        inbox.trySend(Input.Wake)
        if (!running) finishNow(Diagnosis(DiagnosisCode.DETACHED, stage))
    }

    /**
     * Offers one encoded access unit. Suspends while the receiver's acknowledgement window is full (backpressure);
     * returns at once with [VideoResult.Dropped] when video may not flow, or after a focus regain until a keyframe.
     * [isConfig] marks codec configuration (SPS/PPS), sent as CodecConfig without a timestamp. A configuration never
     * waits for the window and does not count against it or start the acknowledgement timer: a head unit need not
     * acknowledge it (the earlier project's car never did), and one that does has its extra acknowledgement absorbed.
     */
    suspend fun offerVideo(
        accessUnit: ByteArray,
        isConfig: Boolean,
        isKeyframe: Boolean,
        timestampMicros: Long
    ): VideoResult {
        var claimed: VideoGate
        while (true) {
            val g = videoGate.value
            if (g.ended) return VideoResult.SessionEnded
            if (!g.ready) return VideoResult.Dropped(VideoResult.DropReason.NOT_READY)
            if (!g.focused) return VideoResult.Dropped(VideoResult.DropReason.NO_FOCUS)
            if (isConfig) {
                claimed = g
                break
            }
            if (g.needKeyframe && !isConfig && !isKeyframe) return VideoResult.Dropped(VideoResult.DropReason.AWAITING_KEYFRAME)
            if (g.unacked >= g.window) {
                videoGate.first { it != g }
                continue
            }
            val next = g.copy(
                unacked = g.unacked + 1,
                oldestUnackedAt = if (g.unacked == 0) clock.nowMillis() else g.oldestUnackedAt,
                needKeyframe = g.needKeyframe && !isKeyframe,
            )
            if (videoGate.compareAndSet(g, next)) {
                claimed = g
                break
            }
        }
        val message: LinkMessage =
            if (isConfig) CodecConfig(accessUnit.toBlob()) else MediaData(timestampMicros, accessUnit.toBlob())
        if (isConfig) {
            // Before the write, so an acknowledgement can never overtake it.
            configsAwaitingAck.incrementAndGet()
            configSent = true
        } else ackDelays.sent()
        return try {
            io.send(message, claimed.channel)
            videoMessagesSent++
            if (!isConfig) timeline.mark(Mark.FIRST_FRAME_SENT)
            if (!isConfig && claimed.unacked == 0) inbox.trySend(Input.Wake)
            VideoResult.Sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            inbox.trySend(Input.WriteFailed(e))
            VideoResult.SessionEnded
        }
    }

    /**
     * Requests audio focus for a short reply and starts the media audio stream. True when the car granted it. The car is
     * asked to lower its own audio meanwhile; one that does not allow media then is asked once to pause it instead. [lasting]:
     * for music, which takes the place of the car's own.
     */
    suspend fun startAudio(lasting: Boolean = false): Boolean {
        val reply = CompletableDeferred<Boolean>()
        if (ended.isCompleted || !inbox.trySend(Input.StartAudio(reply, lasting)).isSuccess) return false
        return awaitOrEnded(reply) ?: false
    }

    /** Offers interleaved PCM in the car's media-sink format. Suspends while the window is full. */
    suspend fun offerAudio(pcm: ByteArray, timestampMicros: Long): AudioResult {
        var claimed: VideoGate
        while (true) {
            val g = audioGate.value
            if (g.ended) return AudioResult.SessionEnded
            if (!g.ready || !g.focused) return AudioResult.NotStarted
            if (g.unacked >= g.window) {
                // Whoever plays sound keeps to its speed anyway. Waiting on would silence it for good over one lost answer.
                if (withTimeoutOrNull(AUDIO_ACK_MILLIS) { audioGate.first { it != g } } == null &&
                    audioGate.compareAndSet(g, g.copy(unacked = 0))
                ) {
                    audioFlow.update { it.copy(unanswered = it.unanswered + 1) }
                }
                continue
            }
            if (audioGate.compareAndSet(g, g.copy(unacked = g.unacked + 1))) {
                claimed = g
                audioFlow.update { it.copy(sent = it.sent + 1, window = g.window) }
                break
            }
        }
        return try {
            io.send(MediaData(timestampMicros, pcm.toBlob()), claimed.channel)
            AudioResult.Sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            inbox.trySend(Input.WriteFailed(e))
            AudioResult.SessionEnded
        }
    }

    /** What the car's own displays are to show. What has no place in this car is left out. */
    fun showStatus(status: CarStatus) {
        inbox.trySend(Input.Status(status))
    }

    fun stopAudio() {
        inbox.trySend(Input.StopAudio)
    }

    /** Asks the car to open its microphone. Only the app calls this; the session never opens it by itself. */
    suspend fun openMicrophone(): MicrophoneResult {
        val reply = CompletableDeferred<MicrophoneResult>()
        if (ended.isCompleted || !inbox.trySend(Input.OpenMic(reply)).isSuccess) return MicrophoneResult.SessionEnded
        return awaitOrEnded(reply) ?: MicrophoneResult.SessionEnded
    }

    fun closeMicrophone() {
        inbox.trySend(Input.CloseMic("closed by the app"))
    }

    private suspend fun <T> awaitOrEnded(reply: CompletableDeferred<T>): T? = select {
        reply.onAwait { it }
        ended.onAwait { null }
    }

    // ---------------------------------------------------------------------------------------------- engine internals

    private sealed interface Input {
        class Message(val message: RawMessage, val receivedAtMs: Long) : Input
        class Failed(val error: Throwable) : Input
        class WriteFailed(val error: Throwable) : Input
        data object Wake : Input
        data object Stop : Input
        class OpenMic(val reply: CompletableDeferred<MicrophoneResult>) : Input
        class CloseMic(val reason: String) : Input
        class StartAudio(val reply: CompletableDeferred<Boolean>, val lasting: Boolean) : Input
        data object StopAudio : Input
        class Status(val status: CarStatus) : Input
    }

    private enum class Kind { DISPLAY, INPUT, AUDIO, MICROPHONE, SENSORS, PLAYBACK, NAVIGATION, PHONE }

    /** Shared between the engine and callers of offerVideo/offerAudio; updated only by compare-and-set. */
    private data class VideoGate(
        val channel: Int = -1,
        val ready: Boolean = false,
        val focused: Boolean = false,
        val unacked: Int = 0,
        val window: Int = 1,
        val oldestUnackedAt: Long = 0,
        val needKeyframe: Boolean = true,
        val ended: Boolean = false,
    )

    private val startedAt = clock.nowMillis()

    private val io = MessageIo(transport, config.limits).also {
        it.onSent = { channel, id, bytes -> note(sent = true, clock.nowMillis(), channel, id, bytes) }
    }

    private fun note(sent: Boolean, at: Long, channel: Int, id: Int, bytes: Int) =
        trace.note(TracedMessage(at - startedAt, sent, channel, id, bytes))

    /** The app's commands and wake-ups: only this side puts anything here, a few per call. */
    private val inbox = Channel<Input>(Channel.UNLIMITED)

    /**
     * What the reader got from the head unit, in order (messages, then its failure). Bounded: when full the reader
     * waits, so the peer's sending rate never turns into this side's memory.
     */
    private val incoming = Channel<Input>(config.queues.inboxMessages)

    /** Set by the engine once the head unit's auth-complete is accepted; read by the reader for the pre-auth caps. */
    @Volatile
    private var authenticated = false
    private var preAuthMessages = 0L
    private var preAuthBytes = 0L
    private val videoGate = MutableStateFlow(VideoGate())

    /**
     * Codec configurations sent since the gate last forgot its outstanding messages and not yet matched by an
     * acknowledgement. They are not in the gate's count: an acknowledgement is taken for a picture while pictures are
     * outstanding, and only one beyond those is taken for a configuration (a head unit that acknowledges them) rather
     * than counted stale. Acknowledgements carry a count, not a message, so nothing finer can be known.
     */
    private val configsAwaitingAck = java.util.concurrent.atomic.AtomicInteger()

    /** A codec configuration was sent at least once (for [Mark.CODEC_CONFIG_ACKNOWLEDGED]). */
    @Volatile
    private var configSent = false
    private val audioGate = MutableStateFlow(VideoGate())

    /** Pieces of sound sent, what the car confirmed of them and in how many answers, and how often none came in time. */
    data class AudioFlow(val sent: Long = 0, val confirmed: Long = 0, val answers: Long = 0, val unanswered: Long = 0, val window: Int = 0)

    private val audioFlow = MutableStateFlow(AudioFlow())

    /** For the log and diagnostics. */
    val soundSoFar: AudioFlow get() = audioFlow.value

    @Volatile
    private var running = false

    @Volatile
    private var detachRequested = false

    @Volatile
    private var stage = SessionStage.AWAITING_VERSION
    private var stageSince = 0L
    private var secure: SecureChannel? = null
    private var services: ServiceDiscoveryResponse? = null
    private val opening = LinkedHashMap<Int, Kind>()
    private val open = HashMap<Int, Kind>()

    private var displayService: ServiceDescriptor? = null
    private var videoStarted = false
    private var videoFocused = false
    private var everStreamed = false

    @Volatile
    private var touchMapper: TouchMapper? = null
    private val videoSessionId = 1

    private var inputBound = false
    private var bindingRetried = false
    private var boundKeys: List<Int> = emptyList()
    private var touchSeen = false
    private var streamingSince = 0L
    private var hintRaised = false

    private var audioConfigured = false
    private var audioFocusReply: CompletableDeferred<Boolean>? = null
    private var audioFocusAskedAt = 0L

    /** A stream that starts again needs a new number, or a car can take it for the one that stopped and stay silent. */
    private var audioSession = 0

    /** The car was asked to lower its own audio, and not yet to pause it. */
    private var audioFocusDucking = false

    private val status = StatusOut { message, channel -> send(message, channel) }

    private var micChannel = -1

    /**
     * The microphone stream's number as the head unit named it in its last answer that named one; 0 (the value a
     * unit that leaves out zeros means) until then. The phone's acknowledgements carry it.
     */
    private var micSessionId: Int? = null
    private var micPending: CompletableDeferred<MicrophoneResult>? = null
    private var micAskedAt = 0L

    private val sensorQueue = ArrayDeque<Int>()
    private var sensorChannel = -1

    /** Sensor types offered by the head unit that the phone wants, in request order. */
    private var sensorsWanted: List<Int> = emptyList()
    private val sensorsStarted = LinkedHashSet<Int>()
    private var sensorPending = -1
    private var sensorAskedAt = 0L
    private var sensorOpenChannel = -1
    private var sensorOpenAskedAt = 0L

    private var lastHeard = 0L
    private var pingSentAt = -1L
    private var pingsOutstanding = 0
    private var pingAnsweredBefore = false

    /** The car's own acknowledgement window; the gate's is 1 while acknowledgements are missing ([askForFreshPicture]). */
    private var carWindow = 1

    /** When the picture whose acknowledgement went missing first was sent; -1 while acknowledgements arrive. */
    private var ackGapSince = -1L

    private var stopping = false
    private var stopDeadline = 0L

    /** A write found the peer gone; the reader usually says more precisely how, so its verdict is awaited briefly. */
    private var writeFailure: Throwable? = null
    private var writeFailedAt = 0L

    private suspend fun readLoop() {
        try {
            while (true) {
                val message = io.receive()
                // Stamped here, once the message is whole: everything downstream carries this time, not its own.
                val at = clock.nowMillis().coerceAtLeast(lastReceivedAt ?: Long.MIN_VALUE)
                note(sent = false, at, message.channel, message.id, message.body.size)
                if (!authenticated) checkPreAuth(message)
                _received.value = ++receivedCount // only this coroutine writes it
                lastReceivedAt = at
                onMessageReceived?.invoke(receivedCount)
                receipts?.onMessageReceivedAt(receivedCount, at)
                incoming.send(Input.Message(message, at))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // After the messages already read, so the engine handles a goodbye before the end of stream that follows.
            incoming.send(Input.Failed(e))
        }
    }

    private fun checkPreAuth(message: RawMessage) {
        val q = config.queues
        preAuthMessages++
        preAuthBytes += message.body.size + 2L
        if (preAuthMessages > q.messagesBeforeAuth) {
            throw WireError.LimitExceeded("messages before authentication", preAuthMessages, q.messagesBeforeAuth.toLong())
        }
        if (preAuthBytes > q.bytesBeforeAuth) {
            throw WireError.LimitExceeded("bytes before authentication", preAuthBytes, q.bytesBeforeAuth.toLong())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun engine() {
        stageSince = clock.nowMillis()
        lastHeard = stageSince
        while (!ended.isCompleted) {
            if (detachRequested) return finishNow(Diagnosis(DiagnosisCode.DETACHED, stage))
            val wait = (nextDeadline() - clock.nowMillis()).coerceAtLeast(0)
            val input: Input? = select {
                inbox.onReceive { it }
                incoming.onReceive { it }
                onTimeout(wait) { null }
            }
            if (detachRequested) return finishNow(Diagnosis(DiagnosisCode.DETACHED, stage))
            try {
                if (input == null) onTimers() else handle(input)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkTransportException) {
                writeFailed(e) // the engine only writes; reads fail through Input.Failed
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private fun setStage(s: SessionStage) {
        if (s == stage) return
        stage = s
        stageSince = clock.nowMillis()
        transition(LinkEvent.StageReached(s))
    }

    private fun transition(event: LinkEvent) {
        _state.value = machine.next(_state.value, event).state
    }

    private fun emit(event: CarEvent) {
        if (ended.isCompleted) return
        if (pendingEvents.get() >= config.queues.pendingEvents) return ignore { copy(eventsDropped = eventsDropped + 1) }
        pendingEvents.incrementAndGet()
        eventChannel.trySend(event)
    }

    private fun ignore(change: IgnoredCounts.() -> IgnoredCounts) = _ignored.update { it.change() }

    private suspend fun send(
        message: LinkMessage,
        channel: Int,
        control: Boolean = false,
        encrypt: Boolean = secure?.isEstablished == true
    ) {
        io.send(message.on(channel, control), encrypt)
    }

    private suspend fun handle(input: Input) {
        when (input) {
            is Input.Message -> {
                lastHeard = clock.nowMillis()
                handlingReceivedAt = input.receivedAtMs
                try {
                    onMessage(input.message)
                } finally {
                    handlingReceivedAt = -1
                }
            }

            is Input.Failed -> fail(input.error)
            is Input.WriteFailed -> writeFailed(input.error)
            Input.Wake -> Unit
            Input.Stop -> onStop()
            is Input.OpenMic -> onOpenMic(input.reply)
            is Input.CloseMic -> closeMic(input.reason, sendClose = true, tell = false)
            is Input.StartAudio -> onStartAudio(input.reply, input.lasting)
            Input.StopAudio -> onStopAudio()
            is Input.Status -> {
                status.wanted = input.status
                status.tell(clock.nowMillis())
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------ messages

    private suspend fun onMessage(m: RawMessage) {
        try {
            if (m.channel == CONTROL_CHANNEL) onControl(m) else onServiceChannel(m)
        } catch (e: WireError) {
            // A message whose framing was fine but whose body does not parse: counted and skipped.
            ignore { copy(malformed = malformed + 1) }
        }
    }

    private suspend fun onControl(m: RawMessage) {
        when (m.id) {
            ControlId.VERSION_REQUEST -> {
                if (stage != SessionStage.AWAITING_VERSION) return ignore { copy(duplicate = duplicate + 1) }
                timeline.mark(Mark.VERSION_REQUEST)
                val req = try {
                    VersionRequest.decode(m.body)
                } catch (e: WireError) {
                    // Not something to wait out: the car spoke, and what it said cannot be answered.
                    return finishNow(
                        Diagnosis(
                            DiagnosisCode.PROTOCOL_ERROR, stage, "version request: ${e.message}",
                            Cause(Cause.What.VERSION_UNREADABLE),
                        )
                    )
                }
                facts = facts.copy(versionMajor = req.major, versionMinor = req.minor)
                status.modern = req.major > 1 || req.minor >= 6
                val answer = when (req.major) {
                    in config.acceptedMajorVersions -> ProtocolVersion(req.major, req.minor)
                    in config.laterMajorVersions -> config.newestVersion
                    else -> null
                }
                if (answer == null) {
                    send(
                        VersionResponse(req.major, req.minor, VersionResponse.STATUS_MISMATCH),
                        CONTROL_CHANNEL,
                        encrypt = false
                    )
                    finishNow(
                        Diagnosis(
                            DiagnosisCode.VERSION_MISMATCH,
                            stage,
                            "car asked for ${req.major}.${req.minor}",
                            Cause(Cause.What.VERSION_REFUSED, req.major, req.minor),
                        )
                    )
                    return
                }
                facts = facts.copy(answeredVersion = answer)
                send(
                    VersionResponse(answer.major, answer.minor, VersionResponse.STATUS_MATCH),
                    CONTROL_CHANNEL,
                    encrypt = false
                )
                val id = identity
                if (id != null && !id.isDestroyed) {
                    secure = SecureChannels.phoneServer(id, config.peerPolicy).also { it.start() }
                }
                // Without a certificate only the car's first TLS message can still be had: it says what it would take.
                setStage(SessionStage.HANDSHAKE)
            }

            ControlId.ENCAPSULATED_SSL -> {
                val channel = secure
                if (stage != SessionStage.HANDSHAKE) return ignore { copy(duplicate = duplicate + 1) }
                val records = EncapsulatedSsl.decode(m.body).records.toByteArray()
                if (facts.tlsOffer == null) facts = facts.copy(tlsOffer = TlsOffer.parse(records))
                if (channel == null) return finishNow(Diagnosis(DiagnosisCode.NO_IDENTITY, stage))
                val reply = try {
                    channel.handshake(records)
                } catch (e: SecureChannelException) {
                    if (e.alertToSend.isNotEmpty()) runCatching {
                        send(
                            EncapsulatedSsl(e.alertToSend.toBlob()),
                            CONTROL_CHANNEL,
                            encrypt = false
                        )
                    }
                    val who = if (e.peerAlert) "the car sent an alert" else "the handshake failed here"
                    return finishNow(Diagnosis(DiagnosisCode.IDENTITY_REJECTED, stage, "$who: ${e.message}", Cause.ofHandshake(e)))
                }
                // The reader must be able to decrypt before the last flight leaves: the head unit may answer it with
                // an encrypted auth complete at once, while this write is still returning.
                if (channel.isEstablished) io.secure = channel
                if (reply.isNotEmpty()) send(EncapsulatedSsl(reply.toBlob()), CONTROL_CHANNEL, encrypt = false)
                if (channel.isEstablished) {
                    peerFingerprint = channel.peerFingerprint
                    timeline.mark(Mark.SECURE_CHANNEL_UP)
                    setStage(SessionStage.AUTH)
                }
            }

            ControlId.AUTH_COMPLETE -> {
                if (stage != SessionStage.AUTH) return ignore { copy(duplicate = duplicate + 1) }
                val status = AuthComplete.decode(m.body).status
                if (status != 0) return finishNow(
                    Diagnosis(
                        DiagnosisCode.IDENTITY_REJECTED,
                        stage,
                        "auth complete with status $status",
                        Cause(Cause.What.AUTH_REFUSED, status),
                    )
                )
                authenticated = true
                send(ServiceDiscoveryRequest(config.labelText, config.deviceName), CONTROL_CHANNEL)
                setStage(SessionStage.DISCOVERY)
            }

            ControlId.SERVICE_DISCOVERY_RESPONSE -> {
                if (stage != SessionStage.DISCOVERY) return ignore { copy(duplicate = duplicate + 1) }
                val list = try {
                    ServiceDiscoveryResponse.decode(m.body)
                } catch (e: WireError) {
                    // Nothing else will come: say what happened now rather than stall until the stage timeout.
                    return finishNow(
                        Diagnosis(
                            DiagnosisCode.PROTOCOL_ERROR, stage, "service list unreadable: ${e.message}",
                            Cause(Cause.What.SERVICE_LIST_UNREADABLE),
                        )
                    )
                }
                services = list
                facts = facts.copy(services = list)
                timeline.mark(Mark.NEGOTIATION_DONE)
                emit(CarEvent.ServicesDiscovered(list))
                openChannels(list)
            }

            ControlId.PING_REQUEST -> {
                val p = PingRequest.decode(m.body)
                send(PingResponse(p.timestamp, p.data), CONTROL_CHANNEL)
            }

            ControlId.PING_RESPONSE -> {
                if (pingsOutstanding > 0) {
                    pingsOutstanding--
                    pingAnsweredBefore = true
                    pingSentAt = -1
                } else {
                    ignore { copy(duplicate = duplicate + 1) }
                }
            }

            ControlId.BYE_BYE_REQUEST -> {
                val reason = ByeByeRequest.decode(m.body).reason
                runCatching { send(EmptyMessage.BYE_BYE_RESPONSE, CONTROL_CHANNEL) }
                emit(CarEvent.PeerShutdown(reason))
                finishNow(
                    Diagnosis(DiagnosisCode.HEAD_UNIT_ENDED, stage, "reason $reason", Cause(Cause.What.CAR_SAID_GOODBYE, reason))
                )
            }

            ControlId.BYE_BYE_RESPONSE -> {
                if (stopping) finishNow(Diagnosis(DiagnosisCode.STOPPED_BY_USER, stage))
                else ignore { copy(duplicate = duplicate + 1) }
            }

            ControlId.AUDIO_FOCUS_NOTIFICATION -> onAudioFocus(AudioFocusNotification.decode(m.body))

            ControlId.NAV_FOCUS_NOTIFICATION -> {
                val ours = NavFocus.decode(m.id, m.body).type == NavFocus.PROJECTED
                status.onNavigationFocus(ours)
                emit(CarEvent.NavigationFocus(ours))
            }

            else -> ignore { copy(unhandled = unhandled + 1) }
        }
    }

    private suspend fun openChannels(list: ServiceDiscoveryResponse) {
        val wanted = buildList {
            list.display?.let { add(it.id to Kind.DISPLAY) }
            list.input?.let { add(it.id to Kind.INPUT) }
            if (config.wantAudio) list.mediaAudio?.let { add(it.id to Kind.AUDIO) }
            if (config.wantMicrophone) list.microphone?.let { add(it.id to Kind.MICROPHONE) }
            if (config.wantSensors) list.sensors?.let { add(it.id to Kind.SENSORS) }
            list.playbackStatus?.let { add(it.id to Kind.PLAYBACK) }
            list.navigationStatus?.let { add(it.id to Kind.NAVIGATION) }
            list.phoneStatus?.let { add(it.id to Kind.PHONE) }
        }.distinctBy { it.first }
        if (config.wantSensors) {
            val offered = list.sensors?.sensorSource?.sensorTypes.orEmpty().toSet()
            sensorsWanted = SensorType.REQUEST_ORDER.filter { it in offered }
            for (type in SensorType.REQUEST_ORDER) {
                if (type !in offered) sensorEvent(SensorChannelEvent.Unavailable(type, SensorUnavailableReason.NOT_OFFERED))
            }
        }
        displayService = list.display
        if (displayService == null) {
            return finishNow(
                Diagnosis(
                    DiagnosisCode.DISPLAY_NEVER_READY,
                    SessionStage.DISCOVERY,
                    "the car offered no main display: ${list.whyNoDisplay()}",
                    list.causeOfNoDisplay(),
                )
            )
        }
        setStage(SessionStage.CHANNELS)
        for ((id, kind) in wanted) {
            if (id !in 1..255) continue
            opening[id] = kind
            if (kind == Kind.SENSORS) {
                sensorOpenChannel = id
                sensorOpenAskedAt = clock.nowMillis()
            }
            send(ChannelOpenRequest(id), id, control = true)
        }
    }

    private suspend fun onServiceChannel(m: RawMessage) {
        val ch = m.channel
        if (m.id == ControlId.CHANNEL_OPEN_RESPONSE) {
            val kind = opening.remove(ch) ?: return ignore { copy(duplicate = duplicate + 1) }
            if (kind == Kind.SENSORS) sensorOpenChannel = -1
            if (ChannelOpenResponse.decode(m.body).ok) {
                open[ch] = kind
                onChannelOpened(ch, kind)
            } else if (kind == Kind.DISPLAY) {
                finishNow(
                    Diagnosis(
                        DiagnosisCode.DISPLAY_NEVER_READY, stage, "the car refused the display channel",
                        Cause(Cause.What.DISPLAY_CHANNEL_REFUSED),
                    )
                )
            } else if (kind == Kind.SENSORS) {
                sensorsGone(SensorUnavailableReason.CHANNEL_REFUSED)
            }
            return
        }
        val kind = open[ch] ?: return ignore { copy(closedChannel = closedChannel + 1) }
        if (m.id == ControlId.CHANNEL_CLOSE_NOTIFICATION) {
            open.remove(ch)
            status.closed(ch)
            onChannelClosed(kind)
            return
        }
        when (kind) {
            Kind.DISPLAY -> onDisplay(m)
            Kind.INPUT -> onInput(m)
            Kind.AUDIO -> onAudio(m)
            Kind.MICROPHONE -> onMicrophone(m)
            Kind.SENSORS -> onSensors(m)
            Kind.NAVIGATION -> status.onNavigation(m.id)
            // The car's buttons for these come as keys.
            Kind.PLAYBACK, Kind.PHONE -> ignore { copy(unhandled = unhandled + 1) }
        }
        if (kind == Kind.NAVIGATION) status.tell(clock.nowMillis())
    }

    private suspend fun onChannelOpened(ch: Int, kind: Kind) {
        when (kind) {
            Kind.DISPLAY -> {
                videoGate.update { it.copy(channel = ch) }
                send(MediaSetup(CodecType.VIDEO_H264_BP), ch)
                setStage(SessionStage.DISPLAY)
            }

            Kind.INPUT -> {
                val offered = services?.services?.firstOrNull { it.id == ch }?.inputSource?.keycodes.orEmpty().toSet()
                boundKeys = config.wantedKeys.filter { it in offered }
                send(KeyBindingRequest(boundKeys), ch)
            }

            Kind.AUDIO -> {
                audioGate.update { it.copy(channel = ch) }
                send(MediaSetup(CodecType.AUDIO_PCM), ch)
            }

            Kind.MICROPHONE -> micChannel = ch

            Kind.SENSORS -> {
                sensorChannel = ch
                sensorQueue.addAll(sensorsWanted)
                requestNextSensor()
            }

            Kind.PLAYBACK -> status.playbackOpened(ch)
            Kind.NAVIGATION -> status.navigationOpened(ch, services?.turnMillis ?: 0)
            Kind.PHONE -> status.phoneOpened(ch)
        }
        status.tell(clock.nowMillis())
    }

    private fun onChannelClosed(kind: Kind) {
        when (kind) {
            Kind.DISPLAY -> {
                videoGate.update { it.copy(ready = false, focused = false, unacked = 0, window = carWindow) }
                ackDelays.forget()
                ackGapSince = -1
                configsAwaitingAck.set(0)
                emit(CarEvent.VideoFocusLost)
            }

            Kind.MICROPHONE -> {
                micChannel = -1
                closeMicLocal("the car closed the microphone channel")
            }

            Kind.AUDIO -> audioGate.update { it.copy(ready = false, focused = false, unacked = 0) }
            Kind.SENSORS -> {
                sensorChannel = -1
                sensorsGone(SensorUnavailableReason.CHANNEL_CLOSED)
            }
            Kind.PLAYBACK, Kind.NAVIGATION, Kind.PHONE -> Unit

            // Nothing more will come, not even the end of what is held down now: said as for a car that never had any.
            Kind.INPUT -> {
                val worked = inputBound
                inputBound = false
                // There is nothing to wait for. Before the picture the timer says it.
                if (worked && stage == SessionStage.STREAMING) raiseHint()
            }
        }
    }

    private suspend fun onDisplay(m: RawMessage) {
        when (m.id) {
            MediaId.CONFIG -> {
                val cfg = MediaConfig.decode(m.body)
                if (!cfg.ready || videoStarted) return
                val format = chooseFormat(cfg)
                    ?: return finishNow(
                        Diagnosis(
                            DiagnosisCode.DISPLAY_NEVER_READY,
                            stage,
                            "no usable H.264 format offered",
                            Cause(Cause.What.NO_USABLE_FORMAT),
                        )
                    )
                videoFormat = format
                carWindow = cfg.window
                videoGate.update { it.copy(window = carWindow) }
                send(MediaStart(videoSessionId, format.configIndex), videoGate.value.channel)
                videoStarted = true
                _awaitingFocus.value = !videoFocused
                maybeVideoReady()
            }

            MediaId.VIDEO_FOCUS_NOTIFICATION -> {
                val projected = VideoFocusNotification.decode(m.body).projected
                if (projected == videoFocused) return
                videoFocused = projected
                if (!projected) {
                    if (videoStarted) _awaitingFocus.value = true
                    videoGate.update { it.copy(focused = false, unacked = 0, oldestUnackedAt = 0, window = carWindow) }
                    ackDelays.forget()
                    ackGapSince = -1
                    configsAwaitingAck.set(0)
                    if (everStreamed) {
                        emit(CarEvent.VideoFocusLost)
                        transition(LinkEvent.VideoFocus(false))
                    }
                } else {
                    maybeVideoReady()
                }
            }

            MediaId.ACK -> {
                val ack = MediaAck.decode(m.body)
                // One stream per display, so the number carries nothing; ignoring it worked on the
                // earlier project's car. Counted for diagnostics only.
                if (ack.sessionId != videoSessionId) videoAcksForOtherSession++
                var counted = 0
                videoGate.update { g ->
                    counted = minOf(ack.ack, g.unacked)
                    val left = g.unacked - counted
                    g.copy(
                        unacked = left,
                        oldestUnackedAt = if (left == 0) 0 else clock.nowMillis(),
                        window = if (counted > 0) carWindow else g.window,
                    )
                }
                if (counted > 0) {
                    ackGapSince = -1
                    ackDelays.confirmed(counted)
                }
                var extra = ack.ack - counted
                var configs = 0
                while (extra > 0 && configsAwaitingAck.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
                    configs++
                    extra--
                }
                if (extra > 0) ignore { copy(staleAck = staleAck + 1) }
                videoAcknowledged += counted + configs
                // The first acknowledgement after a configuration was sent shows the car took it, whichever message it
                // was for: a car that does not acknowledge configurations could not acknowledge a picture without one.
                if ((counted > 0 || configs > 0) && configSent) timeline.mark(Mark.CODEC_CONFIG_ACKNOWLEDGED)
                if (counted > 0) timeline.mark(Mark.FIRST_FRAME_ACKNOWLEDGED)
            }

            else -> ignore { copy(unhandled = unhandled + 1) }
        }
    }

    private fun maybeVideoReady() {
        if (!videoStarted || !videoFocused) return
        val format = videoFormat ?: return
        _awaitingFocus.value = false
        configsAwaitingAck.set(0)
        ackDelays.forget()
        ackGapSince = -1
        videoGate.update {
            it.copy(
                window = carWindow,
                ready = true,
                focused = true,
                unacked = 0,
                oldestUnackedAt = 0,
                needKeyframe = true
            )
        }
        if (!everStreamed) {
            everStreamed = true
            streamingSince = clock.nowMillis()
            timeline.mark(Mark.DISPLAY_READY)
            setStage(SessionStage.STREAMING)
            transition(LinkEvent.VideoFocus(true))
            emit(CarEvent.VideoReady(format))
        } else {
            transition(LinkEvent.VideoFocus(true))
            emit(CarEvent.VideoFocusGained)
        }
        emit(CarEvent.KeyframeRequested)
    }

    private fun correction(): PictureCorrection = try {
        services?.let(config.correctionFor)
    } catch (e: RuntimeException) {
        // A stored setting that cannot be read must not cost the person the connection.
        null
    } ?: PictureCorrection()

    private fun chooseFormat(cfg: MediaConfig): VideoFormat? {
        val own = correction()
        val sink = displayService?.mediaSink ?: return null
        val touch = services?.input?.inputSource?.touchscreens?.firstOrNull()?.let { Size(it.width, it.height) }
        val indices = cfg.configIndices.ifEmpty { sink.videoConfigs.indices.toList() }
        val candidates = indices.mapNotNull { i ->
            val vc = sink.videoConfigs.getOrNull(i) ?: return@mapNotNull null
            if (sink.codecOf(vc) != CodecType.VIDEO_H264_BP) return@mapNotNull null
            val (w, h) = vc.size ?: return@mapNotNull null
            val frame = Size(w, h)
            val placement = PicturePlacement.fill(frame, vc.widthMargin, vc.heightMargin, own.marginSplit ?: config.marginSplit)
                ?: return@mapNotNull null
            VideoFormat(
                i,
                frame,
                VideoFrameRate.fps(vc.frameRate) ?: 30,
                vc.widthMargin,
                vc.heightMargin,
                vc.density,
                placement,
                touch
            )
        }
        val preferred = listOfNotNull(own.preferredFrame) + config.preferredFrames
        val chosen = selectVideoFormat(candidates, preferred) ?: return null
        videoChoices = candidates
        touchMapper = mapperFor(chosen, own.touchConvention ?: config.touchConvention)
        return chosen
    }

    private fun mapperFor(format: VideoFormat, convention: TouchConvention): TouchMapper? =
        format.touchscreen?.takeIf { it.width >= 2 && it.height >= 2 }
            ?.let { TouchMapper.forFill(format.placement, format.placement.picture, it, convention) }

    /**
     * Reads touches by [convention] from the next one on, in place of what was chosen when the picture started. Does
     * nothing before [CarEvent.VideoReady].
     */
    fun useTouch(convention: TouchConvention) {
        videoFormat?.let { touchMapper = mapperFor(it, convention) }
    }

    private suspend fun onInput(m: RawMessage) {
        when (m.id) {
            InputId.KEY_BINDING_RESPONSE -> {
                if (inputBound) return ignore { copy(duplicate = duplicate + 1) }
                val status = KeyBindingResponse.decode(m.body).status
                if (status == 0) {
                    inputBound = true
                    timeline.mark(Mark.INPUT_BOUND)
                    emit(CarEvent.InputBound(boundKeys))
                    if (hintRaised) clearHintIfResolved()
                } else if (boundKeys.isNotEmpty() && !bindingRetried) {
                    bindingRetried = true
                    boundKeys = emptyList()
                    send(KeyBindingRequest(emptyList()), m.channel)
                }
            }

            InputId.REPORT -> {
                val report = InputReport.decode(m.body)
                report.touch?.let { t ->
                    if (t.action !in TouchAction.KNOWN) return@let
                    touchSeen = true
                    if (t.action == TouchAction.DOWN) touches++
                    val points = t.pointers.map { p ->
                        val mapped = touchMapper?.map(p.x, p.y)
                        TouchPoint(p.pointerId, mapped?.x ?: p.x, mapped?.y ?: p.y, mapped?.outside ?: false)
                    }
                    emit(CarEvent.Touch(t.action, t.actionIndex, points, report.timestamp))
                    if (hintRaised) clearHintIfResolved()
                }
                for (k in report.keys) {
                    if (k.down) keyPresses++
                    emit(CarEvent.Key(CarKey.of(k.keycode), k.keycode, k.down, k.longPress, report.timestamp))
                }
                for (r in report.relative) {
                    if (r.keycode != KeyCode.ROTARY_CONTROLLER || r.delta == 0) continue
                    keyPresses++
                    emit(CarEvent.Turn(r.delta, report.timestamp))
                }
            }

            else -> ignore { copy(unhandled = unhandled + 1) }
        }
    }

    private fun raiseHint() {
        hintRaised = true
        val why = when {
            inputBound -> "no touch received"
            timeline.at(Mark.INPUT_BOUND) != null -> "the car closed its input"
            else -> "input never bound"
        }
        val cause = Cause(if (inputBound) Cause.What.NO_TOUCH_YET else Cause.What.INPUT_NOT_BOUND)
        val hint = Diagnosis(DiagnosisCode.INPUT_NOT_WORKING, stage, why, cause)
        transition(LinkEvent.Hint(hint))
        emit(CarEvent.Hint(hint))
    }

    /** Bound, and touched once if the car has a touchscreen: a knob nobody turned yet says nothing about the link. */
    private fun inputWorks(): Boolean =
        inputBound && (touchSeen || services?.input?.inputSource?.touchscreens.isNullOrEmpty())

    private fun clearHintIfResolved() {
        if (inputWorks()) {
            hintRaised = false
            transition(LinkEvent.Hint(null))
        }
    }

    private fun onAudio(m: RawMessage) {
        when (m.id) {
            MediaId.CONFIG -> {
                val cfg = MediaConfig.decode(m.body)
                if (cfg.ready) {
                    audioConfigured = true
                    audioGate.update { it.copy(window = cfg.window) }
                }
            }

            MediaId.ACK -> {
                val ack = MediaAck.decode(m.body)
                audioFlow.update { it.copy(answers = it.answers + 1, confirmed = it.confirmed + ack.ack) }
                var counted = 0
                audioGate.update { g ->
                    counted = minOf(ack.ack, g.unacked)
                    g.copy(unacked = g.unacked - counted)
                }
                if (counted < ack.ack) ignore { copy(staleAck = staleAck + 1) }
            }

            MediaId.AUDIO_UNDERFLOW -> Unit
            else -> ignore { copy(unhandled = unhandled + 1) }
        }
    }

    private suspend fun onStartAudio(reply: CompletableDeferred<Boolean>, lasting: Boolean) {
        if (!audioConfigured || secure?.isEstablished != true) {
            reply.complete(false)
            return
        }
        if (audioGate.value.focused) {
            reply.complete(true)
            return
        }
        audioFocusReply?.complete(false)
        audioFocusReply = reply
        audioFocusAskedAt = clock.nowMillis()
        audioFocusDucking = !lasting
        send(AudioFocusRequest(if (lasting) AudioFocusRequest.GAIN else AudioFocusRequest.GAIN_TRANSIENT_MAY_DUCK), CONTROL_CHANNEL)
    }

    private suspend fun onAudioFocus(n: AudioFocusNotification) {
        emit(CarEvent.AudioFocus(n.state, n.isGain))
        val reply = audioFocusReply
        if (n.isGain && reply != null) {
            audioFocusReply = null
            send(MediaStart(++audioSession, 0), audioGate.value.channel)
            audioGate.update { it.copy(ready = true, focused = true, unacked = 0) }
            reply.complete(true)
        } else if (!n.isGain && reply != null && audioFocusDucking) {
            audioFocusDucking = false
            audioFocusAskedAt = clock.nowMillis()
            send(AudioFocusRequest(AudioFocusRequest.GAIN_TRANSIENT), CONTROL_CHANNEL)
        } else if (!n.isGain) {
            audioGate.update { it.copy(focused = false, unacked = 0) }
            reply?.complete(false)
            audioFocusReply = null
        }
    }

    private suspend fun onStopAudio() {
        // Stop can race both an unanswered gain request and an unsolicited loss. In the first
        // case a late grant must not start playback; in the second the stream still needs STOP.
        val pending = audioFocusReply
        audioFocusReply = null
        pending?.complete(false)
        val gate = audioGate.value
        audioGate.update { it.copy(focused = false, ready = false, unacked = 0) }
        if (gate.ready) send(EmptyMessage.MEDIA_STOP, gate.channel)
        if (gate.focused || pending != null) send(AudioFocusRequest(AudioFocusRequest.RELEASE), CONTROL_CHANNEL)
    }

    private suspend fun onOpenMic(reply: CompletableDeferred<MicrophoneResult>) {
        if (micChannel < 0 || secure?.isEstablished != true || stopping) {
            reply.complete(MicrophoneResult.Unavailable)
            return
        }
        if (_micOpen.value) {
            reply.complete(MicrophoneResult.Opened(micFormat(), micSessionId))
            return
        }
        micPending?.complete(MicrophoneResult.Refused(-1))
        micPending = reply
        micAskedAt = clock.nowMillis()
        microphoneUse = microphoneUse.let { it.copy(asked = it.asked + 1) }
        send(MicrophoneRequest(open = true, maxUnacked = 1), micChannel)
    }

    private fun micFormat() = services?.services?.firstOrNull { it.id == micChannel }?.mediaSource?.audioConfig

    private suspend fun onMicrophone(m: RawMessage) {
        when (m.id) {
            MediaId.MICROPHONE_RESPONSE, MediaId.MICROPHONE_REQUEST -> {
                val pending = micPending ?: return ignore { copy(duplicate = duplicate + 1) }
                micPending = null
                val r = MicrophoneResponse.decode(m.body)
                r.sessionId?.let { micSessionId = it }
                if (r.status == 0) {
                    _micOpen.value = true
                    microphoneUse = microphoneUse.let { it.copy(opened = it.opened + 1) }
                    pending.complete(MicrophoneResult.Opened(micFormat(), micSessionId))
                } else {
                    microphoneUse = microphoneUse.copy(refusal = r.status)
                    pending.complete(MicrophoneResult.Refused(r.status))
                }
            }

            ControlId.UNEXPECTED_MESSAGE -> {
                val pending = micPending ?: return ignore { copy(unhandled = unhandled + 1) }
                micPending = null
                microphoneUse = microphoneUse.copy(refusal = -1)
                pending.complete(MicrophoneResult.Refused(-1))
            }

            MediaId.DATA -> {
                if (!_micOpen.value) return ignore { copy(closedChannel = closedChannel + 1) }
                microphoneUse = microphoneUse.let { it.copy(pieces = it.pieces + 1) }
                val d = MediaData.decode(m.body)
                send(MediaAck(micSessionId ?: 0, 1), m.channel)
                emit(CarEvent.MicrophoneAudio(d.timestampMicros, d.payload.toByteArray(), micFormat()))
            }

            else -> ignore { copy(unhandled = unhandled + 1) }
        }
    }

    /** Closes the microphone, and also cancels an open request still waiting for its answer. */
    private suspend fun closeMic(reason: String, sendClose: Boolean, tell: Boolean = true) {
        val pending = micPending
        micPending = null
        pending?.complete(MicrophoneResult.Refused(-1))
        if (!_micOpen.value && pending == null) return
        if (sendClose && micChannel >= 0) runCatching { send(MicrophoneRequest(open = false), micChannel) }
        closeMicLocal(reason, tell)
    }

    private fun closeMicLocal(reason: String, tell: Boolean = true) {
        if (!_micOpen.value) return
        _micOpen.value = false
        if (tell) emit(CarEvent.MicrophoneClosed(reason))
    }

    private suspend fun requestNextSensor() {
        val next = sensorQueue.removeFirstOrNull() ?: return
        sensorPending = next
        sensorAskedAt = clock.nowMillis()
        send(SensorStartRequest(next), sensorChannel)
    }

    /** The receipt time of the message being handled, or -1 when the engine acts on a timer. */
    private var handlingReceivedAt = -1L

    private fun decidedAt(): Long = if (handlingReceivedAt >= 0) handlingReceivedAt else clock.nowMillis()

    private fun sensorEvent(e: SensorChannelEvent) {
        val at = decidedAt()
        emit(
            CarEvent.SensorChannel(
                when (e) {
                    is SensorChannelEvent.Started -> e.copy(atMs = at)
                    is SensorChannelEvent.Unavailable -> e.copy(atMs = at)
                }
            )
        )
    }

    /** Every wanted sensor not yet reported unavailable is now: the channel was refused, never answered or closed. */
    private fun sensorsGone(reason: SensorUnavailableReason) {
        val affected = LinkedHashSet<Int>()
        affected += sensorsStarted
        if (sensorPending >= 0) affected += sensorPending
        affected += sensorQueue
        if (reason != SensorUnavailableReason.CHANNEL_CLOSED) affected += sensorsWanted
        sensorsStarted.clear()
        sensorQueue.clear()
        sensorPending = -1
        for (type in SensorType.REQUEST_ORDER.filter { it in affected }) {
            sensorEvent(SensorChannelEvent.Unavailable(type, reason))
        }
    }

    private fun carDataHeard() {
        val at = decidedAt().coerceAtLeast(_lastCarDataAt.value ?: Long.MIN_VALUE)
        carDataCount++
        _lastCarDataAt.value = at
        receipts?.onCarDataAt(carDataCount, at)
    }

    private suspend fun onSensors(m: RawMessage) {
        when (m.id) {
            SensorId.START_RESPONSE -> {
                val type = sensorPending
                if (type < 0) return ignore { copy(duplicate = duplicate + 1) }
                sensorPending = -1
                val status = SensorStartResponse.decode(m.body).status
                if (status == 0) {
                    sensorsStarted += type
                    sensorEvent(SensorChannelEvent.Started(type))
                } else {
                    sensorEvent(SensorChannelEvent.Unavailable(type, SensorUnavailableReason.START_REJECTED, status))
                }
                requestNextSensor()
            }

            SensorId.BATCH -> {
                carDataHeard()
                emit(CarEvent.Sensors(SensorBatch.decode(m.body), decidedAt()))
            }

            SensorId.ERROR -> {
                carDataHeard()
                val e = SensorError.decode(m.body)
                sensorsStarted.remove(e.sensorType)
                sensorEvent(SensorChannelEvent.Unavailable(e.sensorType, SensorUnavailableReason.ERROR_REPORTED, e.errorType))
            }

            else -> ignore { copy(unhandled = unhandled + 1) }
        }
    }

    // -------------------------------------------------------------------------------------------- timers and ending

    private fun stageTimeout(): Long? = when (stage) {
        SessionStage.AWAITING_VERSION -> config.timeouts.versionRequest
        SessionStage.HANDSHAKE -> if (secure == null) config.timeouts.offer else config.timeouts.negotiationStep
        SessionStage.AUTH, SessionStage.DISCOVERY, SessionStage.CHANNELS -> config.timeouts.negotiationStep
        // Until the video start; then the car is waited for without a deadline (it shows the phone when it is ready).
        SessionStage.DISPLAY -> if (videoStarted) null else config.timeouts.displayReady
        SessionStage.STREAMING -> null
    }

    /** Streaming, or started and waiting for the car's video focus: the link is kept alive in both. */
    private fun keepingAlive(): Boolean = stage == SessionStage.STREAMING || (stage == SessionStage.DISPLAY && videoStarted)

    /** When anything last arrived, messages read and not yet handled included. */
    private fun heardAt(): Long = maxOf(lastHeard, lastReceivedAt ?: Long.MIN_VALUE)

    private fun silentSincePing(): Boolean = pingSentAt >= 0 && heardAt() <= pingSentAt

    private fun nextDeadline(): Long {
        val t = config.timeouts
        val candidates = ArrayList<Long>()
        if (stopping) candidates += stopDeadline
        status.dueAt()?.let { candidates += it }
        stageTimeout()?.let { candidates += stageSince + it }
        val g = videoGate.value
        if (g.unacked > 0) candidates += g.oldestUnackedAt + t.videoAck
        if (keepingAlive()) {
            candidates += if (silentSincePing()) pingSentAt + t.keepaliveAnswer else heardAt() + t.keepaliveSilence
        }
        if (stage == SessionStage.STREAMING && !hintRaised && !inputWorks()) {
            candidates += streamingSince + t.inputHint
        }
        if (sensorPending >= 0) candidates += sensorAskedAt + t.sensorStart
        if (sensorOpenChannel >= 0) candidates += sensorOpenAskedAt + t.sensorStart
        if (micPending != null) candidates += micAskedAt + t.negotiationStep
        if (audioFocusReply != null) candidates += audioFocusAskedAt + t.negotiationStep
        if (writeFailure != null) candidates += writeFailedAt + WRITE_FAILURE_GRACE
        return candidates.minOrNull() ?: (clock.nowMillis() + 60_000)
    }

    private suspend fun onTimers() {
        val now = clock.nowMillis()
        val t = config.timeouts
        writeFailure?.let { if (now - writeFailedAt >= WRITE_FAILURE_GRACE) return fail(it) }
        if (stopping && now >= stopDeadline) return finishNow(
            Diagnosis(
                DiagnosisCode.STOPPED_BY_USER,
                stage,
                "no goodbye answer",
                Cause(Cause.What.GOODBYE_UNANSWERED),
            )
        )
        status.tell(now)
        val limit = stageTimeout()
        if (limit != null && now - stageSince >= limit) {
            val d = when (stage) {
                SessionStage.AWAITING_VERSION -> Diagnosis(DiagnosisCode.NO_VERSION_REQUEST, stage)
                SessionStage.DISPLAY -> Diagnosis(
                    DiagnosisCode.DISPLAY_NEVER_READY, stage, "no display config", Cause(Cause.What.NO_DISPLAY_CONFIG),
                )

                else -> Diagnosis(if (secure == null) DiagnosisCode.NO_IDENTITY else DiagnosisCode.NEGOTIATION_STALLED, stage)
            }
            return finish(d)
        }
        val g = videoGate.value
        if (g.unacked > 0 && now - g.oldestUnackedAt >= t.videoAck) {
            if (ackGapSince < 0) ackGapSince = g.oldestUnackedAt
            if (now - ackGapSince >= t.videoAckLost) {
                val detail =
                    if (videoAcknowledged == 0L) "none of $videoMessagesSent video messages acknowledged" else "acknowledgements stopped after $videoAcknowledged"
                val cause = if (videoAcknowledged == 0L) Cause(Cause.What.PICTURE_NEVER_CONFIRMED, videoMessagesSent.toInt())
                else Cause(Cause.What.PICTURE_NO_LONGER_CONFIRMED, videoAcknowledged.toInt())
                return finish(Diagnosis(DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED, stage, detail, cause))
            }
            askForFreshPicture()
        }
        if (keepingAlive()) {
            if (silentSincePing() && now - pingSentAt >= t.keepaliveAnswer) {
                if (pingAnsweredBefore) return finishNow(Diagnosis(DiagnosisCode.HEAD_UNIT_SILENT, stage))
                pingSentAt = -1 // a head unit that never answers pings is not dropped for silence
            }
            if (!silentSincePing() && now - heardAt() >= t.keepaliveSilence) {
                pingSentAt = now
                pingsOutstanding++
                send(PingRequest(now), CONTROL_CHANNEL)
            }
        }
        if (stage == SessionStage.STREAMING) {
            if (!hintRaised && !inputWorks() && now - streamingSince >= t.inputHint) raiseHint()
        }
        if (sensorOpenChannel >= 0 && now - sensorOpenAskedAt >= t.sensorStart) {
            opening.remove(sensorOpenChannel)
            sensorOpenChannel = -1
            sensorsGone(SensorUnavailableReason.CHANNEL_UNANSWERED)
        }
        if (sensorPending >= 0 && now - sensorAskedAt >= t.sensorStart) {
            val type = sensorPending
            sensorPending = -1
            sensorEvent(SensorChannelEvent.Unavailable(type, SensorUnavailableReason.START_UNANSWERED))
            requestNextSensor()
        }
        micPending?.let {
            if (now - micAskedAt >= t.negotiationStep) {
                micPending = null
                microphoneUse = microphoneUse.copy(refusal = -2)
                it.complete(MicrophoneResult.Refused(-2))
            }
        }
        audioFocusReply?.let {
            if (now - audioFocusAskedAt >= t.negotiationStep) {
                audioFocusReply = null
                it.complete(false)
            }
        }
    }

    /**
     * Acknowledgements stopped. What was outstanding is forgotten and a keyframe asked for, so a car that dropped
     * pictures or acknowledgements starts over; until it acknowledges something it gets one picture at a time.
     */
    private fun askForFreshPicture() {
        acknowledgementGaps++
        configsAwaitingAck.set(0)
        ackDelays.forget()
        videoGate.update { it.copy(unacked = 0, oldestUnackedAt = 0, window = 1, needKeyframe = true) }
        emit(CarEvent.KeyframeRequested)
    }

    private suspend fun onStop() {
        if (ended.isCompleted || stopping) return
        val canSayGoodbye = secure?.isEstablished == true && stage.ordinal >= SessionStage.DISCOVERY.ordinal
        transition(LinkEvent.StopPressed)
        if (!canSayGoodbye) return finishNow(Diagnosis(DiagnosisCode.STOPPED_BY_USER, stage))
        closeMic("projection stopped", sendClose = true)
        stopping = true
        stopDeadline = clock.nowMillis() + config.timeouts.goodbye
        send(ByeByeRequest(ByeByeRequest.USER_SELECTION), CONTROL_CHANNEL)
    }

    private fun writeFailed(e: Throwable) {
        if (ended.isCompleted || writeFailure != null) return
        writeFailure = e
        writeFailedAt = clock.nowMillis()
    }

    private fun fail(e: Throwable) {
        if (ended.isCompleted) return
        if (detachRequested) return finishNow(Diagnosis(DiagnosisCode.DETACHED, stage))
        if (stopping) return finishNow(
            Diagnosis(DiagnosisCode.STOPPED_BY_USER, stage, "closed during goodbye", Cause(Cause.What.CLOSED_DURING_GOODBYE))
        )
        // The car had its version answer and hung up or sent something else: the certificate is still what is missing.
        if (stage == SessionStage.HANDSHAKE && secure == null) return finishNow(Diagnosis(DiagnosisCode.NO_IDENTITY, stage))
        val d = when (e) {
            is LinkTransportException -> when (e.kind) {
                LinkTransportException.Kind.PEER_CLOSED -> Diagnosis(DiagnosisCode.DETACHED, stage, "the stream ended")
                else -> Diagnosis(DiagnosisCode.TRANSPORT_FAILURE, stage, "${e.kind}: ${e.message}")
            }

            is WireError -> Diagnosis(DiagnosisCode.PROTOCOL_ERROR, stage, e.message)
            is SecureChannelException -> Diagnosis(DiagnosisCode.PROTOCOL_ERROR, stage, "record: ${e.message}")
            else -> Diagnosis(DiagnosisCode.PROTOCOL_ERROR, stage, e.javaClass.simpleName + ": " + e.message)
        }
        finishNow(d.copy(cause = Cause.of(e)))
    }

    /** Ends after a bounded attempt to close an open microphone politely (the transport is still usable here). */
    private suspend fun finish(d: Diagnosis) {
        if (ended.isCompleted) return
        if ((_micOpen.value || micPending != null) && micChannel >= 0) {
            withTimeoutOrNull(500) { runCatching { send(MicrophoneRequest(open = false), micChannel) } }
        }
        finishNow(d)
    }

    /** Ends the session once. The microphone is marked closed whatever happens; nothing is emitted afterwards. */
    private fun finishNow(d: Diagnosis) {
        if (ended.isCompleted) return
        closeMicLocal("session ended")
        _awaitingFocus.value = false
        micPending?.complete(MicrophoneResult.SessionEnded)
        micPending = null
        audioFocusReply?.complete(false)
        audioFocusReply = null
        videoGate.update { it.copy(ended = true) }
        audioGate.update { it.copy(ended = true) }
        val step = machine.next(
            _state.value,
            // Without a cause Android or the owner said so. With one the stream ended, and how is worth keeping.
            if (d.code == DiagnosisCode.DETACHED && d.cause == null) LinkEvent.Detached else LinkEvent.SessionEnded(d)
        )
        _state.value = step.state
        val final = (step.state as? LinkState.Ended)?.diagnosis ?: d
        eventChannel.trySend(CarEvent.Ended(final))
        eventChannel.close()
        ended.complete(final)
        io.close()
    }

    private companion object {
        /** Less than any car buffers, more than it takes to answer. */
        private const val AUDIO_ACK_MILLIS = 200L

        /** How long a write failure waits for the reader to say how the stream ended. */
        const val WRITE_FAILURE_GRACE: Long = 250
    }
}

private fun ServiceDiscoveryResponse.causeOfNoDisplay(): Cause {
    val video = services.mapNotNull { it.mediaSink }.filter { it.videoConfigs.isNotEmpty() }
    val main = video.any { (it.displayType ?: MediaSinkService.DISPLAY_MAIN) == MediaSinkService.DISPLAY_MAIN }
    return when {
        video.isEmpty() -> Cause(Cause.What.NO_VIDEO_SERVICE, services.size)
        !main -> Cause(Cause.What.NO_MAIN_DISPLAY)
        else -> Cause(Cause.What.NO_BASELINE_FORMAT)
    }
}
