// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import kotlinx.serialization.json.Json

@DrawableRes
internal fun pinIcon(pin: PlacePin): Int = if (pin == PlacePin.HOME) R.drawable.ic_home else R.drawable.ic_work

@StringRes
internal fun pinName(pin: PlacePin): Int = if (pin == PlacePin.HOME) R.string.place_home else R.string.place_work

/** [place] as Home or Work: called that, with what it was called as the address where it had none. */
internal fun pinned(place: Place, pin: PlacePin, name: String): Place =
    place.copy(label = name, saved = true, pin = pin, address = place.address ?: place.label.takeIf { !place.hasPosition })

/** Keeps a place through a rotation. An empty text stands for none. */
internal val PlaceSaver = Saver<Place?, String>(
    save = { place -> place?.let { Json.encodeToString(Place.serializer(), it) }.orEmpty() },
    restore = { text -> if (text.isEmpty()) null else Json.decodeFromString(Place.serializer(), text) },
)

/** [PlacesProblem] in words: what happened to the list and what is kept. */
@Composable
fun problemText(problem: PlacesProblem): String = when (problem) {
    is PlacesProblem.KeptAside -> stringResource(R.string.places_kept_aside)
    is PlacesProblem.Unreadable -> stringResource(R.string.places_unreadable)
    is PlacesProblem.NotSaved -> stringResource(R.string.places_not_saved)
}
