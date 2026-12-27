// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.TimedSensorBatch
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Where the car link's state, sensors and liveness come from. Production: `CarProjection` (the USB service); debug
 * builds can switch to the in-process bench, whose host is not the service's. Every time here is a **receipt time**,
 * taken in the session's reader on `SystemClock.elapsedRealtime()` (the app's `:vehicle` clock), so a consumer that is
 * behind still stamps what it hands on with when the car said it.
 *
 * - [sensors]: the head unit's sensor batches with their receipt time (hot, no replay: an old batch is never taken for
 *   fresh).
 * - [lastHeardAtMs]: receipt time of the latest message of any kind (link liveness); [lastCarDataAtMs]: of the latest
 *   car-data message on the sensor channel. Both never go backwards and are kept after a session ends.
 * - [sensorChannel]: per sensor type, started or unavailable with a typed reason; [sensorStatus]: the latest of those
 *   per type for the current session (cleared when a session discovers the car and when it ends).
 */
class CarSource(
    val label: String,
    val state: StateFlow<ProjectionState>,
    val sensors: Flow<TimedSensorBatch>,
    val lastHeardAtMs: StateFlow<Long?>,
    val simulated: Boolean,
    val lastCarDataAtMs: StateFlow<Long?> = MutableStateFlow(null),
    val sensorChannel: Flow<SensorChannelEvent> = emptyFlow(),
    val sensorStatus: StateFlow<Map<Int, SensorChannelEvent>> = MutableStateFlow(emptyMap()),
)
