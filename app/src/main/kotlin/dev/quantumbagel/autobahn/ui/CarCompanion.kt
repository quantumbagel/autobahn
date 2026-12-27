// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.ForCar
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.TileRenderers
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The phone's Home while a car display runs: what the car shows, the layouts to switch between, and Stop. It is not a
 * second dashboard. The previews are the solver's rectangles for the car's own display, never its content. Without a car it
 * says why the last connection failed and offers the ways to connect.
 *
 * Stop is outside the scrolling part, and nothing else ever takes its place. Nothing here depends on whether the car is
 * moving.
 *
 * A wide, short window (a phone held sideways) has the preview on the left, sized to the room above Stop, and what can
 * be done with it on the right. Any other window has one column.
 *
 * Call it inside `AutobahnTheme` where [CarCompanionState.visible] is true. [onStopSimulated] ends a simulated session,
 * which `CarProjection` does not own; without it the page has no Stop for one.
 */
@Composable
fun CarCompanion(
    container: AppContainer,
    ui: HomeUiState,
    state: CarCompanionState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onStopSimulated: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val source by container.carSources.collectAsStateWithLifecycle()
    val projection = source.state.collectAsStateWithLifecycle()
    val session by remember(projection) { derivedStateOf { companionSession(projection.value) } }
    val wireless by WirelessProjection.state.collectAsStateWithLifecycle()
    val status by container.car.state.collectAsStateWithLifecycle()

    val transport = when {
        source.simulated -> CompanionTransport.SIMULATED
        wireless.active -> CompanionTransport.WIRELESS
        else -> CompanionTransport.USB
    }
    val link = companionLink(session.phase, transport == CompanionTransport.WIRELESS)
    val onCar by container.controller.carState.collectAsStateWithLifecycle()
    // The page is about the car's layout.
    val document = onCar.document
    val profile = status.profile.takeIf { link != CompanionLink.NONE && link != CompanionLink.STOPPING && document != null }
    val carMode = container.prefs.startChoice != StartChoice.THIS_DEVICE
    val actions = companionActions(
        link,
        hasLayout = profile != null && document != null,
        carMode = carMode,
        stoppable = transport != CompanionTransport.SIMULATED || onStopSimulated != null,
    )

    val stop = rememberStopCheck(link)
    val title = stringResource(R.string.car_companion_title)
    val car = status.carName ?: stringResource(R.string.car_companion_your_car)
    val shown = if (document == null || profile == null) null else Shown(
        name = remember(document, ui.savedScreens) {
            overviewLayouts(document, ui.savedScreens).first { it.current }.name
        },
        geometry = remember(document, profile) { container.solver.solve(document, profile).geometry() },
    )

    // Update and Revert belong with switching: they act on the same layouts, and only while the car shows one.
    val changed = onCar.changedLayout.takeIf { profile != null && CompanionAction.SWITCH_LAYOUT in actions }
    val forCar: (HomeIntent) -> Unit = { container.controller.onIntent(if (it is EditIntent) ForCar(it) else it) }
    val layoutWords: @Composable (Boolean) -> Unit = { short ->
        if (shown != null) FigureWords(
            changed?.let { stringResource(R.string.layout_changed, it) } ?: shown.name
                ?: stringResource(R.string.car_companion_unsaved),
            short,
            onEdit = if (profile != null && CompanionAction.EDIT_LAYOUT in actions) ({
                editFor(profile).forEach(container.controller::onIntent)
            }) else null,
        )
        // The name above says that it is changed.
        if (shown != null && changed != null) ChangedLayout(
            changed, forCar, Modifier.padding(top = Dash.space3), words = false,
        )
    }
    val rows = if (profile != null && document != null && CompanionAction.SWITCH_LAYOUT in actions) {
        remember(document, ui.savedScreens, profile) {
            companionLayouts(document, ui.savedScreens).map { row ->
                val alone = document.copy(layout = row.layout, fullscreen = null)
                row to container.solver.solve(alone, profile).geometry()
            }.takeIf { it.size > 1 }.orEmpty()
        }
    } else emptyList()
    val choices: @Composable (Dp?) -> Unit = { cards ->
        if (rows.isNotEmpty()) LayoutChoices(rows, cards) { name ->
            forCar(EditIntent.SwitchTo(name))
        }
    }
    val words = companionWords(link, session.phase, transport, wireless)
    val cable by CarProjection.cableOffered.collectAsStateWithLifecycle()
    val lines = listOfNotNull(words.step, R.string.car_touch_off.takeIf { session.touchOff }).map { stringResource(it) }
    val find: () -> Unit = {
        val idle = !container.carSources.value.state.value.link.isLive && !WirelessProjection.state.value.active
        // A start Android refuses comes back as the session's reason.
        if (idle && CarProjection.carModeAllowed()) CarProjection.lookForCar(context)
    }
    val notice: (@Composable () -> Unit)? = when {
        link == CompanionLink.NONE ->
            ({ NoCar(container, session, wireless, carMode, find.takeIf { CompanionAction.FIND_CAR in actions }) })

        cable -> ({
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                if (lines.isNotEmpty()) Notice(lines)
                CableOffer()
            }
        })
        lines.isNotEmpty() -> ({ Notice(lines) })
        else -> null
    }
    val dashboard: @Composable () -> Unit = {
        ListRow(
            title = stringResource(R.string.car_companion_phone_dashboard),
            icon = R.drawable.ic_phone,
            onClick = { state.showDashboard() },
            trailing = { OpensPage() },
        )
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(LocalPalette.current.surface.toColor())
            .safeDrawingPadding()
            .semantics { paneTitle = title },
    ) {
        val text = LocalDensity.current.fontScale
        // From the window alone, so Stop keeps its place and size while the session changes what is above it.
        val wide = companionWide(maxWidth.value, maxHeight.value, text)
        val short = wide || maxHeight < SHORT
        val page = Modifier
            .widthIn(max = if (wide) WIDE_PAGE else Dash.pageWidth)
            .fillMaxWidth()
            .padding(horizontal = MARGIN)
        val contentWidth = (minOf(maxWidth, WIDE_PAGE) - MARGIN * 2).value
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val viewport = maxHeight.value
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        page.padding(
                            top = if (short) SHORT_GAP else Dash.space6,
                            bottom = if (short) SHORT_GAP else Dash.space4,
                        ),
                        verticalArrangement = Arrangement.spacedBy(if (short) SHORT_GAP else Dash.space6),
                    ) {
                        Header(
                            title = status.carName.takeIf { link != CompanionLink.NONE } ?: title,
                            status = stringResource(words.status),
                            live = link == CompanionLink.CONNECTED,
                            microphoneOpen = session.microphoneOpen,
                            short = short,
                            onOpenSettings = onOpenSettings,
                        )
                        val geometry = shown?.geometry
                        val picture: @Composable (Dp) -> Unit = { height ->
                            if (geometry != null) Figure(shown.name, car, geometry, container.tiles, height)
                        }
                        if (wide) {
                            Row(horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP)) {
                                val plan = geometry?.let { widePlan(contentWidth, viewport, it.ratio, text) }
                                if (plan != null) {
                                    // A dp of slack: rounding to pixels must not make the height the tighter limit.
                                    Box(Modifier.width(plan.previewWidth.dp)) { picture((plan.previewHeight + 1f).dp) }
                                } else if (notice != null) {
                                    Box(Modifier.weight(1f)) { notice() }
                                }
                                Column(
                                    Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SHORT_GAP),
                                ) {
                                    val room = wideRoom(viewport, text)
                                    val cards = geometry != null && plan != null && cardsFit(
                                        if (changed != null) room - Dash.TARGET.value - SHORT_GAP.value else room,
                                        plan.sideWidth, geometry.ratio, rows.size, text,
                                    )
                                    layoutWords(true)
                                    if (geometry != null) notice?.invoke()
                                    choices(if (cards) WIDE_CARD_PICTURE.dp else null)
                                    dashboard()
                                }
                            }
                        } else {
                            if (shown != null) Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                                // Without the height for both, the name and Edit come before the preview.
                                if (short) layoutWords(true)
                                picture((viewport * 0.8f).coerceIn(MIN_PREVIEW_HEIGHT, PREVIEW_HEIGHT).dp)
                                if (!short) layoutWords(false)
                            }
                            choices(if (short) null else CARD_PICTURE)
                            notice?.invoke()
                            dashboard()
                        }
                    }
                }
            }

            if (CompanionAction.STOP in actions) Dock(
                page, short,
                text = stringResource(
                    when {
                        link == CompanionLink.CONNECTING -> R.string.car_companion_cancel
                        link == CompanionLink.STOPPING && !stop.late -> R.string.car_companion_stopping
                        else -> R.string.car_companion_stop
                    },
                ),
                enabled = link != CompanionLink.STOPPING || stop.late,
                note = if (stop.late) stringResource(R.string.car_companion_stop_late) else null,
                onClick = {
                    // Never gated. The source is read now: a cable can replace a simulated session at any moment.
                    if (container.carSources.value.simulated) onStopSimulated?.invoke()
                    else CarProjection.stop(context)
                    stop.asked()
                },
            )
        }
    }
}

