// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.state

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * What Android provides. The app implements it over `UsbManager`; tests use a fake.
 */
interface AccessoryPort {
    /** A ready wireless socket needs neither a USB prompt nor a USB timing mark. */
    val handoff: Mark get() = Mark.USB_HANDOFF

    /** Ask the user; true when access was granted. */
    suspend fun requestPermission(): Boolean

    /** Open the accessory; null when Android would not open it. Wrap the descriptor in a `StreamTransport`. */
    suspend fun open(): LinkTransport?

    /**
     * After a drop: a connection to the same car built from the start, or null when it is not there (yet). Asks the
     * person nothing. It is given up after [reopenWaitMillis].
     */
    suspend fun reopen(): LinkTransport? = open()

    val reopenWaitMillis: Long get() = 15_000
}

/**
 * Runs [LinkMachine] for one phone: executes its effects (permission, open, session start/stop, bounded reconnect)
 * and feeds back what happened. One [CarSession] per attach or reconnect, each with a new [generation]; events and
 * results from an older generation are counted and dropped.
 */
class LinkController(
    private val scope: CoroutineScope,
    private val port: AccessoryPort,
    private val identity: () -> ProjectionIdentity?,
    private val config: SessionConfig = SessionConfig(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    policy: ReconnectPolicy = ReconnectPolicy.DEFAULT,
    private val accessoryWaitMillis: Long = 10_000,
    private val stopWaitMillis: Long = 3_000,
    /**
     * Given to every session as its `onMessageReceived`: the running message count of the current session, from its
     * reader, for every message heard. Lets an owner follow liveness across sessions without a collector of its own
     * that would have to be stopped when each session ends. Must not block.
     */
    private val onMessageReceived: ((Long) -> Unit)? = null,
    /** Given to every session as its `onCarData` (car-data liveness, see `CarSession.carDataReceived`). Must not block. */
    private val onCarData: ((Long) -> Unit)? = null,
    /** Given to every session as its `receipts` (receipt times; see [dev.quantumbagel.autobahn.link.session.ReceiptListener]). */
    private val receipts: dev.quantumbagel.autobahn.link.session.ReceiptListener? = null,
    /** Includes any identity lookup inside open, but never time spent on the permission dialog. */
    private val openWaitMillis: Long = 15_000,
    /** How long a session after a reconnect must stream before a later drop gets its own attempts. */
    private val settledMillis: Long = 60_000,
) {
    private val machine = LinkMachine(policy)
    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _session = MutableStateFlow<CarSession?>(null)
    val session: StateFlow<CarSession?> = _session.asStateFlow()

    private val out = Channel<CarEvent>(Channel.UNLIMITED)

    /** Events of the current session only, for one collector. */
    val events: Flow<CarEvent> = out.receiveAsFlow()

    @Volatile
    var generation: Int = 0
        private set

    @Volatile
    var staleDropped: Int = 0
        private set

    @Volatile
    var timeline: LinkTimeline = LinkTimeline(clock)
        private set

    private class Posted(
        val generation: Int?, val event: LinkEvent, val epoch: Long? = null, val opened: LinkTransport? = null,
    )

    // A permission request and a blocking open can both outlive Stop, before generation even changes.
    // Only the controller loop may transfer ownership of a returned transport to a session.
    private val inbox = Channel<Posted>(Channel.UNLIMITED, onUndeliveredElement = { it.opened?.close() })
    private var epoch = 0L
    private var acquisition: Job? = null
    private var accessoryTimer: Job? = null
    private var stopTimer: Job? = null
    private var openTimer: Job? = null
    private var settleTimer: Job? = null
    @Volatile
    private var transport: LinkTransport? = null

    init {
        scope.launch(CoroutineName("link-controller")) {
            try {
                for (p in inbox) {
                    if ((p.generation != null && p.generation != generation) || (p.epoch != null && p.epoch != epoch)) {
                        p.opened?.close()
                        staleDropped++
                        continue
                    }
                    if (p.opened != null) {
                        transport = p.opened
                        timeline.mark(port.handoff)
                    }
                    apply(p.event)
                }
            } finally {
                inbox.cancel()
                acquisition?.cancel()
                openTimer?.cancel()
                transport?.close()
            }
        }
    }

    fun carExpected() = post(LinkEvent.CarExpected)

    fun accessoryAttached(permitted: Boolean) = post(LinkEvent.AccessoryAttached(permitted))

    /** USB detach broadcast. The transport is closed at once; the reducer makes it the outcome whatever else happens. */
    fun detached() {
        _session.value?.detached()
        transport?.close()
        post(LinkEvent.Detached)
    }

    fun stop() = post(LinkEvent.StopPressed)

    /** Stops accepting events. Call when the owning service is destroyed. */
    fun close() {
        detached()
        inbox.close()
    }

    private fun post(event: LinkEvent, gen: Int? = null) {
        inbox.trySend(Posted(gen, event))
    }

    private fun apply(event: LinkEvent) {
        val before = _state.value
        if (!before.isLive && (event == LinkEvent.CarExpected || event is LinkEvent.AccessoryAttached)) {
            timeline = LinkTimeline(clock)
        }
        val step = machine.next(before, event)
        val again = before is LinkState.Reconnecting && step.state is LinkState.Opening
        if (again) timeline = LinkTimeline(clock) // each attempt is timed on its own
        if (again || event == LinkEvent.CarExpected || event is LinkEvent.AccessoryAttached) timeline.mark(Mark.ATTACH)
        // A terminal state lets the host destroy its identity and accept another attempt.
        if (LinkEffect.CloseAll in step.effects) acquisition?.cancel()
        _state.value = step.state
        step.effects.forEach(::execute)
        val now = step.state
        if (now is LinkState.Streaming && now.attempt > 0 && before !is LinkState.Streaming) {
            val held = Posted(generation, LinkEvent.Settled, epoch)
            settleTimer = scope.launch {
                delay(settledMillis)
                inbox.trySend(held)
            }
        }
    }

    private fun execute(effect: LinkEffect) {
        val attempt = epoch
        when (effect) {
            LinkEffect.StartAccessoryTimer -> {
                accessoryTimer?.cancel()
                accessoryTimer = scope.launch {
                    delay(accessoryWaitMillis)
                    inbox.trySend(Posted(null, LinkEvent.AccessoryWaitTimedOut, attempt))
                }
            }

            LinkEffect.RequestPermission -> {
                accessoryTimer?.cancel()
                acquisition = scope.launch {
                    val granted = try { port.requestPermission() } catch (_: Exception) { false }
                    inbox.trySend(Posted(null, LinkEvent.PermissionResult(granted), attempt))
                }
            }

            LinkEffect.OpenAccessory -> {
                accessoryTimer?.cancel()
                // A blocking platform open may not cooperate with cancellation. The timer must be
                // independent so the controller can retire its epoch and dispose a late descriptor.
                val again = _state.value.isReconnecting
                val limit = if (again) port.reopenWaitMillis else openWaitMillis
                openTimer = scope.launch {
                    delay(limit)
                    inbox.trySend(Posted(null, LinkEvent.AccessoryOpened(false), attempt))
                }
                acquisition = scope.launch {
                    val t = try { if (again) port.reopen() else port.open() } catch (_: Exception) { null }
                    val result = Posted(null, LinkEvent.AccessoryOpened(t != null), attempt, t)
                    if (inbox.trySend(result).isFailure) t?.close()
                }
            }

            LinkEffect.StartSession -> {
                openTimer?.cancel()
                startSession()
            }

            LinkEffect.StopSession -> {
                val s = _session.value
                scope.launch { s?.stop() }
                stopTimer?.cancel()
                stopTimer = scope.launch {
                    delay(stopWaitMillis)
                    inbox.trySend(Posted(null, LinkEvent.StopTimedOut, attempt))
                }
            }

            is LinkEffect.ScheduleReconnect -> {
                val gen = generation
                scope.launch {
                    delay(effect.delayMillis)
                    inbox.trySend(Posted(gen, LinkEvent.ReconnectDue, attempt))
                }
            }

            LinkEffect.CloseAll -> {
                epoch++
                acquisition = null
                openTimer?.cancel()
                accessoryTimer?.cancel()
                stopTimer?.cancel()
                settleTimer?.cancel()
                _session.value?.let { if (!it.result.isCompleted) it.detached() }
                transport?.close()
                transport = null
            }
        }
    }

    private fun startSession() {
        val t = transport ?: return post(
            LinkEvent.SessionEnded(
                Diagnosis(
                    DiagnosisCode.TRANSPORT_FAILURE,
                    SessionStage.AWAITING_VERSION,
                    "no transport"
                )
            )
        )
        val attempt = epoch
        val gen = ++generation
        val s = CarSession(t, identity(), config, clock, timeline, gen, onMessageReceived, onCarData, receipts)
        _session.value = s
        s.start(scope)
        scope.launch(CoroutineName("link-events-$gen")) {
            s.events.collect { e -> if (gen == generation) out.trySend(e) else staleDropped++ }
        }
        scope.launch(CoroutineName("link-state-$gen")) {
            s.state.takeWhile { it !is LinkState.Ended }.collect { st ->
                when (st) {
                    is LinkState.Connecting -> post(LinkEvent.StageReached(st.stage), gen)
                    is LinkState.Streaming -> {
                        post(LinkEvent.StageReached(SessionStage.STREAMING), gen)
                        post(LinkEvent.VideoFocus(st.videoFocused), gen)
                        post(LinkEvent.Hint(st.hint), gen)
                    }

                    else -> Unit
                }
            }
        }
        scope.launch(CoroutineName("link-result-$gen")) {
            val d = s.result.await()
            // A detach Android reported came through detached(); this one is a stream that ended without a goodbye.
            inbox.trySend(Posted(gen, LinkEvent.SessionEnded(d), attempt))
        }
    }
}
