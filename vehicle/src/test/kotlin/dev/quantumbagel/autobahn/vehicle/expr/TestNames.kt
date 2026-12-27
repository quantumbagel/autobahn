// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

/**
 * The reading names the ported expression tests were written against (the earlier project's catalog). The language itself
 * is independent of them: production names come from the signal registry ([ExprNames.of]).
 */
object TestNames {
    val READINGS: List<ExprNames.Reading> = listOf(
        ExprNames.Reading("speed", ExprType.Quantity(Dimension.SPEED), "the car's speed"),
        ExprNames.Reading("fuel_level", ExprType.Quantity(Dimension.PERCENT), "fuel left, 0 to 100 %"),
        ExprNames.Reading("fuel_range", ExprType.Quantity(Dimension.DISTANCE), "how far the car can go"),
        ExprNames.Reading("fuel_low", ExprType.Flag, "low-fuel warning"),
        ExprNames.Reading("gear", ExprType.Gear, "the gear"),
        ExprNames.Reading("parking_brake", ExprType.Flag, "the parking brake is on"),
        ExprNames.Reading("night", ExprType.Flag, "night mode"),
        ExprNames.Reading("trip_minutes", ExprType.Quantity(Dimension.DURATION), "minutes since the car connected"),
        ExprNames.Reading("trip_km", ExprType.Quantity(Dimension.DISTANCE), "distance driven this trip"),
        ExprNames.Reading("is_parked", ExprType.Flag, "verified Park"),
        ExprNames.Reading("rpm", ExprType.Quantity(Dimension.NONE), "engine revolutions per minute"),
        ExprNames.Reading("odometer", ExprType.Quantity(Dimension.DISTANCE), "odometer"),
        ExprNames.Reading("outside_temp", ExprType.Quantity(Dimension.TEMPERATURE), "outside temperature"),
        ExprNames.Reading("coolant_temp", ExprType.Quantity(Dimension.TEMPERATURE), "coolant temperature"),
        ExprNames.Reading("battery_voltage", ExprType.Quantity(Dimension.NONE), "battery voltage"),
    )

    fun reading(name: String): ExprNames.Reading? = READINGS.firstOrNull { it.name == name }
}

fun testNames(constants: List<ExprConstant> = emptyList()): ExprNames = ExprNames(TestNames.READINGS, constants)
