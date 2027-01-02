// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.scrollToIndex
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.AppSet
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.iconScale
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The apps of the set view. [first] are the ones to have beside the sets, most wanted first. */
@Immutable
data class DeskApps(
    val all: List<DeskApp> = emptyList(), val first: List<String> = emptyList(),
    val loading: Boolean = false, val retry: (() -> Unit)? = null,
) {
    val names: Map<String, String> = all.associate { it.key to it.label }
}

/** What a press in the set view does. */
internal class SetActions(
    val visit: (Int) -> Unit,
    val closeSet: (Int) -> Unit,
    val closeWindow: (Int, PaneId) -> Unit,
    val takeOut: (Int, PaneId) -> Unit,
    val options: (Int, PaneId) -> Unit,
    val app: (DeskApp, RectDp?) -> Unit,
    val addHere: (DeskApp, RectDp?) -> Unit,
    val closeApp: (DeskApp) -> Unit,
    val newSet: () -> Unit,
    val insert: (before: Int) -> Unit,
    val list: (open: Boolean) -> Unit,
    val sets: () -> Unit,
    /** What the knob does by being held on an app or a set. */
    val holdApp: (DeskApp) -> Unit,
    val holdSet: (Int) -> Unit,
    val moveSet: (Int, Int) -> Unit,
    /** The app the knob holds. A press on a set, or on New set, puts it there. */
    val taken: DeskApp? = null,
) {
    companion object {
        /** Does what [latest] does by then, and stays the same meanwhile: nothing in the set view is composed again for it. */
        fun of(taken: DeskApp?, latest: () -> SetActions) = SetActions(
            visit = { latest().visit(it) }, closeSet = { latest().closeSet(it) }, takeOut = { set, id -> latest().takeOut(set, id) },
            closeWindow = { set, id -> latest().closeWindow(set, id) },
            addHere = { app, origin -> latest().addHere(app, origin) },
            options = { set, id -> latest().options(set, id) },
            app = { app, origin -> latest().app(app, origin) }, closeApp = { latest().closeApp(it) },
            newSet = { latest().newSet() }, insert = { latest().insert(it) }, list = { latest().list(it) }, sets = { latest().sets() }, holdApp = { latest().holdApp(it) },
            holdSet = { latest().holdSet(it) }, moveSet = { set, to -> latest().moveSet(set, to) }, taken = taken,
        )
    }
}

/** An app in the preview, including during a drag. */
@Immutable
internal class Member(val id: PaneId, val content: PaneContent)

/** What the set view shows. [stands] is where the windows of each set are. [current] is the set on screen: closed, the view must not follow that while the sets move. */
@Immutable
internal class SetsSeen(
    val plan: FarPlan, val run: AppRun, val apps: DeskApps, val sets: List<AppSet>, val current: Int, val plates: Map<Int, List<Member>>, val carry: Carry?,
    val way: HomeWay? = null, val stands: Map<Int, Map<PaneId, RectDp>> = emptyMap(),
)

/** One line under the apps while nothing is open: something that isn't set up yet, and the way there. [close]: what the person doesn't want can go. */
@Immutable
class HomeWay(val words: String, val icon: Int, val close: (() -> Unit)? = null, val go: () -> Unit)

/** Absolute placement uses display coordinates. Words and navigation icons use the reader's direction. */
internal val LocalDeskDirection = staticCompositionLocalOf { LayoutDirection.Ltr }

@Composable
internal fun rememberPickerText(apps: DeskApps, scale: Float): PickerText {
    val measure = rememberTextMeasurer()
    val title = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    val name = MaterialTheme.typography.titleSmall
    val tabs = listOf(stringResource(R.string.sets_apps), stringResource(R.string.sets_open))
    val actions = listOf(stringResource(R.string.sets_new), stringResource(R.string.action_cancel))
    val density = LocalDensity.current.density
    return remember(measure, title, name, tabs, actions, apps.names, scale, density) {
        val display = Density(density, scale)
        fun width(label: String, style: TextStyle) = measure.measure(
            label, style, softWrap = false, maxLines = 1, density = display,
        ).size.width / density.toDouble()
        PickerText(
            tabs.maxOf { width(it, title) } + 20, actions.maxOf { width(it, title) } + 52,
            apps.names.mapValues { (_, label) -> width(label, name) },
        )
    }
}

internal const val HEAD_DP = FarPlan.TARGET

/** The room for a [HomeWay], and the line itself. */
internal const val WAY_DP = 72.0

/** One line under Apps before the first app, in letters of the usual size. */
internal const val HINT_DP = 30.0

/** What stands beside the sets comes in with them, and nothing crosses. */
internal fun Strip.farness(): Float = ((zoom.value - 0.4) / 0.45).coerceIn(0.0, 1.0).toFloat()

