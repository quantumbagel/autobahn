// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.edit
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * The list as Autobahn kept it before it moved to [FilePlaces]: one private preferences entry holding the JSON. Opened
 * on first use (the service's first load, on its I/O worker), never while the app starts.
 */
class SharedPreferencesLegacyPlaces(open: () -> SharedPreferences) : LegacyPlaces {
    private val prefs by lazy(open)

    override fun read(): String? = prefs.getString(KEY, null)

    override fun clear() = prefs.edit { remove(KEY) }

    companion object {
        const val FILE: String = "autobahn-places"
        private const val KEY = "places"
    }
}

@DrawableRes
internal fun pinIcon(pin: PlacePin): Int = if (pin == PlacePin.HOME) R.drawable.ic_home else R.drawable.ic_work

@DrawableRes
internal fun placeIcon(place: Place): Int = place.pin?.let(::pinIcon) ?: R.drawable.ic_place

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

/**
 * Destination entry on the phone: type a place, Go starts navigation. Home and Work, then the places kept and gone to,
 * those that fit what is typed. Each opens for its name, its address and removal, and the last row for the map app. Both
 * take the list's place and have their own way back.
 */
@Composable
fun DestinationSheetContent(service: PlacesService, onDone: () -> Unit) {
    // Each time it opens: a map app may have been installed since.
    LaunchedEffect(Unit) { service.look() }
    val state by service.state.collectAsState()
    val maps = service.maps?.state?.collectAsState()?.value
    var text by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    var fresh by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    // Only for what was removed here: an earlier removal is no news when the sheet opens again.
    var offersUndo by rememberSaveable { mutableStateOf(false) }
    val edited = editing
    if (edited != null || choosing) {
        val back = {
            editing = null
            choosing = false
        }
        // Added while a step is open, so it is asked before the Back that closes the sheet.
        BackHandler(onBack = back)
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
            if (edited != null) PlaceEditor(edited, fresh, service, onRemove = { offersUndo = true }, done = back)
            else service.maps?.let { MapAppChoice(it, back) }
        }
        return
    }

    val canGo = state?.available != false
    val clean = if (canGo) PlacesService.clean(text) else null
    val go: () -> Unit = {
        if (clean != null) {
            service.go(clean)
            onDone()
        }
    }
    val edit = { place: Place, new: Boolean ->
        fresh = new
        editing = place
    }
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
        if (canGo) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(PlacesService.MAX_LABEL) },
                label = { Text(stringResource(R.string.places_entry_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                trailingIcon = if (text.isEmpty()) null else ({
                    IconAction(R.drawable.ic_close, stringResource(R.string.places_clear)) { text = "" }
                }),
                modifier = Modifier.fillMaxWidth(),
            )
            PrimaryButton(stringResource(R.string.places_go), go, Modifier.fillMaxWidth(), enabled = clean != null)
        } else {
            Body(stringResource(R.string.places_no_app_title))
            Body(stringResource(R.string.places_no_app_detail), muted = true)
        }
        state?.problem?.let { Body(problemText(it)) }
        val removed = state?.removed.orEmpty()
        if (offersUndo && removed.isNotEmpty()) Removed(removed, onUndo = { service.undoRemoval() })

        val places = state?.places.orEmpty()
        if (clean == null) for (pin in PlacePin.entries) if (places.none { it.pin == pin }) {
            val name = stringResource(pinName(pin))
            ListRow(
                stringResource(if (pin == PlacePin.HOME) R.string.place_add_home else R.string.place_add_work), icon = pinIcon(pin),
                onClick = {
                    // One of that name has been there since places had no pins: it becomes the pinned one, with its address.
                    val named = places.firstOrNull { PlacesService.same(it.label, name) }
                    edit((named ?: Place(name)).copy(saved = true, pin = pin), named == null)
                },
            )
        }
        val row: @Composable (Place) -> Unit = { place ->
            ListRow(
                place.label, icon = placeIcon(place), detail = place.address,
                onClick = {
                    if (canGo) {
                        service.go(place)
                        onDone()
                    } else edit(place, false)
                },
                trailing = {
                    IconAction(R.drawable.ic_edit, stringResource(R.string.place_edit, place.label)) { edit(place, false) }
                },
            )
        }
        val (saved, recent) = matching(places, clean.orEmpty()).partition { it.saved }
        saved.forEach { row(it) }
        if (recent.isNotEmpty()) {
            SectionTitle(stringResource(R.string.places_recent))
            recent.forEach { row(it) }
            if (clean == null) SecondaryButton(
                stringResource(R.string.places_recent_clear),
                {
                    offersUndo = true
                    service.clearRecent()
                },
                Modifier.fillMaxWidth(), icon = R.drawable.ic_trash,
            )
        }
        if (maps != null && maps.installed.size > 1) ListRow(
            stringResource(R.string.places_map_app), icon = R.drawable.ic_navigation,
            detail = maps.installed.firstOrNull { it.packageName == maps.chosen }?.label ?: stringResource(R.string.places_map_app_any),
            onClick = { choosing = true }, trailing = { OpensPage() },
        )
    }
}

