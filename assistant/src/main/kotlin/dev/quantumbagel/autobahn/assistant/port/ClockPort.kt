// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId

/** What is known after the phone's clock app was asked for something. */
sealed interface ClockAnswer {
    /** The phone's next alarm is the one that was asked for. */
    data object Set : ClockAnswer

    /** It was handed over, and nothing says whether it was set. */
    data object HandedOver : ClockAnswer

    /** It didn't get there. [reason] is a sentence. */
    data class No(val reason: String) : ClockAnswer
}

/** The phone's own clock app, whose the timers and alarms are. It can only be asked for new ones. */
interface ClockPort {
    val zone: ZoneId

    suspend fun timer(seconds: Int, name: String?): ClockAnswer

    /** At the next [at] that comes, or at each on [days]. */
    suspend fun alarm(at: LocalTime, days: List<DayOfWeek>, name: String?): ClockAnswer
}
