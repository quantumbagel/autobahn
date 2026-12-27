// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class MediaProgressTest {
    private fun of(
        position: Long = 86_000, duration: Long = 226_000, updated: Long = 10_000, speed: Float = 1f,
        advancing: Boolean = true, now: Long = 10_000,
    ) = MediaProgress.of(position, duration, updated, speed, advancing, now)

    @Test
    fun aPlayingTrackMovesOnFromTheAppsLastReportAtItsSpeedAndStopsAtTheEnd() {
        assertEquals(MediaProgress(86_000, 226_000), of())
        assertEquals(MediaProgress(89_000, 226_000), of(now = 13_000))
        assertEquals(MediaProgress(92_000, 226_000), of(now = 13_000, speed = 2f))
        assertEquals(MediaProgress(226_000, 226_000), of(now = 999_000))
        assertEquals(MediaProgress(0, 226_000), of(now = 999_000, speed = -1f))
    }

    @Test
    fun aPausedTrackStaysWhereItIsHoweverOldTheReport() {
        assertEquals(MediaProgress(86_000, 226_000), of(advancing = false, now = 999_000))
        assertEquals(MediaProgress(86_000, 226_000), of(advancing = false, updated = 0))
    }

    @Test
    fun withoutEnoughFromTheAppThereIsNoProgressRatherThanAGuess() {
        assertNull("unknown position", of(position = -1))
        assertNull("no length", of(duration = 0))
        assertNull("live stream", of(duration = -1))
        assertNull("another track's position", of(position = 226_001))
        assertNull("report without a time", of(updated = 0))
        assertNull("report from the future", of(updated = 10_001))
        assertNull("no usable speed", of(speed = Float.NaN))
    }

    @Test
    fun timesReadAsMinutesOrForLongTracksAsHours() {
        assertEquals("1:26", MediaProgress.clock(86_999, false, Locale.US))
        assertEquals("0:00", MediaProgress.clock(0, false, Locale.US))
        assertEquals("0:01:26", MediaProgress.clock(86_000, true, Locale.US))
        assertEquals("1:03:46", MediaProgress.clock(3_826_000, true, Locale.US))
    }

    @Test
    fun progressStaysOutOfDiagnostics() {
        val progress = of()!!
        val session = MediaSession("app", "App", null, null, Playback.PLAYING, progress = progress)
        for (text in listOf("$progress", "$session", "${MediaSnapshot(MediaConsent.GRANTED, listOf(session))}")) {
            assertFalse(text, text.contains("86000") || text.contains("226000"))
        }
    }
}
