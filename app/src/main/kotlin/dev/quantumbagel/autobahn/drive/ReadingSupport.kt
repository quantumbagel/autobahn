// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.StandardSignals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason

/**
 * Whether a car reading can arrive here, said before a person turns on a rule that waits for it. An extension's own
 * signal is the extension's to know about.
 */
class ReadingSupport(
    private val registry: SignalRegistry,
    private val view: () -> VehicleView,
    private val text: (id: Int, args: List<Any>) -> String,
) {
    private val words = RuleWords(registry)

    fun check(id: SignalId): ActionCheck {
        if (id in NEVER) return ActionCheck.Refused(text(R.string.reading_never, listOf(words.signal(id.value))))
        if (id !in OPTIONAL) return ActionCheck.Fine
        val now = view()
        val missing = (now.signals.reading(id).value as? SignalValue.Unknown)?.reason == UnknownReason.NOT_REPORTED
        return when {
            now.link is LinkState.Connected && missing ->
                ActionCheck.Note(text(R.string.reading_not_this_car, listOf(words.signal(id.value))))

            now.signals.reading(id).isUsable -> ActionCheck.Fine
            else -> ActionCheck.Note(text(R.string.reading_not_every_car, listOf(words.signal(id.value))))
        }
    }

    companion object {
        /** Known by name, but no car's message carries them to Autobahn. */
        val NEVER: Set<SignalId> = setOf(Signals.IGNITION, Signals.FUEL_RANGE, Signals.BATTERY_LEVEL)

        /** Every car has a speed; the rest depends on the car. */
        private val OPTIONAL: Set<SignalId> =
            StandardSignals.descriptors.mapTo(HashSet()) { it.id } - NEVER - Signals.SPEED
    }
}
