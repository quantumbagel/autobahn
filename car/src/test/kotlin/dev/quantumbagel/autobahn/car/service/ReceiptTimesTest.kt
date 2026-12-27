// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.session.CarEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The receipt times [LinkSignals] exposes are the session's, carried through, never the collector's
 * own processing time; a conflated or dropped intermediate value never makes them go backwards.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptTimesTest {
    @Test
    fun aCollectorBlockedFiveSecondsSeesTheTrueLatestReceiptTime() = runTest {
        val signals = LinkSignals()
        val seen = ArrayList<Pair<Long, Long>>() // (value, the collector's own time when it got it)
        var blocked = false
        backgroundScope.launch {
            signals.lastHeardAtMs.collect { v ->
                if (v == null) return@collect
                seen += v to testScheduler.currentTime
                // Busy for 5 s from the middle of the run until after its last message.
                if (!blocked && v >= 5_000) {
                    blocked = true
                    delay(5_000)
                }
            }
        }
        runCurrent()
        // 100 messages over 10 s, each reported with the time the reader stamped on it.
        val stamps = ArrayList<Long>()
        repeat(100) { i ->
            val at = testScheduler.currentTime
            stamps += at
            signals.onMessageReceivedAt(i + 1L, at)
            signals.onCarDataAt(i + 1L, at)
            advanceTimeBy(100)
        }
        runCurrent()
        val last = stamps.last()
        val (value, processedAt) = seen.last()
        assertEquals("the latest receipt time, after the collector was blocked", last, value)
        assertTrue("processed after the last message ($processedAt), so not its own time", processedAt > last)
        assertNotEquals("not the collector's own processing time", processedAt, value)
        assertTrue("intermediates were conflated while it was blocked: ${seen.size}", seen.size < 100)
        assertEquals("never backwards", seen.map { it.first }.sorted().distinct(), seen.map { it.first })
        assertEquals(last, signals.lastCarDataAtMs.value)
    }

    @Test
    fun anOlderTimeNeverReplacesANewerOne() = runTest {
        val signals = LinkSignals()
        signals.onMessageReceivedAt(5, 9_000)
        signals.onMessageReceivedAt(6, 8_000) // a late report of an older message
        assertEquals(9_000L, signals.lastHeardAtMs.value)
        signals.onCarDataAt(1, 4_000)
        signals.onCarDataAt(2, 3_999)
        assertEquals(4_000L, signals.lastCarDataAtMs.value)
    }

    @Test
    fun timedSensorsCarryTheSessionsReceiptTimeToASlowCollector() = runTest {
        val signals = LinkSignals()
        val got = ArrayList<Pair<TimedSensorBatch, Long>>()
        backgroundScope.launch {
            signals.timedSensors.collect {
                got += it to testScheduler.currentTime
                delay(1_000)
            }
        }
        runCurrent()
        repeat(10) { i ->
            signals.onEvent(CarEvent.Sensors(SensorBatch(speedE3 = listOf(i)), receivedAtMs = i * 100L))
            advanceTimeBy(100)
        }
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(10, got.size)
        assertEquals((0 until 10).map { it * 100L }, got.map { it.first.receivedAtMs })
        assertTrue("processed late, stamped at receipt", got.last().second > got.last().first.receivedAtMs + 5_000)
    }
}
