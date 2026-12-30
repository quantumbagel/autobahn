// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.MediaSearchResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaCatalogTest {
    /** Some players ignore what comes over their media library and act on the keys their session gets, so those go first. */
    @Test
    fun aPlainCommandGoesToTheActiveSessionAndAnItemToTheLibraryItIsFrom() = runTest {
        val asked = ArrayList<String>()
        var active = true
        val library = object : MediaBrowserHandle {
            override val connected = true
            override suspend fun search(query: String) = BrowserSearch.NoResults
            override fun playback(): PlaybackState? = null
            override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?): MediaControlResponse {
                asked += "library $action $itemId"
                return MediaControlResponse.Sent
            }

            override fun disconnect() = Unit
        }
        val sessions = object : ActiveSessions {
            override fun accessGranted() = true
            override fun playback(packageName: String): PlaybackState? = null
            override fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse? {
                if (!active) return null
                asked += "session $action $itemId"
                return MediaControlResponse.Sent
            }

            override fun playsFromSearch(packageName: String) = false
            override fun playFromSearch(packageName: String, query: String): MediaControlResponse? = null
        }
        val gateway = object : MediaBrowserGateway {
            override suspend fun connect(packageName: String) = BrowserConnect.Connected(library)
        }
        val catalog = AndroidMediaCatalog(gateway, sessions, Clock { testScheduler.currentTime })

        catalog.control("com.example.tunes", MediaAction.PAUSE, null)
        catalog.control("com.example.tunes", MediaAction.PLAY, "track-1")
        active = false
        catalog.control("com.example.tunes", MediaAction.PLAY, null)
        assertEquals(listOf("session PAUSE null", "library PLAY track-1", "library PLAY null"), asked)
    }

    /** An app that hides its library, asked by name, shows the old song for a moment. The new one's name is what tells them apart. */
    @Test
    fun whatPlaysAfterAnAppWasAskedByNameIsUnknownUntilItNamesSomethingNew() = runTest {
        var shown = PlaybackState(PlaybackStatus.PLAYING, "old", "Morning Static", "The Placeholders")
        val sessions = object : ActiveSessions {
            override fun accessGranted() = true
            override fun playback(packageName: String) = shown
            override fun control(packageName: String, action: MediaAction, itemId: String?) = MediaControlResponse.Sent
            override fun playsFromSearch(packageName: String) = true
            override fun playFromSearch(packageName: String, query: String) = MediaControlResponse.Sent
        }
        val gateway = object : MediaBrowserGateway {
            override suspend fun connect(packageName: String) = BrowserConnect.Refused
        }
        val app = "com.example.tunes"
        val catalog = AndroidMediaCatalog(gateway, sessions, Clock { testScheduler.currentTime })
        val words = (catalog.search(app, "chlorine", 5) as MediaSearchResponse.ByName).item

        catalog.control(app, MediaAction.PLAY, words.id)
        assertEquals(PlaybackStatus.UNKNOWN, catalog.playback(app).status)
        shown = PlaybackState(PlaybackStatus.PLAYING, "new", "Chlorine", "Twenty One Pilots")
        assertEquals(shown, catalog.playback(app))
        // The same song again names nothing new, so it takes the whole wait.
        catalog.control(app, MediaAction.PLAY, words.id)
        assertEquals(PlaybackStatus.UNKNOWN, catalog.playback(app).status)
        testScheduler.advanceTimeBy(5_000)
        assertEquals(shown, catalog.playback(app))
    }
}
