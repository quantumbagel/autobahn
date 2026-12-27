// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.timeline

import dev.quantumbagel.autobahn.link.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTimelineTest {
    private var now = 0L
    private val clock = MonotonicClock { now }

    private fun at(t: Long, timeline: LinkTimeline, mark: Mark) {
        now = t
        timeline.mark(mark)
    }

    @Test
    fun intervalsAndTheFirstOccurrenceRule() {
        val tl = LinkTimeline(clock)
        at(1_000, tl, Mark.ATTACH)
        at(1_050, tl, Mark.USB_HANDOFF)
        at(1_100, tl, Mark.VERSION_REQUEST)
        at(1_190, tl, Mark.SECURE_CHANNEL_UP)
        at(1_250, tl, Mark.NEGOTIATION_DONE)
        at(1_300, tl, Mark.DISPLAY_READY)
        at(1_310, tl, Mark.INPUT_BOUND)
        at(1_700, tl, Mark.ENCODER_READY)
        at(1_800, tl, Mark.FIRST_FRAME_SENT)
        at(1_820, tl, Mark.CODEC_CONFIG_ACKNOWLEDGED)
        at(1_850, tl, Mark.FIRST_FRAME_ACKNOWLEDGED)
        assertFalse("a repeated mark keeps its first time", tl.mark(Mark.VERSION_REQUEST).also { now = 9_999 })
        at(3_000, tl, Mark.FIRST_WORKING_TAP)
        assertEquals(1_100L, tl.at(Mark.VERSION_REQUEST))
        assertEquals(Mark.entries - setOf(Mark.WIRELESS_HANDOFF, Mark.FIRST_LIVE_APP), tl.recorded().map { it.first })
        assertEquals(750L, tl.versionRequestToUsableHome())
        assertEquals(850L, tl.cableToUsableHome())
        assertEquals(700L, tl.versionRequestToFirstFrame())
        assertEquals(2_000L, tl.interval(Mark.ATTACH, Mark.FIRST_WORKING_TAP))
        assertNull(tl.interval(Mark.ATTACH, Mark.FIRST_LIVE_APP))
        assertEquals(Triple(Mark.ATTACH, Mark.USB_HANDOFF, 50L), tl.steps().first())
    }

    @Test
    fun usableHomeNeedsBothAnAcknowledgedFrameAndBoundInput() {
        val tl = LinkTimeline(clock)
        at(0, tl, Mark.VERSION_REQUEST)
        at(500, tl, Mark.FIRST_FRAME_ACKNOWLEDGED)
        assertNull(tl.versionRequestToUsableHome())
        at(900, tl, Mark.INPUT_BOUND)
        assertEquals(900L, tl.versionRequestToUsableHome())
        assertNull("no attach recorded", tl.cableToUsableHome())
    }

    @Test
    fun theConfigurationAcknowledgementIsNotAFrameAcknowledgement() {
        val tl = LinkTimeline(clock)
        at(0, tl, Mark.VERSION_REQUEST)
        at(100, tl, Mark.INPUT_BOUND)
        at(300, tl, Mark.CODEC_CONFIG_ACKNOWLEDGED)
        assertNull("home is not usable on the configuration alone", tl.usableHomeAt())
        assertNull(tl.versionRequestToUsableHome())
        at(450, tl, Mark.FIRST_FRAME_ACKNOWLEDGED)
        assertEquals(450L, tl.usableHomeAt())
        assertEquals(300L, tl.at(Mark.CODEC_CONFIG_ACKNOWLEDGED))
    }

    @Test
    fun medianAndP95WithFailuresApart() {
        val values: List<Long?> = (1L..30L).map { it * 100 } + listOf(null, null)
        val s = TimingSummary.of(values)
        assertEquals(32, s.sessions)
        assertEquals(2, s.failures)
        assertEquals(1_500L, s.medianMillis)
        assertEquals(2_900L, s.p95Millis)
        assertEquals(TimingSummary(2, 2, null, null), TimingSummary.of(listOf(null, null)))
        assertEquals(7L, TimingSummary.percentile(listOf(7L), 95.0))
    }

    @Test
    fun theTimelineHoldsOnlyMarksAndNumbers() {
        val fields = LinkTimeline::class.java.declaredFields.map { it.type }
        assertTrue(fields.all { it == MonotonicClock::class.java || Map::class.java.isAssignableFrom(it) })
    }
}
