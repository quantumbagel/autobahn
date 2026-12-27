// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossDetail
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossReason
import dev.quantumbagel.autobahn.vehicle.policy.VehicleSensor
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlin.math.abs

/** The head unit's sensor batches as `:vehicle` samples. Pure; the source is always the car link. */
object CarSignals {
    /** The car's own head unit over the projection link: trusted, as `:vehicle` defines it. */
    val SOURCE: SignalSource = SignalSource.headUnit()

    /** The debug bench's simulated head unit: trusted like a car (so Park can be verified), and marked simulated. */
    val SIMULATED_SOURCE: SignalSource = SignalSource(SOURCE.provider, trusted = true, simulated = true)

    /** The newest value of each reading in [batch], observed at [atMs] on the `:vehicle` clock. */
    fun samples(batch: SensorBatch, atMs: Long, source: SignalSource = SOURCE): List<SignalSample> = buildList {
        // Speed travels as metres per second × 1000; the sign is the direction, which the policy does not need.
        batch.speedE3.lastOrNull()?.let {
            add(
                SignalSample(
                    Signals.SPEED,
                    SignalValue.Numeric(abs(it) / 1000.0 * 3.6, SignalUnit.KM_PER_H),
                    source,
                    atMs
                )
            )
        }
        batch.gear.lastOrNull()?.let { add(SignalSample(Signals.GEAR, gear(it), source, atMs)) }
        batch.parkingBrake.lastOrNull()?.let {
            add(SignalSample(Signals.PARKING_BRAKE, SignalValue.Flag(it), source, atMs))
        }
        batch.drivingStatus.lastOrNull()?.let {
            add(SignalSample(Signals.DRIVING_RESTRICTED, SignalValue.Flag(it != 0), source, atMs))
        }
        batch.nightMode.lastOrNull()?.let { add(SignalSample(Signals.NIGHT, SignalValue.Flag(it), source, atMs)) }
        batch.fuel.lastOrNull()?.let { fuel ->
            fuel.level?.let { add(measured(Signals.FUEL_LEVEL, fuelPercent(it), SignalUnit.PERCENT, source, atMs)) }
            fuel.low?.let { add(SignalSample(Signals.FUEL_LOW, SignalValue.Flag(it), source, atMs)) }
            // The range has no known unit (km in one car, miles in the next), so it is never turned into a distance.
        }
        batch.odometer.lastOrNull()?.let { odometer ->
            val total = odometer.totalKmE1
            total?.let { add(measured(Signals.ODOMETER, odometerKm(it), SignalUnit.KM, source, atMs)) }
            odometer.tripKmE1?.let { add(measured(Signals.TRIP_DISTANCE, tripKm(it, total), SignalUnit.KM, source, atMs)) }
        }
        batch.environment.lastOrNull()?.temperatureE3?.let {
            add(measured(Signals.OUTSIDE_TEMP, outsideCelsius(it), SignalUnit.CELSIUS, source, atMs))
        }
    }

    /** [amount], or "not a valid reading" when it is null: a wrong scale must never look like a number. */
    private fun measured(id: SignalId, amount: Double?, unit: SignalUnit, source: SignalSource, atMs: Long): SignalSample {
        val value = amount?.let { SignalValue.Numeric(it, unit) } ?: SignalValue.Unknown(UnknownReason.INVALID)
        return SignalSample(id, value, source, atMs)
    }

    // The scales below are uncertain (link/PROVENANCE.md), so each result has to be one a real car could report.

    /** Percent, or null outside 0 to 100. */
    internal fun fuelPercent(level: Int): Double? = level.toDouble().takeIf { level in 0..100 }

    /** Tenths of a km. A car that has never moved, or has gone more than two million km, is a misread one. */
    internal fun odometerKm(tenths: Int): Double? = (tenths / 10.0).takeIf { tenths in 1..20_000_000 }

    /** Tenths of a km since the driver's last reset: at most 100 000 km, and never more than the car has gone. */
    internal fun tripKm(tenths: Int, odometerTenths: Int?): Double? =
        (tenths / 10.0).takeIf { tenths in 0..1_000_000 && (odometerTenths == null || tenths <= odometerTenths) }