/** The layout on the car. No [name]: not a saved one. */
private class Shown(val name: String?, val geometry: LayoutGeometry?)

private val MARGIN = Dash.space6
private val COLUMN_GAP = Dash.space6
private val SHORT_GAP = Dash.space3

/** Below this height the page gives up spacing before it gives up what is in sight. */
private val SHORT = 480.dp

/** The widest the two columns get, margins included. */
private val WIDE_PAGE = 1280.dp
private const val PREVIEW_HEIGHT = 320f
private const val MIN_PREVIEW_WIDTH = 220f
private const val MIN_PREVIEW_HEIGHT = 104f

/** Edit beside the layout's name. With large text it goes below, so the column stops growing at [SIDE_TEXT]. */
private const val MIN_SIDE = 300f
private const val SIDE_TEXT = 1.4f

/** From here on two layouts side by side have room for their names; the preview gets the rest. */
private const val FULL_SIDE = 420f

/** The preview's frame around the windows, both sides. */
private val FRAME = Dash.space1.value * 2

/** The most a layout's picture is high on its card, in one column and beside the preview. */
private val CARD_PICTURE = 96.dp
private const val WIDE_CARD_PICTURE = 80f

private fun minSide(text: Float): Float = MIN_SIDE * text.coerceIn(1f, SIDE_TEXT)

