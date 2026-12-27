// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.CarKeys
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock

/** The car link as the rest of the app needs it, reduced from `:car`'s [ProjectionState]. */
enum class CarLinkPhase {
    /** No session, and nothing of ours is on a car screen. */
    NONE,

    /** A session is negotiating or projecting. */
    CONNECTED,

    /** The session dropped, is reconnecting or stopping, or ended while its car surface is still up. */
    LOST,
}

/**
 * One observation of the link. [generation] identifies the `:link` session (a new attach or reconnect); [identity] is
 * what the head unit said about itself in service discovery, if anything.
 */
data class CarLinkSnapshot(
    val phase: CarLinkPhase,
    val generation: Int,
    val identity: HeadUnitIdentity? = null,
) {
    companion object {
        /**
         * Off-trip ([CarLinkPhase.NONE]) only on `:car`'s explicit word: before any session, when no car surface is
         * up; after a session, only once `:car` has reported [SurfacePhase.RELEASED] for that session (it is emitted
         * once, after the session ended **and** its presentation, display and encoder were released). Anything else
         * after a session is [CarLinkPhase.LOST].
         */
        fun of(state: ProjectionState): CarLinkSnapshot {
            val surface = state.surface
            val releasedThisSession = surface.isReleased && surface.generation >= state.generation
            val phase = when (val link = state.link) {
                is LinkState.Connecting, is LinkState.Streaming -> CarLinkPhase.CONNECTED
                is LinkState.Reconnecting, is LinkState.Stopping -> CarLinkPhase.LOST
                // A reopening in the middle of a reconnect is not off-trip, even once the dropped session's surface is
                // released: the car is still there and gets our picture again in a moment.
                is LinkState.Opening ->
                    if (link.attempt > 0 || surface.isUp) CarLinkPhase.LOST else CarLinkPhase.NONE

                LinkState.Idle, LinkState.WaitingForAccessory, LinkState.WaitingForPermission ->
                    if (surface.isUp) CarLinkPhase.LOST else CarLinkPhase.NONE

                is LinkState.Ended -> if (releasedThisSession) CarLinkPhase.NONE else CarLinkPhase.LOST
            }
            return CarLinkSnapshot(phase, state.generation, state.carIdentity?.takeUnless { it.isEmpty })
        }
    }
}

/** The keys a connected car is known by. Pure. */
object CarKeysFor {
    /**
     * The one car key: `:vehicle`'s [CarKeys.of] on the head unit's make, model, year and head-unit make and model
     * (`make/model/year` when make and model are known, which `:vehicle`'s built-in table matches; `partial:…`
     * otherwise). Null when the head unit said nothing usable: the car is not identified.
     */
    fun of(identity: HeadUnitIdentity?): String? =
        identity?.let { CarKeys.of(it.make, it.model, it.year, it.headUnitMake, it.headUnitModel) }

    /** The key `:vehicle` remembers the car's gear delivery under, and `identifyCar` gets: [of]. */
    fun vehicle(identity: HeadUnitIdentity?): String? = of(identity)

    /** The key per-car preferences are stored under: [of], else the picture (same-size pictures share them). */
    fun preferences(identity: HeadUnitIdentity?, profile: DisplayProfile): String =
        of(identity) ?: CarProfiles.preferenceKey(profile)

    /**
     * What earlier builds stored things under for [identity], when it differs from [of]: `:car`'s `carKey()`
     * (`car:make=…;…`), used for per-car preferences of every identified car and for the gear delivery of a head unit
     * that did not give make and model.
     */
    fun legacy(identity: HeadUnitIdentity?): String? = identity?.carKey()?.takeIf { it != of(identity) }
}

/** What the bridge tells the rest of the app, beyond the driving monitor. */
interface CarLinkListener {
    /** A new car session reached the car (first time this session is connected). */
    fun onConnected(generation: Int) {}

    /** The link dropped or is going away; the car surface may still be up. */
    fun onDisconnected() {}

    /** The same session came back after a drop. */
    fun onReconnected() {}

    /** The session is over and nothing of ours is on the car screen. */
    fun onReleased() {}
}

