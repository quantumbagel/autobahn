// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarLinkSnapshot
import dev.quantumbagel.autobahn.carlink.CarMark
import dev.quantumbagel.autobahn.carlink.CarsWhileLocked
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.windows.WindowHost
import dev.quantumbagel.autobahn.windows.wire.CarMay
import dev.quantumbagel.autobahn.windows.wire.LockBar
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold

/**
 * One stay with one car: from its connection until that is over for good. A drop that `:link` brings back [overWireless] is
 * the same stay, if it is the same car. Every session over a cable is one of its own: nobody can tell where the cable leads now.
 */
internal data class CarStay(val number: Int = 0, val generation: Int = 0, val on: Boolean = false, val mark: CarMark? = null) {
    fun next(state: ProjectionState, overWireless: Boolean): CarStay {
        val here = CarLinkSnapshot.of(state).phase != CarLinkPhase.NONE
        // An attempt that was given up may leave what its car had said. The next one starts by forgetting that.
        val now = CarMark.of(state).takeIf { here }
        val same = on && (state.generation == generation || overWireless && state.link.reconnect > 0) &&
                (now == null || mark == null || now == mark)
        return CarStay(if (same || !here) number else number + 1, state.generation, here, now ?: mark.takeIf { same })
    }
}

/** The connected car, and what it may do now. */
data class CarNow(
    /** Null until it has said who it is. */
    val mark: CarMark? = null,
    /** What the person lets it do behind the phone's lock. */
    val leave: Leave? = null,
    /**
     * It may be used at all. An unknown car shows nothing until the phone was unlocked once with it connected, and no car does while
     * [barred]. Null: not known yet, for [CarWhileLocked.PATIENCE_MS] at most.
     */
    val open: Boolean? = null,
    /** Android wants more than a lock does, such as after Lockdown, and the phone wasn't unlocked since. Or somebody else uses the phone. */
    val barred: Boolean = false,
    /** Counts the cars that came and went. */
    val stay: Int = 0,
    /** Which projection this decision applies to, including reconnects within one stay. */
    val generation: Int = 0,
) {
    /** The person allowed it and it may be used now: its messages can be answered behind the lock too, whether or not its apps go on there. */
    val trusted: Boolean get() = open == true && (leave == Leave.YES || leave == Leave.EACH_TIME)
}

/** What `:windows`' companion can say: whether it runs, and its word about this car, null until it has answered. */
data class HelperSays(val on: Boolean = false, val word: WindowHost.LockWord? = null)

/**
 * Follows the connected car: whether it may be used, and what `:windows` is told of it. What becomes of its apps is the companion's
 * decision ([WindowHost.lockWord]), which also hears first when Android wants more than a lock does. It is told of every car for that.
 */