    /**
     * Thousandths of a °C, from -60 to 60 °C. A value from 1 to 600 either side of zero is more likely whole degrees
     * or tenths sent by a car with another scale than air within 0.6 °C of freezing, so it is not shown.
     */
    internal fun outsideCelsius(thousandths: Int): Double? =
        (thousandths / 1_000.0).takeIf { thousandths == 0 || abs(thousandths.toLong()) in 601..60_000 }

    /** What a sensor that only informs would report: said to be missing when the car does not provide it. */
    internal fun readingsOf(sensorType: Int): List<SignalId> = when (sensorType) {
        SensorType.NIGHT_MODE -> listOf(Signals.NIGHT)
        SensorType.FUEL -> listOf(Signals.FUEL_LEVEL, Signals.FUEL_LOW)
        SensorType.ODOMETER -> listOf(Signals.ODOMETER, Signals.TRIP_DISTANCE)
        SensorType.ENVIRONMENT -> listOf(Signals.OUTSIDE_TEMP)
        else -> emptyList()
    }

    /** Gear codes as our notes give them; manual gears 1-10 count as a driving gear. */
    fun gear(code: Int): SignalValue = when (code) {
        SensorBatch.GEAR_PARK -> SignalValue.Gear(GearPosition.PARK)
        SensorBatch.GEAR_DRIVE, in 1..10 -> SignalValue.Gear(GearPosition.DRIVE)
        SensorBatch.GEAR_REVERSE -> SignalValue.Gear(GearPosition.REVERSE)
        SensorBatch.GEAR_NEUTRAL -> SignalValue.Gear(GearPosition.NEUTRAL)
        else -> SignalValue.Unknown(UnknownReason.INVALID)
    }
}

/**
 * How the head unit's sensor channel maps onto `:vehicle`'s sensor inputs. Pure.
 *
 * The sensors a held Park depends on are **required**: the gear (what is held) and at least one movement signal (speed
 * or the driving-restricted status, which is how the car's starting to move is seen). The sensor channel closing, being
 * refused or never answering, and the gear's start failing (or the gear reporting an error), end a held Park at once as
 * a lost channel ([DrivingMonitor.onSensorChannelLost], with `:vehicle`'s finer [SensorLossDetail] where `:car` gives
 * one). A movement sensor's trouble is declared to `:vehicle` as that sensor being unavailable
 * ([DrivingMonitor.onSensorAvailability]); `:vehicle` itself ends a held Park the moment the last movement sensor is
 * gone (`not_held_movement_lost`) and wants a fresh gear report when one comes back. Any other sensor's trouble only
 * declares it unavailable.
 */
object CarSensors {
    /** A loss to report to `:vehicle`: its reason, and the finer cause when `:car`'s reason has one. */
    data class Loss(val reason: SensorLossReason, val detail: SensorLossDetail? = null)

    /** `:link`'s sensor type as `:vehicle` knows it, or null for one the driving policy does not use (night, fuel…). */
    fun vehicleSensor(type: Int): VehicleSensor? = when (type) {
        SensorType.GEAR -> VehicleSensor.GEAR
        SensorType.SPEED -> VehicleSensor.SPEED
        SensorType.PARKING_BRAKE -> VehicleSensor.PARKING_BRAKE
        SensorType.DRIVING_STATUS -> VehicleSensor.DRIVING_STATUS
        else -> null
    }

    /** The loss a channel-wide reason means, or null when the reason is about one sensor. */
    fun channelLoss(reason: SensorUnavailableReason): Loss? = when (reason) {
        SensorUnavailableReason.CHANNEL_CLOSED -> Loss(SensorLossReason.CHANNEL_CLOSED)
        SensorUnavailableReason.CHANNEL_REFUSED -> Loss(SensorLossReason.CHANNEL_REFUSED)
        SensorUnavailableReason.CHANNEL_UNANSWERED ->
            Loss(SensorLossDetail.CHANNEL_OPEN_UNANSWERED.nearestReason, SensorLossDetail.CHANNEL_OPEN_UNANSWERED)

        else -> null
    }