/** The picture of one set: what its apps looked like last, each at its place. While something is held over it, how it would be then. */
@Composable
internal fun SetPicture(
    plate: Plate, contents: (PaneId) -> PaneContent?, pictures: Pictures, images: DashboardImages, plan: FarPlan, strip: Strip, key: Int, mine: PaneId?,
) {
    val palette = LocalPalette.current
    val paper = palette.surface.toColor()
    val held = palette.surfaceRaised.toColor()
    val ink = palette.onSurface.toColor()
    // In high contrast paper has the color of what it lies on.
    val line = palette.outline.toColor().takeIf { palette.appearance == Appearance.HIGH_CONTRAST }
    val c = plan.content
    Box(
        Modifier.layoutId(c).graphicsLayer { stripped(strip, key, plan) }.clearAndSetSemantics { }.drawBehind {
            for ((id, pose) in plate.poses) {
                val r = pose.rect
                val at = Rect(Offset(((r.x - c.x) * density).toFloat(), ((r.y - c.y) * density).toFloat()), Size((r.width * density).toFloat(), (r.height * density).toFloat()))
                if (at.width < 1 || at.height < 1) continue
                val last = if (id == mine) null else pictures[id, pose.target]
                picture(at, last, if (id == mine) held else paper)
                if (last == null && line != null) drawRoundRect(line, at.topLeft, at.size, androidx.compose.ui.geometry.CornerRadius(WINDOW_CORNER.toPx()), style = Stroke(4.dp.toPx()))
                if (id == mine) drawRoundRect(ink, at.topLeft, at.size, androidx.compose.ui.geometry.CornerRadius(WINDOW_CORNER.toPx()), style = Stroke(6.dp.toPx()))
            }
        },
    ) {
        for (id in plate.ids) if (id != mine && pictures[id] == null) key(id.value) {
            val content = contents(id)
            Column(
                Modifier.graphicsLayer {
                    val r = plate.poses[id]?.rect ?: return@graphicsLayer
                    translationX = ((r.x - c.x + r.width / 2) * density).toFloat() - size.width / 2
                    translationY = ((r.y - c.y + r.height / 2) * density).toFloat() - size.height / 2
                }.width(220.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (content != null) ContentIcon(content, images, 72.dp)
                Text(
                    content?.let { nameOf(it) }.orEmpty(), color = ink, textAlign = TextAlign.Center, maxLines = 2,
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
        }
    }
}

/** An app's last picture in a window that may have another shape by now: as large as fills it, from the corner the eye starts at. */
internal fun DrawScope.picture(at: Rect, picture: Pictures.Picture?, paper: Color) {
    val radius = androidx.compose.ui.geometry.CornerRadius(WINDOW_CORNER.toPx())
    if (picture == null) return drawRoundRect(paper, at.topLeft, at.size, radius)
    clipPath(Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(at, radius)) }) {
        drawRect(paper, at.topLeft, at.size)
        still(at, picture)
    }
}

/** Only the picture itself, for a window that has its paper and its corners already. */
internal fun DrawScope.still(at: Rect, picture: Pictures.Picture, alpha: Float = 1f) {
    val image = picture.image
    val natural = (picture.width * density / image.width).toFloat()
    val scale = maxOf(natural, at.width / image.width, at.height / image.height).let { if (it < natural * 1.02f) natural else it }
    drawImage(
        image, dstOffset = IntOffset(at.left.roundToInt(), at.top.roundToInt()),
        dstSize = IntSize((image.width * scale).roundToInt(), (image.height * scale).roundToInt()), alpha = alpha, filterQuality = FilterQuality.Medium,
    )
}

/** Drawn at the place of set [key], for something that is laid out where the windows are. */
internal fun androidx.compose.ui.graphics.GraphicsLayerScope.stripped(strip: Strip, key: Int, plan: FarPlan) {
    val spot = strip.spot(key, plan)
    transformOrigin = TransformOrigin(0f, 0f)
    scaleX = spot.scale.toFloat()
    scaleY = spot.scale.toFloat()
    translationX = ((spot.x - plan.content.x) * density).toFloat()
    translationY = ((spot.y - plan.content.y) * density).toFloat()
    alpha = strip.shown(key)
}

/** Everything from afar, except for the windows themselves: which set is where, their icons, and the apps beside them. */
@Composable
internal fun SetView(strip: Strip, shown: SetsSeen, images: DashboardImages, actions: SetActions, target: Double, systemControls: (@Composable () -> Unit)?, modifier: Modifier = Modifier) {
    val plan = shown.plan
    val run = shown.run
    val sets = shown.sets
    val carry = shown.carry
    val title = stringResource(R.string.sets_view)
    // The knob starts on the set that is on screen, and goes back to where it was when this closes.
    val here = remember { FocusRequester() }
    val inside = remember { FocusRequester() }
    val active by remember(strip) { derivedStateOf { strip.acceptsPickerInput } }
    if (active) FocusSurface(here, inside)
    val panel = remember { Position() }
    val access = if (active) Modifier.semantics { paneTitle = title; isTraversalGroup = true }.focusRequester(inside).focusGroup()
    else Modifier.clearAndSetSemantics { }.outOfReach()
    Desktop(modifier.onPlaced { panel.at = it }.then(access)) {
        val previews = plan.at(0.0, 0.0, FarPlan.INSET + plan.long * plan.small + plan.buttons, plan.cross)
        if (sets.isNotEmpty()) Desktop(Modifier.layoutId(previews).pickerScroll(strip.roll, strip.most(plan), plan.upright, sets.size) {
            strip.run.to(0.0)
            strip.show(strip.order[it], plan)
        }) {
            for (set in sets) key(set.id) {
                SetMarks(set, set.id == shown.current, shown.plates[set.id].orEmpty(), shown.stands[set.id].orEmpty(),
                    strip, plan, previews, images, sets.size > 1, actions, target, here, calm = carry == null && actions.taken == null && strip.lifted == null)
            }
        }
        if (carry?.held == true || strip.picking || actions.taken != null) {
            for (set in sets.drop(1)) {
                val gap = strip.gapBefore(set.id, plan) ?: continue
                key("gap", set.id) {
                    val selected = if (strip.picking) strip.insertBefore == set.id else carry?.aim?.before == set.id
                    val label = stringResource(R.string.sets_insert_before, setTitle(set, set.members.map { it.content }))
                    InsertionMark(gap, plan.upright, selected, label, set.id) { actions.insert(set.id) }
                }
            }
        }
        val fresh = carry?.held == true && carry.aim == Aim(null)
        if (fresh && strip.emptyTail(plan) != null) {
            val next = plan.at(FarPlan.INSET, sets.size * plan.pitch - strip.roll.value + plan.lead, plan.long * plan.small, plan.cross * plan.small)
            Box(
                Modifier.layoutId(next.copy(x = next.x + strip.aside(plan))).border(2.dp, LocalPalette.current.onSurface.toColor(), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_add), null, Modifier.size(26.dp), LocalPalette.current.onSurface.toColor()) }
        }
        if (systemControls != null && !strip.picking && actions.taken == null) {
            val end = if (strip.bare || strip.leaving) run.view.right else newSetAt(plan, run).x
            Box(
                Modifier.layoutId(RectDp(end - run.controls, run.area.y, run.controls, run.lineHeight)).beside(strip, plan, run),
                contentAlignment = Alignment.CenterEnd,
            ) { CompositionLocalProvider(LocalLayoutDirection provides LocalDeskDirection.current) { systemControls() } }
        }
        CompositionLocalProvider(LocalLayoutDirection provides LocalDeskDirection.current) {
            Head(strip, plan, run, actions, fresh, several = !(strip.bare || strip.leaving) || strip.bare && shown.apps.all.any { it.open })
        }
        val retry = shown.apps.retry
        when {
            strip.listing -> OpenApps(strip, plan, run, shown.apps.all.filter { it.open }, images, carry, actions, panel)
            retry != null -> {
                val label = stringResource(R.string.apps_load_failed) + " " + stringResource(R.string.action_retry)
                val area = run.view.copy(height = minOf(run.view.height, FarPlan.TARGET * 1.5))
                Pressed(area, Modifier.beside(strip, plan, run), label, retry, tag = "apps_retry") {
                    Text(label, Modifier.padding(8.dp), color = LocalPalette.current.onSurface.toColor(), style = MaterialTheme.typography.titleMedium)
                }
            }
            shown.apps.loading && run.cells.isEmpty() -> Box(Modifier.layoutId(run.view), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.apps_loading), color = LocalPalette.current.onSurfaceMuted.toColor())
            }
            else -> Run(strip, plan, run, images, carry, actions, panel)
        }
        if (carry?.from != null && carry.held && strip.open) {
            SetDropArea(run.view, null, carry.aim?.out == true, member = true)
        }
        strip.lifted?.takeIf { it.held }?.let { lifted ->
            val last = sets.singleOrNull()?.let { shown.plates[it.id]?.singleOrNull() }
            SetDropArea(run.area, last?.content, lifted.removing)
        }
        shown.way?.let { way ->
            val ink = LocalPalette.current.onSurface.toColor()
            val room = RectDp(run.view.x, run.view.bottom + 6, run.view.width, WAY_DP - 6)
            Pressed(room, Modifier.beside(strip, plan, run), way.words, way.go, tag = "home_way") {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp).clip(RoundedCornerShape(14.dp)).background(LocalPalette.current.surface.toColor())
                        .absolutePadding(left = 16.dp, right = if (way.close == null) 16.dp else (room.height + 8).dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(painterResource(way.icon), null, Modifier.size(24.dp), ink)
                    Text(way.words, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = labelLines(), overflow = TextOverflow.Ellipsis)
                }
            }
            way.close?.let { close ->
                Pressed(
                    RectDp(room.right - 8 - room.height, room.y, room.height, room.height), Modifier.beside(strip, plan, run), stringResource(R.string.home_line_close), close,
                    tag = "home_way_close",
                ) { Icon(painterResource(R.drawable.ic_close), null, Modifier.size(22.dp), LocalPalette.current.onSurfaceMuted.toColor()) }
            }
        }
    }
}

