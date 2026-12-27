// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.OptInSessions
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.MediaSearchResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCatalogTest {
    /** One app's browser service: what it returns and every call made to it. */
    private class FakeBrowser(
        var playbackState: PlaybackState = PlaybackState(PlaybackStatus.PAUSED, "track-old"),
        val results: List<BrowsedItem>? = null,
    ) : MediaBrowserHandle {
        val calls = ArrayList<String>()
        override var connected = true

        override suspend fun search(query: String): BrowserSearch {
            calls += "search:$query"
            return results?.let { BrowserSearch.Items(it) } ?: BrowserSearch.NoResults
        }

        override fun playback(): PlaybackState = playbackState

        override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?): MediaControlResponse {
            calls += "control:${action.name}:$itemId:${item?.title}"
            if (action == MediaAction.PLAY) playbackState = PlaybackState(PlaybackStatus.PLAYING, itemId)
            return MediaControlResponse.Sent
        }

        override fun disconnect() {
            calls += "disconnect"
            connected = false
        }
    }

    private class Gateway(val answers: Map<String, BrowserConnect>, val hang: Set<String> = emptySet()) :
        MediaBrowserGateway {
        val connects = ArrayList<String>()

        override suspend fun connect(packageName: String): BrowserConnect {
            connects += packageName
            if (packageName in hang) awaitCancellation()
            return answers[packageName] ?: BrowserConnect.NoService
        }
    }

    private class Sessions(var granted: Boolean, val states: Map<String, PlaybackState>) : ActiveSessions {
        val controls = ArrayList<String>()

        override fun accessGranted() = granted

        override fun playback(packageName: String) = states[packageName]

        override fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse? {
            controls += "$packageName:${action.name}"
            return if (packageName in states) MediaControlResponse.Sent else null
        }

        override fun playsFromSearch(packageName: String) = false
        override fun playFromSearch(packageName: String, query: String): MediaControlResponse? = null
    }

    private val clock = Clock { 1_800_000_000_000 }
    private val catalogItems = listOf(
        BrowsedItem("artist-1", "Example Band", "12 albums", browsable = true, playable = false, folderType = 3),
        BrowsedItem("album-1", "Example Album", "Example Band", browsable = true, playable = true, folderType = 2),
        BrowsedItem("track-1", "Example Song", "Example Band", browsable = false, playable = true),
        BrowsedItem(null, "No id", null, browsable = false, playable = true),
        BrowsedItem("blank", "  ", null, browsable = false, playable = true),
    )

    @Test
    fun `search returns the items the service returned and never touches playback`() = runTest {
        val browser = FakeBrowser(results = catalogItems)
        val media =
            AndroidMediaCatalog(Gateway(mapOf("org.example.music" to BrowserConnect.Connected(browser))), null, clock)
        assertNull("never tried", media.accepted("org.example.music"))
        assertEquals(
            "no observation before a connection, and none invented",
            PlaybackStatus.UNKNOWN,
            media.playback("org.example.music").status
        )

        val r = media.search("org.example.music", "example band", 5) as MediaSearchResponse.Results
        assertEquals(
            listOf(
                MediaItem("artist-1", "Example Band", "12 albums", MediaKind.ARTIST),
                MediaItem("album-1", "Example Album", "Example Band", MediaKind.ALBUM),
                MediaItem("track-1", "Example Song", "Example Band", MediaKind.OTHER),
            ),
            r.items,
        )
        assertEquals(clock.nowMillis(), r.retrievedAtMs)
        assertEquals(listOf("search:example band"), browser.calls)
        assertEquals(PlaybackState(PlaybackStatus.PAUSED, "track-old"), media.playback("org.example.music"))
        assertEquals(true, media.accepted("org.example.music"))

        // The connection stays open, so the next search has a before observation, and it is unchanged after.
        val before = media.playback("org.example.music")
        media.search("org.example.music", "example song", 1)
        assertEquals(before, media.playback("org.example.music"))
        assertTrue(browser.calls.none { it.startsWith("control") })
    }

    @Test
    fun `a refused connection is unsupported, names the reason and is remembered`() = runTest {
        val media = AndroidMediaCatalog(Gateway(mapOf("org.example.closed" to BrowserConnect.Refused)), null, clock)
        val r = media.search("org.example.closed", "anything", 5) as MediaSearchResponse.Unsupported
        assertTrue(r.reason, r.reason.contains("refused Autobahn"))
        assertTrue(r.reason, r.reason.contains("allow-listed"))
        assertEquals(false, media.accepted("org.example.closed"))
        assertEquals(PlaybackStatus.UNKNOWN, media.playback("org.example.closed").status)
    }

    @Test
    fun `a service without search, a missing service and a silent one are each unsupported`() = runTest {
        val gateway = Gateway(
            mapOf("org.example.nosearch" to BrowserConnect.Connected(FakeBrowser(results = null))),
            hang = setOf("org.example.silent"),
        )
        val media = AndroidMediaCatalog(gateway, null, clock, connectTimeoutMs = 2_000)
        val noSearch = media.search("org.example.nosearch", "q", 5) as MediaSearchResponse.Unsupported
        assertTrue(noSearch.reason, noSearch.reason.contains("may not implement search"))
        assertEquals("connected, so browsing was accepted", true, media.accepted("org.example.nosearch"))
        val none = media.search("org.example.none", "q", 5) as MediaSearchResponse.Unsupported
        assertTrue(none.reason, none.reason.contains("doesn't share a media library"))
        val silent = media.search("org.example.silent", "q", 5) as MediaSearchResponse.Unsupported
        assertTrue(silent.reason, silent.reason.contains("didn't answer in time"))
    }

    @Test
    fun `control goes through the connection, else notification access, else is unsupported`() = runTest {
        val browser = FakeBrowser(results = catalogItems)
        val sessions =
            Sessions(granted = false, states = mapOf("org.example.closed" to PlaybackState(PlaybackStatus.PLAYING)))
        val media = AndroidMediaCatalog(
            Gateway(
                mapOf(
                    "org.example.music" to BrowserConnect.Connected(browser),
                    "org.example.closed" to BrowserConnect.Refused
                )
            ),
            sessions, clock,
        )
        media.search("org.example.music", "example", 5)
        assertEquals(MediaControlResponse.Sent, media.control("org.example.music", MediaAction.PLAY, "track-1"))
        assertEquals("control:PLAY:track-1:Example Song", browser.calls.last())
        assertEquals(PlaybackStatus.PLAYING, media.playback("org.example.music").status)

        val off = media.control("org.example.closed", MediaAction.PAUSE, null) as MediaControlResponse.Unsupported
        assertTrue(off.reason, off.reason.contains("notification access, which is off"))
        assertEquals(
            "without access the session is not read",
            PlaybackStatus.UNKNOWN,
            media.playback("org.example.closed").status
        )

        sessions.granted = true
        assertEquals(PlaybackStatus.PLAYING, media.playback("org.example.closed").status)
        assertEquals(MediaControlResponse.Sent, media.control("org.example.closed", MediaAction.PAUSE, null))
        assertEquals(listOf("org.example.closed:PAUSE"), sessions.controls)
    }

    @Test
    fun `connections are bounded and closed`() = runTest {
        val browsers = (1..4).associate { "org.example.app$it" to FakeBrowser(results = emptyList()) }
        val media = AndroidMediaCatalog(
            Gateway(browsers.mapValues { BrowserConnect.Connected(it.value) }),
            null,
            clock,
            maxConnections = 3
        )
        browsers.keys.forEach { media.search(it, "q", 1) }
        assertFalse("the oldest was closed", browsers.getValue("org.example.app1").connected)
        assertTrue(browsers.getValue("org.example.app4").connected)
        media.close()
        assertTrue(browsers.values.none { it.connected })
    }

    /** An active player that takes a request by name, as its session says. */
    private class ByName(val takes: Set<String>, var state: PlaybackState) : ActiveSessions {
        val asked = ArrayList<String>()
        var granted = true
        override fun accessGranted() = granted
        override fun playback(packageName: String) = state
        override fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse? {
            asked += "${action.name} $itemId"
            return MediaControlResponse.Sent
        }

        override fun playsFromSearch(packageName: String) = packageName in takes
        override fun playFromSearch(packageName: String, query: String): MediaControlResponse? {
            asked += "search $query"
            return MediaControlResponse.Sent
        }
    }

    @Test
    fun `a player that refuses browsing can be asked by name, and that is never called confirmed`() = runTest {
        var now = 1_000L
        val sessions = ByName(setOf("org.example.closed", "org.example.nosearch"), PlaybackState(PlaybackStatus.PLAYING, "old"))
        val media = AndroidMediaCatalog(
            Gateway(
                mapOf(
                    "org.example.closed" to BrowserConnect.Refused,
                    "org.example.nosearch" to BrowserConnect.Connected(FakeBrowser(results = null)),
                    "org.example.deaf" to BrowserConnect.Refused,
                )
            ),
            sessions, { now },
        )
        val r = media.search("org.example.closed", " miles davis ", 5) as MediaSearchResponse.ByName
        assertTrue("a search plays nothing", sessions.asked.isEmpty())
        val item = r.item
        assertEquals(MediaKind.OTHER, item.kind)
        assertNull(item.artist)
        assertEquals("the person's own words, and nothing that looks found", "miles davis", item.title)

        assertEquals(PlaybackStatus.PLAYING, media.playback("org.example.closed").status)
        assertEquals(MediaControlResponse.Sent, media.control("org.example.closed", MediaAction.PLAY, item.id))
        assertEquals(listOf("search miles davis"), sessions.asked)
        assertEquals("what is seen now is still the old track", PlaybackStatus.UNKNOWN, media.playback("org.example.closed").status)
        now += 60_000
        assertEquals(PlaybackStatus.PLAYING, media.playback("org.example.closed").status)
        assertTrue(media.control("org.example.closed", MediaAction.QUEUE, item.id) is MediaControlResponse.Unsupported)

        assertTrue(media.search("org.example.nosearch", "jazz", 5) is MediaSearchResponse.ByName)
        // The session does not say it takes one, there is nothing to ask for, or there is no access: the reason stays.
        assertTrue(media.search("org.example.deaf", "jazz", 5) is MediaSearchResponse.Unsupported)
        assertTrue(media.search("org.example.closed", "  ", 5) is MediaSearchResponse.Unsupported)
        sessions.granted = false
        assertTrue(media.search("org.example.closed", "jazz", 5) is MediaSearchResponse.Unsupported)
        assertTrue(media.control("org.example.closed", MediaAction.PLAY, item.id) is MediaControlResponse.Unsupported)
    }

    @Test
    fun `the assistant's opt-in stands before every use of a session, and lets each through`() = runTest {
        val real = ByName(setOf("org.example.closed"), PlaybackState(PlaybackStatus.PAUSED))
        var optedIn = false
        val sessions = OptInSessions({ optedIn }, { real })
        fun uses() = listOf(
            sessions.accessGranted(), sessions.playback("org.example.closed") != null,
            sessions.control("org.example.closed", MediaAction.PAUSE, null) != null,
            sessions.playsFromSearch("org.example.closed"), sessions.playFromSearch("org.example.closed", "jazz") != null,
        )
        assertEquals(List(5) { false }, uses())
        assertTrue(real.asked.isEmpty())
        optedIn = true
        assertEquals(List(5) { true }, uses())
        assertEquals(listOf("PAUSE null", "search jazz"), real.asked)
    }
}
