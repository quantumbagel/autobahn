// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Stable
import androidx.compose.runtime.withFrameNanos
import kotlin.math.exp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import dev.quantumbagel.autobahn.core.edit.DividerSpan
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.dockings
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.reweighted
import dev.quantumbagel.autobahn.core.screen.spans
import dev.quantumbagel.autobahn.core.screen.swapped
import dev.quantumbagel.autobahn.home.ArrangeIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.theme.Dash
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// What dragging on the dashboard means, without Compose: which edit a gesture is, what it would look like, and that it
// is sent once. The geometry is `:core`'s; a preview is the solved layout of the document the edit leads to.

/** Where a window dragged in edit mode goes when it is let go. */
internal sealed interface Drop {
    fun intent(pane: PaneId): ArrangeIntent

    data class Swap(val other: PaneId) : Drop {
        override fun intent(pane: PaneId): ArrangeIntent = EditIntent.SwapPanes(pane, other)
    }

    data class Dock(val edge: Side) : Drop {
        override fun intent(pane: PaneId): ArrangeIntent = EditIntent.DockPane(pane, edge)
    }
}

/** The outer edges [pane] can be docked at here: the sides, or top and bottom on portrait, unless it is there already. */
internal fun SurfaceModel.docks(pane: PaneId): List<Side> {
    if (fullscreen != null || panes.size < 2) return emptyList()
    val arrangement = document.layout.arrangementFor(profile.shape)
    val edges = if (profile.isPortrait) listOf(Side.TOP, Side.BOTTOM) else listOf(Side.START, Side.END)
    return edges.filterNot { arrangement.spans(pane, it) }
}

/** What the selected window's menu offers besides changing, expanding and closing it. */
internal data class WindowChoices(
    val swaps: List<PaneId>,
    val docks: List<Side>,
    val minimize: Boolean,
    /** The minimized windows, the latest first. */
    val restore: List<PaneId>,
    /** The window holds a tile with something to choose about it. */
    val settings: Boolean = false,
)

internal fun SurfaceModel.choices(pane: PaneId, configurable: (tileId: String) -> Boolean = { false }) = WindowChoices(
    swaps = if (fullscreen != null) emptyList() else panes.map { it.id } - pane,
    docks = docks(pane),
    minimize = document.layout.shownPanes.size > 1,
    restore = document.layout.minimizedPanes,
    settings = (document.layout.content(pane) as? PaneContent.Tile)?.let { configurable(it.tileId) } == true,
)

/** Equal names told apart by number, so a list of windows never offers the same words twice. */
internal fun numbered(names: List<String>): List<String> = names.mapIndexed { i, name ->
    if (names.count { it == name } == 1) name else "$name ${names.take(i + 1).count { it == name }}"
}

/** The drop for [pane] held at ([x], [y]), in profile dp. Null outside the windows and over its own place: a cancel. */
internal fun SurfaceModel.dropAt(pane: PaneId, x: Double, y: Double, edgeDp: Double): Drop? {
    if (x < content.x || x >= content.right || y < content.y || y >= content.bottom) return null
    val edge = docks(pane).firstOrNull {
        val distance = when (it) {
            Side.START -> x - content.x
            Side.END -> content.right - x
            Side.TOP -> y - content.y
            Side.BOTTOM -> content.bottom - y
        }
        distance < edgeDp
    }
    if (edge != null) return Drop.Dock(edge)
    // Half the gap belongs to each neighbour, so the preview does not blink on the way across.
    val reach = LayoutSolver.GAP_DP / 2
    return panes.firstOrNull { it.id != pane && it.bounds.reaches(x, y, reach) }?.let { Drop.Swap(it.id) }
}

private fun RectDp.reaches(x: Double, y: Double, by: Double) =
    x >= this.x - by && x < right + by && y >= this.y - by && y < bottom + by

/** The document [drop] leads to, chosen as the editor chooses: the first docking that [fits], else the first. */
internal fun ScreenDocument.after(
    drop: Drop, pane: PaneId, profile: DisplayProfile, fits: (ScreenDocument) -> Boolean,
): ScreenDocument {
    val stored = layout.storedArrangementFor(profile.shape)
    fun arranged(node: LayoutNode) = copy(layout = layout.withArrangementFor(profile.shape, node))
    return when (drop) {
        is Drop.Swap -> arranged(stored.swapped(pane, drop.other))
        is Drop.Dock -> stored.dockings(pane, drop.edge).map(::arranged).let { ways -> ways.firstOrNull(fits) ?: ways.first() }
    }
}

