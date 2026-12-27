// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.kept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.home.OptionalService
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * One consistent look at the vehicle for the tiles: the view, whether it comes from a simulation, and when (on the
 * view's clock) the current car session was first seen connected, or null with no car session.
 */
data class VehicleFrame(val view: VehicleView, val simulated: Boolean, val sessionSinceMs: Long? = null)

/**
 * When the current car session began, as Autobahn saw it: the first view in which a session id is connected. Kept
 * through a lost link of the same session (the car UI may still be up) and cleared when there is no car. The car does
 * not report its own trip time, so this is the only elapsed time Autobahn can honestly show.
 */
class SessionClock {
    private var session: String? = null
    private var since: Long? = null

    fun observe(view: VehicleView): Long? {
        val id = view.link.sessionId
        if (id == null) {
            session = null
            since = null
        } else if (id != session) {
            session = id
            since = view.atMs
        }
        return since
    }
}

/**
 * Publishes a fresh [VehicleFrame] of the device's one [DrivingMonitor] whenever its decision changes (a link event, a
 * sample, a recheck by any gate) and whenever [simulated] changes, at once. While [frames] is collected (a vehicle-aware
 * tile is on screen in a started activity or on the car) **and** a car session exists (real or simulated), it also
 * publishes every [periodMs], so ages count up and stale readings turn unknown on screen; with no session (`OffTrip`,
 * nothing can age) or nobody watching, nothing ticks. The first frame after either becomes true is published at once.
 * The first frame is taken on construction, which needs no I/O (with no car identified the gear store is not read), so
 * the tile draws its final shape immediately.
 *
 * This ticker is not what keeps the driving decision fresh while a car link is up: `CarCoordinator` refreshes the
 * monitor every 0.5 s for that, whether or not anything is drawn.
 *
 * @param simulated true while a simulated drive or the debug bench feeds the monitor.
 */
class VehicleFeed(
    private val monitor: DrivingMonitor,
    private val simulated: StateFlow<Boolean>,
    private val periodMs: Long = 1_000,
) : OptionalService {
    private val sessions = SessionClock()
    private val frame = MutableStateFlow(read())

    val frames: StateFlow<VehicleFrame> = frame.asStateFlow()

    // recheck(), not view(): it also publishes, so a reading that went stale restricts at once, and its gear
    // explanation is the one the policy just used.
    private fun read(): VehicleFrame {
        val view = monitor.recheck()
        return VehicleFrame(view, simulated.value, synchronized(sessions) { sessions.observe(view) })
    }

    override fun start(scope: CoroutineScope) {
        scope.launchKept { monitor.decision.collectKept { frame.value = read() } }
        scope.launchKept { simulated.collectKept { frame.value = read() } }
        scope.launchKept {
            val watched = frame.subscriptionCount.map { it > 0 }
            val session = monitor.decision.map { it !is DrivingDecision.OffTrip }
            combine(watched, session) { w, s -> w && s }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                while (true) {
                    kept { frame.value = read() }
                    delay(periodMs)
                }
            }
        }
    }
}
