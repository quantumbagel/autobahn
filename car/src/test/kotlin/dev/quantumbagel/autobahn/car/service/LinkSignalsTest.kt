// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkSignalsTest {
    private fun speed(kmhE3: Int) = SensorBatch(speedE3 = listOf(kmhE3))

    @Test
    fun sensorBatchesAreRoutedInOrderAndOtherEventsAreNot() = runTest(UnconfinedTestDispatcher()) {
        val signals = LinkSignals()
        val seen = ArrayList<SensorBatch>()
        backgroundScope.launch { signals.sensors.collect { seen += it } }

        val park = SensorBatch(gear = listOf(SensorBatch.GEAR_PARK), parkingBrake = listOf(true))
        val drive =
            SensorBatch(gear = listOf(SensorBatch.GEAR_DRIVE), speedE3 = listOf(13_889), drivingStatus = listOf(31))
        assertTrue(signals.onEvent(CarEvent.Sensors(park)))
        assertTrue(signals.onEvent(CarEvent.Sensors(drive)))
        assertFalse(signals.onEvent(CarEvent.VideoFocusLost))
        assertFalse(signals.onEvent(CarEvent.Ended(Diagnosis(DiagnosisCode.DETACHED, SessionStage.STREAMING))))
        assertFalse(signals.onEvent(CarEvent.InputBound(listOf(4))))

        assertEquals(listOf(park, drive), seen)
    }

    @Test
    fun aLateSubscriberGetsNothingOlderThanItsSubscription() = runTest(UnconfinedTestDispatcher()) {
        val signals = LinkSignals()
        signals.onEvent(CarEvent.Sensors(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK))))
        signals.onHeard(7)

        val sensors = ArrayList<SensorBatch>()
        val heard = ArrayList<Long>()
        backgroundScope.launch { signals.sensors.collect { sensors += it } }
        backgroundScope.launch { signals.heard.collect { heard += it } }
        assertEquals("no replayed batch", emptyList<SensorBatch>(), sensors)
        assertEquals("no replayed heartbeat", emptyList<Long>(), heard)

        signals.onEvent(CarEvent.Sensors(speed(1_000)))
        signals.onHeard(8)
        assertEquals(listOf(speed(1_000)), sensors)
        assertEquals(listOf(8L), heard)
    }

    @Test
    fun aSlowCollectorSkipsToRecentBatchesAndNeverBlocksTheLink() = runTest {
        val signals = LinkSignals()
        val seen = ArrayList<Int>()
        backgroundScope.launch { signals.sensors.collect { seen += it.speedE3.single(); delay(1_000) } }
        runCurrent()

        // 200 batches while the collector has not run: emitting never suspends or fails.
        repeat(200) { assertTrue(signals.onEvent(CarEvent.Sensors(speed(it + 1)))) }
        advanceTimeBy(100_000)
        runCurrent()

        assertEquals("the newest batch arrives", 200, seen.last())
        assertEquals("in order, without repeats", seen.sorted().distinct(), seen)
        assertTrue(
            "the oldest were dropped, not the newest: ${seen.size} seen, first ${seen.first()}",
            seen.first() > 100
        )
    }

    @Test
    fun heardFiresForEveryMessageCountWhenTheCollectorKeepsUp() = runTest(UnconfinedTestDispatcher()) {
        val signals = LinkSignals()
        val heard = ArrayList<Long>()
        backgroundScope.launch { signals.heard.collect { heard += it } }
        (1L..25L).forEach { signals.onHeard(it) }
        assertEquals((1L..25L).toList(), heard)
    }

    @Test
    fun heardIsConflatedForACollectorThatIsBehind() = runTest {
        val signals = LinkSignals()
        val heard = ArrayList<Long>()
        backgroundScope.launch { signals.heard.collect { heard += it } }
        runCurrent()
        (1L..500L).forEach { signals.onHeard(it) }
        runCurrent()
        assertEquals("the newest count is never lost", 500L, heard.last())
        assertTrue("older ones were conflated: ${heard.size}", heard.size < 5)
    }

    @Test
    fun sensorChannelEventsAreRoutedAndTheStatusLastsOneSession() = runTest(UnconfinedTestDispatcher()) {
        val signals = LinkSignals()
        val seen = ArrayList<SensorChannelEvent>()
        backgroundScope.launch { signals.sensorChannel.collect { seen += it } }

        val gearMissing = SensorChannelEvent.Unavailable(SensorType.GEAR, SensorUnavailableReason.NOT_OFFERED)
        val speed = SensorChannelEvent.Started(SensorType.SPEED)
        val speedClosed = SensorChannelEvent.Unavailable(SensorType.SPEED, SensorUnavailableReason.CHANNEL_CLOSED)
        assertFalse(signals.onEvent(CarEvent.ServicesDiscovered(ServiceDiscoveryResponse(emptyList()))))
        assertTrue(signals.onEvent(CarEvent.SensorChannel(gearMissing)))
        assertTrue(signals.onEvent(CarEvent.SensorChannel(speed)))
        assertEquals(mapOf(SensorType.GEAR to gearMissing, SensorType.SPEED to speed), signals.sensorStatus.value)
        assertTrue(signals.onEvent(CarEvent.SensorChannel(speedClosed)))
        assertEquals(speedClosed, signals.sensorStatus.value[SensorType.SPEED])
        assertEquals(listOf(gearMissing, speed, speedClosed), seen)

        signals.onEvent(CarEvent.Ended(Diagnosis(DiagnosisCode.DETACHED, SessionStage.STREAMING)))
        assertEquals("nothing known without a session", emptyMap<Int, SensorChannelEvent>(), signals.sensorStatus.value)
        signals.onEvent(CarEvent.SensorChannel(speed))
        signals.onEvent(CarEvent.ServicesDiscovered(ServiceDiscoveryResponse(emptyList())))
        assertEquals("a new session starts empty", emptyMap<Int, SensorChannelEvent>(), signals.sensorStatus.value)
    }

    @Test
    fun carDataLivenessIsSeparateFromLinkLiveness() = runTest(UnconfinedTestDispatcher()) {
        val signals = LinkSignals()
        val heard = ArrayList<Long>()
        val carData = ArrayList<Long>()
        backgroundScope.launch { signals.heard.collect { heard += it } }
        backgroundScope.launch { signals.carDataHeard.collect { carData += it } }
        (1L..10L).forEach { signals.onHeard(it) }
        assertEquals(emptyList<Long>(), carData)
        signals.onCarData(1)
        assertEquals(listOf(1L), carData)
        assertEquals((1L..10L).toList(), heard)
    }

    @Test
    fun livenessFollowsTheCurrentSessionAndForgetsThePreviousOne() = runTest(UnconfinedTestDispatcher()) {
        val signals = LinkSignals()
        val heard = ArrayList<Long>()
        backgroundScope.launch { signals.heard.collect { heard += it } }

        val current = MutableStateFlow<Flow<Long>?>(null)
        backgroundScope.launch { signals.followLiveness(current) }

        val a = MutableStateFlow(0L)
        current.value = a
        a.value = 1
        a.value = 2
        assertEquals("a session's own count, starting from what it already has", listOf(0L, 1L, 2L), heard)

        val b = MutableStateFlow(0L)
        current.value = b
        a.value = 3 // the old session is gone: this must not be heard
        b.value = 1
        assertEquals(listOf(0L, 1L, 2L, 0L, 1L), heard)

        current.value = null
        b.value = 2
        assertEquals("no session, nothing heard", listOf(0L, 1L, 2L, 0L, 1L), heard)
    }
}