/** The editor's fit rule on one display: an edit may not add a problem that [before] does not have. */
internal fun FitValidator.allows(before: ScreenDocument, after: ScreenDocument, profile: DisplayProfile): Boolean {
    fun problems(doc: ScreenDocument) = listOf(doc, doc.copy(layout = doc.layout.restored())).distinct()
        .flatMap { validate(it, listOf(profile)) }.map { it.key }.toSet()
    return problems(before).containsAll(problems(after))
}

/** A divider of [span] moved so that its first side is [firstDp] long. */
internal data class DividerMove(val span: DividerSpan, val firstDp: Double) {
    val deltaDp: Double get() = firstDp - span.firstDp
    val percent: Int get() = (100 * firstDp / span.pairDp).roundToInt()
    val changes: Boolean get() = abs(deltaDp) >= 0.5
    val atMin: Boolean get() = firstDp - span.minDp < 0.5
    val atMax: Boolean get() = span.maxDp - firstDp < 0.5
}

/** Half, three fifths and two thirds, for whichever side is the larger. */
private val SNAPS = listOf(1 / 3.0, 0.4, 0.5, 0.6, 2 / 3.0)

private const val PROJECTION_SECONDS = 0.16
private const val OMEGA = 20.0
private const val RUBBER_DP = 40.0

/** Integrate in finger space. The same continuous map limits overtravel both under the hand and in flight. */
private fun DividerSpan.shown(raw: Double): Double {
    val edge = raw.coerceIn(minDp, maxDp)
    return edge + (raw - edge) / (1 + abs(raw - edge) / RUBBER_DP)
}

/** This document with [move] applied, by the numbers the editor saves. */
internal fun ScreenDocument.with(move: DividerMove, profile: DisplayProfile): ScreenDocument {
    val (path, i) = move.span.ref
    val split = layout.arrangementFor(profile.shape).nodeAt(path) as LayoutNode.Split
    val weights = split.children.map { it.weight }.toMutableList()
    val pair = weights[i] + weights[i + 1]
    weights[i] = pair * move.firstDp / move.span.pairDp
    weights[i + 1] = pair - weights[i]
    val stored = layout.storedArrangementFor(profile.shape).reweighted(layout.minimizedPanes, path, weights)
    return copy(layout = layout.withArrangementFor(profile.shape, stored))
}

/** The windows on the two sides of divider [ref]. */
internal fun SurfaceModel.sides(ref: DividerRef): Pair<List<PaneId>, List<PaneId>> {
    val split = document.layout.arrangementFor(profile.shape).nodeAt(ref.splitPath) as? LayoutNode.Split
        ?: return emptyList<PaneId>() to emptyList()
    fun side(i: Int) = split.children.getOrNull(i)?.leaves().orEmpty()
    return side(ref.index) to side(ref.index + 1)
}

/**
 * The touch target of a divider's grip: [across] the divider and [along] it, centred. A narrow window beside it keeps
 * at least a third of itself on either side.
 */
internal fun DividerModel.grip(span: DividerSpan, across: Double, along: Double): RectDp {
    val thick = minOf(across, LayoutSolver.GAP_DP + minOf(span.firstDp, span.pairDp - span.firstDp) * 2 / 3)
    return if (axis == Axis.ROW) bounds.centred(thick, minOf(along, bounds.height))
    else bounds.centred(minOf(along, bounds.width), thick)
}

/**
 * A grip's size across its divider, in profile dp. While editing it is [target] to the finger at any scale. On the
 * dashboard it reaches no further into a window than tiles keep their own buttons clear of, so it never takes their taps.
 */
internal fun gripDp(target: Dp, unit: Float, editing: Boolean): Double {
    val size = target.value * unit.toDouble()
    return if (editing) size else minOf(size, Dash.CAR_TARGET.value.toDouble())
}

/** A window being dragged: where the finger is (profile dp), and what letting go there would do. */
internal data class PaneDrag(
    val pane: PaneId,
    val x: Double,
    val y: Double,
    val drop: Drop? = null,
    /** The solved result of [drop], for the preview. */
    val landing: SurfaceModel? = null,
    /** The editor would refuse [drop] for lack of room, so letting go does nothing. */
    val refused: Boolean = false,
)

