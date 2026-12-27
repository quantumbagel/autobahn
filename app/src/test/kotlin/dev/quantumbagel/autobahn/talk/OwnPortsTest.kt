// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.MapHost
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.Player
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.carlink.CarMediaKeys
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSessionsPort
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.Transport
import dev.quantumbagel.autobahn.places.InMemoryPlaces
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.places.Place
import dev.quantumbagel.autobahn.places.PlacePin
import dev.quantumbagel.autobahn.places.PlacesService
import dev.quantumbagel.autobahn.places.WindowRoute
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The assistant goes to a kept place and presses pause through the same owners as the person's own taps. */
class OwnPortsTest {
    private class Maps : IntentLauncher {
        val launched = ArrayList<String>()
        override fun handlerLabel(intent: ViewIntent): String = "Maps"
        override fun launch(intent: ViewIntent): Boolean = launched.add(intent.uri)
    }

    @Test
    fun aKeptPlaceGoesToTheMapWindowOfTheDisplayAskedFromAndReplacesARouteThatWasAskedAbout() = runTest {
        val maps = Maps()
        var onCar = true
        val places = PlacesService(
            InMemoryPlaces(
                listOf(
                    Place("Flat", saved = true, address = "4 Oak Lane", pin = PlacePin.HOME), Place("Gym", saved = true), Place("Seen once"),
                ),
            ),
            IntentNavigation(maps) { DisplayMode.PROJECTED }, backgroundScope, StandardTestDispatcher(testScheduler),
            window = { to, car -> if (car) WindowRoute("Car map to ${to.label}", route = true) else null },
            routing = { true },
        )
        val kept = KeptPlaces(places) { onCar }
        assertEquals("only what the person kept", listOf(SavedPlace("Flat", listOf("home")), SavedPlace("Gym")), kept.list())

        val inWindow = kept.go("Flat") as NavigationResponse.Requested
        assertEquals("Car map to 4 Oak Lane", inWindow.app)
        assertEquals(NavigationShown.SHOWN_IN_PANE, inWindow.shown)
        assertTrue(maps.launched.isEmpty())
        assertNull("the assistant has asked: no second question on the tile", places.state.value?.instead)

        // An automation that was told "home" means the same place.
        assertEquals("Flat", (places.navigate("home", onCar = true, replace = true) as NavOutcome.Opened).place)

        onCar = false
        val onPhone = kept.go("Gym") as NavigationResponse.Requested
        assertEquals(NavigationShown.OPENED_ON_PHONE, onPhone.shown)
        assertEquals(1, maps.launched.size)
        assertFalse("it cannot be seen", onPhone.guidanceObserved)
    }

    @Test
    fun aRunningRouteIsKnownToTheAssistantsNavigation() {
        var running = false
        val navigation = IntentNavigation(Maps(), { MapHost(routeRunning = { running }) }) { DisplayMode.LOCAL }
        assertFalse(navigation.routeRunning)
        running = true
        assertTrue(navigation.routeRunning)
    }

    @Test
    fun pauseIsThePlaybackKeyOnTheWheel() = runTest {
        val sent = ArrayList<Transport>()
        var snapshot = MediaSnapshot(MediaConsent.GRANTED, listOf(MediaSession("music", "Music", "Song", "Band", Playback.PLAYING, canNext = false)))
        val port = object : MediaSessionsPort {
            override fun read() = snapshot
            override fun send(packageName: String, transport: Transport): Boolean = sent.add(transport)
        }
        val keys = CarMediaKeys(port, { null }, {}, this, StandardTestDispatcher(testScheduler)) {}
        val player = KeysPlayer { keys }
        assertEquals(Player("music", "Music", playing = true), player.current())
        assertEquals(PlayerAnswer.Sent, player.perform(MediaAction.PAUSE))
        assertEquals(listOf(Transport.PAUSE), sent)
        assertEquals(PlayerAnswer.Declined("Music"), player.perform(MediaAction.NEXT))
        snapshot = MediaSnapshot(MediaConsent.GRANTED)
        assertNull(player.current())
        assertEquals(PlayerAnswer.NothingPlaying, player.perform(MediaAction.PLAY))
        snapshot = MediaSnapshot(MediaConsent.NOT_OPTED_IN)
        assertNull(player.current())
        assertEquals(PlayerAnswer.NeedsAccess, player.perform(MediaAction.PAUSE))
    }
}
