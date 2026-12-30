// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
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
}