/** A step inside the sheet: its name, and the way back to the list. */
@Composable
private fun StepTitle(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconAction(R.drawable.ic_back, stringResource(R.string.action_back), onClick = onBack)
        Text(
            title, Modifier.weight(1f).padding(start = Dash.space1).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, color = LocalPalette.current.onSurface.toColor(),
            maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What has just gone from the list, with the way to bring it back. */
@Composable
private fun Removed(places: List<Place>, onUndo: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space3)) {
        Body(
            places.singleOrNull()?.let { stringResource(R.string.place_removed, it.label) }
                ?: stringResource(R.string.places_recent_cleared),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        SecondaryButton(stringResource(R.string.action_undo), onUndo, icon = R.drawable.ic_undo)
    }
}

/**
 * One place's name and address. A position it came with stays, unless another address is typed. What would take the place of
 * another one is not saved, and says why.
 */
@Composable
private fun PlaceEditor(place: Place, fresh: Boolean, service: PlacesService, onRemove: () -> Unit, done: () -> Unit) {
    val state by service.state.collectAsState()
    var name by rememberSaveable { mutableStateOf(place.label) }
    var address by rememberSaveable { mutableStateOf(place.address.orEmpty()) }
    val label = PlacesService.clean(name)
    val typed = PlacesService.clean(address, PlacesService.MAX_ADDRESS)
    val moved = typed != place.address && typed != null
    val after = label?.let {
        place.copy(
            label = it, saved = true, address = typed, latitude = place.latitude.takeUnless { moved },
            longitude = place.longitude.takeUnless { moved },
        )
    }
    val conflict = after?.let { PlacesService.conflict(state?.places.orEmpty(), place, it) }
    StepTitle(
        when {
            !fresh -> stringResource(R.string.place_edit, place.label)
            place.pin == PlacePin.HOME -> stringResource(R.string.place_home_address)
            else -> stringResource(R.string.place_work_address)
        },
        done,
    )
    // A new Home or Work has its name from the row that was tapped.
    if (!fresh) OutlinedTextField(
        name, { name = it.take(PlacesService.MAX_LABEL) }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.place_name)) }, singleLine = true,
    )
    if (conflict != null) Body(
        stringResource(if (conflict == PlaceConflict.Full) R.string.place_full else R.string.place_name_taken),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    OutlinedTextField(
        address, { address = it.take(PlacesService.MAX_ADDRESS) }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.place_address)) },
    )
    if (after?.hasPosition == true) Body(stringResource(R.string.place_has_position), muted = true)
    Body(stringResource(R.string.places_private), muted = true)
    PrimaryButton(
        stringResource(R.string.action_save),
        {
            if (after != null) service.replace(place, after)
            done()
        },
        Modifier.fillMaxWidth(),
        // Home without an address would be a search for the word.
        enabled = after != null && conflict == null && (place.pin == null || typed != null || place.hasPosition),
    )
    if (!fresh) Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
        if (place.saved && place.pin == null) SecondaryButton(
            stringResource(R.string.places_unsave),
            {
                service.setSaved(place.label, false)
                done()
            },
            Modifier.weight(1f),
        )
        SecondaryButton(
            stringResource(R.string.places_remove),
            {
                onRemove()
                service.remove(place.label)
                done()
            },
            Modifier.weight(1f), icon = R.drawable.ic_trash,
        )
    }
}

/** Which map app routes open in, where there is more than one. */
@Composable
private fun MapAppChoice(maps: MapApps, onBack: () -> Unit) {
    val state by maps.state.collectAsState()
    val scope = rememberCoroutineScope()
    fun choose(packageName: String?) {
        scope.launch(Dispatchers.IO) { maps.choose(packageName) }
    }
    StepTitle(stringResource(R.string.places_map_app), onBack)
    ListRow(
        stringResource(R.string.places_map_app_any), selected = state?.chosen == null,
        detail = stringResource(R.string.places_map_app_any_detail), onClick = { choose(null) },
    )
    for (app in state?.installed.orEmpty()) {
        ListRow(app.label, selected = state?.chosen == app.packageName, onClick = { choose(app.packageName) })
    }
    Body(stringResource(R.string.places_map_app_detail), muted = true)
}

/** [PlacesProblem] in words: what happened to the list and what is kept. */
@Composable
fun problemText(problem: PlacesProblem): String = when (problem) {
    is PlacesProblem.KeptAside -> stringResource(R.string.places_kept_aside)
    is PlacesProblem.Unreadable -> stringResource(R.string.places_unreadable)
    is PlacesProblem.NotSaved -> stringResource(R.string.places_not_saved)
}
