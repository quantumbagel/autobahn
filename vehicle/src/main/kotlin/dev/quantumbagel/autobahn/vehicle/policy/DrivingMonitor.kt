// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.AcceptResult
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.SignalSnapshot
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.selects.select

/** Everything one evaluation saw: the link, the signals at [atMs], and the decision made from them. */
data class VehicleView(
    val atMs: Long,
    val link: LinkState,
    val signals: SignalSnapshot,
    val decision: DrivingDecision,
    /** How the car's gear delivery was decided and why Park is, or is not, being kept; see [GearExplanation]. */
    val gear: GearExplanation = GearExplanation.UNKNOWN,
    /**
     * When the car was first seen to move in this session (speed above zero or its restriction flag, never a gear
     * alone), or null. For "started driving"; it decides nothing about Park.
     */
    val movedSinceMs: Long? = null,
    /** When this car session began, kept through a dropped link; null without one. */
    val sessionSinceMs: Long? = null,
)

/** A held subscription; close it to stop receiving. */
fun interface Subscription : AutoCloseable

/** The result of running work under a [DrivingMonitor.guarded] guard. */
sealed interface Guarded<out T> {
    data class Completed<T>(val value: T) : Guarded<T>

    /** Refused up front: the capability was not permitted when asked. */
    data class Denied(val permission: Permission.Denied) : Guarded<Nothing>

    /** Cancelled in flight because the decision stopped permitting the capability. */
    data class Cancelled(val decision: DrivingDecision) : Guarded<Nothing>
}

/**
 * Ties the link state, the [SignalStore] and the clock to the pure [DrivingPolicy], and gives callers the three
 * things they need:
 *
 * - [recheck]: evaluate right now, from the live store, immediately before acting;
 * - [decision] / [subscribe] / [onBecameRestricted]: be told when the car starts moving (or the link drops, or data
 *   goes stale) so in-flight work can be cancelled;
 * - [guarded]: run a block that is cancelled automatically when a capability stops being permitted.
 *
 * Staleness happens with the passage of time, not with an event, so the host must call [refresh] on a ticker (the
 * automation engine does so on every step). Nothing here sleeps or owns a thread.
 */
