// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent.Started
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent.Unavailable
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.SessionTimeouts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The sensor channel's fate is reported per sensor type, so the app can tell "this car provides no gear" from "gear is
 * quiet"; and car-data liveness moves only on car data, never on pings or acknowledgements.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class SensorChannelTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private val all = SensorType.REQUEST_ORDER

    /** The events without their decision time (compared on their own in [eachEventCarriesWhenItWasDecided]). */
    private fun Rig.sensorEvents(): List<SensorChannelEvent> = timedSensorEvents().map {
        when (it) {
            is Started -> it.copy(atMs = -1)
            is Unavailable -> it.copy(atMs = -1)
        }
    }

    private fun Rig.timedSensorEvents(): List<SensorChannelEvent> = log.ofType<CarEvent.SensorChannel>().map { it.event }

    @Test
    fun eachEventCarriesWhenItWasDecided() = runTest {
        val rig = streaming(HeadUnitFaults(unansweredSensors = setOf(SensorType.GEAR)))
        advanceTimeBy(1_000)
        runCurrent()
        val askedGearBy = testScheduler.currentTime
        advanceTimeBy(SessionTimeouts().sensorStart + 100)
        runCurrent()
        val events = rig.timedSensorEvents()
        assertTrue("$events", events.all { it.atMs in 0..testScheduler.currentTime })
        assertEquals("in order of decision", events.map { it.atMs }.sorted(), events.map { it.atMs })
        val gear = events.first { it.sensorType == SensorType.GEAR }
        assertTrue("decided at the deadline, not earlier: ${gear.atMs}", gear.atMs >= SessionTimeouts().sensorStart)
        assertTrue(gear.atMs <= askedGearBy + SessionTimeouts().sensorStart)
    }

    private suspend fun TestScope.streaming(
        faults: HeadUnitFaults = HeadUnitFaults(),
        profile: HeadUnitProfile = flavor.of(HeadUnitProfile.WIDE),
        config: SessionConfig = SessionConfig(touchConvention = profile.touchConvention),
    ): Rig {
        val rig = Rig(this, profile, faults, config).start()
        withTimeout(60_000) { rig.awaitStreaming() }
        return rig
    }

    @Test
    fun everyOfferedSensorIsReportedStarted() = runTest {
        val rig = streaming()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(all.map { Started(it) }, rig.sensorEvents())
    }

    @Test
    fun aSensorTheCarDoesNotOfferIsReportedNotOffered() = runTest {
        val profile = flavor.of(HeadUnitProfile.WIDE).copy(sensors = listOf(SensorType.DRIVING_STATUS, SensorType.SPEED))
        val rig = streaming(profile = profile)
        advanceTimeBy(1_000)
        runCurrent()
        val events = rig.sensorEvents()
        for (t in listOf(SensorType.GEAR, SensorType.PARKING_BRAKE, SensorType.NIGHT_MODE)) {
            assertTrue("$t in $events", Unavailable(t, SensorUnavailableReason.NOT_OFFERED) in events)
        }
        assertTrue(Started(SensorType.SPEED) in events)
        assertTrue(Started(SensorType.GEAR) !in events)
    }

    @Test
    fun noSensorServiceAtAllReportsEverySensorNotOffered() = runTest {
        val rig = streaming(profile = flavor.of(HeadUnitProfile.WIDE).copy(sensors = emptyList()))
        runCurrent()
        assertEquals(all.map { Unavailable(it, SensorUnavailableReason.NOT_OFFERED) }, rig.sensorEvents())
    }

    @Test
    fun theSensorChannelClosedMidSessionStopsEverySensor() = runTest {
        val rig = streaming()
        advanceTimeBy(1_000)
        rig.sim.closeSensorChannel()
        advanceTimeBy(100)
        runCurrent()
        val closed = rig.sensorEvents().filterIsInstance<Unavailable>()
        assertEquals(all.map { Unavailable(it, SensorUnavailableReason.CHANNEL_CLOSED) }, closed)
        // Batches on the closed channel are not car data any more.
        val before = rig.session.carDataReceived.value
        rig.sim.sendSensors(SensorBatch(gear = listOf(1)))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(before, rig.session.carDataReceived.value)
        assertTrue(rig.log.ofType<CarEvent.Sensors>().isEmpty())
    }

    @Test
    fun aRefusedOrUnansweredSensorChannelIsReported() = runTest {
        val refused = streaming(HeadUnitFaults(refuseSensorChannel = true))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(all.map { Unavailable(it, SensorUnavailableReason.CHANNEL_REFUSED) }, refused.sensorEvents())

        val silent = streaming(HeadUnitFaults(answerSensorChannel = false))
        runCurrent()
        assertTrue(silent.sensorEvents().isEmpty())
        advanceTimeBy(SessionTimeouts().sensorStart + 100)
        runCurrent()
        assertEquals(all.map { Unavailable(it, SensorUnavailableReason.CHANNEL_UNANSWERED) }, silent.sensorEvents())
    }

    @Test
    fun aRejectedStartIsReportedWithItsStatus() = runTest {
        val rig = streaming(HeadUnitFaults(rejectSensors = setOf(SensorType.GEAR)))
        advanceTimeBy(1_000)
        runCurrent()
        val events = rig.sensorEvents()
        assertTrue("$events", Unavailable(SensorType.GEAR, SensorUnavailableReason.START_REJECTED, -1) in events)
        assertEquals(all.filter { it != SensorType.GEAR }.map { Started(it) }, events.filterIsInstance<Started>())
    }

    @Test
    fun anUnansweredStartIsReportedAfterTheDeadlineAndTheNextIsAskedFor() = runTest {
        val rig = streaming(HeadUnitFaults(unansweredSensors = setOf(SensorType.GEAR)))
        advanceTimeBy(1_000)
        runCurrent()
        val early = rig.sensorEvents()
        assertEquals(listOf(Started(SensorType.DRIVING_STATUS), Started(SensorType.SPEED)), early)
        advanceTimeBy(SessionTimeouts().sensorStart)
        runCurrent()
        val events = rig.sensorEvents()
        assertEquals(Unavailable(SensorType.GEAR, SensorUnavailableReason.START_UNANSWERED), events[2])
        assertEquals(all.drop(3).map { Started(it) }, events.drop(3))
        assertEquals(all, rig.sim.record().sensorRequests)
    }

    /** Fuel, odometer and temperature are asked for last, so a car that never answers them delays nothing else. */
    @Test
    fun fuelOdometerAndTemperatureFailingLeavesTheOthersAlone() = runTest {
        val extra = SensorType.CAR_DATA
        val rig = streaming(HeadUnitFaults(unansweredSensors = extra.take(2).toSet(), rejectSensors = setOf(extra.last())))
        advanceTimeBy(1_000)
        runCurrent()
        val needed = all - extra.toSet()
        assertEquals("all started before the first of them failed", needed.map { Started(it) }, rig.sensorEvents())
        advanceTimeBy(2 * SessionTimeouts().sensorStart + 100)
        runCurrent()
        assertEquals(
            listOf(
                Unavailable(extra[0], SensorUnavailableReason.START_UNANSWERED),
                Unavailable(extra[1], SensorUnavailableReason.START_UNANSWERED),
                Unavailable(extra[2], SensorUnavailableReason.START_REJECTED, -1),
            ),
            rig.sensorEvents().drop(needed.size),
        )
        rig.sim.sendSensors(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf(SensorBatch.GEAR_PARK), rig.log.ofType<CarEvent.Sensors>().single().batch.gear)
    }

    @Test
    fun aSensorErrorIsReportedAndCountsAsCarData() = runTest {
        val rig = streaming()
        advanceTimeBy(1_000)
        rig.sim.sendSensorError(SensorType.SPEED, errorType = 4)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(Unavailable(SensorType.SPEED, SensorUnavailableReason.ERROR_REPORTED, 4) in rig.sensorEvents())
        assertEquals(1L, rig.session.carDataReceived.value)
    }

    @Test
    fun linkLivenessTicksOnPingsWhileCarDataLivenessIsSilent() = runTest {
        val profile = flavor.of(HeadUnitProfile.WIDE)
        val rig = streaming(
            config = SessionConfig(
                touchConvention = profile.touchConvention,
                timeouts = SessionTimeouts.withLivenessKeepalive()
            )
        )
        advanceTimeBy(1_000)
        runCurrent()
        val linkBefore = rig.session.messagesReceived.value
        assertEquals("sensor-start answers are not car data", 0L, rig.session.carDataReceived.value)
        advanceTimeBy(10_000)
        runCurrent()
        val linkAfter = rig.session.messagesReceived.value
        assertTrue("pings answered: $linkBefore -> $linkAfter", linkAfter - linkBefore >= 10)
        assertEquals("no car data, however many pings", 0L, rig.session.carDataReceived.value)

        rig.sim.sendSensors(SensorBatch(speedE3 = listOf(12_000)))
        rig.sim.sendSensors(SensorBatch(gear = listOf(3)))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2L, rig.session.carDataReceived.value)
    }
}
