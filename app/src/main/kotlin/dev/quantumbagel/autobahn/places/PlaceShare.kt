// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.net.toUri
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import kotlinx.coroutines.launch

/**
 * Where another app hands Autobahn an address, a map link or a `geo:` place. It is shown first; nothing is kept or opened
 * before a button is pressed. It takes text only, reads no file and follows no link.
 */
class PlaceShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = when (intent.action) {
            // The subject is often the place's name, which some apps leave out of the text.
            Intent.ACTION_SEND ->
                PlaceLinks.read(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT))

            Intent.ACTION_VIEW -> PlaceLinks.read(intent.dataString?.takeIf { it.startsWith("geo:", ignoreCase = true) })
            else -> SharedPlace.Nothing
        }
        val container = (application as AutobahnApplication).container
        enableEdgeToEdge()
        setContent {
            val theme = container.controller.state.value.document?.theme ?: ThemeRef()
            val dark = isSystemInDarkTheme()
            val palette = remember(theme, dark) { ThemeResolver.resolve(theme, dark) }
            AutobahnTheme(palette, theme) {
                val title = stringResource(R.string.place_share_title)
                val outside = stringResource(R.string.panel_outside)
                Box(Modifier.fillMaxSize()) {
                    // Beside the sheet and not around it: what the sheet says would be read as the words of this button.
                    Box(
                        Modifier.matchParentSize().background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA))
                            .focusProperties { canFocus = false }
                            .semantics {
                                contentDescription = outside
                                traversalIndex = 1f
                            }
                            .clickable(
                                remember { MutableInteractionSource() }, indication = null,
                                onClickLabel = stringResource(R.string.action_close), onClick = ::finish,
                            ),
                    )
                    Surface(
                        Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(Dash.space2)
                            .widthIn(max = Dash.pageWidth).fillMaxWidth().semantics { paneTitle = title },
                        shape = Dash.panel, color = palette.surface.toColor(), contentColor = palette.onSurface.toColor(),
                    ) {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()).padding(Dash.space4),
                            verticalArrangement = Arrangement.spacedBy(Dash.space2),
                        ) {
                            when (shared) {
                                is SharedPlace.Found -> FoundPlace(shared.place, container, ::say, ::finish)

                                is SharedPlace.LinkOnly -> {
                                    Title(title, ::finish)
                                    Body(stringResource(R.string.place_share_link_only))
                                    PrimaryButton(
                                        stringResource(R.string.place_share_open_link), { openLink(shared.link) }, Modifier.fillMaxWidth(),
                                    )
                                }

                                SharedPlace.Nothing -> {
                                    Title(title, ::finish)
                                    Body(stringResource(R.string.place_share_nothing))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun say(message: Int, name: String) =
        Toast.makeText(applicationContext, getString(message, name), Toast.LENGTH_SHORT).show()

    private fun openLink(link: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(applicationContext, R.string.places_no_app, Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}

/** What the sheet is about now, with Close, and with a way back where this is a step inside it. */
@Composable
private fun Title(text: String, onClose: () -> Unit, onBack: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconAction(R.drawable.ic_back, stringResource(R.string.action_back), onClick = onBack)
        Text(
            text, Modifier.weight(1f).padding(horizontal = Dash.space1).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, color = LocalPalette.current.onSurface.toColor(),
            maxLines = 1 + labelLines(), overflow = TextOverflow.Ellipsis,
        )
        IconAction(R.drawable.ic_close, stringResource(R.string.action_close), onClick = onClose)
    }
}

/**
 * The place, where it can go, and Save, which asks for a name and whether it is Home or Work. A running route ends, and a
 * place that is kept already goes, only after a yes. It closes once what was asked for has happened, and otherwise says that
 * it did not.
 */
@Composable
private fun FoundPlace(found: Place, container: AppContainer, say: (message: Int, name: String) -> Unit, close: () -> Unit) {
    val service = container.places
    LaunchedEffect(Unit) { service.look() }
    val state by service.state.collectAsState()
    // Null until it is known: a button must not change where it leads under the finger.
    val mapOnCar by produceState<Boolean?>(null) { value = container.mapOnCar() }
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(found.label) }
    var saving by rememberSaveable { mutableStateOf(false) }
    // The display a route was asked for on, and the place to keep, while each waits for a yes.
    var instead by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var replacing by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf<Place?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    val label = PlacesService.clean(name)
    val place = if (label == null) found else found.copy(
        // Renaming a place that was only words must not lose the words the map app looks for.
        label = label, address = found.address ?: found.label.takeIf { l -> !found.hasPosition && l != label },
    )
    val places = state?.places.orEmpty()

    fun start(onCar: Boolean) {
        busy = true
        failed = false
        scope.launch {
            val went = service.open(place, onCar)
            busy = false
            instead = null
            failed = went !is NavOutcome.Opened
            if (went is NavOutcome.Opened) {
                // On the phone the map app is in front by now.
                if (onCar && went.inWindow) say(R.string.place_share_on_car, place.label)
                close()
            }
        }
    }

    fun go(onCar: Boolean) {
        if (routeAhead.running.value != null) instead = onCar else start(onCar)
    }

    fun keep(kept: Place, sure: Boolean = false) {
        if (!sure && PlacesService.conflict(places, null, kept) is PlaceConflict.Replaces) {
            replacing = kept
            return
        }
        busy = true
        failed = false
        scope.launch {
            val stored = service.store(kept, kept)
            busy = false
            replacing = null
            failed = !stored
            if (stored) {
                say(R.string.place_share_saved, kept.label)
                close()
            }
        }
    }

    val back = {
        when {
            replacing != null -> replacing = null
            instead != null -> instead = null
            else -> saving = false
        }
        failed = false
    }
    BackHandler(enabled = !busy && (saving || instead != null || replacing != null), onBack = back)

    val asked = instead
    val new = replacing
    val wide = Modifier.fillMaxWidth()
    when {
        new != null -> {
            val question = when (new.pin) {
                PlacePin.HOME -> stringResource(R.string.place_replace_home)
                PlacePin.WORK -> stringResource(R.string.place_replace_work)
                null -> stringResource(R.string.place_replace_named, new.label)
            }
            Title(question, close, back)
            (PlacesService.conflict(places, null, new) as? PlaceConflict.Replaces)?.places.orEmpty().forEach {
                Body(listOfNotNull(it.label, it.address).joinToString(", "), muted = true)
            }
            PrimaryButton(stringResource(R.string.place_replace_confirm), { keep(new, sure = true) }, wide, !busy)
            SecondaryButton(stringResource(R.string.place_replace_keep), back, wide, !busy)
        }

        asked != null -> {
            Title(stringResource(R.string.route_replace, place.label), close, back)
            PrimaryButton(stringResource(R.string.route_go), { start(asked) }, wide, !busy)
            SecondaryButton(stringResource(R.string.route_keep), back, wide, !busy)
        }

        saving -> {
            Title(stringResource(R.string.place_share_save_title), close, back)
            OutlinedTextField(
                name, { name = it.take(PlacesService.MAX_LABEL) }, wide,
                label = { Text(stringResource(R.string.place_name)) }, singleLine = true,
            )
            place.address?.let { Body(it, muted = true) }
            // Until the list was read, nobody can say what this would replace.
            val ready = !busy && label != null && state != null
            val full = PlacesService.conflict(places, null, place) == PlaceConflict.Full
            if (full) Body(stringResource(R.string.place_full))
            PrimaryButton(stringResource(R.string.places_save), { keep(place) }, wide, ready && !full)
            Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                for (pin in PlacePin.entries) {
                    val called = stringResource(pinName(pin))
                    SecondaryButton(
                        stringResource(if (pin == PlacePin.HOME) R.string.place_set_home else R.string.place_set_work),
                        { keep(pinned(place, pin, called)) }, Modifier.weight(1f), ready, pinIcon(pin),
                    )
                }
            }
        }

        else -> {
            Title(place.label, close)
            place.address?.let { Body(it) }
            if (place.hasPosition) Body(stringResource(R.string.place_has_position), muted = true)
            val ready = !busy && mapOnCar != null
            when {
                state?.available == false -> Body(stringResource(R.string.places_no_app))
                mapOnCar == true -> {
                    PrimaryButton(stringResource(R.string.place_go_car), { go(true) }, wide, ready)
                    SecondaryButton(stringResource(R.string.place_go_phone), { go(false) }, wide, ready)
                }

                else -> PrimaryButton(stringResource(R.string.places_go), { go(false) }, wide, ready)
            }
            SecondaryButton(stringResource(R.string.place_share_save), { saving = true }, wide, !busy)
        }
    }
    val said = when {
        // A map on the car display can take a few seconds to start.
        busy -> if (saving) null else stringResource(R.string.place_share_sent, place.label)
        !failed -> null
        saving -> state?.problem?.let { problemText(it) } ?: stringResource(R.string.places_not_saved)
        else -> stringResource(R.string.places_failed, place.label)
    }
    if (said != null) Body(said, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
