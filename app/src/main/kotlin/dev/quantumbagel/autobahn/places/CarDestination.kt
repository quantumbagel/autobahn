// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.Dictation
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.CarField
import dev.quantumbagel.autobahn.ui.CarKeyboard
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.hearingProblem

/** Places whose name or address has [text] in it, those that start with it first. */
internal fun matching(places: List<Place>, text: String): List<Place> {
    val part = PlacesService.clean(text) ?: return places
    return places.filter { it.label.contains(part, ignoreCase = true) || it.address?.contains(part, ignoreCase = true) == true }
        .sortedByDescending { it.label.startsWith(part, ignoreCase = true) }
}

/**
 * The address of [place] on a display that passengers can read: only where [text] is found in it and not in the name, or
 * nobody could tell why the place is offered.
 */
internal fun addressShown(place: Place, text: String): String? {
    val part = PlacesService.clean(text) ?: return null
    return place.address?.takeIf { it.contains(part, ignoreCase = true) && !place.label.contains(part, ignoreCase = true) }
}

/**
 * "Where to?" on the car display, without the phone: say it, type it on Autobahn's own keyboard, or pick a place. What was
 * said is shown first and goes nowhere until Go is pressed. The keyboard has its own way back to the places.
 */
@Composable
internal fun ColumnScope.CarDestination(service: PlacesService, dictation: Dictation, onDone: () -> Unit) {
    LaunchedEffect(Unit) { service.look() }
    DisposableEffect(dictation) { onDispose { dictation.cancel() } }
    val state by service.state.collectAsState()
    val hearing by dictation.state.collectAsState()
    var text by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    // The text is what was heard, untouched.
    var heard by remember { mutableStateOf(false) }
    val clean = PlacesService.clean(text)
    fun go(place: Place) {
        service.go(place, onCar = true)
        onDone()
    }

    fun go() {
        clean?.let {
            service.go(it, onCar = true)
            onDone()
        }
    }
    if (state?.available == false) {
        Body(stringResource(R.string.places_no_app_title))
        Body(stringResource(R.string.places_no_app_detail_car), muted = true)
        return
    }
    val listening = hearing.listening
    val hint = stringResource(
        when {
            hearing.speaking -> R.string.message_go_on
            listening -> R.string.message_listening
            else -> R.string.places_entry_label
        },
    )
    if (typing) {
        // The place that fits what was typed so far has its room from the start, or the keys would move under the finger.
        val match = clean?.let { matching(state?.places.orEmpty(), it).firstOrNull() }
        val keys = remember { FocusRequester() }
        // With the knob the keys come first, not the way back.
        FocusSurface(keys)
        Row(
            Modifier.fillMaxWidth().heightIn(min = Dash.CAR_TARGET), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            IconAction(R.drawable.ic_back, stringResource(R.string.places_keyboard_back)) { typing = false }
            CarField(text, hint, Modifier.weight(0.6f), onClear = { text = "" })
            Box(Modifier.weight(0.4f)) {
                if (match != null) SecondaryButton(match.label, { go(match) }, Modifier.fillMaxWidth(), icon = placeIcon(match))
            }
        }
        CarKeyboard(
            text, PlacesService.MAX_LABEL, stringResource(R.string.places_go), enabled = clean != null,
            onText = {
                text = it
                heard = false
            },
            onDone = ::go, modifier = Modifier.weight(1f, fill = false).focusRequester(keys).focusGroup(),
        )
        return
    }
    CarField(text, hint, onClear = { text = "" })
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        val trouble = hearing.problem?.let(::hearingProblem) ?: R.string.message_nothing_heard.takeIf { hearing.silence }
        if (trouble != null) Body(stringResource(trouble))
        state?.problem?.let { Body(problemText(it)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
            val say: () -> Unit = {
                text = ""
                dictation.start {
                    text = it.take(PlacesService.MAX_LABEL)
                    heard = true
                }
            }
            when {
                listening -> {
                    SecondaryButton(stringResource(R.string.action_cancel), dictation::cancel, Modifier.weight(1f))
                    PrimaryButton(stringResource(R.string.message_done), dictation::finish, Modifier.weight(1f), hearing.speaking)
                }

                clean != null -> {
                    SecondaryButton(
                        stringResource(if (heard) R.string.places_say_again else R.string.places_say), say, Modifier.weight(1f),
                        icon = R.drawable.ic_mic,
                    )
                    SecondaryButton(stringResource(R.string.places_edit_heard), { typing = true }, Modifier.weight(1f))
                    PrimaryButton(stringResource(R.string.places_go), ::go, Modifier.weight(1f))
                }

                else -> {
                    SecondaryButton(stringResource(R.string.places_type), { typing = true }, Modifier.weight(1f))
                    PrimaryButton(stringResource(R.string.places_say), say, Modifier.weight(1f), icon = R.drawable.ic_mic)
                }
            }
        }
        for (place in matching(state?.places.orEmpty(), text)) {
            ListRow(place.label, icon = placeIcon(place), detail = addressShown(place, text), onClick = { go(place) })
        }
    }
}
