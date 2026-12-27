// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.talk.SyntheticDrives
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.replay.TimelineEvent
import dev.quantumbagel.autobahn.vehicle.replay.TimelinePlayer
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays a synthetic `:vehicle` timeline in real time into the app's **live** driving monitor with `:vehicle`'s
 * [TimelinePlayer] (no second monitor): its `link up` starts a simulated session, its samples reach the vehicle tile
 * and the driving policy exactly as a car's would, and its `link released` ends it. Stopping early releases the
 * simulated session, and only that one. It refuses to start while a car session holds the monitor. Debug builds only.
 * Approved automations are not carried out while it runs unless the developer allows it (`AssistantHost`'s
 * `automationsLive`); the Developer page shows a dry run of them on this timeline instead.
 *
 * @param simulated set while the drive runs, so Home and the vehicle tile say "simulated".
 */
class SimulatedDrive(
    private val monitor: DrivingMonitor,
    private val clock: VehicleClock,
    private val scope: CoroutineScope,
    private val simulated: MutableStateFlow<Boolean>,
    val timeline: Timeline = SyntheticDrives.DRIVE,
    private val tickMs: Long = 250,
) {
    sealed interface Status {
        data object Idle : Status

        data class Running(val atMs: Long, val durationMs: Long, val phase: String?, val decision: String) : Status
    }

    private val status = MutableStateFlow<Status>(Status.Idle)
    private var job: Job? = null

    /** Identifies the current run, so a cancelled run finishing late cannot undo a newer one. */
    private var current: Any? = null

    val state: StateFlow<Status> = status.asStateFlow()

    /** The session id the timeline announces, released on Stop. */
    private val sessionId: String? =
        timeline.events.filterIsInstance<TimelineEvent.Link>().firstOrNull()?.event?.sessionId

    /** False (and nothing starts) while another session holds the monitor: a car, the bench. */
    fun start(): Boolean {
        val held = monitor.linkState.sessionId
        if (held != null && held != sessionId) return false
        stop()
        val token = Any()
        current = token
        val player = TimelinePlayer(timeline, clock, monitor, tickMs = tickMs)
        simulated.value = true
        job = scope.launch {
            try {
                while (isActive) {
                    player.pump()
                    publish(player)
                    if (player.isFinished) break
                    delay(tickMs)
                }
            } finally {
                if (current === token) finish()
            }
        }
        return true
    }

    fun stop() {
        val running = current != null
        job?.cancel()
        job = null
        if (running) finish()
    }

    private fun finish() {
        current = null
        // Only our own session: a car that took over has its own id and is never released from here.
        val id = sessionId
        if (id != null && monitor.linkState.sessionId == id) monitor.onLink(LinkEvent.SurfaceReleased(id))
        simulated.value = false
        status.value = Status.Idle
    }

    private fun publish(player: TimelinePlayer) {
        val at = player.offsetMs.coerceAtMost(timeline.durationMs)
        val phase = timeline.events.filterIsInstance<TimelineEvent.Mark>().lastOrNull { it.atMs <= at }?.name
        status.value = Status.Running(at, timeline.durationMs, phase, monitor.decision.value.sentence)
    }
}
