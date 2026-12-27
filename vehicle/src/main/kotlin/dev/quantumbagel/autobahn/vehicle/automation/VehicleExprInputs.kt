// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.expr.Dimension
import dev.quantumbagel.autobahn.vehicle.expr.ExprInputs
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprValue
import dev.quantumbagel.autobahn.vehicle.expr.Provenance
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue

/**
 * Reads the expression language's names from one [VehicleView]: every registered signal by its expression name, and
 * `is_parked`. Anything not fresh and known is unknown *with the reason in words* (`speed is too old, last seen 4.2 s
 * ago`), never a number.
 *
 * Expressions are for conditions and tiles, not safety gates: when a signal has several sources this reads the best
 * one (usable, then trusted, then newest). What may run in Park is decided by the driving policy alone.
 */
class VehicleExprInputs(private val view: VehicleView) : ExprInputs {
    override fun read(name: String): ExprValue {
        if (name == ExprNames.IS_PARKED.name) return ExprValue.Flag(view.decision is DrivingDecision.VerifiedPark)
        val descriptor = view.signals.registry.byExprName(name) ?: return ExprValue.Unknown("there's no reading called $name")
        val reading = view.signals.reading(descriptor.id)
        val provenance = if (reading.source?.simulated == true) Provenance.SIMULATED else Provenance.NONE
        return when (val v = reading.value) {
            is SignalValue.Numeric -> {
                val unit = v.unit?.let { ExprNames.exprUnitOf(it) }
                ExprValue.Quantity(unit?.toBase(v.amount) ?: v.amount, unit?.dimension ?: Dimension.NONE, provenance)
            }

            is SignalValue.Gear -> ExprValue.Gear(v.position, provenance)
            is SignalValue.Flag -> ExprValue.Flag(v.on, provenance)
            is SignalValue.Unknown -> ExprValue.Unknown(reading.describe(), provenance)
        }
    }
}