/** While a preview is held, Apps shows what dropping it there will do. */
@Composable
private fun SetDropArea(area: RectDp, last: PaneContent?, active: Boolean, member: Boolean = false) {
    val palette = LocalPalette.current
    val ink = palette.onSurface.toColor()
    val paper = palette.surface.toColor()
    val shape = RoundedCornerShape(16.dp)
    val label = if (member) stringResource(R.string.sets_remove) else if (last == null) stringResource(R.string.sets_remove_group)
    else stringResource(R.string.sets_app_close, nameOf(last))
    Box(
        Modifier.layoutId(area).padding(6.dp).clip(shape).background(palette.background.toColor().copy(alpha = if (active) 0.8f else 0.66f))
            .border(if (active) 3.dp else 1.dp, if (active) ink else palette.control.toColor(), shape).padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val color = if (active) paper else ink
        Column(
            Modifier.clip(shape).background(if (active) ink else paper).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(painterResource(if (last == null) R.drawable.ic_trash else R.drawable.ic_close), null, Modifier.size(28.dp), color)
            Words(label, 22f, FontWeight.Bold, color, lines = 2)
            if (last == null) Words(stringResource(if (member) R.string.sets_remove_detail else R.string.sets_apps_stay_open), 17f, FontWeight.Medium, color, lines = 2)
        }
    }
}