/** Whether a window of this size (dp, without the system bars) has the preview beside the rest instead of above it. */
internal fun companionWide(width: Float, height: Float, text: Float): Boolean =
    height <= width * 0.75f && width >= MARGIN.value * 2 + MIN_PREVIEW_WIDTH + COLUMN_GAP.value + minSide(text)

/** The two columns in dp. */
internal data class WidePlan(val previewWidth: Float, val previewHeight: Float, val sideWidth: Float)

/** The wide header: Settings' target, or the name over the status when text is larger than that. */
internal fun wideHeader(text: Float): Float = maxOf(Dash.TARGET.value, 52f * text)

/** The height left for the columns in the [viewport] above Stop. */
internal fun wideRoom(viewport: Float, text: Float): Float = viewport - wideHeader(text) - SHORT_GAP.value * 3

/**
 * The largest preview of [ratio] that is whole in the [viewport] above Stop, under the header, and leaves the other
 * column the room its actions need. [width] is the page without its margins.
 */
internal fun widePlan(width: Float, viewport: Float, ratio: Float, text: Float): WidePlan {
    val room = width - COLUMN_GAP.value
    val least = minSide(text)
    val side = (room * 0.48f).coerceIn(least, maxOf(least, FULL_SIDE))
    val height = wideRoom(viewport, text).coerceAtLeast(MIN_PREVIEW_HEIGHT)
    val preview = minOf(room - side, (height - FRAME) * ratio + FRAME)
    return WidePlan(preview, (preview - FRAME) / ratio + FRAME, room - preview)
}

/**
 * Whether [count] layouts as cards, two to a line with the picture over the name, leave the current name with Edit and
 * Phone dashboard in the [room] too, in a column [side] wide. Otherwise each is one line high.
 */
internal fun cardsFit(room: Float, side: Float, ratio: Float, count: Int, text: Float): Boolean {
    if (text > LARGE_TEXT) return false
    val gap = SHORT_GAP.value
    val picture = minOf(WIDE_CARD_PICTURE, ((side - gap) / 2 - Dash.space2.value * 2) / ratio + FRAME)
    // Two lines of name: a long one must not push Phone dashboard under Stop.
    val card = picture + Dash.space2.value * 3 + 40f * text
    val lines = (count + 1) / 2
    return 2 * Dash.TARGET.value + gap + lines * (card + gap) <= room
}

/**
 * Notices a Stop that did not end the session, from the session's real state, also one asked for elsewhere (the
 * notification, the Car page): Stop must not stay disabled behind a session that hangs while stopping.
 */
