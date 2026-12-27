// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.timeline.TimingSummary
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class SessionTimelineTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    /** Every frame takes [millis] of virtual time to arrive. */
    private class Slow(private val inner: LinkTransport, private val millis: Long) : LinkTransport by inner {
        override suspend fun read(): ByteArray = inner.read().also { delay(millis) }
    }

    @Test
    fun marksAppearInOrderWithVirtualTimeAndTheIntervalsAddUp() = runTest {
        val hop = 10L
        val results = ArrayList<Long?>()
        repeat(3) { n ->
            val link = MemoryLink.pair()
            val clock = MonotonicClock { testScheduler.currentTime }
            val timeline = LinkTimeline(clock)
            val session =
                CarSession(Slow(link.phone, hop), TestIds.phone, clock = clock, timeline = timeline, generation = n + 1)
            val sim = SimulatedHeadUnit(
                Slow(link.headUnit, hop),
                flavor.of(HeadUnitProfile.WIDE),
                clock = clock,
                identity = TestIds.headUnit
            )
            val phone = DashboardPhone(session, timeline)
            val t0 = testScheduler.currentTime
            timeline.mark(Mark.ATTACH)
            delay(40)
            timeline.mark(Mark.USB_HANDOFF)
            EventLog(session, backgroundScope, phone::onEvent)
            sim.start(backgroundScope)
            session.start(backgroundScope)
            withTimeout(30_000) { sim.awaitRecord { it.videoFrames.isNotEmpty() && it.acksSent >= flavor.profile.videoAcksFor(1, 1) && it.boundKeys != null } }
            delay(5 * hop) // let the acknowledgements and the binding answer arrive
            val a = phone.dashboard!!.layout().pane(PaneId("a"))!!.boundsPx
            val (fx, fy) = phone.format!!.placement.uiToFrame(a.left + 5, a.top + 5)
            sim.tapFrame(fx, fy)
            withTimeout(5_000) { sim.awaitRecord { it.lastUserData?.startsWith("a=1") == true } }

            val order = listOf(
                Mark.ATTACH,
                Mark.USB_HANDOFF,
                Mark.VERSION_REQUEST,
                Mark.SECURE_CHANNEL_UP,
                Mark.NEGOTIATION_DONE,
                Mark.DISPLAY_READY,
                Mark.ENCODER_READY,
                Mark.FIRST_FRAME_SENT,
                Mark.CODEC_CONFIG_ACKNOWLEDGED,
                Mark.FIRST_FRAME_ACKNOWLEDGED,
                Mark.FIRST_WORKING_TAP,
            )
            val times = order.map { timeline.at(it) ?: throw AssertionError("missing $it") }
            assertEquals("marks in order: ${timeline.recorded()}", times.sorted(), times)
            assertEquals(t0, timeline.at(Mark.ATTACH))
            assertEquals(40L, timeline.interval(Mark.ATTACH, Mark.USB_HANDOFF))
            assertEquals(
                "the version request arrives one hop after the head unit starts",
                t0 + 40 + hop,
                timeline.at(Mark.VERSION_REQUEST)
            )
            assertTrue(
                "a round trip costs at least two hops",
                timeline.interval(Mark.VERSION_REQUEST, Mark.SECURE_CHANNEL_UP)!! >= 2 * hop
            )
            assertTrue(timeline.interval(Mark.FIRST_FRAME_SENT, Mark.FIRST_FRAME_ACKNOWLEDGED)!! >= 2 * hop)
            val usable = maxOf(timeline.at(Mark.FIRST_FRAME_ACKNOWLEDGED)!!, timeline.at(Mark.INPUT_BOUND)!!)
            assertEquals(usable - timeline.at(Mark.VERSION_REQUEST)!!, timeline.versionRequestToUsableHome())
            assertEquals(usable - t0, timeline.cableToUsableHome())
            assertEquals(Mark.FIRST_WORKING_TAP, timeline.recorded().last().first)
            assertEquals(timeline.interval(Mark.ATTACH, Mark.FIRST_WORKING_TAP), timeline.steps().sumOf { it.third })
            // The head unit's own view (the bench's "first frame" figure), by its clock: one more hop each way.
            assertTrue(sim.record().firstFrameAfterVersionRequestMillis!! >= timeline.versionRequestToFirstFrame()!! + hop)
            results += timeline.versionRequestToUsableHome()
            session.stop()
            delay(100)
        }
        results += null // a session that never got there counts as a failure, apart from the timings
        val s = TimingSummary.of(results)
        assertEquals(4, s.sessions)
        assertEquals(1, s.failures)
        assertTrue(results[0]!! > 0)
        assertEquals("identical virtual sessions take identical time: $results", results[0], s.medianMillis)
        assertEquals(results[0], s.p95Millis)
    }
}
