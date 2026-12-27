// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.GearExplanation
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossDetail
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossReason

/**
 * What the car is (or is not) telling Autobahn about itself, from `:vehicle`'s [GearExplanation]: the sensor channel
 * lost and why, whether movement can be seen at all, and how long the car has been quiet. The UI words each line from
 * string resources; the order is most important first.
 */
sealed interface CarDataLine {
    /**
     * The sensor channel is gone ([GearExplanation.sensorsLost]): the car's movement cannot be seen. [sentence] is
     * `:vehicle`'s [GearExplanation.lossSentence] (the finer [detail] when the car's link gave one).
     */
    data class SensorsLost(
        val reason: SensorLossReason,
        val detail: SensorLossDetail? = null,
        val sentence: String = detail?.sentence ?: reason.sentence,
    ) : CarDataLine

    /**
     * A held Park ended because movement stopped being visible mid-hold ([GearHoldCode.NOT_HELD_MOVEMENT_LOST]), or the
     * car's speed and driving status stopped arriving for longer than its limit
     * ([GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE]), or movement is visible again but the car has not reported its gear
     * since ([GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED]). [sentence] is `:vehicle`'s [GearExplanation.sentence].
     */
    data class HoldEnded(val code: GearHoldCode, val sentence: String) : CarDataLine {
        val movementLost: Boolean get() = code == GearHoldCode.NOT_HELD_MOVEMENT_LOST
    }

    /** Neither speed nor driving status was offered or sent ([GearExplanation.movementObservable] false). */
    data object MovementNotObservable : CarDataLine

    /** The sensor channel has delivered nothing in this connection ([GearExplanation.noCarDataYet]). */
    data object NoDataYet : CarDataLine

    /**
     * Park is kept and the car has sent nothing for [ageMs] ([GearExplanation.carDataQuiet]); only a per-car limit
     * above 30 s allows it.
     */
    data class Quiet(val ageMs: Long) : CarDataLine

    /** The car's latest data arrived [ageMs] ago ([GearExplanation.carDataAgeMs]). */
    data class LastData(val ageMs: Long) : CarDataLine
}

object CarDataPresenter {
    /** Every line for a connected car, most important first. A lost channel says only that: nothing else counts. */
    fun lines(g: GearExplanation): List<CarDataLine> = buildList {
        g.sensorsLost?.let {
            add(CarDataLine.SensorsLost(it, g.sensorsLostDetail, g.lossSentence ?: it.sentence))
            return@buildList
        }
        if (g.hold in HOLD_ENDED) add(CarDataLine.HoldEnded(g.hold, g.sentence))
        if (!g.movementObservable && g.hold != GearHoldCode.NOT_HELD_MOVEMENT_LOST) {
            add(CarDataLine.MovementNotObservable)
        }
        val age = g.carDataAgeMs
        when {
            g.carDataQuiet && age != null && !g.noCarDataYet -> add(CarDataLine.Quiet(age))
            g.noCarDataYet -> add(CarDataLine.NoDataYet)
            age != null -> add(CarDataLine.LastData(age))
        }
    }

    /** The one line worth a small tile's space: a problem, never the routine "last data N s ago". */
    fun headline(g: GearExplanation): CarDataLine? = lines(g).firstOrNull { it !is CarDataLine.LastData }

    private val HOLD_ENDED = setOf(
        GearHoldCode.NOT_HELD_MOVEMENT_LOST,
        GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE,
        GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED,
    )
}
