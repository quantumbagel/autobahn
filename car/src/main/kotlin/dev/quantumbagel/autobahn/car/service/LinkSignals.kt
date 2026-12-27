// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.ReceiptListener
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update

/**
 * What a car link tells the app while it runs, as hot flows that outlive any one session: the head unit's sensor batches
 * and a "something was heard" signal. Pure Kotlin (no Android types), so the routing is tested with fakes; the host feeds
 * it from the session ([CarProjectionHost]) and the app reads it from `CarProjection`.
 *
 * Both flows are **hot with no replay**: a collector sees what arrives after it subscribes and nothing older. That is on
 * purpose. A stored batch would be taken for fresh by whoever reads it (the driving monitor stamps a sample with the
 * time it was *received*), and a stale "Park" must never look current. Subscribe once at app start, not per screen.
 * Neither flow suspends or blocks the link: with a slow collector the **oldest** undelivered item is dropped, so a
 * collector that is behind skips to recent values instead of stalling the session's reader.
 */
class LinkSignals : ReceiptListener {
    private val _sensors = MutableSharedFlow<SensorBatch>(
        replay = 0,
        extraBufferCapacity = SENSOR_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Sensor batches from the head unit (speed, gear, parking brake, driving status, night mode) as they arrive, in
     * order, across sessions. A batch carries only what changed; each list holds the values in arrival order.
     */
    val sensors: SharedFlow<SensorBatch> = _sensors.asSharedFlow()

    private val _heard = MutableSharedFlow<Long>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Fires for every message received from the head unit on any channel (pings, acknowledgements, input, sensors, even
     * messages that are then ignored); the value is the session's running count of them. Cheap: one `tryEmit` of a
     * boxed `Long`. A collector that is momentarily behind sees the newest count only (conflated), so use it as "the link
     * was alive just now", not to count messages exactly.
     *
     * With the default session configuration of `CarProjectionConfig` an idle healthy link is heard at least once every
     * 0.5 s plus the head unit's reply time (the keepalive ping); a head unit that answers no pings and sends nothing
     * else is, by this signal, indistinguishable from a dead one.
     */
    val heard: SharedFlow<Long> = _heard.asSharedFlow()

    private val _carData = MutableSharedFlow<Long>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Car-data liveness: fires only for messages the head unit sends on its own on the sensor channel (sensor batches
     * and sensor error reports); the value is that session's running count of them. Never fires for ping answers,
     * video or audio acknowledgements, or answers to this side's requests, so [heard] can keep ticking on pings while
     * this is silent. Cars report sensors on change: silence here means "no new car data", which only together with
     * [sensorStatus] says whether a sensor is quiet ([SensorChannelEvent.Started]) or not provided at all. Same
     * delivery rules as [heard] (hot, no replay, conflated).
     */
    val carDataHeard: SharedFlow<Long> = _carData.asSharedFlow()

    private val _sensorChannel = MutableSharedFlow<SensorChannelEvent>(
        replay = 0,
        extraBufferCapacity = SENSOR_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * What the head unit did with each sensor type the phone asks for, as it happens: started, or unavailable with a
     * typed reason (not offered, channel refused / unanswered / closed, start rejected / unanswered, error reported).
     * Hot, no replay; [sensorStatus] holds the latest per type for the current session.
     */
    val sensorChannel: SharedFlow<SensorChannelEvent> = _sensorChannel.asSharedFlow()

    private val _sensorStatus = MutableStateFlow<Map<Int, SensorChannelEvent>>(emptyMap())

    /**
     * The latest [SensorChannelEvent] per sensor type in the current session, empty when no session has discovered the
     * car's services yet (cleared when a session starts and when it ends). A type missing here is not known yet.
     */
    val sensorStatus: StateFlow<Map<Int, SensorChannelEvent>> = _sensorStatus.asStateFlow()

    private val _timedSensors = MutableSharedFlow<TimedSensorBatch>(
        replay = 0,
        extraBufferCapacity = SENSOR_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The same batches as [sensors], each with the time the session's reader received it ([TimedSensorBatch.receivedAtMs],
     * see [RECEIPT_CLOCK]), so a consumer that is behind still stamps a sample with when it arrived, not when it got to
     * it. Same delivery rules as [sensors].
     */
    val timedSensors: SharedFlow<TimedSensorBatch> = _timedSensors.asSharedFlow()

    private val _lastHeardAt = MutableStateFlow<Long?>(null)

    /**
     * The receipt time of the latest message heard from the head unit (what [heard] counts), on the receipt clock
     * ([RECEIPT_CLOCK]); null until the first. A `StateFlow`: a collector that is behind gets the newest time, and the
     * value never goes backwards (an older time is never written over a newer one). It is a *time*, not a "fresh" signal:
     * a late collector sees how old it is by comparing it with now on the same clock. Kept after a session ends.
     */
    val lastHeardAtMs: StateFlow<Long?> = _lastHeardAt.asStateFlow()

    private val _lastCarDataAt = MutableStateFlow<Long?>(null)

    /** The receipt time of the latest car-data message (what [carDataHeard] counts); same rules as [lastHeardAtMs]. */
    val lastCarDataAtMs: StateFlow<Long?> = _lastCarDataAt.asStateFlow()

    /** Routes one session event; returns whether it was one of the app-facing kinds handled here. */
    fun onEvent(event: CarEvent): Boolean = when (event) {
        is CarEvent.Sensors -> {
            _sensors.tryEmit(event.batch)
            _timedSensors.tryEmit(TimedSensorBatch(event.batch, event.receivedAtMs))
            true
        }

        is CarEvent.SensorChannel -> {
            _sensorStatus.update { it + (event.event.sensorType to event.event) }
            _sensorChannel.tryEmit(event.event)
            true
        }

        is CarEvent.ServicesDiscovered, is CarEvent.Ended -> {
            _sensorStatus.value = emptyMap()
            false
        }

        else -> false
    }

    /** The session has now received [messageCount] messages in total. */
    fun onHeard(messageCount: Long) {
        _heard.tryEmit(messageCount)
    }

    /** The session has now received [count] car-data messages in total. */
    fun onCarData(count: Long) {
        _carData.tryEmit(count)
    }

    override fun onMessageReceivedAt(count: Long, receivedAtMs: Long) {
        _lastHeardAt.update { advance(it, receivedAtMs) }
    }

    override fun onCarDataAt(count: Long, receivedAtMs: Long) {
        _lastCarDataAt.update { advance(it, receivedAtMs) }
    }

    private fun advance(previous: Long?, next: Long): Long = if (previous == null || next > previous) next else previous

    /**
     * Follows the current session's received-message count for as long as it is collected: [sessions] emits the count
     * of each new session (null while there is none) and the previous one is dropped.
     *
     * Not used by the host: an inner flow that does not complete when its session ends (a session's `messagesReceived`
     * is a `StateFlow`, which never completes) keeps a coroutine collecting the ended session until the next one
     * starts, plus `collectLatest`'s own three. The host uses [hostLinkController] instead, which needs no coroutine.
     */
    suspend fun followLiveness(sessions: Flow<Flow<Long>?>) {
        sessions.collectLatest { counts -> counts?.collect { onHeard(it) } }
    }

    companion object {
        /** A batch is a few hundred bytes and a car sends a handful a second; this is seconds of slack. */
        const val SENSOR_BUFFER: Int = 64

        /**
         * The clock of every receipt time here: the session's `MonotonicClock`, which on Android (`CarProjectionService`
         * and the debug bench) is `SystemClock.elapsedRealtime()`, milliseconds since boot including deep sleep
         * (CLOCK_BOOTTIME). Not the same time base as `System.nanoTime` / `SystemClock.uptimeMillis` (CLOCK_MONOTONIC,
         * which stops in deep sleep); `:vehicle`'s production `MonotonicClock` is `System.nanoTime`, so the app must give
         * `:vehicle` an elapsed-realtime clock (or convert) before passing these times to it, and verify which it uses.
         */
        const val RECEIPT_CLOCK: String = "SystemClock.elapsedRealtime() on Android (CLOCK_BOOTTIME), ms"
    }
}

/**
 * The host's car link: a [LinkController] whose sessions report every message heard straight from their reader into
 * [signals] ([LinkSignals.onHeard]). Nothing here runs a coroutine, so nothing outlives a session: each session's
 * reader stops when the session ends, and the next session's reader takes over. (Following each session's
 * `messagesReceived` from a host-lifetime collector, as before, left one coroutine per host collecting the ended session
 * and holding it until the next attach.) Pure Kotlin, so the reconnect cycles are tested on the JVM.
 */
internal fun hostLinkController(
    scope: CoroutineScope,
    port: AccessoryPort,
    identity: () -> ProjectionIdentity?,
    config: SessionConfig,
    clock: MonotonicClock,
    reconnect: ReconnectPolicy,
    signals: LinkSignals,
): LinkController = LinkController(
    scope, port, identity, config, clock, reconnect,
    onMessageReceived = signals::onHeard,
    onCarData = signals::onCarData,
    receipts = signals,
)

/** A sensor batch and when the session's reader received it ([LinkSignals.RECEIPT_CLOCK]; -1 only outside a session). */
data class TimedSensorBatch(val batch: SensorBatch, val receivedAtMs: Long)