/**
 * Feeds the car link into the device's [DrivingMonitor] through [CarVehicleLink]: one session id per `:link`
 * generation (so readings from another session are never evidence), head-unit sensor batches as trusted samples while
 * connected, link liveness and car-data liveness (throttled) for the held-gear rule, what the head unit did with each
 * sensor (a closed or refused sensor channel ends a held Park at once), the car's identity, `LinkDown` on any drop, and
 * `SurfaceReleased` **only** once `:car` reports the session's surface `RELEASED`. Silence, staleness, a timeout or a
 * drop never reach off-trip. Every time passed on is `:car`'s receipt time. Single-threaded: call from one coroutine.
 */
class CarLinkBridge(
    private val monitor: () -> DrivingMonitor,
    private val clock: VehicleClock,
    private val listener: CarLinkListener = object : CarLinkListener {},
    /** Session ids, unique across attaches and process restarts (production: a persisted counter, see [SessionIds]). */
    private val ids: SessionIds = SessionIds.inProcess(),
) {
    private var link: CarVehicleLink? = null
    private var identifiedAs: String? = null

    /** The link for the current session, if any (for tests and diagnostics). */
    val current: CarVehicleLink? get() = link

    /**
     * [simulated]: the session is the debug bench's simulated head unit; its readings are marked simulated.
     * [sensorStatus]: `:car`'s latest per-sensor status for the session, replayed into a newly made link (what the head
     * unit said about its sensors before this state arrived).
     */
    fun onState(
        s: CarLinkSnapshot,
        simulated: Boolean = false,
        sensorStatus: Map<Int, SensorChannelEvent> = emptyMap(),
    ) {
        val l = link
        when (s.phase) {
            CarLinkPhase.CONNECTED -> {
                if (l == null || l.generation != s.generation || l.simulated != simulated || l.isReleased) {
                    // A new session replaces the old one; LinkUp with a new id clears the old readings.
                    val source = if (simulated) CarSignals.SIMULATED_SOURCE else CarSignals.SOURCE
                    val id = ids.mint(s.generation, simulated)
                    link = CarVehicleLink(monitor, id, clock, source, generation = s.generation).also {
                        it.up()
                        it.replay(sensorStatus)
                    }
                    listener.onConnected(s.generation)
                } else if (!l.isUp) {
                    l.up()
                    listener.onReconnected()
                }
                identify(CarKeysFor.vehicle(s.identity))
            }

            CarLinkPhase.LOST -> if (l != null && l.isUp) {
                l.down()
                listener.onDisconnected()
            }

            CarLinkPhase.NONE -> if (l != null && !l.isReleased) {
                if (l.isUp) {
                    l.down()
                    listener.onDisconnected()
                }
                l.released()
                link = null
                identify(null)
                listener.onReleased()
            }
        }
    }

    /** A sensor batch and when `:car`'s reader received it. */
    fun onSensors(batch: SensorBatch, receivedAtMs: Long) {
        link?.onBatch(batch, receivedAtMs)
    }

    /** `:car` heard a message from the head unit at [receivedAtMs]. Throttled inside [CarVehicleLink.alive]. */
    fun onHeardAt(receivedAtMs: Long) {
        link?.alive(receivedAtMs)
    }

    /** `:car` received car data (sensor-channel traffic) at [receivedAtMs]. */
    fun onCarDataAt(receivedAtMs: Long) {
        link?.carData(receivedAtMs)
    }

    /** What the head unit did with one sensor; [current] is `:car`'s latest per-sensor status for this session. */
    fun onSensorEvent(event: SensorChannelEvent, current: Map<Int, SensorChannelEvent>) {
        link?.onSensorEvent(event, current)
    }

    /** Call on a ticker while a session exists, so stale head-unit data is noticed. */
    fun refresh() {
        link?.refresh()
    }

    /** The key the monitor knows the car by now (null: not identified). */
    val carKey: String? get() = identifiedAs

    private fun identify(key: String?) {
        if (key == identifiedAs) return
        identifiedAs = key
        monitor().identifyCar(key)
    }
}