private class StopCheck {
    var taps by mutableIntStateOf(0)
    var late by mutableStateOf(false)

    fun asked() {
        taps++
    }
}

@Composable
private fun rememberStopCheck(link: CompanionLink): StopCheck {
    val check = remember { StopCheck() }
    val ended = link == CompanionLink.NONE
    val stopping = link == CompanionLink.STOPPING
    LaunchedEffect(check.taps, ended, stopping) {
        check.late = false
        if (ended) {
            check.taps = 0
        } else if (stopping || check.taps > 0) {
            delay(STOP_LATE_MILLIS)
            check.late = true
        }
    }
    return check
}

private const val STOP_LATE_MILLIS = 5_000L

@Composable
private fun Header(
    title: String,
    status: String,
    live: Boolean,
    microphoneOpen: Boolean,
    short: Boolean,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalPalette.current
    Row(Modifier.heightIn(min = Dash.TARGET), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                color = palette.onSurface.toColor(),
                maxLines = if (short) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            FlowRow(
                Modifier.padding(top = if (short) 0.dp else Dash.space1),
                horizontalArrangement = Arrangement.spacedBy(Dash.space4),
            ) {
                Row(
                    Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (live) {
                        Box(Modifier.size(8.dp).background(palette.accent.toColor(), CircleShape))
                        Spacer(Modifier.width(Dash.space2))
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onSurfaceMuted.toColor(),
                    )
                }
                // Not said when it appears: the microphone that opens would hear it.
                if (microphoneOpen) Row(
                    Modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_mic), contentDescription = null,
                        tint = palette.accent.toColor(), modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(Dash.space1))
                    Text(
                        stringResource(R.string.control_center_microphone_car),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onSurface.toColor(),
                    )
                }
            }
        }
        TextButton(
            onClick = onOpenSettings,
            shape = Dash.control,
            colors = ButtonDefaults.textButtonColors(contentColor = palette.onSurface.toColor()),
            modifier = Modifier.heightIn(min = Dash.TARGET),
        ) {
            Icon(painterResource(R.drawable.ic_settings), contentDescription = null, Modifier.size(22.dp))
            Spacer(Modifier.width(Dash.space2))
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Without a car: what went wrong with its first step, and the ways to connect. [onFind] null: cars are ignored. */
@Composable
private fun NoCar(
    container: AppContainer,
    session: CompanionSession,
    wireless: WirelessStatus,
    carMode: Boolean,
    onFind: (() -> Unit)?,
) {
    val lines = if (!carMode) listOf(stringResource(R.string.car_mode_off_detail))
    else listOfNotNull(wirelessFailure(wireless, session) ?: session.reason, session.fixes.firstOrNull())
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
        if (lines.isNotEmpty()) Notice(lines)
        if (carMode && !wireless.active) {
            WirelessFixButton(wireless.problem)
            WirelessSetup(container, remember(wireless) { mutableStateOf(null) }, retry = false, knownOnly = true)
        }
        if (onFind != null) PrimaryButton(
            stringResource(R.string.car_find), onFind, Modifier.fillMaxWidth(), icon = R.drawable.ic_cable,
        )
    }
}

/** Why wireless failed, as the Car page words it; null when it did not, or when the session itself knows better. */
@Composable
private fun wirelessFailure(wireless: WirelessStatus, session: CompanionSession): String? {
    if (wireless.failure == null) return null
    if (wireless.failure == WirelessStage.SESSION && wireless.problem == null && session.reason != null) return null
    val detail = wirelessDetail(wireless, session.phase)?.let { stringResource(it) } ?: return null
    return if (wireless.problem != WirelessProblem.TIMEOUT) detail
    else stringResource(R.string.projection_timeout, detail)
}

@Composable
private fun layoutDescription(name: String?, car: String): String =
    if (name == null) stringResource(R.string.car_companion_current_for, car)
    else stringResource(R.string.car_companion_layout_for, name, car)

/** The layout's windows, each with its kind: a tile's name, "App" for any app, or that it is empty. */
@Composable
private fun Figure(name: String?, car: String, geometry: LayoutGeometry, tiles: TileRenderers, maxHeight: Dp) {
    val kinds = geometry.windows.map { w ->
        stringResource(
            when {
                w.empty -> R.string.pane_empty
                w.tile != null -> tiles[w.tile].title
                else -> R.string.car_companion_app
            },
        )
    }
    val description = layoutDescription(name, car) + ": " + kinds.joinToString(", ")
    Box(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.TopCenter,
    ) { GeometryPreview(geometry, kinds, maxHeight, corner = Dash.windowCorner, frame = Dash.space1, mark = 32.dp) }
}