/** Show insertion points only while the user is choosing a place for an app. */
@Composable
private fun InsertionMark(bounds: RectDp, upright: Boolean, selected: Boolean, label: String, key: Int, choose: () -> Unit) {
    val palette = LocalPalette.current
    val fill = if (selected) palette.accent.toColor() else palette.surface.toColor()
    val ink = if (selected) palette.onAccent.toColor() else palette.onSurface.toColor()
    val amount by animateFloatAsState(if (selected) 1f else 0f, tween(100), label = "insert")
    Pressed(bounds, Modifier.semantics { this.selected = selected }, label, choose, tag = "insert_before_$key", quiet = true) {
        val length = if (upright) Modifier.fillMaxWidth() else Modifier.fillMaxHeight()
        Box(length.then(if (upright) Modifier.height(3.dp) else Modifier.width(3.dp)).graphicsLayer { alpha = amount }
            .background(palette.accent.toColor(), CircleShape))
        Box(
            Modifier.size(32.dp).graphicsLayer { scaleX = 0.82f + 0.18f * amount; scaleY = scaleX }
                .background(fill, CircleShape).border(1.dp, if (selected) palette.accent.toColor() else palette.control.toColor(), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp), ink) }
    }
}

/** A preview opens its set. The cross on a window closes that app. Its icon has the other actions. */
@Composable
private fun SetMarks(
    set: AppSet, here: Boolean, members: List<Member>, stands: Map<PaneId, RectDp>, strip: Strip, plan: FarPlan, previews: RectDp, images: DashboardImages, several: Boolean, actions: SetActions, target: Double,
    focus: FocusRequester, calm: Boolean,
) {
    val palette = LocalPalette.current
    val title = setTitle(set, members.map { it.content })
    val w = plan.content.width * plan.small
    val h = plan.content.height * plan.small
    val outline = palette.onSurface.toColor()
    fun Modifier.follow(beside: Boolean) = graphicsLayer {
        if (!strip.seen) return@graphicsLayer // Kept out of sight, it does not move along with the sets.
        val spot = strip.spot(set.id, plan)
        val more = spot.scale / plan.small
        transformOrigin = TransformOrigin(0f, 0f)
        if (!beside) {
            scaleX = more.toFloat()
            scaleY = more.toFloat()
        }
        val wide = w * (more - 1)
        val high = h * (more - 1)
        translationX = ((spot.x - previews.x + if (!beside) 0.0 else if (plan.dock == DockPosition.START) wide else 0.0) * density).toFloat()
        translationY = ((spot.y - previews.y + if (beside && plan.upright) high / 2 else 0.0) * density).toFloat()
        val hand = strip.lifted
        // The outline of another would show through the one in the hand, and its own icons would run over the others.
        val clear = if (hand != null && (hand.key != set.id) != beside) 1 - hand.up.value.coerceIn(0.0, 1.0).toFloat() else 1f
        alpha = strip.farness() * strip.shown(set.id) * clear
    }
    fun Modifier.showSet() = whenFocused { strip.run.to(0.0); strip.show(set.id, plan) }
    val earlier = stringResource(R.string.picker_move_earlier)
    val later = stringResource(R.string.picker_move_later)
    val index = strip.index(set.id)
    Pressed(
        RectDp(0.0, 0.0, w, h), Modifier.follow(false).then(if (here) Modifier.focusRequester(focus) else Modifier).showSet().semantics {
            if (calm && several) customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction(earlier) { actions.moveSet(set.id, index - 1); true })
                if (index in 0 until strip.order.lastIndex) add(CustomAccessibilityAction(later) { actions.moveSet(set.id, index + 1); true })
            }
        }, stringResource(R.string.sets_here, title).takeIf { here } ?: title, { actions.visit(set.id) },
        onHold = if (several && calm) ({ actions.holdSet(set.id) }) else null, tag = "set_${set.id}", quiet = true,
    ) {
        if (here) Box(Modifier.matchParentSize().padding(0.dp).border(3.dp, outline, RoundedCornerShape((WINDOW_CORNER.value * plan.small).dp + 3.dp)))
    }
    // Small previews leave Close in the full-size options sheet. Keep the centre for selecting the set.
    if (calm) Box(Modifier.layoutId(RectDp(0.0, 0.0, w, h)).then(Modifier.follow(false))) {
        for (member in members) stands[member.id]?.let { r ->
            // The centre of even a small preview must select it, never close a neighbour.
            val side = minOf(target, r.width * plan.small * 0.45, r.height * plan.small)
            if (side < FarPlan.COMPACT) return@let
            val x = (r.right - plan.content.x) * plan.small - side
            val y = (r.y - plan.content.y) * plan.small
            if (w / 2 in (x - 8)..(x + side + 8) && h / 2 in (y - 8)..(y + side + 8)) return@let
            key(member.id.value) {
                PressBox(
                    Modifier.absoluteOffset(x.dp, y.dp).size(side.dp).showSet(), stringResource(R.string.sets_app_close, nameOf(member.content)), { actions.closeWindow(set.id, member.id) }, null,
                    "close_window_${set.id}_${member.content.key}", quiet = true,
                ) {
                    Box(Modifier.align(AbsoluteAlignment.TopRight).padding(5.dp).size(26.dp).clip(CircleShape).background(palette.background.toColor()), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_close), null, Modifier.size(19.dp), outline)
                    }
                }
            }
        }
    }
    val canRemoveSet = several || members.size > 1
    val cells = plan.buttonCells(members.size, canRemoveSet)
    members.zip(cells).forEach { (member, cell) ->
        key(member.id.value, "icon") {
            val size = (cell.width - 6).coerceIn(12.0, if (plan.upright) 36.0 else 30.0).dp
            val leave = stringResource(R.string.sets_take_out, nameOf(member.content))
            Pressed(
                cell, Modifier.follow(true).showSet().semantics { customActions = listOf(CustomAccessibilityAction(leave) { actions.takeOut(set.id, member.id); true }) },
                stringResource(R.string.sets_options, nameOf(member.content)),
                { actions.options(set.id, member.id) }, tag = "options_${set.id}_${member.content.key}",
            ) { ContentIcon(member.content, images, size) }
        }
    }
    if (canRemoveSet) {
        Pressed(cells.last(), Modifier.follow(true).showSet(), stringResource(R.string.sets_close, title), { actions.closeSet(set.id) }, tag = "close_set_${set.id}") {
            Icon(painterResource(R.drawable.ic_trash), null, Modifier.size(22.dp), palette.onSurfaceMuted.toColor())
        }
    }
}