/** Per surface. A release is only a proposed landing until it reaches rest. A down invalidates even a
 * landing that is waiting for pictures. A sent edit, by contrast, may be acknowledged during the next drag. */
@Stable
internal class ArrangeGestures {
    var pane: PaneDrag? by mutableStateOf(null)
    var active: DividerRef? by mutableStateOf(null)
    var divider: DividerMove? by mutableStateOf(null)
    var flight: Flight? by mutableStateOf(null)
    var pending: DividerMove? by mutableStateOf(null)
    var origin = 0.0
    var raw = 0.0
    var down by mutableStateOf(false)
    val busy: Boolean get() = active != null || pane != null
    val held: Boolean get() = pane != null || down || flight != null

    fun clear() {
        pane = null
        flight = null
        down = false
        divider = pending
        active = pending?.span?.ref
    }

    fun revised(span: DividerSpan?) {
        val saved = pending
        pending = null
        if (saved == null || span == null || abs(saved.firstDp - span.firstDp) > 0.5 || (!down && flight == null)) {
            clear()
        } else {
            divider = divider?.copy(span = span)
        }
    }
}

internal class Flight(
    val from: Double, val speed: Double, val target: Double, val balance: Boolean = false, val releasedAt: Long? = null,
)

/** One divider's gestures, steps and keys. Every way of moving it ends in one intent judged on [revision]. */
internal class DividerControl(
    val span: DividerSpan,
    private val revision: Long,
    private val gestures: ArrangeGestures,
    private val send: (SurfaceIntent) -> Unit,
) {
    fun begin(): Boolean = with(gestures) {
        if (pane != null || down || (active != null && active != span.ref)) return false
        val here = divider?.firstDp ?: span.firstDp
        flight = null
        active = span.ref
        down = true
        // Preserve the uncompressed distance, including a catch beyond a limit.
        origin = if (divider != null) raw else here
        raw = origin
        divider = DividerMove(span, here)
        true
    }

    fun drag(totalDp: Double): Unit = with(gestures) {
        if (!down || active != span.ref) return
        raw = origin + totalDp
        divider = DividerMove(span, span.shown(raw))
    }

    fun release(speed: Double, atNanos: Long? = null): Unit = with(gestures) {
        if (!down || active != span.ref) return
        down = false
        val aim = span.shown(raw) + speed * PROJECTION_SECONDS
        val stop = SNAPS.map { (it * span.pairDp).coerceIn(span.minDp, span.maxDp) }.minBy { abs(it - aim) }
        flight = Flight(raw, speed, stop, releasedAt = atNanos)
    }

    fun cancel(): Unit = with(gestures) {
        if (down && active == span.ref) {
            clear()
            raw = pending?.firstDp ?: span.firstDp
        }
    }

    fun step(points: Int) = to(span.firstDp + span.pairDp * points / 100)
    fun toShare(share: Double) = to(span.pairDp * share)
    fun toLimit(first: Boolean) = to(if (first) span.minDp else span.maxDp)
    fun balance() = to(span.balancedDp, balance = true)

    private fun to(firstDp: Double, balance: Boolean = false): Unit = with(gestures) {
        if (busy) return
        active = span.ref
        raw = span.firstDp
        divider = DividerMove(span, raw)
        flight = Flight(raw, 0.0, span.after(firstDp - raw), balance)
    }

    /** Closed form of a unit mass critically damped spring. No integration error on a slow car frame. */
    suspend fun settle(go: Flight, scale: Float, prepare: suspend () -> Unit): Unit = with(gestures) {
        val distance = go.from - go.target
        val slope = go.speed + OMEGA * distance
        if (scale > 0f) {
            val start = go.releasedAt ?: withFrameNanos { it }
            while (flight === go) {
                val t = withFrameNanos { (it - start).coerceAtLeast(0L) } / (scale * 1e9)
                if (flight !== go) return
                val decay = exp(-OMEGA * t)
                val remaining = (distance + slope * t) * decay
                raw = go.target + remaining
                divider = DividerMove(span, span.shown(raw))
                if (abs(remaining) < 0.15 && abs(slope * decay - OMEGA * remaining) < 5) break
            }
        }
        if (flight !== go) return
        raw = go.target
        val move = DividerMove(span, go.target)
        divider = move
        if (!move.changes) return clear()
        prepare()
        if (flight !== go) return
        pending = move
        flight = null
        val intent = if (go.balance) EditIntent.BalanceDivider(span.ref, revision)
        else EditIntent.MoveDivider(span.ref, move.deltaDp, revision)
        send(intent)
    }
}