@Composable
private fun FigureWords(name: String, short: Boolean, onEdit: (() -> Unit)?) {
    val palette = LocalPalette.current
    val words: @Composable (Modifier) -> Unit = { m ->
        Text(
            name,
            style = MaterialTheme.typography.titleLarge,
            color = palette.onSurface.toColor(),
            maxLines = if (short) 2 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
            modifier = m.semantics { heading() },
        )
    }
    val edit: @Composable (Modifier) -> Unit = { m ->
        if (onEdit != null) {
            SecondaryButton(stringResource(R.string.car_companion_edit), onEdit, m, icon = R.drawable.ic_edit)
        }
    }
    if (LocalDensity.current.fontScale > LARGE_TEXT) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
            words(Modifier.fillMaxWidth())
            edit(Modifier.fillMaxWidth())
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            words(Modifier.weight(1f).padding(end = Dash.space3))
            edit(Modifier)
        }
    }
}

/** From here on side-by-side labels would be cut off, so they stack. */
private const val LARGE_TEXT = 1.3f

/**
 * Each layout as a card with a picture up to [cards] high over its name. Null: one line high, with the picture beside
 * the name where both have room.
 */
@Composable
private fun LayoutChoices(
    choices: List<Pair<OverviewLayout, LayoutGeometry?>>,
    cards: Dp?,
    onSwitch: (String) -> Unit,
) {
    val label = stringResource(R.string.car_companion_choose)
    val large = LocalDensity.current.fontScale > LARGE_TEXT
    BoxWithConstraints(Modifier.selectableGroup().semantics { contentDescription = label }) {
        val columns = if (large) 1 else 2
        val pictures = cards != null || large || maxWidth >= COMPACT_PAIR
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
            choices.chunked(columns).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(Dash.space3)) {
                    line.forEach { (row, geometry) ->
                        LayoutChoice(
                            row.name, row.current, geometry.takeIf { pictures }, cards, Modifier.weight(1f),
                        ) {
                            if (!row.current) row.name?.let(onSwitch)
                        }
                    }
                    repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Two one-line layouts side by side need this much for their pictures, or their names are cut off. */
private val COMPACT_PAIR = 360.dp

@Composable
private fun LayoutChoice(
    name: String?,
    selected: Boolean,
    geometry: LayoutGeometry?,
    cards: Dp?,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val shownName = name ?: stringResource(R.string.car_companion_unsaved)
    val card = modifier
        .clip(Dash.control)
        .background(palette.surfaceRaised.toColor())
        .then(if (selected) Modifier.border(2.dp, palette.accent.toColor(), Dash.control) else Modifier)
        .selectable(selected, role = Role.RadioButton, onClick = onClick)
        .semantics { contentDescription = shownName }
        .heightIn(min = Dash.TARGET)
        .padding(Dash.space2)
    val picture: @Composable (Modifier, Dp) -> Unit = { m, height ->
        if (geometry != null) Box(m, contentAlignment = Alignment.Center) {
            GeometryPreview(geometry, null, height, corner = 8.dp, frame = 2.dp, mark = 16.dp)
        }
    }
    val label: @Composable (Modifier) -> Unit = { m ->
        Row(
            m.padding(horizontal = Dash.space1).heightIn(min = 24.dp).clearAndSetSemantics { },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                shownName,
                style = MaterialTheme.typography.labelLarge,
                color = palette.onSurface.toColor(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    painterResource(R.drawable.ic_check), contentDescription = null,
                    tint = palette.accent.toColor(), modifier = Modifier.size(20.dp),
                )
            }
        }
    }
    if (cards == null) {
        Row(
            card, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space1),
        ) {
            picture(Modifier.width(64.dp), 40.dp)
            label(Modifier.weight(1f))
        }
    } else {
        Column(card, verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            picture(Modifier.fillMaxWidth(), cards)
            label(Modifier)
        }
    }
}

/**
 * The preview's colours. The windows' fill is close to what is around it in every palette, so [edge] draws each one's
 * outline: it stands out from both in day, night and high contrast.
 */
internal data class PreviewTones(val field: Int, val window: Int, val empty: Int, val edge: Int)

