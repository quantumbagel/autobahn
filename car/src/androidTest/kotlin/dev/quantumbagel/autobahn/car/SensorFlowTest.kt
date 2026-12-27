// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SensorTimeline
import dev.quantumbagel.autobahn.link.message.SensorBatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The debug bench's simulated head unit reaches the app through the public flows a USB car's do:
 * `CarProjection.sensors` and `CarProjection.liveness`. Simulated receiver, in-memory link, emulator.
 */
@RunWith(AndroidJUnit4::class)
class SensorFlowTest {
    @Test
    fun theSimulatedDriveArrivesOnCarProjectionSensorsAndTheLinkIsHeard() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val batches = CopyOnWriteArrayList<SensorBatch>()
            val heardAt = CopyOnWriteArrayList<Long>()
            scope.launch { CarProjection.sensors.collect { batches += it } }
            scope.launch { CarProjection.liveness.collect { heardAt += System.nanoTime() / 1_000_000 } }
            delay(100)

            h.connectAndStream()
            h.sim.replay(SensorTimeline.SHORT_DRIVE)
            eventually(what = "the six scripted batches") { batches.size >= 6 }

            assertEquals(
                listOf(SensorBatch.GEAR_PARK, SensorBatch.GEAR_DRIVE, SensorBatch.GEAR_PARK),
                batches.flatMap { it.gear },
            )
            assertEquals(listOf(true, false, true), batches.flatMap { it.parkingBrake })
            assertTrue("the drive reached 50 km/h", batches.flatMap { it.speedE3 }.max() in 13_000..14_000)
            assertTrue("every message of the session was heard: ${heardAt.size}", heardAt.size > batches.size)

            // A subscriber that starts now gets nothing that came before it.
            val late = CopyOnWriteArrayList<SensorBatch>()
            scope.launch { CarProjection.sensors.collect { late += it } }
            delay(500)
            assertTrue("no replay to a late subscriber: $late", late.isEmpty())
            scope.cancel()
        }
    }

    @Test
    fun anIdleBenchLinkIsHeardAtLeastOnceASecond() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val heardAt = CopyOnWriteArrayList<Long>()
            scope.launch { CarProjection.liveness.collect { heardAt += System.nanoTime() / 1_000_000 } }
            h.connectAndStream()
            delay(1_500) // the first frames settle
            val from = System.nanoTime() / 1_000_000
            delay(6_000)
            val inWindow = heardAt.filter { it >= from }
            val gaps = inWindow.zipWithNext { a, b -> b - a } + (System.nanoTime() / 1_000_000 - inWindow.last())
            assertTrue("heard in the quiet window: $inWindow", inWindow.size >= 6)
            assertTrue("the longest silence was ${gaps.max()} ms", gaps.max() < 1_000)
            scope.cancel()
        }
    }
}
