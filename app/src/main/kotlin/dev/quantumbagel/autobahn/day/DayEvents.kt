// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayCall
import dev.quantumbagel.autobahn.assistant.day.DayEvent
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.automation.TriggerWatch
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Brings the reminders that wait for the car: when it parks, drives off, connects or goes. With `:vehicle`'s own triggers, so that "when I
 * park" means here what it means to an automation. The car is looked at only while there is one and a reminder waits for it.
 */
internal class DayEvents(
    private val book: DayBook,
    private val monitor: DrivingMonitor,
    private val io: CoroutineDispatcher,
    /** False while a simulated drive must do nothing for real, as for automations. */
    private val live: () -> Boolean,
    private val tell: suspend (List<DayCall>) -> Unit,
) {
    /** Runs until it is cancelled, on the monitor's dispatcher. */
    suspend fun follow() {
        // Asked for before the app was started, perhaps by the car itself: its connecting is what they wait for.
        val watch = TriggerWatch(monitor, before = withContext(io) { book.waiting() }.keys)
        while (true) {
            val waiting = book.waiting()
            val session = monitor.linkState.sessionId
            if (live()) {
                val came = watch.look(waiting.mapValues { trigger(it.value) })
                if (came.isNotEmpty()) {
                    tell(withContext(io) { book.came(came) })
                    continue
                }
            }
            // Without a car nothing can come, and with nothing to wait for nothing is looked at.
            val change = combine(book.state, monitor.decision) { _, _ -> book.waiting() != waiting || monitor.linkState.sessionId != session }
            if (session != null && waiting.isNotEmpty()) withTimeoutOrNull(LOOK_MS) { change.first { it } } else change.first { it }
        }
    }

    private fun trigger(event: DayEvent): Trigger = when (event) {
        DayEvent.PARKED -> Trigger.BecameParked()
        DayEvent.STARTED_DRIVING -> Trigger.StartedDriving()
        DayEvent.GOT_IN -> Trigger.CarConnected
        DayEvent.TRIP_ENDED -> Trigger.CarDisconnected
    }

    private companion object {
        /** Park has to hold for a second, which takes two looks. */
        const val LOOK_MS = 500L
    }
}
