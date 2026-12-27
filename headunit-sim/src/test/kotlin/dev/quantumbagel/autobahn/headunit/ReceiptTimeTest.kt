// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.session.CarEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
 * Times are taken when the session's reader receives a message, not when a consumer gets to it. The
 * app's event collector is blocked for 5 s while the car sends 100 sensor batches over 10 s of virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ReceiptTimeTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    @Test
    fun aBlockedConsumerSeesEachBatchWithItsOwnReceiptTime() = runTest {
        var blocked = true
        val rig = Rig(this, flavor.profile).start(react = { e -> if (e is CarEvent.Sensors && blocked) { blocked = false; delay(5_000) } })
        withTimeout(60_000) { rig.awaitStreaming() }
        val sentAt = ArrayList<Long>()
        backgroundScope.launch {
            repeat(100) { i ->
                sentAt += testScheduler.currentTime
                rig.sim.sendSensors(SensorBatch(speedE3 = listOf(i)))
                delay(100)
            }
        }
        advanceTimeBy(2_000)
        runCurrent()
        // Still blocked: the session's own receipt times are current all the same.
        assertEquals(sentAt.last(), rig.session.lastCarDataAtMs.value)
        assertTrue(rig.session.lastReceivedAtMs.value!! >= sentAt.last())
        advanceTimeBy(9_000)
        runCurrent()
        val batches = rig.log.ofType<CarEvent.Sensors>()
        assertEquals(100, batches.size)
        assertEquals("each batch carries its own receipt time", sentAt, batches.map { it.receivedAtMs })
        assertEquals((0 until 100).toList(), batches.map { it.batch.speedE3.single() })
        assertEquals(sentAt.last(), rig.session.lastCarDataAtMs.value)
        assertEquals(100L, rig.session.carDataReceived.value)
    }

    @Test
    fun receiptTimesNeverGoBackwards() = runTest {
        val rig = Rig(this, flavor.profile).start()
        withTimeout(60_000) { rig.awaitStreaming() }
        val seen = ArrayList<Long?>()
        backgroundScope.launch { rig.session.lastReceivedAtMs.collect { seen += it; delay(700) } }
        repeat(50) {
            rig.sim.sendSensors(SensorBatch(gear = listOf(it % 3)))
            advanceTimeBy(37)
        }
        advanceTimeBy(5_000)
        runCurrent()
        val times = seen.filterNotNull()
        assertEquals("never backwards, never repeated", times.distinct().sorted(), times)
        assertEquals(rig.session.lastReceivedAtMs.value, times.last())
    }
}
