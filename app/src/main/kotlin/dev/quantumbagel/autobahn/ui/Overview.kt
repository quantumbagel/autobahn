// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.ArrangeTarget
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.render.DashboardImages
import dev.quantumbagel.autobahn.render.numbered
import dev.quantumbagel.autobahn.settings.RAIL_POSITIONS
import dev.quantumbagel.autobahn.settings.position
import dev.quantumbagel.autobahn.settings.railIntent
import dev.quantumbagel.autobahn.settings.railPositionLabel
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.roundToInt

// Overview's pictures of layouts and its windows. A picture is rectangles with an icon for what each window holds; it is
// never made from what an app or a tile is showing.

/** One window of a [LayoutPicture], as fractions of the window area. */
internal data class PictureSlot(val pane: Pane, val x: Float, val y: Float, val width: Float, val height: Float)

/** Where the windows of a layout are on one display, without the rail. [ratio] is the window area's width to height. */
internal data class LayoutPicture(val ratio: Float, val slots: List<PictureSlot>)

/**
 * This layout as it would be on [profile], by the solver that places the real windows. Like the dashboard, it leaves out
 * a minimized window and gives the others its room. Null when the display has no room for windows.
 */
internal fun ScreenLayout.picture(rail: RailConfig, solver: LayoutSolver, profile: DisplayProfile): LayoutPicture? {
    val solved = solver.solve(ScreenDocument(layout = this, rail = rail), profile)
    val area = solved.contentDp
    if (area.width <= 0.0 || area.height <= 0.0) return null
    return LayoutPicture(
        ratio = (area.width / area.height).toFloat(),
        slots = solved.panes.map { slot ->
            val b = slot.boundsDp
            PictureSlot(
                Pane(slot.id, slot.content),
                x = ((b.x - area.x) / area.width).toFloat(),
                y = ((b.y - area.y) / area.height).toFloat(),
                width = (b.width / area.width).toFloat(),
                height = (b.height / area.height).toFloat(),
            )
        },
    )
}

/** How many cards of at least [minCardDp] fit side by side. One or two cards never leave more than half a row empty. */
internal fun cardColumns(widthDp: Float, minCardDp: Float, gapDp: Float, cards: Int): Int =
    ((widthDp + gapDp) / (minCardDp + gapDp)).toInt().coerceIn(1, maxOf(2, cards))

/** The proportions of a card when there is no display to draw for. */
internal const val PLAIN_RATIO = 1.6f

/** Between two cards, and between the layouts and what is beside or under them. */
private val GAP = Dash.space4.value

/** A picture's edge, on both sides together. */
private val FRAME = Dash.space1.value * 2

private fun pictureHeight(width: Float, ratio: Float) = (width - FRAME) / ratio + FRAME

private fun pictureWidth(height: Float, ratio: Float) = (height - FRAME) * ratio + FRAME

/**
 * How the layouts are drawn, in dp: [columns] of cards [cardWidth] wide with pictures up to [pictureHeight] high.
 *
 * @param sideWidth the width of the column beside them for the open windows; null puts the windows under them.
 * @param windowsFirst the windows go above the layouts, which are too many to leave room under them.
 */
internal data class OverviewPlan(
    val columns: Int,
    val cardWidth: Float,
    val pictureHeight: Float,
    val sideWidth: Float? = null,
    val windowsFirst: Boolean = false,
) {
    /** What the cards take in all when something is beside them. */
    val width: Float get() = columns * cardWidth + (columns - 1) * GAP

    /** Rename and Delete go below each other where side by side their names would be cut off. */
    fun stacksActions(text: Float): Boolean = width < 304f * text.coerceAtLeast(1f)
}

/**
 * The room under Overview's own actions, in dp. [caption] is what a card needs under its picture, [windows] the height of
 * the open windows when they are under the layouts (0: none), and [minSide] the least width of a column beside the
 * layouts (null: nothing to put there).
 */
internal data class OverviewRoom(
    val width: Float, val height: Float, val caption: Float, val minCard: Float, val windows: Float, val minSide: Float?,
)

/**
 * The largest pictures that leave the open windows on screen: beside a single layout, and under several, or beside those
 * too when that does not make them smaller (it leaves no hole between them). When not all layouts fit, rows of them
 * scroll past the windows beside them; without the width for that the windows come first.
 */
