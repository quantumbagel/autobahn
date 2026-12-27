// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalReading
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import java.util.Locale

/** The car link as the vehicle tile words it. */
enum class CarConnection { NONE, CONNECTED, LOST }

/** A value ready to show: a number with its unit, a gear, on/off, or explicitly unknown (never a number). */
sealed interface ShownValue {
    data class Number(val text: String, val unit: String?) : ShownValue

    data class Gear(val position: GearPosition) : ShownValue

    data class Flag(val on: Boolean) : ShownValue

    data class Unknown(val reason: UnknownReason) : ShownValue
}

/** One reading line: label, value, where it came from and how old it is. */
data class ReadingLine(
    val id: SignalId,
    val label: String,
    val value: ShownValue,
    val provider: String?,
    val simulated: Boolean,
    val ageMs: Long?,
)

/**
 * The tile's gear detail, from `:vehicle`'s [dev.quantumbagel.autobahn.vehicle.policy.GearExplanation]: why Park is or
 * is not being kept, how this car's gear delivery was decided, and the last gear reported and its age. Null with no car.
 */
data class GearDetail(
    val sentence: String,
    val deliverySentence: String,
    val lastReport: GearPosition?,
    val lastReportAgeMs: Long?,
    val held: Boolean,
    /** What the car is (not) telling Autobahn, most important first; empty unless a car is connected. */
    val carData: List<CarDataLine> = emptyList(),
) {
    /** The line a small tile shows: a lost sensor channel, invisible movement or a quiet car; null when all is well. */
    val carDataHeadline: CarDataLine? get() = carData.firstOrNull { it !is CarDataLine.LastData }
}

/**
 * What the vehicle tile shows, built from one consistent `:vehicle` view. [secondary] starts with the gear; fuel and
 * the outside temperature follow only while the car sends them, so a car without them keeps the tile it had.
 */
data class VehicleTileModel(
    val connection: CarConnection,
    val simulatedSession: Boolean,
    val primary: ReadingLine,
    val secondary: List<ReadingLine>,
    val decisionSummary: String,
    val restricted: Boolean,
    val gear: GearDetail? = null,
    /** The car's own low-fuel warning is on. */
    val lowFuel: Boolean = false,
) {
    companion object {
        /** Readings shown after the gear when the car has them. */
        private val WHEN_SENT = listOf(Signals.FUEL_LEVEL, Signals.OUTSIDE_TEMP)

        /** The config key that names the reading shown large, any registered signal. */
        const val READING: String = "reading"

        /** The reading shown large when nothing or an unknown signal is chosen. */
        val DEFAULT_PRIMARY: SignalId = Signals.SPEED

        /** The signals worth a window of their own, in the registry's order: not what only says how to draw or warn. */
        fun readings(registry: SignalRegistry): List<SignalDescriptor> = registry.all.filter { it.id !in NOT_READINGS }

        private val NOT_READINGS = setOf(Signals.DRIVING_RESTRICTED, Signals.NIGHT, Signals.IGNITION, Signals.FUEL_LOW)

        fun from(
            view: VehicleView,
            simulatedSession: Boolean,
            primary: SignalId = DEFAULT_PRIMARY,
            units: Units = Units(UnitSystem.METRIC, Locale.getDefault()),
        ): VehicleTileModel {
            val id = if (view.signals.registry[primary] != null) primary else DEFAULT_PRIMARY
            val lowFuel = view.signals.reading(Signals.FUEL_LOW).flag == true
            val sent = WHEN_SENT.filter { view.signals.reading(it).isUsable }
            // The warning alone still deserves its line when the car gives no level with it.
            val warning = listOf(Signals.FUEL_LOW).filter { lowFuel && Signals.FUEL_LEVEL !in sent }
            val secondaryIds = (listOf(Signals.GEAR) + warning + sent).filter { it != id }
            val connection = when (view.link) {
                LinkState.NoCar -> CarConnection.NONE
                is LinkState.Connected -> CarConnection.CONNECTED
                is LinkState.Lost -> CarConnection.LOST
            }
            val g = view.gear
            return VehicleTileModel(
                connection = connection,
                simulatedSession = simulatedSession,
                primary = line(view, id, units),
                secondary = secondaryIds.map { line(view, it, units) },
                decisionSummary = view.decision.summary,
                restricted = view.decision.restricted,
                lowFuel = lowFuel,
                gear = if (connection == CarConnection.NONE) null else
                    GearDetail(
                        g.sentence, g.deliverySentence, g.lastReport, g.lastReportAgeMs, g.held,
                        // A dropped link resets what the car declared: "link lost" already says it all then.
                        carData = if (connection == CarConnection.CONNECTED) CarDataPresenter.lines(g) else emptyList(),
                    ),
            )
        }

        internal fun line(view: VehicleView, id: SignalId, units: Units): ReadingLine {
            val reading = view.signals.reading(id)
            return ReadingLine(
                id = id,
                label = view.signals.registry[id]?.label ?: id.value,
                value = shown(reading, units),
                provider = reading.source?.provider,
                simulated = reading.source?.simulated == true,
                ageMs = reading.ageMs,
            )
        }

        private fun shown(reading: SignalReading, units: Units): ShownValue {
            // A stale, missing or future sample is already Unknown in the reading; keep the store's reason.
            if (reading.freshness != Freshness.FRESH && reading.value !is SignalValue.Unknown) {
                return ShownValue.Unknown(UnknownReason.STALE)
            }
            return when (val v = reading.value) {
                is SignalValue.Numeric -> (v.unit ?: reading.unit).let { unit ->
                    ShownValue.Number(units.number(v.amount, unit), unit?.let(units::symbol))
                }

                is SignalValue.Gear -> ShownValue.Gear(v.position)
                is SignalValue.Flag -> ShownValue.Flag(v.on)
                is SignalValue.Unknown -> ShownValue.Unknown(v.reason)
            }
        }

        /** Whole numbers plain, others to one decimal, in the user's locale. */
        fun formatAmount(amount: Double, locale: Locale = Locale.getDefault()): String =
            Units.format(amount, 1, locale)
    }
}
