// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import java.time.LocalDateTime

/**
 * What a rule may ask about besides the car. Injected, because `:vehicle` has no wall clock and sees no Android.
 *
 * @param now the local date and time, or null where there is none (replays): then no time of day ever comes.
 * @param dark whether it is dark where the person is, as far as the phone knows; the car's own night setting comes
 *   first while it sends one.
 */
data class Surroundings(val now: LocalDateTime? = null, val dark: Boolean? = null) {
    companion object {
        val UNKNOWN = Surroundings()
    }
}