internal fun overviewPlan(room: OverviewRoom, ratio: Float, cards: Int): OverviewPlan {
    val least = if (ratio < 1f) 160f else 104f

    /** With the most columns first. [scrolls]: as many rows as it takes, each low enough to be seen whole. */
    fun plans(beside: Boolean, scrolls: Boolean = false): List<OverviewPlan> = (cards downTo 1).mapNotNull { columns ->
        val minSide = if (beside) room.minSide ?: return@mapNotNull null else 0f
        val width = when {
            !beside -> room.width
            cards == 1 -> minOf(room.width * 0.54f, room.width - minSide - GAP)
            else -> room.width - minSide - GAP
        }
        val cell = (width - GAP * (columns - 1)) / columns
        val byWidth = pictureHeight(cell, ratio)
        // Only a card with the whole width to itself may be smaller: there is no other way to draw it.
        val alone = columns == 1 && !beside
        if (cell <= FRAME || (!alone && (cell < room.minCard || byWidth < least))) return@mapNotNull null
        val rows = if (scrolls) 1 else (cards + columns - 1) / columns
        val height = if (beside) room.height else room.height - room.windows
        val byHeight = (height - GAP * (rows - 1)) / rows - room.caption
        if (byHeight < least && !scrolls) return@mapNotNull null
        val picture = minOf(byWidth, maxOf(byHeight, least), MOST_HEIGHT)
        val card = maxOf(pictureWidth(picture, ratio), minOf(room.minCard, cell))
        val plan = OverviewPlan(columns, card, picture)
        if (beside) plan.copy(sideWidth = room.width - plan.width - GAP) else plan
    }

    val under = plans(beside = false).maxByOrNull { it.pictureHeight }
    val beside = plans(beside = true).maxByOrNull { it.pictureHeight }
    val fits = when {
        beside == null || under == null -> beside ?: under
        cards == 1 || beside.pictureHeight >= under.pictureHeight -> beside
        else -> under
    }
    return fits
        ?: plans(beside = true, scrolls = true).firstOrNull { it.columns > 1 || cards == 1 }
        ?: pagePlan(room.width, ratio, room.minCard, cards).copy(windowsFirst = true)
}

/** Larger pictures say no more, and push the layouts to start from off a tablet's or a phone's first screen. */
private const val MOST_HEIGHT = 360f

/** Cards on a page that scrolls anyway: as many side by side as can be read. */
internal fun pagePlan(width: Float, ratio: Float, minCard: Float, cards: Int): OverviewPlan {
    val columns = cardColumns(width, minCard, GAP, cards)
    val cell = (width - GAP * (columns - 1)) / columns
    return OverviewPlan(columns, cell, minOf(pictureHeight(cell, ratio), if (ratio < 1f) 200f else 224f))
}

/** The least width of a card: a name beside its More button. */
@Composable
internal fun minCardWidth(): Float =
    (if (LocalDashSurface.current == DashSurface.CAR) 164f else 148f) * LocalDensity.current.fontScale.coerceAtLeast(1f)

/** The least width of a starter, whose name is on one line. */
private fun minStarterWidth(car: Boolean, text: Float): Float = (if (car) 360f else 300f) * text

/**
 * [width] and [height] are Overview's, for controls of [target] and a text size of [text]. [saved]: a card has a More
 * button. [hint]: a line under the actions. [changed]: [ChangedLayout] is under them.
 */
internal fun overviewRoom(
    width: Float, height: Float, target: Float, text: Float, minCard: Float,
    saved: Boolean, hint: Boolean, windows: Boolean, starters: Boolean, cards: Int, changed: Boolean = false,
): OverviewRoom {
    val car = target >= Dash.CAR_TARGET.value
    val actions = if (text > STACK_LABELS_ABOVE || width < 304f * text) maxOf(target, 44f + 22f * text) else target
    val label = if (labelInline(width, text)) 0f else 22f * text + Dash.space2.value
    return OverviewRoom(
        width = width,
        height = height - actions - Dash.space3.value - (if (hint && !hintInline(width, text)) 48f * text else 0f) -
            if (changed) changedHeight(width, target, text) + Dash.space3.value else 0f,
        caption = if (saved) maxOf(target, 48f * text) else maxOf(40f, 32f * text),
        minCard = minCard,
        windows = if (windows) label + target + GAP else 0f,
        minSide = when {
            windows -> (if (car) 200f else 144f) * text
            starters && cards == 1 -> minStarterWidth(car, text)
            else -> null
        },
    )
}

