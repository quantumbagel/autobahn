// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.render.tileControl
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.tiles.TileRenderer
import dev.quantumbagel.autobahn.tiles.TILE_PADDING
import dev.quantumbagel.autobahn.tiles.TileEmpty
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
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

/**
 * The navigation tile: "Where to?" along the top opens destination entry on the phone (or says to park), then the
 * saved and recent places as large rows that start a route, and a line when there is something to say about the last one. The header and the rows
 * sit exactly where [PlacesTileModel.targetAt] looks for them. A route opens in a window that shows a map on the display that
 * was tapped, else in the person's navigation app on the phone; the line says which.
 */
class PlacesTileRenderer(
    private val service: PlacesService,
    private val frames: StateFlow<VehicleFrame>,
    private val restrictions: StateFlow<Boolean>,
    private val turn: StateFlow<NextTurn?>,
) : TileRenderer {
    override val title: Int get() = R.string.tile_places

    @Composable
    override fun Content(context: TileContext) {
        LaunchedEffect(Unit) { service.load() }
        val data by service.state.collectAsState()
        val frame by frames.collectAsStateWithLifecycle()
        val enabled by restrictions.collectAsStateWithLifecycle()
        val turn by turn.collectAsState()
        val state = remember(data, frame.view.decision, enabled, turn) {
            PlacesTileModel.from(data, frame.view.decision, enabled, turn)
        }
        val palette = LocalPalette.current
        val muted = palette.onSurfaceMuted.toColor()
        val ready = state as? PlacesTileState.Ready ?: return
        if (!ready.available) {
            val car = LocalDashSurface.current == DashSurface.CAR
            TileEmpty(
                R.drawable.ic_navigation, stringResource(R.string.places_no_app_title),
                detail = stringResource(if (car) R.string.places_no_app_detail_car else R.string.places_no_app_detail),
            )
            return
        }
        Column(Modifier.fillMaxSize()) {
            // "Where to?": drawn as the field it stands for, inside the header's target.
            Box(
                Modifier.fillMaxWidth().height(PlacesTileModel.HEADER_DP.dp)
                    .tileControl(RectDp(0.0, 0.0, context.widthDp.toDouble(), PlacesTileModel.HEADER_DP))
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .padding(start = Dash.space3, end = Dash.space3, top = Dash.space3),
            ) {
                Row(
                    Modifier.fillMaxSize().clip(Dash.control).background(palette.surfaceRaised.toColor())
                        .padding(horizontal = Dash.space4),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_navigation), contentDescription = null,
                        tint = (if (ready.typing == null) palette.onSurface else palette.onSurfaceMuted).toColor(),
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(Dash.space3))
                    Text(
                        stringResource(if (ready.typing == null) R.string.places_enter else R.string.places_enter_parked),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Normal,
                        color = (if (ready.typing == null) palette.onSurface else palette.onSurfaceMuted).toColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val top = PlacesTileModel.top(ready.band)
            val footerFits = context.heightDp >= top + PlacesTileModel.FOOTER_DP
            val failed = (ready.last as? NavOutcome.Failed)?.let { stringResource(R.string.places_failed, it.place) }
            if (ready.band) Box(
                Modifier.fillMaxWidth().height(PlacesTileModel.BAND_DP.dp).padding(horizontal = Dash.space3),
            ) {
                val instead = ready.instead
                if (instead != null) Instead(instead, context) else ready.turn?.let { Turn(it, failed.takeUnless { footerFits }) }
            }
            val rows = PlacesTileModel.rows(context.heightDp.toDouble(), ready.band, ready.says)
            Column(Modifier.weight(1f).fillMaxWidth()) {
                if (ready.places.isEmpty() && !ready.band) {
                    Box(Modifier.fillMaxSize().padding(TILE_PADDING), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.places_none), style = MaterialTheme.typography.bodyLarge,
                            color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    ready.places.take(rows).forEachIndexed { index, place ->
                        val y = top + index * PlacesTileModel.ROW_DP
                        Row(
                            Modifier.fillMaxWidth().height(PlacesTileModel.ROW_DP.dp)
                                .tileControl(RectDp(0.0, y, context.widthDp.toDouble(), PlacesTileModel.ROW_DP))
                                .semantics(mergeDescendants = true) { role = Role.Button }
                                .padding(horizontal = Dash.space3 + Dash.space4),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painterResource(placeIcon(place)), contentDescription = null,
                                tint = (if (place.saved) palette.onSurface else palette.onSurfaceMuted).toColor(),
                                modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.width(Dash.space3))
                            Text(
                                place.label, style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Normal,
                                color = palette.onSurface.toColor(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            // In the smallest window the band takes this line's room, and says itself that a route failed.
            val says = footer(ready, failed)
            if (footerFits && says != null) Box(
                Modifier.fillMaxWidth().height(PlacesTileModel.FOOTER_DP.dp)
                    .padding(horizontal = Dash.space3 + Dash.space4),
                contentAlignment = Alignment.CenterStart,
            ) {
                val wrong = ready.problem != null || failed != null
                Text(
                    text = says,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (wrong) palette.onSurface.toColor() else muted,
                    maxLines = if (LocalDensity.current.fontScale <= 1f) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    /** How far, what to do, and when the person arrives, or in place of that what [failed]. */
    @Composable
    private fun Turn(turn: NextTurn, failed: String?) {
        val palette = LocalPalette.current
        Row(
            Modifier.fillMaxSize().semantics(mergeDescendants = true) {}.padding(horizontal = Dash.space4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space4),
        ) {
            Text(
                turn.distance, style = MaterialTheme.typography.headlineMedium, color = palette.onSurface.toColor(),
                maxLines = 1,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    turn.turn ?: turn.road.orEmpty(), style = MaterialTheme.typography.titleLarge,
                    // The band keeps its height, which at a large text size holds one line of this and one below.
                    color = palette.onSurface.toColor(), overflow = TextOverflow.Ellipsis,
                    maxLines = if (failed == null) 3 - labelLines() else 1,
                )
                val more = listOfNotNull(
                    turn.road.takeIf { turn.turn != null }, turn.eta?.let { stringResource(R.string.turn_arrival, it) } ?: turn.left,
                )
                if (failed != null) Text(
                    failed, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge, color = palette.onSurface.toColor(),
                    maxLines = 3 - labelLines(), overflow = TextOverflow.Ellipsis,
                ) else if (more.isNotEmpty()) Text(
                    more.joinToString("  ·  "), style = MaterialTheme.typography.bodyLarge,
                    color = palette.onSurfaceMuted.toColor(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    /** A route is running: whether to give it up for [place]. The answers are where [PlacesTileModel] looks for them. */
    @Composable
    private fun Instead(place: Place, context: TileContext) {
        val palette = LocalPalette.current
        val half = context.widthDp / 2.0
        val top = PlacesTileModel.HEADER_DP + PlacesTileModel.QUESTION_DP
        val height = PlacesTileModel.BAND_DP - PlacesTileModel.QUESTION_DP
        val style = MaterialTheme.typography.titleMedium.copy(lineHeight = TextUnit.Unspecified)
        // 16 dp where the text size leaves room for that in the question's one line.
        val least = with(LocalDensity.current) { maxOf(12.sp.toDp(), 16.dp).toSp() }
            .takeIf { it.value < style.fontSize.value } ?: 12.sp
        Column(Modifier.fillMaxSize()) {
            Text(
                stringResource(R.string.route_replace, place.label),
                Modifier.height(PlacesTileModel.QUESTION_DP.dp).padding(horizontal = Dash.space4)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = style, color = palette.onSurface.toColor(),
                maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(least, style.fontSize),
            )
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                Answer(R.string.route_keep, palette.surfaceRaised, palette.onSurface, RectDp(0.0, top, half, height))
                Answer(R.string.route_go, palette.accent, palette.onAccent, RectDp(half, top, half, height))
            }
        }
    }

    @Composable
    private fun RowScope.Answer(text: Int, ground: Int, ink: Int, target: RectDp) {
        Box(
            Modifier.weight(1f).fillMaxHeight().tileControl(target).semantics { role = Role.Button }
                .padding(vertical = Dash.space1).clip(Dash.control).background(ground.toColor()),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(text), style = MaterialTheme.typography.titleLarge, color = ink.toColor(),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }

    /** Null when the places above say it all. Where a route opens is explained until there is one to show it. */
    @Composable
    private fun footer(state: PlacesTileState.Ready, failed: String?): String? {
        state.problem?.let { return problemText(it) }
        return when (val last = state.last) {
            // One that waits is asked about above the list.
            null, is NavOutcome.Waiting ->
                if (state.places.isEmpty()) stringResource(R.string.places_opens_own_app) else null
            is NavOutcome.Opened -> stringResource(
                when {
                    last.inWindow -> if (last.placeOnly) R.string.places_window_place else R.string.places_window_route
                    last.placeOnly -> R.string.places_opened_place_only
                    else -> R.string.places_opened
                },
                last.app, last.place,
            )

            is NavOutcome.Failed -> failed
        }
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
