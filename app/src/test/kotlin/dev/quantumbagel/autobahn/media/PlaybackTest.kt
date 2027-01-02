// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.assistant.android.ports.BrowsedItem
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserSearch
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserHandle
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.carlink.CarMediaKeys
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTest {
    private class Players(vararg sessions: MediaSession) : MediaSessionsPort {
        var now = MediaSnapshot(MediaConsent.GRANTED, sessions.toList())
        val sent = mutableListOf<Pair<Any, Transport>>()
        override fun read(withArtwork: Boolean) = now
        override fun select(session: MediaSession) { now = now.copy(selected = session.token) }
        override fun send(session: MediaSession, transport: Transport, current: () -> Boolean): Boolean {
            if (!current()) return false
            sent += session.token to transport
            return true
        }
    }

    @Test
    fun aWheelPressAndATapStayWithTheDisplayedSessionEvenWhenAndroidReordersOrReplacesIt() = runTest {
        val idle = MediaSession("music", "Music", "Home", Playback.PAUSED, canPause = false)
        val live = MediaSession("music", "Music", "Car", Playback.PLAYING, canPlay = false)
        val players = Players(idle, live)
        var edge = players.now
        var allowed: Int? = null
        val answers = mutableListOf<MediaKeyResult>()
        val keys = CarMediaKeys(players, { edge }, {}, this, StandardTestDispatcher(testScheduler), { allowed }) { answers += it }

        keys.press(MediaKey.PLAY_PAUSE)
        runCurrent()
        assertTrue(players.sent.isEmpty())
        allowed = 1
        val other = MediaSession("other", "Other", null, Playback.PLAYING)
        players.now = players.now.copy(sessions = listOf(other, idle, live))
        keys.press(MediaKey.PLAY_PAUSE)
        runCurrent()
        assertEquals(listOf(live.token to Transport.PAUSE), players.sent)
        players.now = players.now.copy(sessions = listOf(other, idle, live.copy(playback = Playback.PAUSED)))
        advanceUntilIdle()
        assertEquals(listOf(MediaKeyResult.Sent), answers)

        players.select(idle)
        edge = players.now
        assertEquals(idle.token, keys.current()?.token)
        assertEquals(MediaKeyResult.Declined("Music"), keys.perform(MediaKey.PAUSE))
        val request = PlaybackRequest()
        assertEquals(MediaKeyResult.Sent, keys.perform(MediaKey.NEXT, request))
        assertEquals(idle.token to Transport.NEXT, players.sent.last())
        keys.press(idle, Transport.PLAY, onCar = false) { answers += it }
        advanceUntilIdle()
        assertEquals("no response from the player", MediaKeyResult.Declined("Music"), answers.last())
        players.now = players.now.copy(sessions = listOf(idle.copy(token = Any()), other))
        assertEquals(MediaKeyResult.Declined("Music"), keys.perform(MediaKey.NEXT))
        assertEquals("no commands reached a replacement or an unsupported control", 3, players.sent.size)
        players.select(players.now.sessions.first())
        edge = players.now
        assertEquals(
            "Undo can't skip on a replacement from the same app", MediaKeyResult.Declined("Music"), keys.perform(MediaKey.PREVIOUS, request),
        )
        assertEquals(3, players.sent.size)
        assertFalse(keys.pauseSession(live.token))
    }

    @Test
    fun pauseOrAChangeOfCarStopsALateLibraryOrSpeakerFromStartingPlayback() = runTest {
        val players = Players()
        val worker = StandardTestDispatcher(testScheduler)
        val last = LastMusic(object : LastPlayerStore {
            override fun read() = "player"
            override fun write(packageName: String) = Unit
        })
        var attempts = 0
        val library = object : MediaBrowserGateway, MediaBrowserHandle {
            override suspend fun connect(packageName: String): BrowserConnect {
                attempts++
                delay(500)
                return if (attempts == 1) BrowserConnect.Connected(this) else BrowserConnect.Refused
            }

            override val connected = true
            override suspend fun search(query: String) = BrowserSearch.NoResults
            override fun playback() = null
            override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?, request: PlaybackRequest): MediaControlResponse = error("late Play")
            override fun disconnect() = Unit
        }
        val resume = MusicResume(players, last, library, { error("late fallback key") }, { it }, this, worker)
        var generation = 1
        val keys = CarMediaKeys(players, { players.now }, {}, this, worker, { generation }, resume::resume) {}
        keys.press(MediaKey.PLAY)
        runCurrent()
        keys.press(MediaKey.PAUSE)
        advanceUntilIdle()
        keys.press(MediaKey.PLAY)
        runCurrent()
        generation++
        advanceUntilIdle()
        assertEquals(2, attempts)

        val phone = object : PhoneSound {
            override fun busy() = false
            override fun awayFromPhone() = true // Earbuds are already connected.
        }
        var routed = false
        val late = mutableListOf<ConnectMusic?>()
        repeat(2) {
            routed = false
            assertNull(keys.automate(MediaKey.PLAY, { true }, phone, { routed }) { late += it })
            runCurrent()
            if (it == 0) keys.perform(MediaKey.PAUSE) else generation++
            routed = true
            advanceUntilIdle()
        }
        assertEquals(listOf(ConnectMusic.SILENT, ConnectMusic.SILENT), late)
        assertEquals("the route arrived after the request ended", 2, attempts)
    }
}