class CarWhileLocked(
    private val cars: CarsWhileLocked,
    private val car: Flow<ProjectionState>,
    private val overWireless: () -> Boolean,
    /** Android wouldn't ask for the PIN now. */
    private val phoneOpen: () -> Boolean,
    private val helper: Flow<HelperSays>,
    /** Apps may go on in the windows of an allowed car. Without it they stop with the lock there too, and the rest goes on. */
    private val apps: Flow<Boolean>,
    /** A car is connected and may do this behind the lock; null: it is gone. */
    private val tell: (CarMay?) -> Unit,
) {
    private val current = MutableStateFlow(CarNow())
    val state: StateFlow<CarNow> = current.asStateFlow()

    /** The latest stay in which the phone was unlocked. */
    private val opened = MutableStateFlow(0)

    /** The latest stay that waited long enough for the companion. */
    private val waited = MutableStateFlow(0)

    /** Kept until the phone is unlocked, whatever becomes of the car or the companion meanwhile. */
    private val barred = MutableStateFlow(false)

    /** The stay whose question the person put off. It is asked again with the next. */
    private val off = MutableStateFlow(0)
    val putOff: StateFlow<Int> = off.asStateFlow()

    fun putOff() {
        off.value = current.value.stay
    }

    suspend fun follow() = coroutineScope {
        val stays = MutableStateFlow(CarStay())
        launchKept { car.runningFold(CarStay()) { stay, state -> stay.next(state, overWireless()) }.collectKept { stays.value = it } }
        val here = stays.map { it.takeIf { it.on && it.mark != null }?.copy(generation = 0) }.distinctUntilChanged()
        launchKept { helper.collectKept { if (it.word?.bar == LockBar.MORE_THAN_A_LOCK) barred.value = true } }
        launchKept {
            here.collectLatest { stay ->
                cars.connected(stay?.mark ?: return@collectLatest)
                delay(PATIENCE_MS)
                waited.value = stay.number
            }
        }
        launchKept {
            combine(here, barred, ::Pair).collectLatest { (stay, closed) ->
                if (stay == null || !closed && opened.value == stay.number) return@collectLatest
                while (!phoneOpen()) delay(LOOK_MS)
                barred.value = false
                cars.phoneOpened(stay.mark!!)
                opened.value = stay.number
            }
        }
        var told: Pair<Int, CarMay>? = null
        // A car that was open stays so when the companion starts or ends; only what bars every car closes it.
        var open = 0
        combine(stays, combine(cars.state, apps) { _, apps -> apps }, combine(opened, waited, barred, ::Triple), helper) { stay, apps, (opened, waited, barred), helper ->
            val mark = stay.mark.takeIf { stay.on }
            Look(stay.number, mark, mark?.let(cars::leaveFor), apps, opened == stay.number, waited == stay.number, barred, helper, stay.generation)
        }.collectKept { look ->
            val next = look.leave?.let { leave -> look.stay to if (look.apps) mayOf(leave) else CarMay.STOP_WITH_THE_LOCK }
            if (next != told) {
                // Told also in between two cars, which is what makes the second one start from nothing.
                if (told != null && told?.first != next?.first) tell(null)
                told = next
                if (next != null) tell(next.second)
            }
            val bars = look.barred || look.helper.word?.bar == LockBar.MORE_THAN_A_LOCK || look.helper.word?.bar == LockBar.OTHER_USER
            val opens = when {
                look.leave == null -> null
                bars -> false
                look.opened || open == look.stay -> true
                look.leave != Leave.YES -> false
                else -> look.trusted()
            }
            open = if (opens == true) look.stay else if (bars) 0 else open
            current.value = CarNow(look.mark, look.leave, opens, bars && look.leave != null, look.stay, look.generation)
        }
    }

    private class Look(
        val stay: Int, val mark: CarMark?, val leave: Leave?, val apps: Boolean, val opened: Boolean, val waited: Boolean, val barred: Boolean,
        val helper: HelperSays, val generation: Int,
    ) {
        /**
         * Whether a trusted car opens behind the lock. With the companion that waits for its word, and for its apps to go on: a window that
         * asks for a display before that would get one that Android locks.
         */
        fun trusted(): Boolean? = when {
            !helper.on -> true
            helper.word == null -> if (waited) false else null
            // Nothing but Lockdown and the like stands in the way then, and that is known by now.
            !apps -> true
            helper.word.state == WhileLocked.ON || helper.word.state == WhileLocked.UNSUPPORTED || helper.word.bar == LockBar.UNREADABLE -> true
            else -> if (waited) true else null
        }
    }

    companion object {
        /** How long a trusted car shows nothing while the companion hasn't said yes. It takes about a fifth of a second. */
        const val PATIENCE_MS = 3_000L
        private const val LOOK_MS = 1_000L

        private fun mayOf(leave: Leave) = when (leave) {
            Leave.YES -> CarMay.GO_ON
            Leave.EACH_TIME -> CarMay.GO_ON_ONCE_UNLOCKED
            Leave.NO, Leave.ASK -> CarMay.STOP_WITH_THE_LOCK
        }
    }
}
