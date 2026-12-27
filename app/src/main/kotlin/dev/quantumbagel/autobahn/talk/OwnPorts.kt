// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.Player
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.carlink.CarMediaKeys
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.places.PlacesService

/** The Navigation tile's own list and "Go", for the assistant: the map window of the display that asked, and the recents. */
internal class KeptPlaces(private val places: PlacesService, private val onCar: () -> Boolean) : SavedPlacesPort {
    override suspend fun list(): List<SavedPlace> = places.kept().map { SavedPlace(it.label, it.alsoCalled) }

    override suspend fun go(name: String): NavigationResponse =
        when (val went = places.navigate(name, onCar(), replace = true)) {
            is NavOutcome.Opened -> NavigationResponse.Requested(
                went.app, guidanceObserved = false,
                when {
                    went.placeOnly -> NavigationShown.PLACE_ONLY
                    went.inWindow -> NavigationShown.SHOWN_IN_PANE
                    else -> NavigationShown.OPENED_ON_PHONE
                },
            )

            is NavOutcome.Failed -> NavigationResponse.Unavailable(went.reason)
            is NavOutcome.Waiting -> NavigationResponse.Unavailable("a route is running")
            null -> NavigationResponse.Unavailable("the place has no name")
        }
}

/** The player the wheel's playback keys and the automations press, for the assistant's "pause" and "next". */
internal class KeysPlayer(private val keys: () -> CarMediaKeys) : PlayerPort {
    override suspend fun current(): Player? =
        keys().current()?.let { Player(it.packageName, it.appLabel, it.playback == Playback.PLAYING) }

    override suspend fun perform(action: MediaAction): PlayerAnswer {
        val key = when (action) {
            MediaAction.PLAY -> MediaKey.PLAY
            MediaAction.PAUSE -> MediaKey.PAUSE
            MediaAction.NEXT -> MediaKey.NEXT
            MediaAction.PREVIOUS -> MediaKey.PREVIOUS
            MediaAction.QUEUE -> return PlayerAnswer.NothingPlaying
        }
        return when (val done = keys().perform(key)) {
            MediaKeyResult.Sent -> PlayerAnswer.Sent
            MediaKeyResult.NeedsAccess -> PlayerAnswer.NeedsAccess
            MediaKeyResult.NothingPlaying -> PlayerAnswer.NothingPlaying
            is MediaKeyResult.Declined -> PlayerAnswer.Declined(done.app)
            MediaKeyResult.Silent -> PlayerAnswer.Silent
        }
    }
}
