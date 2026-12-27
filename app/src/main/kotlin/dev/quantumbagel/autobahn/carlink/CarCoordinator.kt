// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.kept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.home.CarScreenIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.SystemEdit
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.vehicle.policy.CarGearRecord
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The car as the phone UI shows it. [profile] is null until the car picture has been composed. [carKey] is the key
 * `:vehicle` knows this car by (null: the head unit did not identify itself); [carName] is what it calls itself.
 */
data class CarStatus(
    val phase: CarLinkPhase = CarLinkPhase.NONE,
    val profile: DisplayProfile? = null,
    val sourceLabel: String? = null,
    val simulated: Boolean = false,
    val carKey: String? = null,
    val carName: String? = null,
    val identity: HeadUnitIdentity? = null,
    /** A car that just connected does not show the layout it opens with yet ([awaitOpened]). */
    val opening: Boolean = false,
) {
    val projecting: Boolean get() = phase == CarLinkPhase.CONNECTED && profile != null
}

/**
 * Waits for a car that is just connecting to show the layout it opens with, so that what is meant for its display neither
 * lands on the phone nor is replaced by that layout. A car whose picture never comes is not waited for longer than this.
 */
suspend fun StateFlow<CarStatus>.awaitOpened() {
    if (value.opening) withTimeoutOrNull(OPENS_WITHIN_MS) { first { !it.opening } }
}

private const val OPENS_WITHIN_MS = 10_000L