/** What a set is called: the apps in it, or the one that matters most and how many there are besides. */
@Composable
internal fun setTitle(set: AppSet, contents: List<PaneContent>): String {
    val names = contents.map { nameOf(it) }
    val ground = set.layout.panes.firstOrNull { it.id == set.ground }?.let { nameOf(it.content) } ?: names.firstOrNull().orEmpty()
    return when (names.size) {
        0, 1 -> ground
        2 -> stringResource(R.string.desk_both, names[0], names[1])
        else -> stringResource(R.string.sets_more, ground, names.size - 1)
    }
}

/** What each app is called, by [PaneContent.key]. */
internal val LocalAppNames = staticCompositionLocalOf<Map<String, String>> { emptyMap() }

internal fun PaneContent.named(names: Map<String, String>): String =
    names[key] ?: (this as? PaneContent.App)?.let { it.label ?: it.packageName } ?: (this as? PaneContent.Tile)?.tileId.orEmpty()

@Composable
internal fun nameOf(content: PaneContent): String = content.named(LocalAppNames.current)

/**
 * The line above the apps: back to the sets once they are out of sight, all apps or the open ones, and a new set. With nothing open ([several] is
 * false) it only says what they are.
 */
@Composable
private fun Head(strip: Strip, plan: FarPlan, run: AppRun, actions: SetActions, aimed: Boolean, several: Boolean) {
    val palette = LocalPalette.current
    val y = run.view.y - run.hint - run.lineHeight
    val top = run.view.y - run.head
    val c = plan.content
    // How far the sets are gone, near the end of their way.
    fun gone() = if (run.sets < 1) 0f else ((strip.run.value / run.sets - 0.55) / 0.45).coerceIn(0.0, 1.0).toFloat()
    val back = strip.run.target > run.sets * 0.7 && run.sets > 1
    val large = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    val ink = palette.onSurface.toColor()
    val muted = palette.onSurfaceMuted.toColor()
    if (back) Pressed(
        RectDp(if (plan.dock == DockPosition.END) c.right - 120 else c.x + 8, top, 112.0, run.lineHeight), Modifier.beside(strip, plan, run).graphicsLayer { alpha = gone() }, stringResource(R.string.sets_back), actions.sets, tag = "sets_back",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.ic_back), null, Modifier.size(22.dp), ink)
            if (LocalDensity.current.fontScale <= 1.3f) Text(stringResource(R.string.sets_back), style = large, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    val tight = run.compactHeader
    val tab = run.tab
    val start = run.view.x
    // They keep clear of Sets, wherever the run is.
    fun Modifier.tabs() = graphicsLayer {
        val to = if (plan.dock == DockPosition.START) maxOf(start - strip.run.value.coerceAtLeast(0.0), minOf(start, c.x + 124)) else start
        translationX = ((to - start) * density).toFloat()
    }
    val taken = actions.taken
    val button = newSetAt(plan, run)
    val ground = button.x
    if (strip.picking || taken != null) Box(
        Modifier.layoutId(RectDp(start, y, (if (run.twoLines) run.view.right else ground) - start, run.lineHeight)).then(Modifier.beside(strip, plan, run)).tabs().padding(start = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            if (taken == null) stringResource(R.string.sets_pick) else stringResource(R.string.sets_put, taken.label), style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    else if (!several) Box(Modifier.layoutId(RectDp(start, y, run.view.width - run.controls, run.lineHeight)).then(Modifier.beside(strip, plan, run)).padding(start = 12.dp), contentAlignment = Alignment.CenterStart) {
        Text(stringResource(R.string.sets_apps), Modifier.semantics { heading() }, style = large, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }.also {
        if (run.hint > 0) Box(Modifier.layoutId(RectDp(start, y + run.lineHeight - 8, run.view.width, run.hint)).then(Modifier.beside(strip, plan, run)).padding(horizontal = 12.dp)) {
            Text(stringResource(R.string.sets_first), style = MaterialTheme.typography.bodyLarge, color = muted, maxLines = labelLines(), overflow = TextOverflow.Ellipsis)
        }
    }
    else listOf(false to R.string.sets_apps, true to R.string.sets_open).forEach { (open, word) ->
        val on = strip.listing == open
        Pressed(
            RectDp(start + if (open) tab else 0.0, y, tab, run.lineHeight), Modifier.beside(strip, plan, run).tabs().semantics { selected = on },
            stringResource(word), { actions.list(open) }, tag = if (open) "sets_open" else "sets_apps",
        ) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                // As much room over the word as the line takes under it, so the word stays on the height of New set.
                Spacer(Modifier.height(9.dp))
                Text(
                    stringResource(word), style = if (run.tab < 56 * LocalDensity.current.fontScale) MaterialTheme.typography.titleSmall else large,
                    color = if (on) ink else muted, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(if (on) palette.accent.toColor() else Color.Transparent))
            }
        }
    }
    // The first app starts a set anyway.
    if (strip.bare || strip.leaving) return
    val word = stringResource(if (strip.picking) R.string.action_cancel else R.string.sets_new)
    val fill by animateFloatAsState(if (aimed) 1f else 0f, tween(120), label = "new")
    Pressed(button, Modifier.beside(strip, plan, run), word, actions.newSet, tag = "new_set") {
        Box(Modifier.matchParentSize().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(ink.copy(alpha = fill)))
        val on = if (aimed) palette.background.toColor() else ink
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(if (strip.picking) R.drawable.ic_close else R.drawable.ic_add), null, Modifier.size(22.dp), on)
            if (!tight) Text(word, style = large, color = on, maxLines = 1)
        }
    }
}

