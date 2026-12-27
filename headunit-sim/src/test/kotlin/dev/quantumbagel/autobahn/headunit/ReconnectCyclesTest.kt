// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class ReconnectCyclesTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    /** Each open is a fresh cable to a fresh simulated head unit, run in [scope]. */
    private class Bench(
        private val scope: CoroutineScope,
        private val clock: MonotonicClock,
        private val profile: HeadUnitProfile,
        var faults: HeadUnitFaults = HeadUnitFaults()
    ) : AccessoryPort {
        val links = ArrayList<MemoryLink>()
        val sims = ArrayList<SimulatedHeadUnit>()
        val simJobs = ArrayList<Job>()
        override suspend fun requestPermission(): Boolean = true
        override suspend fun open(): LinkTransport {
            val link = MemoryLink.pair()
            val sim = SimulatedHeadUnit(link.headUnit, profile, faults, clock, TestIds.headUnit)
            links += link
            sims += sim
            simJobs += sim.start(scope)
            return link.phone
        }
    }

    @Test
    fun tenConnectStreamDetachCyclesLeakNothingAndNeverReopenTheMicrophone() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val parent = Job()
        val scope = CoroutineScope(coroutineContext + parent)
        val bench = Bench(scope, clock, flavor.profile)
        val controller = LinkController(scope, bench, { TestIds.phone }, clock = clock, policy = ReconnectPolicy.NONE)
        // The app's video source: on every VideoReady, send config and a keyframe through the current session.
        val app = scope.launch {
            controller.events.collect { e ->
                val s = controller.session.value ?: return@collect
                if (e is CarEvent.KeyframeRequested) {
                    s.offerVideo(SyntheticEncoder.config(), true, false, 0)
                    s.offerVideo(SyntheticEncoder.frame("home", true), false, true, 1)
                }
            }
        }
        val baseline = parent.children.count { it.isActive } // controller loop + the app collector
        val threadsBefore = Thread.getAllStackTraces().keys.filter { !it.isDaemon }.map { it.name }.toSet()
        for (cycle in 1..10) {
            controller.accessoryAttached(permitted = true)
            withTimeout(30_000) { controller.state.first { it is LinkState.Streaming } }
            val sim = bench.sims.last()
            withTimeout(5_000) { sim.awaitRecord { it.videoFrames.isNotEmpty() && it.acksSent >= flavor.profile.videoAcksFor(1, 1) } }
            val session = controller.session.value!!
            assertEquals(cycle, session.generation)
            assertTrue(controller.timeline.at(Mark.USB_HANDOFF)!! <= controller.timeline.at(Mark.VERSION_REQUEST)!!)
            assertEquals(
                "the session never opens the microphone by itself",
                emptyList<Boolean>(),
                sim.record().microphoneRequests
            )
            if (cycle % 2 == 1) {
                assertTrue(session.openMicrophone() is MicrophoneResult.Opened)
                assertTrue(session.microphoneOpen.value)
            }
            // Detach: odd cycles by the USB broadcast, even cycles by the cable.
            if (cycle % 2 == 1) controller.detached() else sim.unplug()
            val end = withTimeout(5_000) { controller.state.first { it is LinkState.Ended } } as LinkState.Ended
            assertEquals("cycle $cycle", DiagnosisCode.DETACHED, end.diagnosis.code)
            assertEquals(DiagnosisCode.DETACHED, session.result.await().code)
            assertFalse("cycle $cycle microphone", session.microphoneOpen.value)
            assertTrue("cycle $cycle transport closed", bench.links.last().phone.isClosed)
            withTimeout(5_000) { bench.simJobs.last().join() }
            testScheduler.advanceTimeBy(100)
            assertEquals("cycle $cycle: coroutines left running", baseline, parent.children.count { it.isActive })
        }
        assertEquals(10, controller.generation)
        assertTrue("every cable closed at both ends", bench.links.all { it.phone.isClosed && it.headUnit.isClosed })
        val threadsAfter = Thread.getAllStackTraces().keys.filter { !it.isDaemon && it.isAlive }.map { it.name }.toSet()
        assertEquals("no thread was started and left running", emptySet<String>(), threadsAfter - threadsBefore)
        app.cancel()
        controller.close()
        parent.cancel()
    }

    @Test
    fun boundedAutomaticReconnectAfterATransportFailureThenGivesUp() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val parent = Job()
        val scope = CoroutineScope(coroutineContext + parent)
        val bench = Bench(scope, clock, flavor.profile)
        val policy = ReconnectPolicy(maxAttempts = 2, backoffMillis = listOf(1_000, 2_000))
        val controller = LinkController(scope, bench, { TestIds.phone }, clock = clock, policy = policy)
        controller.accessoryAttached(permitted = true)
        repeat(3) { attempt ->
            withTimeout(30_000) { controller.state.first { it is LinkState.Streaming } }
            bench.sims.last().cutMidFrame()
            if (attempt < 2) {
                val r =
                    withTimeout(5_000) { controller.state.first { it is LinkState.Reconnecting } } as LinkState.Reconnecting
                assertEquals(attempt + 1, r.attempt)
                assertEquals(DiagnosisCode.TRANSPORT_FAILURE, r.after.code)
            }
        }
        val end = withTimeout(10_000) { controller.state.first { it is LinkState.Ended } } as LinkState.Ended
        assertEquals(DiagnosisCode.TRANSPORT_FAILURE, end.diagnosis.code)
        assertEquals("one attach plus two retries", 3, bench.links.size)
        testScheduler.advanceTimeBy(60_000)
        assertEquals("no further attempts", 3, bench.links.size)
        controller.close()
        parent.cancel()
    }
}