/**
 * Runs the car side of the app: follows the active [CarSource] into a [CarLinkBridge] (link events, head-unit
 * sensors, liveness and the car's identity into `:vehicle`), keeps the connected car's display profile (set by the car
 * picture's host), has Home open that car's own current layout when its picture appears and put it away when the session is
 * over, and remembers what the car shows.
 *
 * **Opening.** The car's layout is as it was the last time, also after a dropped link. A layout the person chose for the car
 * to open with comes first, once per session: after that whatever is picked on the car stays. What the car showed under an
 * earlier build ([CarPreference.lastScreen]) is what a car without a layout of its own starts with. It is still written, for
 * backups and for such a build.
 *
 * All work runs in [scope] (the editor's worker), one coroutine at a time; the bridge is only touched from there. A
 * message or a state that cannot be handled is reported and the next one is handled as usual ([launchKept]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CarCoordinator(
    private val scope: CoroutineScope,
    private val sources: StateFlow<CarSource>,
    private val bridgeFactory: (CarLinkListener) -> CarLinkBridge,
    private val preferences: CarPreferences,
    /** What the car display shows ([dev.quantumbagel.autobahn.home.HomeController.carState]). */
    private val home: StateFlow<HomeUiState>,
    private val send: (HomeIntent) -> Unit,
    private val listener: CarLinkListener = object : CarLinkListener {},
    private val refreshMs: Long = 500,
    /** `:vehicle`'s per-car gear delivery store, for moving records kept under an old key form ([CarKeysFor.legacy]). */
    private val gearStore: GearDeliveryStore? = null,
) {
    private val migrated = HashSet<String>()

    /**
     * Earlier builds kept per-car preferences under `:car`'s `carKey()` and, for a head unit without make and model,
     * the gear delivery too. On the first connection of such a car its records move to the one key [CarKeysFor.of]
     * (only where the new key has nothing yet), and the old ones are removed. Before the bridge identifies the car.
     */
    private fun migrate(identity: HeadUnitIdentity?) {
        val to = CarKeysFor.of(identity) ?: return
        val from = CarKeysFor.legacy(identity) ?: return
        if (!migrated.add(from)) return
        preferences.migrate(from, to)
        gearStore?.let { store ->
            val old = store.read(from)
            if (!old.isDefault) {
                if (store.read(to).isDefault) store.write(to, old)
                store.write(from, CarGearRecord())
            }
        }
    }

    private val status = MutableStateFlow(CarStatus())
    private val carProfile = MutableStateFlow<DisplayProfile?>(null)

    /** The car whose layout Home was asked to open, and whether it has shown what it is to open with. */
    private var opened: CarScreenIntent.Connected? = null
    private var settled = false

    val state: StateFlow<CarStatus> = status.asStateFlow()

    private val bridge = bridgeFactory(object : CarLinkListener {
        override fun onConnected(generation: Int) = listener.onConnected(generation)

        override fun onDisconnected() = listener.onDisconnected()

        override fun onReconnected() = listener.onReconnected()

        override fun onReleased() = listener.onReleased()
    })

    /** The car picture's host reports the profile it draws at (null when the picture is gone). */
    fun onCarProfile(profile: DisplayProfile?) {
        carProfile.value = profile
    }

    fun start() {
        scope.launchKept {
            sources.flatMapLatest { src -> src.state.map { src to CarLinkSnapshot.of(it) } }.collectKept { (src, snap) ->
                // Even if either fails, the car's state is shown as it is.
                kept { migrate(snap.identity) }
                kept { bridge.onState(snap, src.simulated, src.sensorStatus.value) }
                val identity = snap.identity.takeIf { snap.phase != CarLinkPhase.NONE }
                status.value = status.value.copy(
                    phase = snap.phase,
                    sourceLabel = src.label,
                    simulated = src.simulated,
                    carKey = bridge.carKey,
                    carName = identity?.describe(),
                    identity = identity,
                    // After a drop the car goes on with the layout that is still open.
                    opening = snap.phase == CarLinkPhase.CONNECTED && (status.value.opening || opened == null),
                )
            }
        }
        // Every time handed on is `:car`'s receipt time, so this worker being busy never lengthens a hold.
        scope.launchKept { sources.flatMapLatest { it.sensors }.collectKept { bridge.onSensors(it.batch, it.receivedAtMs) } }
        scope.launchKept { sources.flatMapLatest { it.lastHeardAtMs }.collectKept { at -> at?.let(bridge::onHeardAt) } }
        scope.launchKept { sources.flatMapLatest { it.lastCarDataAtMs }.collectKept { at -> at?.let(bridge::onCarDataAt) } }
        scope.launchKept {
            sources.flatMapLatest { src -> src.sensorChannel.map { src to it } }.collectKept { (src, e) ->
                bridge.onSensorEvent(e, src.sensorStatus.value)
            }
        }
        scope.launchKept {
            while (isActive) {
                delay(refreshMs)
                kept {
                    // The newest receipt times, read directly (a conflated collector may not have run since).
                    val src = sources.value
                    src.lastHeardAtMs.value?.let(bridge::onHeardAt)
                    src.lastCarDataAtMs.value?.let(bridge::onCarDataAt)
                    bridge.refresh()
                }
            }
        }
        scope.launchKept {
            combine(status, carProfile) { s, p -> s.phase to p }.collectKept { (phase, profile) ->
                if (status.value.profile != profile) status.value = status.value.copy(profile = profile)
                when {
                    phase == CarLinkPhase.CONNECTED && profile != null -> open(profile)
                    phase == CarLinkPhase.NONE && opened != null -> {
                        opened = null
                        send(CarScreenIntent.Gone)
                    }
                }
            }
        }
        scope.launchKept { combine(status, home) { _, h -> h }.collectKept(::follow) }
    }

    private fun open(profile: DisplayProfile) {
        val key = CarKeysFor.preferences(status.value.identity, profile)
        val before = opened
        if (before?.key == key && before.display == profile) return
        val known = preferences.get(key)
        val next = CarScreenIntent.Connected(
            key, profile, listOfNotNull(known?.defaultScreen, known?.lastScreen), known?.themeMode,
        )
        if (before?.key != key) {
            settled = false
            status.value = status.value.copy(opening = true)
        }
        opened = next
        send(next)
    }

    private fun follow(car: HomeUiState) {
        val open = opened ?: return
        val doc = car.document
        if (doc == null || car.carKey != open.key) return
        if (!settled) {
            settled = true
            val chosen = preferences.opensWith(open.key, doc, car.namedScreens)
            if (chosen != null) return send(OnDisplay(open.display, SystemEdit(chosen) { shown() }))
            shown()
        }
        preferences.remember(open.key, doc)
    }

    private fun shown() {
        status.value = status.value.copy(opening = false)
    }
}
