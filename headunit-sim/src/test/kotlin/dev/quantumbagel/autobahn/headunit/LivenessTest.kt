// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.flow.first
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.SessionTimeouts
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** `CarSession.messagesReceived` and the keepalive that makes it move at least once a second on an idle link. */
@RunWith(Parameterized::class)
class LivenessTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private fun settled(rig: Rig) = rig.session.messagesReceived.value

    @Test
    fun everyMessageFromTheHeadUnitIsCountedWhateverItsChannel() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        delay(500)
        val before = settled(rig)
        assertTrue("the negotiation was heard", before > 10)

        repeat(3) { rig.sim.sendSensors(SensorBatch(speedE3 = listOf(1_000 * it))) }
        delay(100)
        assertEquals("three sensor messages", before + 3, settled(rig))

        rig.sim.key(4)           // a key press and its release: two reports on the input channel
        delay(300)
        assertEquals("a press and a release", before + 5, settled(rig))

        rig.sim.sendLate(LateMessage.UNOPENED_CHANNEL)   // ignored by the session, but heard
        delay(100)
        assertEquals(before + 6, settled(rig))
        assertEquals(1, rig.session.ignored.value.closedChannel)
    }

    @Test
    fun theCountMovesWithEveryMessageForACollector() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        delay(500)
        val seen = ArrayList<Long>()
        val job = backgroundScope.launch { rig.session.messagesReceived.collect { seen += it } }
        delay(10)
        repeat(4) {
            rig.sim.sendSensors(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)))
            delay(20)
        }
        job.cancel()
        assertEquals("one wake-up per message when the collector keeps up", 4, seen.size - 1)
        assertEquals(seen.first() + 4, seen.last())
    }


    @Test
    fun withTheDefaultKeepaliveAnIdleLinkIsQuietForTenSeconds() = runTest {
        val rig = Rig(this, flavor.profile).start()
        rig.awaitStreaming()
        delay(1_000)
        val before = settled(rig)
        delay(8_000)
        assertEquals("nothing heard in 8 s of silence: the 10 s keepalive has not fired", before, settled(rig))
        delay(2_500)
        assertTrue("the ping and its answer", settled(rig) > before)
    }

    @Test
    fun theLivenessKeepaliveHearsFromAnIdleLinkAtLeastOnceASecond() = runTest {
        val config = SessionConfig(
            touchConvention = flavor.of(HeadUnitProfile.WIDE).touchConvention,
            timeouts = SessionTimeouts.withLivenessKeepalive(),
        )
        val rig = Rig(this, flavor.profile, config = config).start()
        rig.awaitStreaming()
        delay(1_000)
        var last = settled(rig)
        val windows = ArrayList<Long>()
        repeat(30) {
            delay(1_000)
            val now = settled(rig)
            windows += now - last
            last = now
        }
        assertTrue("every one-second window heard something: $windows", windows.all { it >= 1 })
        // About two pings a second: a ping and its answer are two messages, one of them ours, so one heard per ping.
        assertTrue("and not a flood: $windows", windows.all { it <= 4 })
    }

    @Test
    fun theReaderCallbackSeesEveryCountTheStateFlowHoldsAndNothingAfterTheEnd() = runTest {
        val link = MemoryLink.pair()
        val clock = MonotonicClock { testScheduler.currentTime }
        val counts = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val session = CarSession(
            link.phone, TestIds.phone, SessionConfig(timeouts = SessionTimeouts.withLivenessKeepalive()), clock,
            generation = 1, onMessageReceived = { counts += it },
        )
        SimulatedHeadUnit(link.headUnit, flavor.of(HeadUnitProfile.WIDE), HeadUnitFaults(), clock, TestIds.headUnit)
            .start(backgroundScope)
        session.start(backgroundScope)
        session.state.first { it is LinkState.Streaming }
        delay(3_000)
        assertEquals("one call per message, in order", (1L..session.messagesReceived.value).toList(), counts.toList())
        session.detached()
        session.result.await()
        val atEnd = counts.size
        delay(5_000)
        assertEquals("nothing after the session ended", atEnd, counts.size)
    }

    @Test
    fun theLivenessKeepaliveDoesNotChangeWhatAnAnsweringHeadUnitSees() = runTest {
        val config = SessionConfig(timeouts = SessionTimeouts.withLivenessKeepalive())
        val rig = Rig(this, flavor.profile, config = config).start()
        rig.awaitStreaming()
        val before = rig.session.ignored.value // a real-shaped unit's unknown ids are counted before this
        delay(5_000)
        val pings = rig.sim.record().messages.count { !it.outgoing && it.name == "PingRequest" }
        assertTrue("the phone pinged an idle link several times in 5 s: $pings", pings >= 5)
        assertEquals("answered pings are not counted as ignored", before, rig.session.ignored.value)
    }
}