private fun labelInline(width: Float, text: Float) = width >= 560f * text

private fun hintInline(width: Float, text: Float) = width >= 560f * text

/**
 * The layouts, the current one marked, and the windows open on it, together on one screen where they fit; then the
 * layouts to start again from. [typingBlocked] is why [textEntry] is off, when it is not for want of a keyboard.
 */
@Composable
internal fun Overview(
    ui: HomeUiState,
    env: SheetEnvironment,
    onIntent: (HomeIntent) -> Unit,
    textEntry: Boolean,
    typingBlocked: String?,
    onSwitched: () -> Unit,
) {
    // A window has its own controls while editing, and opening one is not for driving.
    val idle = !ui.editing && !ui.drive.homeRestricted
    val windows = if (!idle) emptyList() else {
        ui.document?.layout?.let { openWindows(it, env.profile.shape) }.orEmpty()
    }
    val rail = ui.document?.rail ?: RailConfig()
    val recents = LocalWorkspace.current?.takeIf { idle && it.tasksEnabled && it.hasRecents() }
    val anyWindows = windows.isNotEmpty() || recents != null || ui.minimizedWindows.isNotEmpty()
    val hint = typingBlocked.takeIf { !textEntry }
    val target = targetSize().value
    val car = LocalDashSurface.current == DashSurface.CAR
    // One tap on the car display saves under a name made from the windows. Rename changes it, there or on the phone.
    val name = automaticName(ui, env)
    val atOnce = car && textEntry && typingBlocked == null && layoutUnsaved(ui)
    val save: (() -> Unit)? = when {
        atOnce -> ({ onIntent(EditIntent.SaveAs(name)) })
        textEntry -> ({ onIntent(ShellIntent.OpenSheet(Sheet.SaveAs)) })
        else -> null
    }
    val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val least = minCardWidth()

    LayoutLibrary(ui, onIntent, textEntry, env, onSwitched, typingBlocked) { layouts, ratio, cards ->
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxWidth.value
            val room = overviewRoom(
                width, maxHeight.value, target, text, least, saved = layouts.any { it.name != null }, hint = hint != null,
                windows = anyWindows, starters = env.offeredStarters().isNotEmpty(), cards = layouts.size,
                changed = ui.changedLayout != null,
            )
            val plan = overviewPlan(room, ratio, maxOf(1, layouts.size))
            val side = plan.sideWidth
            val startersBeside = side != null && side >= minStarterWidth(car, text)
            val chips: @Composable () -> Unit = {
                if (anyWindows) {
                    WindowChips(
                        ui, env, windows, recents,
                        labelInline = side == null && labelInline(width, text),
                        // One below the other as equal rows where two would hardly ever fit side by side.
                        wide = side != null && side < 240f * text, onIntent,
                    )
                }
            }
            Column(
                Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dash.space3),
            ) {
                OverviewActions(
                    width, text, hint, heading = !plan.windowsFirst,
                    onEdit = if (ui.editing || ui.drive.homeRestricted) null else ({ onIntent(ShellIntent.EnterEdit) }),
                    onSave = save,
                    saveDescription = if (atOnce) stringResource(R.string.layout_save_as, name)
                    else stringResource(R.string.screens_save_as),
                )
                ui.changedLayout?.let { ChangedLayout(it, onIntent) }
                if (plan.windowsFirst) {
                    chips()
                    SectionLabel(stringResource(R.string.screens_title))
                }
                if (layouts.isEmpty()) Body(stringResource(R.string.screens_none), muted = true)
                if (side != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(GAP.dp)) {
                        // A screen reader finishes one column before the other.
                        Box(Modifier.width(plan.width.dp).semantics { isTraversalGroup = true }) { cards(plan) }
                        Column(
                            Modifier.weight(1f).semantics { isTraversalGroup = true },
                            verticalArrangement = Arrangement.spacedBy(Dash.space2),
                        ) {
                            chips()
                            if (startersBeside) Starters(env, rail, onIntent)
                        }
                    }
                } else {
                    cards(plan)
                    if (!plan.windowsFirst) chips()
                }
                if (!startersBeside && env.offeredStarters().isNotEmpty()) {
                    // Until something is saved, starting is what there is to do here. Then it waits behind one row.
                    var starting by rememberSaveable { mutableStateOf(ui.savedScreens.isEmpty()) }
                    Disclosure(
                        stringResource(R.string.overview_start_new), R.drawable.ic_add, starting, { starting = it },
                    ) {
                        Starters(env, rail, onIntent, columns = (width / minStarterWidth(car, text)).toInt().coerceIn(1, 2))
                    }
                }
                // The phone's own rail has its page in Settings. A car's is chosen here, on it or while arranging it.
                if (car || (ui.editing && ui.arranging.target == ArrangeTarget.CONNECTED_CAR)) RailChoice(rail, onIntent)
            }
        }
    }
}