class DrivingMonitor(
    val store: SignalStore,
    private val clock: VehicleClock,
    initialLink: LinkState = LinkState.NoCar,
    /**
     * What is stated about this car. A gear entry in it is an explicit setting for the car ([VehicleProfile]); with none
     * (the default) the gear delivery is worked out, see [gearDelivery].
     */
    val profile: VehicleProfile = VehicleProfile.DEFAULT,
    /** Which car this is, for remembering what is learned and for the built-in table; null: not identified (yet). */
    carKey: String? = null,
    /**
     * Decides how this car delivers its gear (a setting, the built-in table, or what was learned) and remembers it. The
     * default remembers nothing between runs; pass one on a [FileGearDeliveryStore] to keep settings and what is learned.
     */
    val gearDelivery: GearDeliveryResolver = GearDeliveryResolver.inMemory(),
) {
    private val lock = Any()
    private var link: LinkState = initialLink
    private var carKey: String? = carKey

    /** When the link last came up (continuously since); null unless connected. Only the held-gear rule reads it. */
    private var connectedSinceMs: Long? = if (initialLink is LinkState.Connected) clock.nowMs() else null
    private var linkAliveAtMs: Long? = null

    /** Why the sensor channel is lost, or null. Reset by every new connection (the car renegotiates its channels). */
    private var sensorsLost: SensorLossReason? = null
    private var sensorsLostDetail: SensorLossDetail? = null
    private var sensorsLostAtMs: Long = 0

    /** What the head unit said it provides, per sensor, in this connection (absent: not said). */
    private val sensorAvailability = java.util.EnumMap<VehicleSensor, Boolean>(VehicleSensor::class.java)

    /**
     * Per movement sensor (speed, driving status): when a trusted real reading of it was last received in this
     * connection. Cleared for a sensor that is then reported unavailable.
     */
    private val movementDeliveredAtMs = java.util.EnumMap<VehicleSensor, Long>(VehicleSensor::class.java)

    /** Movement sensors reported unavailable (when), and not back since: not delivered again, not declared again. */
    private val movementDownAtMs = java.util.EnumMap<VehicleSensor, Long>(VehicleSensor::class.java)

    /** Whether some movement sensor was positively available at the last change (to see the loss and the return). */
    private var movementWasUp = false

    /**
     * Null until movement has been lost in this connection. [Long.MAX_VALUE] while it is lost. After it returns, the
     * time it returned: a held Park must rest on a gear report received then or later.
     */
    private var gearHeldFromMs: Long? = null

    /** When the sensor channel last delivered anything in this connection (a trusted reading, or [onCarDataAlive]). */
    private var carDataAtMs: Long? = null

    /**
     * The receipt time of the latest positive movement evidence ([DrivingPolicy.showsMovement]) ever processed, from any
     * source, or null. A latch: never lowered and never reset (a Park report received later, in this connection or a
     * later one, is not affected by it; one received earlier never counts again).
     */
    private var movementEvidenceAtMs: Long? = null

    /** See [VehicleView.movedSinceMs]. Kept through a dropped link of the same session, cleared by another one. */
    private var movedSinceMs: Long? = null
    private var sessionSinceMs: Long? = if (initialLink.sessionId != null) clock.nowMs() else null

    /** When this connection's trusted speed and driving-status readings were received. Reset with the sensors. */
    private val movementReadings = MovementCoverage()

    /** Readings received at or before this (a sensor-channel loss) never count as movement readings. */
    private var movementReadingsFloorMs: Long = Long.MIN_VALUE

    /**
     * The limit applied to the Park report received at [limitParkAtMs]: the smallest one in force since it was first
     * evaluated, so widening the setting (or identifying a car with a wider one) never revives a report that had lapsed.
     * A new Park report starts at the limit in force.
     */
    private var limitForParkMs: Long = GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS
    private var limitParkAtMs: Long? = null
    private val learner = GearLearner()
    private var learned: GearLearner.State = GearLearner.State()

    /** What this session learned while the car was not identified; filed under its key if it is identified later. */
    private var sessionRecord = CarGearRecord()
    private val sessionFindings = ArrayList<Finding>()
    private val listeners = LinkedHashMap<Int, (DrivingDecision, DrivingDecision) -> Unit>()
    private var nextListenerId = 0
    private val state = MutableStateFlow(evaluate().decision)

    /** The latest published decision. Updated by every [refresh], [onLink], [onSample] and [recheck]. */
    val decision: StateFlow<DrivingDecision> get() = state

    val linkState: LinkState get() = synchronized(lock) { link }

    /**
     * Applies a link event and publishes the new decision. Returns the new link state.
     *
     * When the session changes (a new session id, or the session is released), every held sample is dropped: readings
     * left over from another session are never evidence about this one. A link that merely drops and comes back with
     * the same session id keeps them, and they still age out on their own.
     */
    fun onLink(event: LinkEvent, atMs: Long = clock.nowMs()): LinkState {
        val sessionChanged = synchronized(lock) {
            val before = link
            link = link.after(event)
            val after = link
            if (after !is LinkState.Connected) {
                connectedSinceMs = null
                linkAliveAtMs = null
                resetSensors()
                learned = learner.onLinkBreak(learned)
            } else if (before !is LinkState.Connected || before.sessionId != after.sessionId) {
                // A new continuous stretch of link: anything held from an earlier one no longer counts. The time is
                // when the link came up, clamped to now (a link event always applies; only its time is bounded).
                connectedSinceMs = minOf(atMs, clock.nowMs())
                linkAliveAtMs = null
                resetSensors()
                learned = learner.onLinkBreak(learned)
            }
            if (after.sessionId != before.sessionId) {
                movedSinceMs = null
                sessionSinceMs = if (after.sessionId == null) null else clock.nowMs()
                sessionRecord = CarGearRecord()
                sessionFindings.clear()
            }
            after.sessionId != before.sessionId
        }
        if (sessionChanged) store.clear()
        refresh()
        return linkState
    }

    /** Must be called with the lock held. */
    private fun resetSensors() {
        sensorsLost = null
        sensorsLostDetail = null
        sensorAvailability.clear()
        movementDeliveredAtMs.clear()
        movementDownAtMs.clear()
        movementWasUp = false
        gearHeldFromMs = null
        carDataAtMs = null
        movementReadings.clear()
        movementReadingsFloorMs = Long.MIN_VALUE
    }

    /** Some movement sensor is positively available: declared provided, or delivering. Lock held. */
    private fun movementUp(): Boolean = VehicleSensor.entries.any {
        it.showsMovement && (sensorAvailability[it] == true || it in movementDeliveredAtMs)
    }

    /**
     * Call, with the lock held, after anything that can change [movementUp]. Losing every movement sensor ends the hold
     * at once (movement can no longer be seen); when one comes back the hold may resume only on a gear report received
     * at [atMs] or later. The first time movement can be seen in a connection sets no restriction.
     */
    private fun noteMovement(atMs: Long) {
        val up = movementUp()
        if (movementWasUp && !up) {
            gearHeldFromMs = Long.MAX_VALUE
        } else if (!movementWasUp && up && gearHeldFromMs != null) {
            gearHeldFromMs = minOf(atMs, clock.nowMs())
        }
        movementWasUp = up
    }

    /**
     * Reports that the car link itself is alive: a keepalive, a ping answer, a video acknowledgement, any message at
     * all, **received** at [observedAtMs] on this monitor's clock. Ignored unless a car is connected.
     *
     * **Stamp at receipt**, on the thread that reads the message, and pass that time: a consumer that stamps when it gets
     * round to processing makes a hold last as long as its backlog. A time in the future is refused (it proves nothing);
     * a time older than one already seen changes nothing (the latest wins). The default, now, is for callers that
     * really are the receiver.
     *
     * This says the **link** is up and nothing about the car's data: it is necessary for a hold and never sufficient.
     * It never stands in for a speed or driving-status reading, so a channel that stalls while pings are answered still
     * ends a hold within the car's limit ([DrivingPolicy.holdStatus]). Trusted readings given to [onSample] do not count
     * as link liveness for holding; they count for learning.
     */
    fun onLinkAlive(observedAtMs: Long = clock.nowMs()): DrivingDecision {
        synchronized(lock) {
            // A time in the future cannot be a receipt time on this clock: it is refused (it proves nothing), never
            // clamped, so a bug cannot lengthen a hold. Out of order is harmless: the latest time wins.
            if (link is LinkState.Connected && observedAtMs <= clock.nowMs()) {
                linkAliveAtMs = maxOf(linkAliveAtMs ?: Long.MIN_VALUE, observedAtMs)
                learned = learner.onLiveness(learned, observedAtMs)
            }
        }
        return refresh()
    }

    /**
     * Tells the monitor which car this is (the head unit's identity usually arrives after the link is up), so settings and
     * what was learned are looked up and remembered under [carKey] ([CarKeys.of]). Null: not identified. Changes only
     * how the car's gear delivery is resolved; it never keeps a reading or ends one.
     */
    fun identifyCar(carKey: String?): DrivingDecision {
        val toFile: List<Finding>
        synchronized(lock) {
            val firstKey = this.carKey == null && carKey != null
            this.carKey = carKey
            toFile = if (firstKey) sessionFindings.toList()
                .also { sessionFindings.clear(); sessionRecord = CarGearRecord() } else emptyList()
        }
        toFile.forEach { gearDelivery.recordFinding(carKey, it) }
        return refresh()
    }

    /** Files a finding under the car's key, or holds it for the session while the car is not identified. */
    private fun record(finding: Finding) {
        val key = synchronized(lock) {
            carKey ?: run {
                sessionFindings += finding
                sessionRecord = sessionRecord.withFinding(finding, null)
                null
            }
        }
        if (key != null) gearDelivery.recordFinding(key, finding)
    }

    /** The key set by the constructor or [identifyCar]. */
    val car: String? get() = synchronized(lock) { carKey }

    /**
     * Stores [sample] and re-evaluates. [SignalSample.observedAtMs] must be the time the car's message was **received**
     * (see [onLinkAlive]); one in the future is rejected by the store, and out-of-order samples are handled by the
     * store (an older one from the same provider is not stored, but still counts for the movement latch and as a
     * movement reading at its receipt time). A trusted reading dated before the current connection began is never Park
     * evidence, not even while fresh, never shows that movement can be seen and never counts as car data: it belongs to
     * an earlier connection, so a stale batch handled late cannot prove or extend anything. Movement it shows counts.
     */
    fun onSample(sample: SignalSample): AcceptResult {
        val result = store.accept(sample)
        // A superseded sample (older than one the store already has from that provider) is still what the car said at
        // its receipt time: it counts for the movement latch and the readings, so processing order does not matter.
        if (result != AcceptResult.Accepted && result != AcceptResult.Superseded) return result.also { refresh() }
        noteReceipt(sample)
        if (result == AcceptResult.Accepted && sample.source.trusted) observeTrusted(sample)
        refresh()
        return result
    }

    /**
     * Positive movement evidence from any source latches its receipt time (an earlier Park report never counts again).
     * A trusted, real speed or driving-status reading received in this connection, after any sensor-channel loss, is a
     * movement reading: what keeps a held Park observable. Nothing else is (not link liveness, not other sensors).
     */
    private fun noteReceipt(sample: SignalSample) {
        synchronized(lock) {
            if (DrivingPolicy.showsMovement(sample)) {
                movementEvidenceAtMs = maxOf(movementEvidenceAtMs ?: Long.MIN_VALUE, sample.observedAtMs)
            }
            val since = connectedSinceMs ?: return
            val at = sample.observedAtMs
            if (movedSinceMs == null && at >= since && sample.id != Signals.GEAR && DrivingPolicy.showsMovement(sample)) {
                movedSinceMs = at
            }
            if (link !is LinkState.Connected || !sample.source.trusted || at < since || sensorsLost != null) return
            if (at <= movementReadingsFloorMs) return
            when {
                sample.value is SignalValue.Unknown -> Unit
                sample.id == Signals.SPEED || sample.id == Signals.DRIVING_RESTRICTED -> movementReadings.add(at)
                // Nothing before the newest Park report matters for holding it.
                sample.id == Signals.GEAR && (sample.value as? SignalValue.Gear)?.position == GearPosition.PARK ->
                    movementReadings.pruneBefore(at)
            }
        }
    }

    /**
     * A trusted reading was accepted while a car is connected: it feeds the gear learner (a real gear value is a gear
     * report; any other real value is other sensor traffic), it is car data, and a real speed or driving-restricted
     * reading shows movement can be seen. It does **not** count as link liveness for holding a gear reading: only
     * [onLinkAlive] does, so a caller that never reports liveness never gets a held Park.
     */
    private fun observeTrusted(sample: SignalSample) {
        val finding: Finding?
        synchronized(lock) {
            if (link !is LinkState.Connected) return
            val at = minOf(sample.observedAtMs, clock.nowMs())
            val gear = (sample.value as? SignalValue.Gear)?.position
            learned = when {
                sample.id == Signals.GEAR && gear != null -> learner.onGear(learned, at, gear)
                sample.value !is SignalValue.Unknown && sample.id != Signals.GEAR -> learner.onTraffic(learned, at)
                else -> learner.onLiveness(learned, at)
            }
            finding = learned.finding
            // Only what was received in this connection says anything about this connection.
            if (at >= (connectedSinceMs ?: Long.MAX_VALUE)) {
                carDataAtMs = maxOf(carDataAtMs ?: Long.MIN_VALUE, at)
                val sensor = when (sample.id) {
                    Signals.SPEED -> VehicleSensor.SPEED
                    Signals.DRIVING_RESTRICTED -> VehicleSensor.DRIVING_STATUS
                    else -> null
                }
                // A reading received before the sensor was reported unavailable says nothing about it now.
                if (sensor != null && sample.value !is SignalValue.Unknown &&
                    movementDownAtMs[sensor]?.let { at > it } != false
                ) {
                    movementDeliveredAtMs[sensor] = maxOf(movementDeliveredAtMs[sensor] ?: Long.MIN_VALUE, at)
                    movementDownAtMs.remove(sensor)
                    noteMovement(at)
                }
            }
        }
        // Filed outside the lock (it may write a file). A finding is present only on the step that produced it.
        finding?.let(::record)
    }

    /**
     * The car's **sensor channel** delivered something, anything (a batch of any content), received at [observedAtMs].
     * Feed it only from sensor-channel traffic, never from pings or video acknowledgements. Used only to tell a person
     * how long the car has been quiet: it never keeps a Park report (only speed and driving-status readings do, see
     * [DrivingPolicy.holdStatus]). Trusted readings given to [onSample] count as car data too. Future times are refused;
     * the latest wins.
     */
    fun onCarDataAlive(observedAtMs: Long = clock.nowMs()): DrivingDecision {
        synchronized(lock) {
            if (link is LinkState.Connected && observedAtMs <= clock.nowMs()) {
                carDataAtMs = maxOf(carDataAtMs ?: Long.MIN_VALUE, observedAtMs)
            }
        }
        return refresh()
    }

    /**
     * The head unit opened its sensor channel and provides [provided] (the sensors it offered and accepted; an empty set
     * is allowed). Call after the link is up. Declares availability (speed or driving status here is what makes
     * movement observable without waiting for a reading) and ends a lost state. A connection that never calls this still
     * works: movement is then observable once a speed or driving-restricted reading has been delivered.
     */
    fun onSensorChannelOpened(provided: Set<VehicleSensor>, atMs: Long = clock.nowMs()): DrivingDecision {
        synchronized(lock) {
            // An "opened" that is from the future, or older than the loss it would undo, cannot end that loss.
            val staleForLoss = sensorsLost != null && atMs < sensorsLostAtMs
            if (link is LinkState.Connected && atMs <= clock.nowMs() && !staleForLoss) {
                sensorsLost = null
                sensorsLostDetail = null
                VehicleSensor.entries.forEach { sensorAvailability[it] = it in provided }
                provided.filter { it.showsMovement }.forEach { movementDownAtMs.remove(it) }
                noteMovement(minOf(atMs, clock.nowMs()))
            }
        }
        return refresh()
    }

    /**
     * One sensor's availability: [provided] false when the head unit does not offer it, rejected its start request or
     * reported an error for it; true when it provides it. [atMs] is when the head unit's message was **received** (a
     * future time is clamped to now; one from before this connection began is ignored). Does not by itself end a lost
     * channel.
     *
     * For the movement sensors (speed, driving status) a failure also forgets that the sensor ever delivered: movement is
     * observable only while at least one of them is positively available (declared, or delivering). When the last one
     * fails, a held Park ends at once ([GearHoldCode.NOT_HELD_MOVEMENT_LOST]); when one returns (declared again, or a
     * reading received after the failure) the hold resumes only on a gear report received then or later
     * ([GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED] until then). While one fails and the other is still available, a
     * hold continues and [GearExplanation.sentence] says so. A reading received at or before the failure's [atMs]
     * does not bring the sensor back.
     */
    fun onSensorAvailability(
        sensor: VehicleSensor,
        provided: Boolean,
        atMs: Long = clock.nowMs(),
    ): DrivingDecision {
        synchronized(lock) {
            val at = minOf(atMs, clock.nowMs())
            val fromEarlierConnection = connectedSinceMs?.let { at < it } ?: true
            if (link is LinkState.Connected && !fromEarlierConnection) {
                sensorAvailability[sensor] = provided
                if (sensor.showsMovement) {
                    if (provided) {
                        movementDownAtMs.remove(sensor)
                    } else if ((movementDeliveredAtMs[sensor] ?: Long.MIN_VALUE) <= at) {
                        // Not when it delivered after this failure was received: the failure is the older fact.
                        movementDeliveredAtMs.remove(sensor)
                        movementDownAtMs[sensor] = at
                    }
                }
                noteMovement(at)
            }
        }
        return refresh()
    }

    /**
     * The car's sensor channel is gone: the head unit closed or refused it, or a sensor the app requires had its start
     * request rejected or never answered. Takes effect **at once**: everything the car said is dropped (untrusted
     * contrary readings stay), a held Park ends, and while connected the decision is `Unknown` with
     * `DecisionCode.UNKNOWN_SENSORS_LOST` (or `Driving`, if contrary evidence arrives), because with no sensor data
     * movement cannot be seen. It stays so until [onSensorChannelOpened] says the channel is back, or the link comes up
     * again (a new connection renegotiates its channels). Ignored unless a car is connected, and when [atMs] (the time the
     * closing was received; a future time is clamped to now) is from before this connection began. [detail] is for logs.
     */
    fun onSensorChannelLost(
        reason: SensorLossReason = SensorLossReason.CHANNEL_CLOSED,
        @Suppress("UNUSED_PARAMETER") detail: String? = null,
        atMs: Long = clock.nowMs(),
        detailCode: SensorLossDetail? = null,
    ): DrivingDecision {
        synchronized(lock) {
            // A loss always applies (never ignored for being late) unless it is from before this connection began.
            val fromEarlierConnection = connectedSinceMs?.let { atMs < it } ?: true
            if (link is LinkState.Connected && sensorsLost == null && !fromEarlierConnection) {
                sensorsLost = reason
                sensorsLostDetail = detailCode
                sensorsLostAtMs = minOf(atMs, clock.nowMs())
                store.dropTrusted()
                movementDeliveredAtMs.clear()
                noteMovement(sensorsLostAtMs)
                carDataAtMs = null
                movementReadings.clear()
                movementReadingsFloorMs = maxOf(movementReadingsFloorMs, sensorsLostAtMs)
                learned = learner.onLinkBreak(learned)
            }
        }
        return refresh()
    }

    /**
     * [onSensorChannelLost] with a [SensorLossDetail], whose [SensorLossDetail.nearestReason] is the reason: for a head
     * unit error report, or a channel open that was never answered.
     */
    fun onSensorChannelLost(detailCode: SensorLossDetail, atMs: Long = clock.nowMs()): DrivingDecision =
        onSensorChannelLost(detailCode.nearestReason, null, atMs, detailCode)

    /** Why the sensor channel is lost, or null while it is not. */
    val sensorLoss: SensorLossReason? get() = synchronized(lock) { sensorsLost }

    /** The finer cause given with the loss, or null (none given, or not lost). */
    val sensorLossDetail: SensorLossDetail? get() = synchronized(lock) { sensorsLostDetail }

    /** Which sensors the head unit said it provides in this connection (only those it said anything about). */
    val sensorsProvided: Map<VehicleSensor, Boolean> get() = synchronized(lock) { sensorAvailability.toMap() }

    /** Re-evaluates now and publishes. Call it on a timer so staleness is noticed. */
    fun refresh(): DrivingDecision = recheck().decision

    /** Evaluates now, from the live store, and publishes the result. The view is internally consistent. */
    fun recheck(): VehicleView {
        val view = evaluate()
        publish(view.decision)
        return view
    }

    /** Evaluates now without publishing: for explanations and previews that must not notify anyone. */
    fun view(): VehicleView = evaluate()

    /** Evaluates now and says whether [capability] is permitted. Call this immediately before acting. */
    fun recheck(capability: Capability): Permission {
        val decision = recheck().decision
        return if (CapabilityPolicy.permits(decision, capability)) Permission.Allowed(decision) else Permission.Denied(
            capability,
            decision
        )
    }

    /** Calls [listener] with (previous, new) whenever the published decision changes to a different one. */
    fun subscribe(listener: (from: DrivingDecision, to: DrivingDecision) -> Unit): Subscription {
        val id = synchronized(lock) { nextListenerId++.also { listeners[it] = listener } }
        return Subscription { synchronized(lock) { listeners.remove(id) } }
    }

    /** Calls [listener] when the decision goes from unrestricted (verified Park or off trip) to restricted. */
    fun onBecameRestricted(listener: (DrivingDecision) -> Unit): Subscription =
        subscribe { from, to -> if (!from.restricted && to.restricted) listener(to) }

    /**
     * Runs [block] only if [capability] is permitted now, and cancels it if the decision stops permitting it while it
     * runs (the car started moving, the link dropped, data went stale and a [refresh] noticed).
     */
    suspend fun <T> guarded(capability: Capability, block: suspend () -> T): Guarded<T> = coroutineScope {
        val stopped = CompletableDeferred<DrivingDecision>()
        val subscription = subscribe { _, to -> if (!CapabilityPolicy.permits(to, capability)) stopped.complete(to) }
        try {
            // Subscribe first, then check, so a change between the two cannot be missed.
            val permission = recheck(capability)
            if (permission is Permission.Denied) return@coroutineScope Guarded.Denied(permission)
            val work = async { block() }
            select<Guarded<T>> {
                work.onAwait { Guarded.Completed(it) }
                stopped.onAwait {
                    work.cancel()
                    Guarded.Cancelled(it)
                }
            }
        } finally {
            subscription.close()
        }
    }

    private fun evaluate(): VehicleView {
        val now = clock.nowMs()
        val seen = synchronized(lock) {
            val lost = gearHeldFromMs == Long.MAX_VALUE
            Seen(
                link, connectedSinceMs, linkAliveAtMs, sessionRecord, carKey, sensorsLost, carDataAtMs,
                movementObservable = sensorsLost == null && movementUp(),
                movementLost = lost,
                heldFromMs = gearHeldFromMs?.takeIf { !lost },
                movementUnavailable = movementDownAtMs.keys.toSet(),
                sensorsLostDetail = sensorsLostDetail,
                movementEvidenceAtMs = movementEvidenceAtMs,
                movementReadings = movementReadings.snapshot(),
                movedSinceMs = movedSinceMs,
                sessionSinceMs = sessionSinceMs,
            )
        }
        val record = seen.carKey?.let { gearDelivery.record(it) } ?: seen.sessionRecord
        val resolution = gearDelivery.resolve(record, seen.carKey, explicit = profile.gearSetting)
        val snapshot = store.snapshot(now, channelHealthy = seen.link is LinkState.Connected && seen.sensorsLost == null)
        val parkAt = snapshot.heldSamples(Signals.GEAR).firstOrNull()?.observedAtMs
        val within = synchronized(lock) {
            val inForce = record.effectiveMovementWithinMs
            limitForParkMs = if (parkAt != limitParkAtMs) inForce else minOf(limitForParkMs, inForce)
            limitParkAtMs = parkAt
            limitForParkMs
        }
        val onChange = if (resolution.holdsPark) {
            OnChangeContext(
                setOf(Signals.GEAR), seen.connectedSinceMs, seen.aliveAtMs,
                movementObservable = seen.movementObservable,
                movementLost = seen.movementLost,
                heldFromMs = seen.heldFromMs,
                movementEvidenceAtMs = seen.movementEvidenceAtMs,
                movementReadings = seen.movementReadings,
                movementWithinMs = within,
            )
        } else {
            null
        }
        // Park evidence counts only from this connection, and only when received after the latest movement evidence.
        val notBefore = maxOf(
            seen.connectedSinceMs ?: Long.MIN_VALUE,
            seen.movementEvidenceAtMs?.let { it + 1 } ?: Long.MIN_VALUE,
        )
        val decision = DrivingPolicy.decide(
            seen.link, snapshot, onChange, sensorsLost = seen.sensorsLost != null, parkNotBeforeMs = notBefore,
        )
        return VehicleView(
            now,
            seen.link,
            snapshot,
            decision,
            explain(seen, snapshot, decision, resolution, onChange, record.because, within, notBefore),
            seen.movedSinceMs,
            seen.sessionSinceMs,
        )
    }

    private class Seen(
        val link: LinkState,
        val connectedSinceMs: Long?,
        val aliveAtMs: Long?,
        val sessionRecord: CarGearRecord,
        val carKey: String?,
        val sensorsLost: SensorLossReason?,
        val carDataAtMs: Long?,
        val movementObservable: Boolean,
        val movementLost: Boolean,
        val heldFromMs: Long?,
        val movementUnavailable: Set<VehicleSensor>,
        val sensorsLostDetail: SensorLossDetail?,
        val movementEvidenceAtMs: Long?,
        val movementReadings: List<LongRange>,
        val movedSinceMs: Long?,
        val sessionSinceMs: Long?,
    )

    private fun explain(
        seen: Seen,
        snapshot: SignalSnapshot,
        decision: DrivingDecision,
        resolution: GearDeliveryResolution,
        onChange: OnChangeContext?,
        because: LearnEvidence?,
        movementWithinMs: Long,
        parkNotBeforeMs: Long,
    ): GearExplanation {
        val link = seen.link
        val newest = snapshot.heldSamples(Signals.GEAR).firstOrNull()
        val position = (newest?.value as? SignalValue.Gear)?.position
        val age = newest?.let { snapshot.atMs - it.observedAtMs }?.takeIf { it >= 0 }
        val freshPark = snapshot.readings(Signals.GEAR).any {
            val recentEnough = (it.observedAtMs ?: Long.MIN_VALUE) >= parkNotBeforeMs
            it.isUsable && it.isTrusted && it.gear == GearPosition.PARK && recentEnough
        }
        val hold = when {
            link !is LinkState.Connected -> GearHoldCode.NO_PARK_REPORT
            seen.sensorsLost != null -> GearHoldCode.NOT_HELD_SENSORS_LOST
            decision is DrivingDecision.VerifiedPark && decision.basis == ParkBasis.TRUSTED_GEAR_PARK ->
                if (freshPark) GearHoldCode.FRESH else GearHoldCode.HELD

            else -> {
                val status = DrivingPolicy.holdStatus(snapshot, onChange).code
                // Fresh contrary evidence (speed, restriction, another gear) is what is in the way while it lasts; once it
                // is stale, the Park report it contradicted still does not count (moved since Park).
                if (status == GearHoldCode.HELD ||
                    (status == GearHoldCode.NOT_HELD_MOVED_SINCE_PARK && decision is DrivingDecision.Driving)
                ) {
                    GearHoldCode.NOT_HELD_CONTRARY_EVIDENCE
                } else {
                    status
                }
            }
        }
        val dataAge = seen.carDataAtMs?.let { snapshot.atMs - it }?.takeIf { it >= 0 }
        val movementAge = seen.movementReadings.lastOrNull()?.let { snapshot.atMs - it.last }?.takeIf { it >= 0 }
        return GearExplanation(
            resolution.mode, resolution.source, hold, position, age,
            learnedBecause = because.takeIf { resolution.source == DeliverySource.LEARNED },
            carDataAgeMs = dataAge,
            movementRequiredWithinMs = movementWithinMs,
            movementDataAgeMs = movementAge,
            sensorsLost = seen.sensorsLost,
            movementObservable = seen.movementObservable,
            noCarDataYet = seen.carDataAtMs == null,
            movementUnavailable = seen.movementUnavailable,
            sensorsLostDetail = seen.sensorsLostDetail,
        )
    }

    private fun publish(decision: DrivingDecision) {
        val (previous, toNotify) = synchronized(lock) {
            val previous = state.value
            if (previous == decision) return
            state.value = decision
            previous to listeners.values.toList()
        }
        toNotify.forEach { it(previous, decision) }
    }
}