internal fun previewTones(p: Palette): PreviewTones =
    PreviewTones(field = p.background, window = p.surfaceRaised, empty = p.surface, edge = p.onSurfaceMuted)

/**
 * [geometry] as plain rectangles in its display's proportions, as large as fits under [maxHeight]. [kinds] says what
 * each window is; null draws marks only. An empty window has the page's own tone and no mark.
 */
@Composable
private fun GeometryPreview(
    geometry: LayoutGeometry,
    kinds: List<String>?,
    maxHeight: Dp,
    corner: Dp,
    frame: Dp,
    mark: Dp,
) {
    val tones = previewTones(LocalPalette.current)
    val window = RoundedCornerShape(corner / 2)
    Layout(
        content = {
            geometry.windows.forEachIndexed { i, w ->
                Box(
                    Modifier
                        .clip(window)
                        .background((if (w.empty) tones.empty else tones.window).toColor())
                        .border(1.dp, tones.edge.toColor(), window),
                ) { WindowKind(w, kinds?.get(i), mark) }
            }
        },
        modifier = Modifier
            .heightIn(max = maxHeight)
            .clip(RoundedCornerShape(corner))
            .background(tones.field.toColor())
            .padding(frame)
            .aspectRatio(geometry.ratio)
            .clearAndSetSemantics { },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val placeables = measurables.mapIndexed { i, m ->
            val w = geometry.windows[i]
            m.measure(
                Constraints.fixed(
                    (w.width * width).roundToInt().coerceAtLeast(0),
                    (w.height * height).roundToInt().coerceAtLeast(0),
                ),
            )
        }
        layout(width, height) {
            // Not placeRelative: the car display is not mirrored for right-to-left languages.
            placeables.forEachIndexed { i, p ->
                val w = geometry.windows[i]
                p.place((w.x * width).roundToInt(), (w.y * height).roundToInt())
            }
        }
    }
}

/** A window's mark over its [kind]. The mark never outgrows the window; a name that does not fit whole is left out. */
@Composable
private fun WindowKind(window: WindowShape, kind: String?, mark: Dp) {
    val palette = LocalPalette.current
    val ink = (if (window.empty) palette.onSurfaceMuted else palette.onSurface).toColor()
    Layout(
        content = {
            Text(
                kind.orEmpty(), style = MaterialTheme.typography.labelMedium, color = ink,
                maxLines = 1, softWrap = false,
            )
            if (!window.empty) Icon(
                painterResource(window.tile?.let(::tileIcon) ?: R.drawable.ic_apps),
                contentDescription = null, tint = ink,
            )
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = Dash.space1.roundToPx()
        val side = minOf(mark.roundToPx(), minOf(width, height) / 2)
        val icon = measurables.getOrNull(1)?.measure(Constraints.fixed(side, side))
        val text = measurables[0].measure(Constraints())
        val above = if (icon == null) 0 else icon.height + gap
        val named = kind != null && text.width + 2 * gap <= width && above + text.height + 2 * gap <= height
        val top = (height - above - text.height) / 2
        layout(width, height) {
            icon?.place((width - icon.width) / 2, if (named) top else (height - icon.height) / 2)
            if (named) text.place((width - text.width) / 2, top + above)
        }
    }
}

@Composable
private fun Notice(lines: List<String>) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        lines.forEach {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = palette.onSurface.toColor())
        }
    }
}

@Composable
private fun Line() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalPalette.current.outline.toColor()))
}

/** Stop, the page's one fixed control, below the scrolling part. Its label wraps rather than being cut off. */
@Composable
private fun Dock(
    modifier: Modifier,
    short: Boolean,
    text: String,
    enabled: Boolean,
    note: String?,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Line()
    Column(
        modifier.padding(
            top = if (short) Dash.space2 else Dash.space4,
            bottom = if (short) Dash.space3 else Dash.space6,
        ),
        verticalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurface.toColor(),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = Dash.control,
            colors = ButtonDefaults.buttonColors(
                containerColor = palette.onSurface.toColor(),
                contentColor = palette.surface.toColor(),
                disabledContainerColor = palette.surfaceRaised.toColor(),
                disabledContentColor = palette.onSurfaceMuted.toColor(),
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = Dash.TARGET),
        ) {
            Icon(painterResource(R.drawable.ic_stop), contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(Dash.space2))
            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}