/** Which edge this display's rail is on. The choices open under the row, so they do not take room from the layouts. */
@Composable
private fun RailChoice(rail: RailConfig, onIntent: (HomeIntent) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Disclosure(
        stringResource(R.string.rail_position), R.drawable.ic_layout, open, { open = it },
        detail = stringResource(railPositionLabel(rail.position)),
    ) {
        RAIL_POSITIONS.forEach { position ->
            ListRow(
                stringResource(railPositionLabel(position)), selected = position == rail.position,
                onClick = { onIntent(railIntent(position)) },
            )
        }
    }
}

/** A row that opens [content] under itself, for what is needed seldom. What opens is brought into view. */
@Composable
private fun Disclosure(
    title: String, @DrawableRes icon: Int, open: Boolean, onOpen: (Boolean) -> Unit, detail: String? = null,
    content: @Composable () -> Unit,
) {
    val shown = remember { BringIntoViewRequester() }
    // Not when the page comes up with it open: only a press moves the page.
    var pressed by remember { mutableStateOf(false) }
    Column(
        Modifier.bringIntoViewRequester(shown), verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        ListRow(
            title, detail = detail, icon = icon, onClick = { pressed = !open; onOpen(!open) },
            modifier = Modifier.semantics {
                if (open) collapse { onOpen(false); true } else expand { pressed = true; onOpen(true); true }
            },
            trailing = {
                Icon(
                    painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                    tint = LocalPalette.current.onSurfaceMuted.toColor(),
                    modifier = Modifier.size(20.dp).rotate(if (open) 270f else 90f),
                )
            },
        )
        if (open) content()
    }
    if (open && pressed) LaunchedEffect(shown) {
        withFrameNanos {}
        shown.bringIntoView()
    }
}

/** Compact, at the end of the row under the title and Close; they share the row where it is too narrow for a label. */
@Composable
private fun OverviewActions(
    width: Float, text: Float, hint: String?, heading: Boolean, onEdit: (() -> Unit)?, onSave: (() -> Unit)?,
    saveDescription: String,
) {
    val labelled = width >= 424f * text || (onEdit == null && onSave == null)
    val inline = hint != null && labelled && hintInline(width, text)
    val inset = if (width >= 480f * text) Dash.space4 else Dash.space2
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (labelled) {
            Column(Modifier.weight(1f)) {
                if (heading) SectionLabel(stringResource(R.string.screens_title))
                if (hint != null && inline) Hint(hint)
            }
        }
        if (onEdit != null) {
            LauncherAction(
                R.drawable.ic_edit, R.string.menu_edit, if (labelled) Modifier else Modifier.weight(1f),
                inset = inset, stack = width < 304f * text, action = onEdit,
            )
        }
        if (onSave != null) {
            LauncherAction(
                R.drawable.ic_add, R.string.screens_save_as, if (labelled) Modifier else Modifier.weight(1.15f),
                saveDescription, inset, stack = width < 304f * text, action = onSave,
            )
        }
    }
    if (hint != null && !inline) Hint(hint)
}

/** Whether [ChangedLayout] has its two buttons beside its words. */
private fun changedInline(width: Float, text: Float) = width >= 560f * text

internal fun changedHeight(width: Float, target: Float, text: Float): Float =
    if (changedInline(width, text)) target else target + 28f * text + Dash.space2.value