    /** The loss a failed start (or an error report) of the gear means. */
    fun startLoss(reason: SensorUnavailableReason): Loss? = when (reason) {
        SensorUnavailableReason.START_UNANSWERED -> Loss(SensorLossReason.START_UNANSWERED)
        SensorUnavailableReason.START_REJECTED -> Loss(SensorLossReason.START_REJECTED)
        SensorUnavailableReason.ERROR_REPORTED ->
            Loss(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED.nearestReason, SensorLossDetail.HEAD_UNIT_ERROR_REPORTED)

        else -> null
    }
}

/**
 * Feeds one attach's link lifecycle and sensors into a `:vehicle` [DrivingMonitor]:
 * - [up] when a session starts on the transport (the car is there; nothing proves Park yet, so the policy restricts);
 * - [down] when that session ends or drops (the car may still show our last picture: the policy stays restricted);
 * - [released] only after the output host has released the presentation, display and encoder **and** the link has
 *   ended without a reconnect pending: then nothing of ours is on the car and the phone is off-trip again.
 * A reconnect keeps the same [sessionId], so readings from before the drop still age out on their own.
 *
 * **Every time is a receipt time** from `:car` (when the session's reader had the message, on the monitor's clock),
 * never the time this link gets round to it, so a busy consumer cannot make a hold outlast the car's silence.
 * [alive] reports link liveness (at most once per [aliveIntervalMs] of receipt time): a car that reports its gear only
 * on change keeps its Park reading only while the monitor hears it at least every 2 s **and** the car's own speed or
 * driving-status readings ([onBatch]) keep arriving within its limit (10 s by default); liveness never stands in for
 * them. [carData] reports sensor-channel traffic (shown to the person, never a reason to keep Park), [onSensorEvent]
 * what the head unit did with each sensor (see [CarSensors]).
 */
