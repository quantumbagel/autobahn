// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ports.PlaybackRequests
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.assistant.port.Player
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.carlink.CarMediaKeys
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.media.LastMusic
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.places.NavOutcome
import dev.quantumbagel.autobahn.places.Place
import dev.quantumbagel.autobahn.places.PlacePin
import dev.quantumbagel.autobahn.places.PlacesService

/**
 * The person's places for the assistant, which is the only way to correct or remove one: all that [PlacesService] can do. [onCar]: a route opens on
 * the car display. [called]: Home and Work as Autobahn writes them.
 */
internal class KeptPlaces(
    private val places: PlacesService, private val called: (PlacePin) -> String, private val onCar: () -> Boolean,
) : SavedPlacesPort {
    private fun of(p: Place) = SavedPlace(p.label, p.alsoCalled, p.address, p.latitude, p.longitude, p.pin?.let { PlaceRole.valueOf(it.name) })

    private fun of(p: SavedPlace): Place = p.role?.let { PlacePin.valueOf(it.name) }.let { pin ->
        Place(pin?.let(called) ?: p.name, p.address, p.latitude, p.longitude, pin)
    }

    override suspend fun list(): List<SavedPlace> = places.kept().map(::of)

    override suspend fun losing(place: SavedPlace): List<SavedPlace> = places.losing(of(place)).map(::of)

    override suspend fun keep(place: SavedPlace, losing: List<SavedPlace>): PlaceChange {
        val now = places.losing(of(place))
        return if (now.map(::of) == losing) places.store(of(place), now) else PlaceChange.GONE
    }

    private suspend fun on(place: SavedPlace, change: suspend (Place) -> PlaceChange) =
        places.kept().firstOrNull { of(it) == place }?.let { change(it) } ?: PlaceChange.GONE

    override suspend fun rename(place: SavedPlace, name: String): PlaceChange = on(place) { places.rename(it, name) }

    override suspend fun forget(place: SavedPlace): PlaceChange = on(place, places::remove)

    override suspend fun go(name: String, avoid: Set<Avoid>): NavigationResponse =
        when (val went = places.navigate(name, onCar(), replace = true, avoid)) {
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
internal class KeysPlayer(private val played: LastMusic, private val keys: () -> CarMediaKeys) : PlayerPort {
    override fun last(): String? = played.known()

    override suspend fun current(): Player? =
        keys().current()?.let { Player(it.packageName, it.appLabel, it.playback == Playback.PLAYING) }

    override fun begin() = PlaybackRequest(PlaybackRequests.begin())

    override suspend fun perform(action: MediaAction, request: PlaybackRequest): PlayerAnswer {
        val key = when (action) {
            MediaAction.PLAY -> MediaKey.PLAY
            MediaAction.PAUSE -> MediaKey.PAUSE
            MediaAction.NEXT -> MediaKey.NEXT
            MediaAction.PREVIOUS -> MediaKey.PREVIOUS
            MediaAction.QUEUE -> return PlayerAnswer.NothingPlaying
        }
        return when (val done = keys().perform(key, request)) {
            MediaKeyResult.Sent -> PlayerAnswer.Sent
            MediaKeyResult.NeedsAccess -> PlayerAnswer.NeedsAccess
            MediaKeyResult.NothingPlaying -> PlayerAnswer.NothingPlaying
            is MediaKeyResult.Declined -> PlayerAnswer.Declined(done.app)
            MediaKeyResult.Silent -> PlayerAnswer.Silent
        }
    }
}
