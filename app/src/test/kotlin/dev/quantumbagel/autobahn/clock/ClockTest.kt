// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.clock

import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

class ClockTest {
    private val zone = ZoneOffset.UTC

    private fun at(hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(2026, 12, 17, hour, minute, second).toInstant(zone).toEpochMilli()

    @Test
    fun respectsTwelveAndTwentyFourHourClocks() {
        val t = at(14, 5)
        assertEquals(
            ClockReading("14:05", null, "Thursday 17 December", minute = 5),
            ClockFormat(use24Hour = true, Locale.UK, zone).read(t),
        )
        val us = ClockFormat(use24Hour = false, Locale.US, zone, datePattern = "EEEE, MMMM d").read(t)
        assertEquals("2:05", us.time)
        assertEquals("PM", us.dayPeriod)
        assertEquals(5, us.minute)
        assertEquals("Thursday, December 17", us.date)
    }

    @Test
    fun theNextTickIsAtTheStartOfTheNextMinute() {
        assertEquals(30_000L, ClockFormat.millisToNextMinute(at(9, 0, 30)))
        assertEquals(60_000L, ClockFormat.millisToNextMinute(at(9, 0)))
        assertEquals(1L, ClockFormat.millisToNextMinute(at(9, 1) - 1))
    }

    @Test
    fun theServiceUpdatesExactlyAtEachMinuteOnAnInjectedClock() = runTest {
        val start = at(13, 59, 30)
        val clock = Clock { start + testScheduler.currentTime }
        val service = ClockService(clock) { ClockFormat(true, Locale.UK, zone) }
        assertEquals("13:59", service.reading.value.time)

        service.start(backgroundScope)
        // A clock tile on screen watches the reading; with nobody watching nothing ticks (TickerGatingTest).
        backgroundScope.launch { service.reading.collect {} }
        runCurrent()
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals("13:59", service.reading.value.time)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("14:00", service.reading.value.time)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("14:01", service.reading.value.time)
    }
}