class CarVehicleLink(
    private val monitor: () -> DrivingMonitor,
    val sessionId: String,
    private val clock: VehicleClock,
    private val source: SignalSource = CarSignals.SOURCE,
    private val aliveIntervalMs: Long = ALIVE_INTERVAL_MS,
    /** The `:link` generation this link follows (a new one is a new session). */
    val generation: Int = 0,
) {
    /** True for the debug bench's simulated head unit. */
    val simulated: Boolean get() = source.simulated

    private var lastAliveMs: Long? = null
    private var lastCarDataMs: Long? = null

    /** When [up] was processed, on the monitor's clock: the earliest time this connection can be said to exist here. */
    private var upAtMs: Long = Long.MIN_VALUE
    private val started = HashSet<VehicleSensor>()
    private var channelOpened = false

    /** The loss reported to the monitor for this connection, or null. */
    var sensorLoss: SensorLossReason? = null
        private set

    @Volatile
    var isUp: Boolean = false
        private set

    @Volatile
    var isReleased: Boolean = false
        private set

    fun up() {
        if (isReleased) return
        isUp = true
        lastAliveMs = null
        lastCarDataMs = null
        started.clear()
        channelOpened = false
        sensorLoss = null
        upAtMs = clock.nowMs()
        monitor().onLink(LinkEvent.LinkUp(sessionId), upAtMs)
    }

    /** The head unit was heard; [receivedAtMs] is when. Ignored while the link is down or released. */
    fun alive(receivedAtMs: Long) {
        if (!isUp || isReleased) return
        val last = lastAliveMs
        if (last != null && receivedAtMs - last < aliveIntervalMs) return
        lastAliveMs = receivedAtMs
        monitor().onLinkAlive(receivedAtMs)
    }

    /** The car's sensor channel delivered something at [receivedAtMs] (any batch, even one with nothing we map). */
    fun carData(receivedAtMs: Long) {
        if (!isUp || isReleased) return
        val last = lastCarDataMs
        if (last != null && receivedAtMs - last < aliveIntervalMs) return
        lastCarDataMs = receivedAtMs
        monitor().onCarDataAlive(receivedAtMs)
    }

    /**
     * What the head unit did with one sensor. [current] is `:car`'s latest status per sensor type for the session now
     * running: an event found there belongs to this session, so a loss it reports applies even if it was received a
     * moment before [up] was processed (its time is then taken as [up]'s). Any other event keeps its own time, and the
     * monitor ignores a loss from before this connection.
     */
    fun onSensorEvent(event: SensorChannelEvent, current: Map<Int, SensorChannelEvent> = emptyMap()) {
        if (!isUp || isReleased) return
        val m = monitor()
        val sensor = CarSensors.vehicleSensor(event.sensorType)
        val received = if (event.atMs >= 0) event.atMs else clock.nowMs()
        val at = if (current[event.sensorType] == event) maxOf(received, upAtMs) else received
        when (event) {
            is SensorChannelEvent.Started -> {
                if (sensor == null) return
                started += sensor
                if (!channelOpened && sensorLoss == null) {
                    // The first sensor the car accepted: its channel is open. Declares what it provides so far.
                    channelOpened = true
                    m.onSensorChannelOpened(started.toSet(), at)
                } else {
                    m.onSensorAvailability(sensor, true, at)
                }
            }

            is SensorChannelEvent.Unavailable -> {
                CarSensors.channelLoss(event.reason)?.let { return lose(it, event, at) }
                if (sensor == null) return missing(event, at)
                started -= sensor
                // For speed and driving status this is all: `:vehicle` ends a held Park when the last one is gone.
                m.onSensorAvailability(sensor, false, at)
                if (sensor == VehicleSensor.GEAR) CarSensors.startLoss(event.reason)?.let { lose(it, event, at) }
            }
        }
    }

    /** Everything [current] already says about this session, replayed (when the link was made after it arrived). */
    fun replay(current: Map<Int, SensorChannelEvent>) {
        // Started first, so a later failure is not undone by a declaration of what the car provides.
        current.values.filterIsInstance<SensorChannelEvent.Started>().forEach { onSensorEvent(it, current) }
        current.values.filterIsInstance<SensorChannelEvent.Unavailable>().forEach { onSensorEvent(it, current) }
    }

    /**
     * A reading that only informs is not coming: the tiles and rules that use it say why instead of waiting. Written
     * to the store alone, so it is neither car data nor evidence about the gear.
     */
    private fun missing(event: SensorChannelEvent.Unavailable, atMs: Long) {
        val reason = when (event.reason) {
            SensorUnavailableReason.NOT_OFFERED, SensorUnavailableReason.START_REJECTED -> UnknownReason.NOT_REPORTED
            else -> UnknownReason.DISCONNECTED
        }
        val store = monitor().store
        CarSignals.readingsOf(event.sensorType).forEach {
            store.accept(SignalSample(it, SignalValue.Unknown(reason), source, minOf(atMs, clock.nowMs())))
        }
    }

    private fun lose(loss: CarSensors.Loss, event: SensorChannelEvent, atMs: Long) {
        if (sensorLoss != null) return
        sensorLoss = loss.reason
        monitor().onSensorChannelLost(loss.reason, "sensor ${event.sensorType}", atMs, loss.detail)
    }

    fun down() {
        if (!isUp || isReleased) return
        isUp = false
        monitor().onLink(LinkEvent.LinkDown(sessionId))
    }

    fun released() {
        if (isReleased) return
        isReleased = true
        isUp = false
        monitor().onLink(LinkEvent.SurfaceReleased(sessionId))
    }

    /** A sensor batch the session's reader received at [receivedAtMs] (negative only outside a session: then now). */
    fun onBatch(batch: SensorBatch, receivedAtMs: Long) {
        if (!isUp) return
        val m = monitor()
        val at = if (receivedAtMs >= 0) receivedAtMs else clock.nowMs()
        CarSignals.samples(batch, at, source).forEach { m.onSample(it) }
    }

    /** Staleness happens with time, not events: call on a ticker while the link is live. */
    fun refresh() {
        if (!isReleased) monitor().refresh()
    }

    companion object {
        /** Well inside the monitor's 2 s window, and far fewer calls than one per message. */
        const val ALIVE_INTERVAL_MS: Long = 500
    }
}
