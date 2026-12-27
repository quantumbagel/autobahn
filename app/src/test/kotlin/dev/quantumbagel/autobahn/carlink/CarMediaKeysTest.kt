// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSessionsPort
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.ResumeResult
import dev.quantumbagel.autobahn.media.Transport
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CarMediaKeysTest {
    private class FakePort(var sessions: List<MediaSession>, val consent: MediaConsent = MediaConsent.GRANTED) :
        MediaSessionsPort {
        val sent = ArrayList<Pair<String, Transport>>()
        var accepts = true
        override fun read() = MediaSnapshot(consent, if (consent == MediaConsent.GRANTED) sessions else emptyList())
        override fun send(packageName: String, transport: Transport): Boolean {
            if (accepts) sent += packageName to transport
            return accepts
        }
    }

    private val music = MediaSession("music", "Music", "Song", "Band", Playback.PLAYING)
    private val cast = MediaSession("cast", "Casts", "Episode", null, Playback.PAUSED, canNext = false)

    private fun TestScope.keys(port: FakePort, shown: () -> MediaSnapshot? = { null }, answers: MutableList<MediaKeyResult> = ArrayList()) =
        CarMediaKeys(port, shown, {}, this, StandardTestDispatcher(testScheduler)) { answers += it }

    @Test
    fun eachKeyGoesToThePlayingSessionInTheOrderPressed() = runTest {
        val port = FakePort(listOf(cast, music))
        val answers = ArrayList<MediaKeyResult>()
        val keys = keys(port, answers = answers)
        listOf(MediaKey.NEXT, MediaKey.PREVIOUS, MediaKey.PAUSE, MediaKey.PLAY, MediaKey.PLAY_PAUSE).forEach(keys::press)
        testScheduler.advanceUntilIdle()
        val expected = listOf(Transport.NEXT, Transport.PREVIOUS, Transport.PAUSE, Transport.PLAY, Transport.PAUSE)
        assertEquals(expected.map { "music" to it }, port.sent)
        assertEquals(List(5) { MediaKeyResult.Sent }, answers)
    }

    @Test
    fun theSessionOnTheTileWinsAndPlayPauseUsesItsStateNow() = runTest {
        // The tile was drawn while Music played; since then it was paused on the phone and Casts started.
        val port = FakePort(listOf(cast.copy(playback = Playback.PLAYING), music.copy(playback = Playback.PAUSED)))
        val tile = MediaSnapshot(MediaConsent.GRANTED, listOf(music, cast))
        assertEquals(MediaKeyResult.Sent, keys(port, { tile }).act(MediaKey.PLAY_PAUSE))
        assertEquals(listOf("music" to Transport.PLAY), port.sent)
        // Its session is gone: what the tile will show next.
        port.sessions = listOf(cast)
        keys(port, { tile }).act(MediaKey.PLAY)
        assertEquals("cast" to Transport.PLAY, port.sent.last())
    }

    @Test
    fun aPressThatCannotActSaysWhy() = runTest {
        assertEquals(MediaKeyResult.NothingPlaying, keys(FakePort(emptyList())).act(MediaKey.PLAY))
        assertEquals(MediaKeyResult.Declined("Casts"), keys(FakePort(listOf(cast))).act(MediaKey.NEXT))
        for (missing in listOf(MediaConsent.NOT_OPTED_IN, MediaConsent.NEEDS_ANDROID_SWITCH)) {
            assertEquals(MediaKeyResult.NeedsAccess, keys(FakePort(listOf(music), missing)).act(MediaKey.PLAY))
        }
        val deaf = FakePort(listOf(music)).apply { accepts = false }
        assertEquals(MediaKeyResult.Declined("Music"), keys(deaf).act(MediaKey.PAUSE))
    }

    @Test
    fun theKeysFollowThePlayerChosenOnTheTile() = runTest {
        val port = FakePort(listOf(music, cast))
        val tile = MediaSnapshot(MediaConsent.GRANTED, listOf(music, cast), chosen = "cast")
        assertEquals(MediaKeyResult.Sent, keys(port, { tile }).act(MediaKey.PLAY_PAUSE))
        assertEquals(listOf("cast" to Transport.PLAY), port.sent)
    }

    @Test
    fun playWithNothingActiveResumesTheLastPlayer() = runTest {
        var resumed = 0
        var came: ResumeResult? = ResumeResult.Playing("Music")
        val answers = ArrayList<MediaKeyResult>()
        val keys = CarMediaKeys(
            FakePort(emptyList()), { null }, {}, this, StandardTestDispatcher(testScheduler), { resumed++; delay(3_000); came },
        ) { answers += it }
        assertEquals("an automation waits for it", MediaKeyResult.Sent, keys.perform(MediaKey.PLAY))
        assertEquals(3_000L, currentTime)
        came = ResumeResult.Silent("Music", canSee = true)
        assertEquals(MediaKeyResult.Silent, keys.perform(MediaKey.PLAY_PAUSE))
        came = null
        assertEquals("asked already", MediaKeyResult.Sent, keys.perform(MediaKey.PLAY))
        resumed = 2
        // The wait does not hold up the next press.
        keys.press(MediaKey.PLAY)
        keys.press(MediaKey.NEXT)
        advanceTimeBy(1_000)
        assertEquals(listOf(MediaKeyResult.NothingPlaying), answers)
        advanceUntilIdle()
        assertEquals(3, resumed)
        resumed = 2
        assertEquals(MediaKeyResult.NothingPlaying, keys.act(MediaKey.NEXT))
        assertEquals(MediaKeyResult.NothingPlaying, keys.act(MediaKey.PAUSE))
        assertEquals(2, resumed)
    }
}
