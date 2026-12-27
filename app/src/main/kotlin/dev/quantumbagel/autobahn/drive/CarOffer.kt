// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason

/** One kind of data and whether the connected car gives it, for the car's details. */
data class CarOffer(@param:StringRes val label: Int, @param:StringRes val state: Int, val available: Boolean) {
    companion object {
        /** Everything Autobahn asks for, in the order it asks, from the session's latest word on each. */
        fun of(status: Map<Int, SensorChannelEvent>): List<CarOffer> = SensorType.REQUEST_ORDER.map { type ->
            val event = status[type]
            CarOffer(label(type), state(event), event is SensorChannelEvent.Started)
        }

        private fun label(type: Int): Int = when (type) {
            SensorType.DRIVING_STATUS -> R.string.car_offer_moving
            SensorType.SPEED -> R.string.signal_speed
            SensorType.GEAR -> R.string.signal_gear
            SensorType.PARKING_BRAKE -> R.string.signal_parking_brake
            SensorType.NIGHT_MODE -> R.string.car_offer_night
            SensorType.FUEL -> R.string.signal_fuel_level
            SensorType.ODOMETER -> R.string.trip_odometer
            SensorType.ENVIRONMENT -> R.string.car_offer_outside
            else -> R.string.value_unknown
        }

        private fun state(event: SensorChannelEvent?): Int = when (event) {
            is SensorChannelEvent.Started -> R.string.car_offer_yes
            null -> R.string.car_offer_asking
            is SensorChannelEvent.Unavailable -> when (event.reason) {
                SensorUnavailableReason.NOT_OFFERED -> R.string.car_offer_no
                SensorUnavailableReason.START_REJECTED -> R.string.car_offer_refused
                SensorUnavailableReason.START_UNANSWERED -> R.string.car_offer_silent
                else -> R.string.car_offer_stopped
            }
        }
    }
}