/** Where a new set starts, on the display: on New set. */
internal fun newSetAt(plan: FarPlan, run: AppRun): RectDp {
    val width = run.newWidth
    val end = if (plan.dock == DockPosition.END) run.view.right else plan.content.right - 4
    return RectDp(end - width, run.view.y - run.head, width, run.lineHeight)
}

/**
 * What stands beside the pictures comes along with them. When an app further along was opened its set comes in from the side and pushes
 * the run off.
 */
private fun Modifier.beside(strip: Strip, plan: FarPlan, run: AppRun): Modifier = graphicsLayer {
    if (!strip.seen) return@graphicsLayer
    val z = strip.zoom.value.coerceIn(0.0, 1.0)
    val straight = plan.upright && !strip.open && run.sets > 1 && strip.run.value > run.sets / 2
    val s = mix(1.0, plan.small, z)
    val more = plan.long * (s - plan.small)
    alpha = if (straight) (z * 4).coerceIn(0.0, 1.0).toFloat() else strip.farness()
    val by = if (!straight) more else {
        val spot = strip.spot(strip.current, plan)
        if (plan.dock == DockPosition.START) maxOf(0.0, spot.x + plan.content.width * spot.scale - plan.content.x + 24)
        else maxOf(0.0, plan.content.right - spot.x + 24)
    }
    when (plan.dock) {
        DockPosition.START -> translationX = (by * density).toFloat()
        DockPosition.END -> translationX = (-by * density).toFloat()
        DockPosition.BOTTOM -> translationY = (-by * density).toFloat()
    }
}

/** How far the run itself has moved. With the edge at the right the sets leave first, to their own side. */
internal fun AppRun.by(at: Double, plan: FarPlan): Double = if (plan.dock == DockPosition.END && at > 0) maxOf(0.0, at - sets) else at

/** Where the run ends on the display. With the edge at the right it would go on over the sets, so it ends beside them and follows them as they leave. */
internal fun AppRun.until(at: Double, plan: FarPlan): Double =
    if (plan.dock == DockPosition.END && sets > 0) view.right + 8 + at.coerceIn(0.0, sets) else plan.content.right

/** Keep the scroll node off the previews. Cells keep their size while the viewport opens beside them. */
private fun AppRun.left(at: Double, plan: FarPlan): Double =
    if (plan.dock == DockPosition.START && sets > 0) (view.x - plan.content.x - at.coerceAtLeast(0.0)).coerceAtLeast(0.0) else 0.0

private fun Modifier.clearOfSets(strip: Strip, plan: FarPlan, run: AppRun): Modifier = layout { child, bounds ->
    val left = (run.left(strip.run.value, plan) * density).roundToInt()
    val right = ((run.until(strip.run.value, plan) - plan.content.x) * density).roundToInt()
    val visible = child.measure(Constraints.fixed((right - left).coerceAtLeast(0), bounds.maxHeight))
    layout(bounds.maxWidth, bounds.maxHeight) { visible.place(left, 0) }
}.clipToBounds()

/** Read the icon's real position at the press, including scroll and any unfinished movement. */
private class Position {
    var at: LayoutCoordinates? = null

