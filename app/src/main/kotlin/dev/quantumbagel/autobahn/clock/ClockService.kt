// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.clock

import dev.quantumbagel.autobahn.app.kept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.home.OptionalService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the clock tile shows. [dayPeriod] is the AM/PM marker, null on a 24-hour clock. */
data class ClockReading(val time: String, val dayPeriod: String?, val date: String, val minute: Int)

/**
 * How the clock reads in one locale. [use24Hour] comes from the system setting; [datePattern] is the locale's best
 * pattern for weekday, day and month (Android's `DateFormat.getBestDateTimePattern`), passed in so this stays testable.
 */
class ClockFormat(
    val use24Hour: Boolean,
    val locale: Locale,
    val zone: ZoneId,
    datePattern: String = "EEEE d MMMM",
) {
    private val time = DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm", locale)
    private val period = DateTimeFormatter.ofPattern("a", locale)
    private val date = DateTimeFormatter.ofPattern(datePattern, locale)

    fun read(epochMillis: Long): ClockReading {
        val at = Instant.ofEpochMilli(epochMillis).atZone(zone)
        return ClockReading(
            time = time.format(at),
            dayPeriod = if (use24Hour) null else period.format(at),
            date = date.format(at),
            minute = at.minute,
        )
    }

    companion object {
        /** Milliseconds from [epochMillis] to the start of the next minute (never zero, so a tick always advances). */
        fun millisToNextMinute(epochMillis: Long): Long = MINUTE - Math.floorMod(epochMillis, MINUTE)

        private const val MINUTE = 60_000L
    }
}

/**
 * The time the clock tile shows, updated at each minute boundary from an injected [Clock] while [reading] is collected
 * (a clock tile is drawn in a started activity or on the car); with nobody watching nothing ticks, and the first
 * collector gets a fresh reading at once. The first reading is computed on construction so the tile never draws empty
 * and then shifts. [format] is asked again on every tick and on [refresh] (e.g. when the activity resumes after the
 * user switched 12/24 h).
 */
class ClockService(
    private val clock: Clock,
    private val format: () -> ClockFormat,
) : OptionalService {
    private val state = MutableStateFlow(format().read(clock.nowMillis()))
    private var job: Job? = null

    val reading: StateFlow<ClockReading> = state.asStateFlow()

    fun refresh() {
        state.value = format().read(clock.nowMillis())
    }

    override fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launchKept {
            state.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                if (!watched) return@collectLatest
                while (true) {
                    kept { refresh() }
                    delay(ClockFormat.millisToNextMinute(clock.nowMillis()))
                }
            }
        }
    }
}
