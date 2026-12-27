// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import dev.quantumbagel.autobahn.media.MusicOffers
import dev.quantumbagel.autobahn.media.musicControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AdaptiveLayoutTest {
    private val scales = listOf(1f, 1.05f, 1.3f, 2f)

    /** Every window from a tile's least size up; fit validation scales that size with the text. */
    private fun windows(minWidth: Int, minHeight: Int, check: (Float, Float, Float, String) -> Unit) {
        for (scale in scales) {
            for (w in (minWidth * scale).toInt()..1200 step 13) {
                for (h in (minHeight * scale).toInt()..900 step 11) {
                    check(w.toFloat(), h.toFloat(), scale, "$w x $h at $scale")
                }
            }
        }
    }

    @Test
    fun creditsCoverAndProgressFitBesideTheTransport() = windows(240, 140) { w, h, scale, at ->
        for (hasProgress in listOf(false, true)) {
            val m = musicLayout(w, h, scale, hasProgress)
            val credits = m.titleLines * m.titleSp * CREDIT_LINE * scale +
                    if (m.showDetail) m.detailSp * CREDIT_LINE * scale else 0f
            val upper = if (m.stacked) m.coverDp + m.gapDp + credits else maxOf(m.coverDp, credits)
            val used = upper + if (m.progress == ProgressStyle.NONE) 0f else PROGRESS_GAP_DP + m.progressDp
            assertTrue("$at height $used of ${m.heightDp}", used <= m.heightDp + EPS)
            assertTrue("$at width", m.coverDp <= m.widthDp + EPS)
            if (!m.stacked && m.coverDp > 0f) {
                assertTrue("$at title", m.widthDp - m.coverDp - m.gapDp >= 128f * scale - EPS)
            }
            if (!hasProgress) assertEquals(at, ProgressStyle.NONE, m.progress)
            // Beside or above the controls, never under them.
            val clear = m.leftDp + m.widthDp <= m.transport.left + EPS || m.topDp + m.heightDp <= m.transport.top + EPS
            assertTrue("$at overlaps the controls", clear)
        }
    }

    @Test
    fun creditsAndCoverFitAboveTheJumpsTheSwitchAndTheBarToTouch() = windows(240, 140) { w, h, scale, at ->
        for (offers in listOf(MusicOffers(true, true, true, true), MusicOffers(source = true), MusicOffers(seek = true))) {
            val c = musicControls(w.toDouble(), h.toDouble(), offers)
            val m = musicLayout(w, h, scale, hasProgress = c.seek == null, infoBottomDp = c.info.bottom.toFloat())
            val credits = m.titleLines * m.titleSp * CREDIT_LINE * scale +
                    if (m.showDetail) m.detailSp * CREDIT_LINE * scale else 0f
            val upper = if (m.stacked) m.coverDp + m.gapDp + credits else maxOf(m.coverDp, credits)
            val used = upper + if (m.progress == ProgressStyle.NONE) 0f else PROGRESS_GAP_DP + m.progressDp
            assertTrue("$at $offers height $used of ${m.heightDp}", used <= m.heightDp + EPS)
            assertTrue("$at $offers", m.topDp + m.heightDp <= c.info.bottom + EPS)
        }
    }

    @Test
    fun theCoverMovesOnTopOnlyInATallNarrowWindow() {
        assertTrue(musicLayout(400f, 640f, 1f, true).stacked)
        val split = musicLayout(375f, 255f, 1f, true)
        assertFalse(split.stacked)
        assertTrue(split.coverDp >= 48f)
        val wide = musicLayout(1000f, 460f, 1f, true)
        assertFalse(wide.stacked)
        assertTrue(wide.coverDp > split.coverDp)
    }

    @Test
    fun progressGivesUpItsTimesAndThenItsBarBeforeTheArtistGoes() {
        assertEquals(ProgressStyle.TIMES, musicLayout(375f, 255f, 1f, true).progress)
        for (h in 140..500) {
            val m = musicLayout(375f, h.toFloat(), 1f, true)
            if (m.progress != ProgressStyle.NONE) assertTrue("$h", m.showDetail)
        }
        assertEquals(ProgressStyle.NONE, musicLayout(240f, 140f, 1f, true).progress)
    }

    @Test
    fun tripReadingsFitAndDistanceIsNeverTheOneLeftOut() = windows(200, 140) { w, h, scale, at ->
        for (available in 2..3) {
            val r = readingsLayout(w, h, scale, available)
            assertTrue(at, r.count in 1..available)
            val title = 22f * scale
            val body = if (r.list) r.rowDp * r.count else r.rowDp + READINGS_LABEL_GAP_DP + 22f * scale
            val used = 2 * READINGS_EDGE_DP + title + r.gapDp + body
            assertTrue("$at $available: $used", used <= h + EPS)
            if (!r.list) {
                val across = r.valueWidthDp * r.count + READINGS_COLUMN_GAP_DP * (r.count - 1) + 2 * r.paddingDp
                assertTrue("$at across", across <= w + EPS)
            }
        }
    }

    @Test
    fun tripShowsTwoReadingsInASplitAndAllThreeWhenWideOrTall() {
        assertEquals(2, readingsLayout(375f, 185f, 1f, 3).count)
        assertEquals(3, readingsLayout(700f, 300f, 1f, 3).count)
        val tall = readingsLayout(400f, 640f, 1f, 3)
        assertTrue(tall.list)
        assertEquals(3, tall.count)
    }

    @Test
    fun vehicleReadingsFitWithTheirReasonAndWarning() = windows(160, 120) { w, h, scale, at ->
        for (unknown in listOf(false, true)) for (headline in listOf(false, true)) for (secondary in 0..3)
            for (statusLine in listOf(false, true)) {
            val v = vehicleLayout(w, h, scale, unknown, headline, secondary, statusLine)
            var used = 2 * READINGS_EDGE_DP + 22f * scale + v.numeralDp * NUMERAL_LINE
            if (statusLine) used += 22f * scale
            if (v.showReason) used += 26f * scale
            assertTrue(at, unknown || !v.showReason)
            if (unknown && !statusLine) assertTrue("$at only a warning takes the reason's room", v.showReason)
            if (v.showSecondary && !v.beside) used += VEHICLE_ROW_DP * scale
            used += v.extraRows * VEHICLE_ROW_DP * scale
            if (v.showHeadline) used += 8f + 44f * scale
            assertTrue("$at unknown=$unknown headline=$headline secondary=$secondary statusLine=$statusLine: $used", used <= h + EPS)
            assertTrue(at, v.extraRows <= (secondary - 1).coerceAtLeast(0))
        }
    }

    /** The title on two lines, and at least the first line of what to do. */
    @Test
    fun aTileWithNothingToShowFitsItsWordsInTheSmallestWindow() = windows(160, 120) { w, h, scale, at ->
        val room = h - 2 * if (minOf(w, h) < 180f) 12f else 24f
        for (detail in listOf(false, true)) {
            val e = emptyLayout(room, scale, detail)
            val lines = e.detailLines * (if (e.largeTitle) 26f else 22f) * scale
            val used = (if (e.largeTitle) 56f else 48f) * scale + (if (detail) e.gapDp + lines else 0f) +
                    if (e.icon) 36f + 8f else 0f
            assertTrue("$at detail=$detail: $used of $room", used <= room + EPS)
            assertEquals(at, detail, e.detailLines >= 1)
        }
    }

    @Test
    fun fuelAndTemperatureNeverMakeTheSpeedSmaller() = windows(160, 120) { w, h, scale, at ->
        val alone = vehicleLayout(w, h, scale, unknown = false, headline = false, secondaryCount = 1)
        val more = vehicleLayout(w, h, scale, unknown = false, headline = false, secondaryCount = 3)
        assertEquals(at, alone.numeralDp, more.numeralDp, EPS)
        assertEquals(at, alone.beside, more.beside)
    }

    @Test
    fun aRoomyVehicleTileShowsFuelAndTemperature() {
        assertEquals(2, vehicleLayout(400f, 420f, 1f, unknown = false, headline = false, secondaryCount = 3).extraRows)
        assertEquals(0, vehicleLayout(240f, 140f, 1f, unknown = false, headline = false, secondaryCount = 3).extraRows)
    }

    @Test
    fun aLongReadingShrinksToItsColumnInsteadOfBeingCut() {
        assertEquals(60f, numeralDp(60f, 400f, "42.3", "km"), 0f)
        for (text in listOf("8", "42.3", "123456.7")) for (unit in listOf(null, "km", "km/h")) {
            for (width in 110..400 step 10) {
                val size = numeralDp(76f, width.toFloat(), text, unit)
                val unitWidth = unit?.let { UNIT_GAP_DP + it.length * 0.6f * unitDp(size) } ?: 0f
                val used = text.length * 0.6f * size + unitWidth
                assertTrue("$text $unit in $width: $used at $size", used <= width + EPS || abs(size - 14f) < EPS)
            }
        }
    }

    private companion object {
        const val EPS = 0.02f
    }
}