    fun inside(panel: Position, density: Float): RectDp? {
        val icon = at?.takeIf { it.isAttached } ?: return null
        val root = panel.at?.takeIf { it.isAttached } ?: return null
        val box = root.localBoundingBoxOf(icon, clipBounds = false)
        val d = density.toDouble()
        return RectDp(box.left / d, box.top / d, box.width / d, box.height / d)
    }
}

@Composable
private fun Run(strip: Strip, plan: FarPlan, run: AppRun, images: DashboardImages, carry: Carry?, actions: SetActions, panel: Position) {
    val view = RectDp(plan.content.x, run.view.y, plan.content.width, run.view.height)
    val px = LocalDensity.current.density
    val scroll = Modifier.pickerScroll(if (run.grid) strip.rows else strip.run, if (run.grid) run.tall else run.end, run.grid, run.cells.size) {
        strip.follow(run.cells[it], run, plan)
    }
    Box(Modifier.layoutId(view).beside(strip, plan, run).clearOfSets(strip, plan, run).then(scroll)) {
        Box(
            // Only the scroll node changes width. Don't measure every app again as the previews move.
            Modifier.layout { child, bounds ->
                val cells = child.measure(Constraints.fixed((view.width * density).roundToInt(), bounds.maxHeight))
                layout(bounds.maxWidth, bounds.maxHeight) { cells.place(0, 0) }
            }.graphicsLayer {
                translationX = ((run.view.x - view.x - run.by(strip.run.value, plan) - run.left(strip.run.value, plan)) * density).toFloat()
                if (run.grid) translationY = (-strip.rows.value * density).toFloat()
            },
        ) {
            for (cell in run.cells) key(cell.app.key) {
                val app = cell.app
                val icon = remember { Position() }
                val lifted = (carry?.held == true && carry.content.key == app.key) || actions.taken?.key == app.key
                val label = if (app.open) stringResource(R.string.sets_app_open, app.label) else app.label
                PressBox(
                    Modifier.absoluteOffset(cell.x.dp, cell.y.dp).size(run.cellWidth.dp, cell.height.dp).graphicsLayer { alpha = if (lifted) 0.36f else 1f }.whenFocused { strip.follow(cell, run, plan) },
                    label, { actions.app(app, icon.inside(panel, px)) }, if (strip.bare) null else ({ actions.sets(); actions.holdApp(app) }), "app_${app.key}",
                    holdLabel = stringResource(R.string.picker_place),
                ) {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                    ) {
                        ContentIcon(app.content, images, run.icon.dp, Modifier.onPlaced { icon.at = it })
                        Text(
                            app.label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                            color = LocalPalette.current.onSurface.toColor(), textAlign = TextAlign.Center,
                            maxLines = cell.lines, overflow = TextOverflow.Ellipsis,
                        )
                        Box(
                            Modifier.size(20.dp, 5.dp).clip(CircleShape)
                                .background(if (app.open) LocalPalette.current.accent.toColor() else Color.Transparent),
                        )
                    }
                }
            }
        }
    }
}

/** How many columns the list of open apps has, and so how long it is. */
internal fun openColumns(run: AppRun, font: Float): Int = maxOf(1, floor(run.view.width / (320 * maxOf(1f, font * 0.85f))).toInt())

@Composable
private fun OpenApps(strip: Strip, plan: FarPlan, run: AppRun, apps: List<DeskApp>, images: DashboardImages, carry: Carry?, actions: SetActions, panel: Position) {
    val px = LocalDensity.current.density
    val font = LocalDensity.current.fontScale
    val palette = LocalPalette.current
    val columns = openColumns(run, font)
    val wide = run.view.width / columns
    val end = (ceil(apps.size / columns.toDouble()) * run.listed - run.view.height).coerceAtLeast(0.0)
    LaunchedEffect(end) { if (strip.rows.target > end) strip.rows.to(end) }
    fun show(i: Int) {
        val top = (i / columns) * run.listed
        strip.rows.to(strip.rows.target.coerceAtLeast(top + run.listed - run.view.height).coerceAtMost(top).coerceIn(0.0, end))
    }
    Box(Modifier.layoutId(run.view).beside(strip, plan, run).clipToBounds().pickerScroll(strip.rows, end, true, apps.size, ::show)) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationY = (-strip.rows.value * density).toFloat() }) {
            apps.forEachIndexed { i, app ->
                key(app.key) {
                    val icon = remember { Position() }
                    val lifted = carry?.held == true && carry.content.key == app.key || actions.taken?.key == app.key
                    val showIcon = wide - run.openActions(app) >= 88 + 104 * font
                    val action = Modifier.width(run.actionWidth.dp).fillMaxHeight().whenFocused { show(i) }
                    Row(
                        Modifier.absoluteOffset(((i % columns) * wide).dp, ((i / columns) * run.listed).dp).size(wide.dp, run.listed.dp)
                            .graphicsLayer { alpha = if (lifted) 0.36f else 1f },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PressBox(
                            Modifier.weight(1f).fillMaxHeight().whenFocused { show(i) }, listOfNotNull(app.label, app.where).joinToString(),
                            { actions.app(app, icon.inside(panel, px)) }, if (strip.bare) null else ({ actions.sets(); actions.holdApp(app) }), "open_${app.key}",
                            holdLabel = stringResource(R.string.picker_place),
                        ) {
                            Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (showIcon) ContentIcon(app.content, images, 40.dp * iconScale(font), Modifier.onPlaced { icon.at = it })
                                Column {
                                    Text(app.label, style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    app.where?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceMuted.toColor(), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                        if (app.canAddHere) PressBox(
                            action, stringResource(R.string.picker_add_here, app.label), { actions.addHere(app, icon.inside(panel, px)) }, null, "add_here_${app.key}",
                        ) {
                            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(24.dp), palette.onSurface.toColor())
                        }
                        PressBox(action, stringResource(R.string.sets_app_close, app.label), { actions.closeApp(app) }, null, "close_${app.key}") {
                            if (run.actionWidth >= 60 * font) Text(stringResource(R.string.action_close), style = MaterialTheme.typography.labelLarge, color = palette.onSurface.toColor())
                            else Icon(painterResource(R.drawable.ic_close), null, Modifier.size(24.dp), palette.onSurface.toColor())
                        }
                    }
                }
            }
        }
    }
}