/** Both actions apply to this saved layout. Saving a new layout is a separate action above them. */
@Composable
internal fun ChangedLayout(name: String, onIntent: (HomeIntent) -> Unit, modifier: Modifier = Modifier, words: Boolean = true) {
    val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val title: @Composable (Modifier) -> Unit = { m ->
            Text(
                stringResource(R.string.layout_changed, name), m.padding(horizontal = Dash.space1),
                style = MaterialTheme.typography.titleMedium, color = LocalPalette.current.onSurface.toColor(),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        val revertWords = stringResource(R.string.layout_revert_to, name)
        val updateWords = stringResource(R.string.layout_update_to, name)
        val buttons: @Composable (Modifier) -> Unit = { m ->
            val roomy = maxWidth.value >= 424f * text
            SecondaryButton(
                stringResource(if (roomy) R.string.layout_discard_changes else R.string.layout_revert),
                { onIntent(EditIntent.RevertScreen(name)) }, m.semantics { contentDescription = revertWords },
                icon = R.drawable.ic_undo.takeIf { roomy },
            )
            PrimaryButton(
                stringResource(if (roomy) R.string.layout_update_saved else R.string.layout_update),
                { onIntent(EditIntent.UpdateScreen(name)) }, m.semantics { contentDescription = updateWords },
                icon = R.drawable.ic_check.takeIf { roomy },
            )
        }
        if (words && changedInline(maxWidth.value, text)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2), verticalAlignment = Alignment.CenterVertically) {
                title(Modifier.weight(1f))
                buttons(Modifier)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                if (words) title(Modifier)
                Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) { buttons(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text, Modifier.padding(horizontal = Dash.space1), color = LocalPalette.current.onSurfaceMuted.toColor(),
        style = if (LocalDashSurface.current == DashSurface.CAR) MaterialTheme.typography.bodyLarge
        else MaterialTheme.typography.bodyMedium,
    )
}

/** [SectionTitle] without its room above, for a label at the top of a column or in a row. */
@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.padding(horizontal = Dash.space1).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = LocalPalette.current.onSurfaceMuted.toColor(),
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The layouts as cards, each with its picture on this display. The button on a saved one shows [manage] for it under its
 * row. Without [env] there is no display to draw for, and a card has the plain layout icon.
 */
@Composable
internal fun LayoutCards(
    layouts: List<Pair<OverviewLayout, LayoutPicture?>>,
    plan: OverviewPlan,
    apps: Map<String, LaunchableApp>,
    env: SheetEnvironment?,
    managed: String?,
    onSwitch: (OverviewLayout) -> Unit,
    onManage: (String) -> Unit,
    manage: @Composable (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(GAP.dp)) {
        layouts.chunked(plan.columns).forEach { line ->
            // The outer cards keep to the margins, as the title and the actions do. Cards are never closer than GAP.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                line.forEach { (row, picture) -> LayoutCard(row, picture, plan, apps, env, onSwitch, onManage) }
                repeat(plan.columns - line.size) { Spacer(Modifier.width(plan.cardWidth.dp)) }
            }
            line.mapNotNull { (row, _) -> row.name }.firstOrNull { it == managed }?.let { name ->
                // The cards can fill the screen: without this, More would seem to do nothing.
                val shown = remember(name) { BringIntoViewRequester() }
                LaunchedEffect(shown) {
                    // It has a place once it has been laid out.
                    withFrameNanos {}
                    shown.bringIntoView()
                }
                Column(
                    Modifier.bringIntoViewRequester(shown), verticalArrangement = Arrangement.spacedBy(Dash.space2),
                ) { manage(name) }
            }
        }
    }
}

@Composable
private fun LayoutCard(
    row: OverviewLayout,
    picture: LayoutPicture?,
    plan: OverviewPlan,
    apps: Map<String, LaunchableApp>,
    env: SheetEnvironment?,
    onSwitch: (OverviewLayout) -> Unit,
    onManage: (String) -> Unit,
) {
    val palette = LocalPalette.current
    val type = MaterialTheme.typography
    val saved = row.name
    // Said here, seen in [ChangedLayout], which names the layout and has what can be done about it.
    val unsaved = stringResource(R.string.screens_active_changed)
    Column(
        Modifier
            .width(plan.cardWidth.dp)
            .clip(RoundedCornerShape(Dash.windowCorner))
            .then(if (saved != null) Modifier.clickable(role = Role.Button) { onSwitch(row) } else Modifier)
            .semantics(mergeDescendants = true) {
                selected = row.current
                if (row.changed) stateDescription = unsaved
            },
    ) {
        if (picture != null && env != null) {
            val names = picture.slots.map { windowLabel(it.pane.content, env, apps) }
            WindowPicture(picture, names, env.images, plan.pictureHeight.dp, active = row.current)
        } else {
            Box(
                Modifier.fillMaxWidth().heightIn(min = targetSize()).background(palette.surfaceRaised.toColor()),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_layout), null, tint = palette.onSurfaceMuted.toColor()) }
        }
        Row(
            Modifier.heightIn(min = if (saved != null) targetSize() else 40.dp).padding(start = Dash.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    saved ?: stringResource(R.string.layout_not_saved),
                    style = type.titleMedium, color = palette.onSurface.toColor(),
                    maxLines = if (row.current && saved != null) 1 else 2, overflow = TextOverflow.Ellipsis,
                )
                if (row.current && saved != null) {
                    Text(
                        stringResource(R.string.screens_active),
                        style = if (LocalDashSurface.current == DashSurface.CAR) type.bodyMedium else type.bodySmall,
                        color = palette.onSurfaceMuted.toColor(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (saved != null) {
                IconAction(R.drawable.ic_more, stringResource(R.string.screens_more, saved)) { onManage(saved) }
            }
        }
    }
}

/**
 * [picture] in its display's proportions, as large as fits. [names] are its windows', also said to a screen reader; null
 * draws it small, with marks only.
 */
@Composable
private fun WindowPicture(
    picture: LayoutPicture, names: List<String>?, images: DashboardImages, maxHeight: Dp, active: Boolean,
) {
    val palette = LocalPalette.current
    val round = if (names == null) Dash.windowCorner / 2 else Dash.windowCorner
    val corner = RoundedCornerShape(round)
    val window = RoundedCornerShape(round / 2)
    val fill = if (names == null) palette.surface else palette.surfaceRaised
    val windows = names.orEmpty().joinToString(", ")
    Layout(
        content = {
            picture.slots.forEachIndexed { i, slot ->
                key(slot.pane.id) {
                    Box(Modifier.clip(window).background(fill.toColor())) {
                        SlotMark(slot.pane.content, names?.get(i), images)
                    }
                }
            }
        },
        modifier = Modifier
            .heightIn(max = maxHeight)
            .clip(corner)
            // The windows' own colours are too close to the sheet's to tell them apart in daylight.
            .background(palette.outline.toColor())
            .then(if (active) Modifier.border(2.dp, palette.accent.toColor(), corner) else Modifier)
            .padding(if (names == null) 2.dp else Dash.space1)
            .aspectRatio(picture.ratio)
            .clearAndSetSemantics { contentDescription = windows },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val placeables = measurables.mapIndexed { i, m ->
            val slot = picture.slots[i]
            m.measure(Constraints.fixed((slot.width * width).roundToInt(), (slot.height * height).roundToInt()))
        }
        layout(width, height) {
            // Not placeRelative: the dashboard is not mirrored for right-to-left languages.
            placeables.forEachIndexed { i, p ->
                p.place((picture.slots[i].x * width).roundToInt(), (picture.slots[i].y * height).roundToInt())
            }
        }
    }
}

/** A layout that is not saved here yet, as it would be on this display. */
@Composable
internal fun LayoutPreview(ui: HomeUiState, layout: ScreenLayout, env: SheetEnvironment) {
    val rail = ui.document?.rail ?: RailConfig()
    val picture = remember(layout, rail, env.solver, env.profile) { layout.picture(rail, env.solver, env.profile) } ?: return
    val names = picture.slots.map { windowLabel(it.pane.content, env, ui.launchables) }
    WindowPicture(picture, names, env.images, maxHeight = MOST_HEIGHT.dp, active = false)
}

/** [picture] beside a name in a row, too small for the windows' names. */
@Composable
internal fun LayoutThumbnail(picture: LayoutPicture?, images: DashboardImages) {
    val side = targetSize() - Dash.space2 * 2
    if (picture == null) {
        Icon(painterResource(R.drawable.ic_layout), null, tint = LocalPalette.current.onSurfaceMuted.toColor())
        return
    }
    // The same width for every layout on this display, so the names line up.
    Box(Modifier.width(side * picture.ratio.coerceIn(0.6f, 1.8f)).clearAndSetSemantics { }, Alignment.Center) {
        WindowPicture(picture, names = null, images, maxHeight = side, active = false)
    }
}

/** What a window in a picture holds: its mark, and its name where that fits whole. An empty one has no mark. */
@Composable
private fun SlotMark(content: PaneContent, name: String?, images: DashboardImages) {
    val palette = LocalPalette.current
    val empty = content == PaneContent.Empty
    Layout(
        content = {
            Text(
                name.orEmpty(), maxLines = 1, softWrap = false,
                style = MaterialTheme.typography.let { if (LocalDashSurface.current == DashSurface.CAR) it.titleSmall else it.labelMedium },
                color = (if (empty) palette.onSurfaceMuted else palette.onSurface).toColor(),
            )
            if (!empty) PaneMark(content, images)
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = Dash.space1.roundToPx()
        val side = minOf(36.dp.roundToPx(), minOf(width, height) / 2)
        val text = measurables[0].measure(Constraints())
        val mark = measurables.getOrNull(1)?.measure(Constraints.fixed(side, side))
        val above = mark?.let { it.height + gap } ?: 0
        val named = name != null && text.width + 2 * gap <= width && above + text.height + 2 * gap <= height
        val top = (height - above - text.height) / 2
        layout(width, height) {
            mark?.place((width - mark.width) / 2, if (named) top else (height - mark.height) / 2)
            if (named) text.place((width - text.width) / 2, top + above)
        }
    }
}

/** What stands for [content]: an app's own launcher icon once it is read, a tile's icon, else the plain window. */
@Composable
private fun PaneMark(content: PaneContent, images: DashboardImages, modifier: Modifier = Modifier) {
    val pkg = when (content) {
        is PaneContent.App -> content.packageName
        is PaneContent.Widget -> content.provider.packageName
        else -> null
    }
    key(pkg) {
        val icon by produceState<ImageBitmap?>(null, images) { value = pkg?.let { images.appIcon(it) } }
        val loaded = icon
        if (loaded != null) {
            Image(loaded, contentDescription = null, modifier = modifier)
        } else {
            Icon(
                painterResource(paneIcon(content)), contentDescription = null, modifier = modifier,
                tint = LocalPalette.current.onSurfaceMuted.toColor(),
            )
        }
    }
}

/** [PaneMark] in the same room for every kind of window, so names line up. */
@Composable
private fun WindowMark(content: PaneContent, images: DashboardImages) {
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { PaneMark(content, images) }
}

@Composable
private fun windowLabel(content: PaneContent, env: SheetEnvironment, apps: Map<String, LaunchableApp>): String =
    if (content is PaneContent.App) content.launchable(apps).label else paneLabel(content, env)

/** Whether what is on screen is in no saved layout under its own name: then there is something to save. */
internal fun layoutUnsaved(ui: HomeUiState): Boolean {
    val name = ui.document?.activeScreen ?: return true
    return ui.changedLayout != null || ui.namedScreens.none { ScreenNames.same(it, name) }
}

/** What the layout on screen is called when nobody types a name ([ScreenNames.automatic]). */
@Composable
internal fun automaticName(ui: HomeUiState, env: SheetEnvironment): String {
    val layout = ui.document?.layout
    val apps = ui.launchables
    val windows = layout?.arrangementFor(env.profile.shape)?.leaves().orEmpty().mapNotNull { id ->
        layout?.content(id)?.takeIf { it != PaneContent.Empty }?.let { windowLabel(it, env, apps) }
    }
    return ScreenNames.automatic(
        windows, ui.namedScreens,
        and = stringResource(R.string.layout_name_and), comma = stringResource(R.string.layout_name_comma),
        fallback = stringResource(R.string.layout_name_plain),
    )
}

/** Every window's name, with equal ones numbered as the window menu numbers them. */
@Composable
internal fun windowNames(ui: HomeUiState, env: SheetEnvironment): Map<PaneId, String> {
    val panes = ui.document?.layout?.panes.orEmpty()
    val apps = ui.launchables
    return panes.map { it.id }.zip(numbered(panes.map { windowLabel(it.content, env, apps) })).toMap()
}

/** The way back for each minimized window, app or tile. Nothing when no window is minimized. */
@Composable
internal fun RestoreWindow(ui: HomeUiState, env: SheetEnvironment, onIntent: (HomeIntent) -> Unit) {
    val names = windowNames(ui, env)
    ui.minimizedWindows.forEach { window -> ListRow(
        title = stringResource(R.string.arrange_restore, names[window.pane].orEmpty()),
        detail = stringResource(R.string.arrange_state_minimized),
        leading = { WindowMark(window.content, env.images) },
        onClick = { windowIntents(ui, window.pane).forEach(onIntent) },
    ) }
}

/** Whether Recent apps has anything Overview does not: an app that was used, or one in a temporary window. */
internal fun offersRecents(used: List<String>, guest: Stage?): Boolean =
    used.isNotEmpty() || guest == Stage.LIVE || guest == Stage.HIDDEN

@Composable
private fun WorkspaceFrame.hasRecents(): Boolean {
    val used by workspace.guests.history.packages.collectAsState()
    val guest by workspace.guests.state.collectAsState()
    return offersRecents(used, guest?.stage)
}

/**
 * The way back for the minimized windows, the [windows] on screen, to look at one of them, and the recent app windows.
 * Holding an app shows its window options, as in Apps.
 */
@Composable
private fun WindowChips(
    ui: HomeUiState,
    env: SheetEnvironment,
    windows: List<Pane>,
    recents: WorkspaceFrame?,
    labelInline: Boolean,
    wide: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    val frame = LocalWorkspace.current
    val names = windowNames(ui, env)
    val apps = ui.launchables
    val minimized = ui.minimizedWindows
    if (minimized.isEmpty() && windows.isEmpty() && recents == null) return
    val label = stringResource(R.string.launcher_open_windows)
    val chip = if (wide) Modifier.fillMaxWidth() else Modifier
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
        if (!labelInline) SectionLabel(label)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Dash.space2),
            verticalArrangement = Arrangement.spacedBy(Dash.space2),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (labelInline) SectionLabel(label, Modifier.padding(end = Dash.space2))
            minimized.forEach { window ->
                WindowChip(
                    stringResource(R.string.arrange_restore, names[window.pane].orEmpty()), chip,
                    state = stringResource(R.string.arrange_state_minimized),
                    onClick = { windowIntents(ui, window.pane).forEach(onIntent) },
                ) { WindowMark(window.content, env.images) }
            }
            windows.forEach { pane ->
                val app = (pane.content as? PaneContent.App)?.launchable(apps)
                WindowChip(
                    names[pane.id].orEmpty(), chip,
                    onLongClick = if (app != null && frame != null) {
                        { frame.workspace.showOptions(app, frame.dispatch) }
                    } else null,
                    action = stringResource(R.string.pane_fullscreen).takeIf { pane.id != ui.document?.fullscreen },
                    onClick = { windowIntents(ui, pane.id).forEach(onIntent) },
                ) { WindowMark(pane.content, env.images) }
            }
            if (recents != null) {
                WindowChip(
                    stringResource(R.string.desktop_tasks), chip,
                    onClick = { recents.workspace.openTasks(recents.dispatch) },
                ) {
                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_screens), contentDescription = null,
                            modifier = Modifier.size(24.dp), tint = LocalPalette.current.onSurface.toColor(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WindowChip(
    label: String,
    modifier: Modifier = Modifier,
    state: String? = null,
    /** What a press does, said by a screen reader. */
    action: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    mark: @Composable () -> Unit,
) {
    val palette = LocalPalette.current
    val options = stringResource(R.string.app_options)
    Row(
        modifier
            .heightIn(min = targetSize())
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .combinedClickable(
                role = Role.Button,
                onClickLabel = action,
                onLongClickLabel = options.takeIf { onLongClick != null },
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .then(if (state != null) Modifier.semantics { stateDescription = state } else Modifier)
            .padding(start = Dash.space3, end = Dash.space4, top = Dash.space1, bottom = Dash.space1),
        horizontalArrangement = Arrangement.spacedBy(Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        mark()
        Text(
            label, style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}