/** Dragging windows of [model] in edit mode. [edgeDp] is how near an edge docks, [liftDp] how far a drag must go first. */
internal class PaneMover(
    private val model: SurfaceModel,
    private val mapper: RenderModelMapper,
    private val fit: FitValidator?,
    private val gestures: ArrangeGestures,
    private val edgeDp: Double,
    private val liftDp: Double,
    private val send: (SurfaceIntent) -> Unit,
) {
    private var startX = 0.0
    private var startY = 0.0
    private var lifted = false

    fun begin(pane: PaneId, x: Double, y: Double) {
        if (gestures.busy) return
        startX = x
        startY = y
        lifted = false
        gestures.pane = PaneDrag(pane, x, y)
    }

    /** A second finger that drags another window meanwhile is ignored. */
    private fun held(pane: PaneId): PaneDrag? = gestures.pane?.takeIf { it.pane == pane }

    /** True when this event changed what letting go would do. */
    fun move(pane: PaneId, x: Double, y: Double): Boolean {
        val drag = held(pane) ?: return false
        // A window picked up beside an edge is not docked there by the first few dp of the drag.
        lifted = lifted || hypot(x - startX, y - startY) >= liftDp
        val drop = if (lifted) model.dropAt(drag.pane, x, y, edgeDp) else null
        if (drop == drag.drop) {
            gestures.pane = drag.copy(x = x, y = y)
            return false
        }
        gestures.pane = if (drop == null) PaneDrag(drag.pane, x, y) else {
            val fits = { doc: ScreenDocument -> fit?.allows(model.document, doc, model.profile) != false }
            val after = model.document.after(drop, drag.pane, model.profile, fits)
            PaneDrag(drag.pane, x, y, drop, mapper.build(after, model.profile), refused = !fits(after))
        }
        return drop != null
    }

    fun release(pane: PaneId) {
        val drag = held(pane) ?: return
        gestures.clear()
        if (drag.drop != null && !drag.refused) send(drag.drop.intent(pane))
    }

    fun cancel(pane: PaneId) {
        if (held(pane) != null) gestures.clear()
    }
}

/**
 * The part of the content that controls drawn at host size may use, in host dp: beside the rail, clear of an edit bar.
 * A letterboxed preset leaves room outside the picture, which counts.
 */
internal fun arrangeArea(model: SurfaceModel, bar: EditBarInset?, scale: Float, width: Double, height: Double): RectDp {
    val padX = (width - model.widthDp * scale) / 2
    val padY = (height - model.heightDp * scale) / 2
    val dock = model.rail.dock
    val left = if (dock == DockPosition.START) padX + model.content.x * scale else 0.0
    val right = if (dock == DockPosition.END) padX + model.content.right * scale else width
    val room = (bar?.heightDp ?: 0f).toDouble() * scale
    val atTop = bar?.atTop ?: (dock == DockPosition.BOTTOM)
    val top = if (atTop) room else padY + model.content.y * scale
    val bottom = if (atTop) padY + model.content.bottom * scale else height - room
    return RectDp(left, top, (right - left).coerceAtLeast(0.0), (bottom - top).coerceAtLeast(0.0))
}

/**
 * A box [wanted] wide (or as wide as this area) and [h] high, centred on [x] and [clear] above [y], or below it where
 * there is no room above.
 */
internal fun RectDp.beside(x: Double, y: Double, wanted: Double, h: Double, clear: Double): RectDp {
    val margin = Dash.space2.value.toDouble()
    val w = minOf(wanted, width)
    val side = minOf(margin, (width - w) / 2)
    val top = if (y - clear - h >= this.y + margin) y - clear - h else y + clear
    return RectDp(
        (x - w / 2).coerceIn(this.x + side, maxOf(this.x + side, right - side - w)),
        top.coerceIn(this.y, maxOf(this.y, bottom - h)), w, h,
    )
}