/** Accessibility scrolls the same strip, in the same physical pixels, as a drag. */
@Composable
private fun Modifier.pickerScroll(position: Glide, end: Double, vertical: Boolean, count: Int, show: (Int) -> Unit): Modifier {
    if (end <= 0) return this
    val px = LocalDensity.current.density
    return semantics {
        val range = ScrollAxisRange({ (position.value.coerceIn(0.0, end) * px).toFloat() }, { (end * px).toFloat() })
        if (vertical) verticalScrollAxisRange = range else horizontalScrollAxisRange = range
        scrollBy { dx, dy ->
            val delta = (if (vertical) dy else dx) / px
            val next = (position.target + delta).coerceIn(0.0, end)
            if (next == position.target) false else {
                position.to(next)
                true
            }
        }
        scrollToIndex { index ->
            if (index !in 0 until count) false else {
                show(index)
                true
            }
        }
    }
}

/** The knob takes what it goes over along into sight. */
private fun Strip.follow(cell: AppRun.Cell, run: AppRun, plan: FarPlan) {
    if (run.grid) return rows.to(rows.target.coerceAtLeast(cell.y + cell.height - run.view.height).coerceAtMost(cell.y).coerceIn(0.0, run.tall))
    val x = run.view.x - plan.content.x + cell.x - run.by(this.run.target, plan)
    if (x >= 0 && plan.content.x + x + run.cellWidth <= run.until(this.run.target, plan)) return
    this.run.to(run.rest(cell.x + run.sets - plan.content.width / 2 + run.cellWidth / 2))
}

private fun Modifier.whenFocused(action: () -> Unit): Modifier = onFocusChanged { if (it.hasFocus) action() }

/** Something to press at [at] on the display. */
@Composable
private fun Pressed(
    at: RectDp, modifier: Modifier, label: String, onPress: () -> Unit, onHold: (() -> Unit)? = null, tag: String, quiet: Boolean = false, content: @Composable BoxScope.() -> Unit,
) = PressBox(Modifier.layoutId(at).then(modifier), label, onPress, onHold, tag, quiet, content = content)

@Composable
private fun PressBox(
    modifier: Modifier, label: String, onPress: () -> Unit, onHold: (() -> Unit)?, tag: String, quiet: Boolean = false, holdLabel: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            // Before the finger's: the first of the two says whether it has the focus.
            .then(if (onHold == null) Modifier.keyboardPress(shape, onPress) else Modifier.keyboardPress(shape, onHold, onPress))
            .touchPress(source, onPress = onPress)
            .testTag(tag)
            .semantics {
                contentDescription = label
                if (onHold != null && holdLabel != null) onLongClick(holdLabel) { onHold(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (pressed && !quiet) Box(Modifier.matchParentSize().padding(2.dp).clip(shape).background(LocalPalette.current.surfaceRaised.toColor()))
        CompositionLocalProvider(LocalLayoutDirection provides LocalDeskDirection.current) { content() }
    }
}

/** An app in the hand, and beside it what letting go would do. */
@Composable
internal fun HandIcon(carry: Carry, images: DashboardImages, words: Pair<String, String?>?, bounds: RectDp) {
    val palette = LocalPalette.current
    val above = 92.0
    Row(
        Modifier.layoutId(RectDp(0.0, 0.0, bounds.right, above)).clearAndSetSemantics { }.graphicsLayer {
            alpha = carry.on.value.toFloat()
            translationX = ((carry.x.value - 30) * density).toFloat()
            translationY = ((carry.y.value - 30).coerceAtLeast(bounds.y) * density).toFloat()
        },
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top,
    ) {
        ContentIcon(carry.content, images, 60.dp)
        if (words != null && carry.held) Column(
            Modifier.graphicsLayer {
                // The label normally starts 40 dp to the right of the finger. Flip it beside the far edge.
                val right = (carry.x.value + 40) * density
                val left = (carry.x.value - 40) * density - size.width
                val limit = bounds.right * density - size.width
                val start = if (right <= limit) right else left.coerceAtLeast(bounds.x * density).coerceAtMost(limit)
                translationX = (start - right).toFloat()
            }.padding(top = 4.dp).clip(RoundedCornerShape(14.dp)).background(palette.background.toColor())
                .padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 280.dp),
        ) {
            Text(words.first, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = palette.onSurface.toColor(), maxLines = 1)
            words.second?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceMuted.toColor(), maxLines = 1) }
        }
    }
}
