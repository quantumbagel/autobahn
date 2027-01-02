// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.geometry.RectDp
import kotlin.math.abs
import kotlin.math.hypot

/** What a finger can take hold of besides the buttons, on one display. All of it is in dp of the display. */
internal class Hands(
    val strip: Strip,
    val plan: FarPlan,
    val run: AppRun,
    val edge: RectDp,
    /** The open apps, when they are listed: how many, and in how many columns. */
    val rows: Pair<List<DeskApp>, Int>,
    val visit: (Int, speed: Double) -> Unit,
    val reordered: (key: Int, to: Int) -> Unit,
    /** An app, or one of a set by its icon there. */
    val take: (DeskApp, x: Double, y: Double, from: Int?) -> Carry?,
    val carried: (Carry) -> Unit,
    val drop: (Carry, cancelled: Boolean) -> Unit,
    /** What the edge says at a place can be taken hold of and pulled out. */
    val pull: (EdgePlace) -> Pull?,
    val pulled: (Pull, speed: Double, cancelled: Boolean) -> Unit,
    /** A page of ours that comes out of the edge there. True when there is one. */
    val out: (EdgePlace) -> Boolean,
    val places: Map<EdgePlace, RectDp>,
    /** What each set has, as its icons are. */
    val members: Map<Int, List<Member>>,
    val glides: Glides,
    val tick: () -> Unit,
    val remove: (Int) -> Unit,
    undo: Boolean = false,
) {
    private val undoAt = if (undo) undoBounds(places, plan.rail.upright) else null

    /** Undo can sit inside the content on short edges. A press there belongs only to its button. */
    fun onUndo(x: Double, y: Double): Boolean = undoAt?.let { x >= it.x && x < it.right && y >= it.y && y < it.bottom } == true

    fun mostRows(): Double {
        if (!strip.listing) return run.tall
        val (apps, columns) = rows
        return (kotlin.math.ceil(apps.size / columns.toDouble()) * run.listed - run.view.height).coerceAtLeast(0.0)
    }

    /** The edge control an inward swipe starts on. */
    fun pullAt(x: Double, y: Double): EdgePlace? {
        if (strip.setsOpen) return null
        return places.entries.firstOrNull { (_, r) -> x >= r.x && x < r.right && y >= r.y && y < r.bottom }?.key
    }

    /** The app under a finger, in the run or in the list. */
    fun appAt(x: Double, y: Double): DeskApp? {
        val v = run.view
        if (y < v.y || y > v.bottom) return null
        if (strip.listing) {
            val (apps, columns) = rows
            if (x < v.x || x > v.right) return null
            val wide = v.width / columns
            val column = ((x - v.x) / wide).toInt().coerceIn(0, columns - 1)
            val app = apps.getOrNull(((y - v.y + strip.rows.value) / run.listed).toInt() * columns + column) ?: return null
            if (x - v.x - column * wide >= wide - run.openActions(app)) return null
            return app
        }
        if (x > run.until(strip.run.value, plan)) return null
        val at = x - v.x + run.by(strip.run.value, plan)
        val down = y - v.y + if (run.grid) strip.rows.value else 0.0
        return run.cells.firstOrNull { at >= it.x && at < it.x + run.cellWidth && down >= it.y && down < it.y + it.height }?.app
    }

    /** The icon under a finger beside a set's picture, and which set that is. */
    fun iconAt(x: Double, y: Double): Pair<Int, Member>? {
        for (key in strip.order) {
            val spot = strip.spot(key, plan)
            val all = members[key].orEmpty()
            plan.iconCells(all.size, strip.order.size > 1 || all.size > 1).forEachIndexed { i, r -> if (x - spot.x in r.x..r.right && y - spot.y in r.y..r.bottom) return key to all[i] }
        }
        return null
    }

    fun setAt(x: Double, y: Double): Int? = strip.order.firstOrNull { key ->
        val spot = strip.spot(key, plan)
        x >= spot.x && y >= spot.y && x < spot.x + plan.content.width * spot.scale && y < spot.y + plan.content.height * spot.scale
    }

    /** Dragging the only app by its icon has the same effect as dragging its picture. */
    fun loneIcon(key: Int): Boolean = strip.order.size == 1 && members[key]?.size == 1

    /** Near the first or the last set in sight the strip moves on by itself. True when it did. */
    fun rollBy(x: Double, y: Double, seconds: Double): Boolean {
        val at = if (plan.upright) y - plan.content.y else x - plan.content.x
        val push = if (at < NEAR) at - NEAR else if (at > plan.cross - NEAR) at - plan.cross + NEAR else 0.0
        val to = (strip.roll.value + push * 9 * seconds).coerceIn(0.0, strip.most(plan, carrying = true))
        if (push == 0.0 || to == strip.roll.value) return false
        strip.roll.set(to)
        return true
    }

    private companion object {
        const val NEAR = 52.0
    }
}

private enum class Hold { SETS, PULL, RUN, ROWS, ROLL, ZOOM, SET, APP, STOPPED, PAGE }

/**
 * The hands on the strip of sets, over everything else on the display: it sees each movement before a button does, and takes it away from
 * the button once it is a drag. A cancelled gesture changes nothing.
 */
@Composable
internal fun Modifier.setHands(hands: Hands): Modifier {
    val now by rememberUpdatedState(hands)
    val holdMillis = LocalViewConfiguration.current.longPressTimeoutMillis
    return pointerInput(holdMillis) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val hands = now
            val strip = hands.strip
            val plan = hands.plan
            val x0 = (down.position.x / density).toDouble()
            val y0 = (down.position.y / density).toDouble()
            if (hands.onUndo(x0, y0)) return@awaitEachGesture
            val onEdge = x0 >= hands.edge.x && x0 < hands.edge.right && y0 >= hands.edge.y && y0 < hands.edge.bottom
            val axis = if (onEdge) plan.rail else plan
            val far = strip.zoom.value > 0.02
            if (!far && !onEdge) return@awaitEachGesture
            val edgePlace = if (onEdge) hands.pullAt(x0, y0) else null
            val pace = Pace().apply { add(down.uptimeMillis, down.position.x, down.position.y) }
            var hold: Hold? = null
            // What was thrown is stopped by a touch, and that is all the touch does.
            if (strip.open && !onEdge) listOf(strip.run, strip.roll, strip.rows).filter { it.thrown && it.moving && abs(it.speed) > 90 }.forEach {
                it.set(it.value)
                hold = Hold.STOPPED
            }
            if (hold != null) down.consume()
            val inRows = y0 >= hands.run.view.y - hands.run.head && y0 < hands.run.view.bottom
            val picker = strip.acceptsPickerInput && !onEdge && !strip.picking
            val app = if (picker) hands.appAt(x0, y0) else null
            val icon = if (picker && app == null) hands.iconAt(x0, y0) else null
            val set = when {
                !picker || strip.bare || app != null -> null
                icon != null -> icon.first.takeIf(hands::loneIcon)
                else -> hands.setAt(x0, y0)
            }
            var lifts = hold == null && (app != null || icon != null || set != null)
            var from = 0.0
            var startX = x0
            var startY = y0
            var x = x0
            var y = y0
            var carry: Carry? = null
            var pull: Pull? = null
            val patience = when {
                // Android's medium and long touch-and-hold settings take precedence over quick pickup.
                holdMillis > 500L -> holdMillis
                app != null || icon != null -> HOLD_APP_MS
                else -> HOLD_SET_MS
            }
            var latest = down.uptimeMillis
            var done = false
            fun lift(key: Int) {
                if (key !in strip.order) return
                from = strip.slot(key, plan)
                strip.lifted = Lifted(hands.glides, key, strip.order).also { it.up.to(1.0) }
            }
            try {
                while (true) {
                    val change = if (lifts) withTimeoutOrNull((patience - (latest - down.uptimeMillis)).coerceAtLeast(1)) { next(down.id) } else next(down.id)
                    if (change == null) {
                        if (!lifts || !strip.acceptsPickerInput) break
                        // It has been held still long enough.
                        lifts = false
                        if (app != null) {
                            carry = hands.take(app, x, y, null)?.also { hold = Hold.APP }
                        } else if (set != null) {
                            lift(set)
                            hold = Hold.SET
                        } else if (icon != null) {
                            carry = hands.take(DeskApp(icon.second.content, "", open = true), x, y, icon.first)?.also { hold = Hold.APP }
                        }
                        if (hold != null) hands.tick()
                        startX = x
                        startY = y
                        continue
                    }
                    latest = change.uptimeMillis
                    if (change.id != down.id) continue
                    if (change.cancelled) break
                    x = (change.position.x / density).toDouble()
                    y = (change.position.y / density).toDouble()
                    pace.add(change.uptimeMillis, change.position.x, change.position.y)
                    val dx = x - x0
                    val dy = y - y0
                    if (hold == null && hypot(dx, dy) > if (onEdge) EDGE_SLOP else SLOP) {
                        lifts = false
                        val across = abs(axis.inward(dx, dy)) >= abs(axis.along(dx, dy))
                        hold = when {
                            // A direct drag into Apps removes a set. Holding first still allows reordering along the strip.
                            set != null && strip.acceptsPickerInput && across && axis.inward(dx, dy) > 0 -> Hold.SET
                            edgePlace != null && across -> if (axis.inward(dx, dy) < 0) null else {
                                pull = hands.pull(edgePlace)
                                if (pull != null) Hold.PULL else if (hands.out(edgePlace)) Hold.PAGE else null
                            }

                            onEdge && !far -> if (!across && strip.order.size > 1) Hold.SETS else null
                            !onEdge && abs(dx) > abs(dy) && (plan.upright || inRows) -> if (strip.listing || hands.run.grid) null else Hold.RUN
                            !onEdge && inRows && x0 in hands.run.view.x..hands.run.view.right && !across -> if (strip.listing) Hold.ROWS else null
                            // Apps that all fit have nothing to scroll, and a pull there closes the view as beside them.
                            !onEdge && inRows && !plan.upright && (strip.listing || hands.run.tall > 0 && y0 >= hands.run.view.y) -> Hold.ROWS
                            !across -> Hold.ROLL
                            // With nothing open there is nothing to come near to.
                            strip.bare -> null
                            else -> Hold.ZOOM
                        }
                        startX = x
                        startY = y
                        when (hold) {
                            Hold.SET -> {
                                lift(checkNotNull(set))
                                startX = x0
                                startY = y0
                                hands.tick()
                            }
                            Hold.SETS -> strip.focus.let { from = it.value; it.set(it.value) }
                            Hold.PULL, Hold.PAGE -> hands.tick()
                            Hold.RUN -> strip.run.let { from = it.value; it.set(it.value) }
                            Hold.ROWS -> strip.rows.let { from = it.value; it.set(it.value) }
                            Hold.ROLL -> strip.roll.let { from = it.value; it.set(it.value) }
                            Hold.ZOOM -> strip.zoom.let { from = it.value; it.set(it.value) }
                            // Nothing here to take hold of: a button keeps it.
                            else -> return@awaitEachGesture
                        }
                    }
                    val by = axis.inward(x - startX, y - startY)
                    val along = axis.along(x - startX, y - startY)
                    when (hold) {
                        Hold.SETS -> strip.drag(from, along, plan)
                        Hold.PULL -> pull?.drag(by)
                        Hold.RUN -> strip.run.set(soft(from - (x - startX), hands.run.end, 100.0))
                        Hold.ROWS -> strip.rows.set(soft(from - (y - startY), hands.mostRows(), 120.0))
                        Hold.ROLL -> strip.roll.set(soft(from - along, strip.most(plan), 120.0))
                        Hold.ZOOM -> strip.zoom.set((from + by / plan.reach).coerceIn(0.0, 1.0))
                        Hold.SET -> strip.lifted?.let { carrySet(hands, it, from + along, by, x, y) }
                        Hold.APP -> carry?.takeIf { it.held }?.let {
                            // Lifting a stationary finger after the zoom accepts the placement already shown.
                            if (strip.placingIn == null || x != it.fingerX || y != it.fingerY) {
                                it.move(x, y)
                                hands.carried(it)
                            }
                        }
                        Hold.STOPPED, Hold.PAGE, null -> Unit
                    }
                    if (hold != null) change.consume()
                    if (!change.pressed) {
                        done = true
                        break
                    }
                }
            } finally {
                val (vx, vy) = if (done) pace.at(currentEvent.changes.firstOrNull { it.id == down.id }?.uptimeMillis ?: 0L) else 0.0 to 0.0
                val px = vx / density
                val py = vy / density
                val inward = axis.inward(px, py)
                val along = axis.along(px, py)
                when (hold) {
                    Hold.SETS -> {
                        val to = if (done) strip.drop(from, along, plan) else strip.current
                        if (to == strip.current) strip.back(if (done) -along / plan.far else 0.0) else hands.visit(to, -along / plan.far)
                    }

                    Hold.PULL -> pull?.let { hands.pulled(it, inward, !done) }
                    Hold.RUN -> strip.run.let {
                        if (!done) it.to(hands.run.rest(from), 0.0, RUN) else {
                            val to = hands.run.thrown(from, it.value, -px)
                            val way = to - it.value
                            it.thrown = abs(px) > AppRun.FLICK
                            it.to(to, -px, if (way * -px > 0) (2 * Math.PI * abs(way) / abs(px)).coerceIn(0.3, 1.8) else RUN)
                        }
                    }

                    Hold.ROWS -> strip.rows.fling(if (done) -py else 0.0, hands.mostRows())
                    Hold.ROLL -> strip.roll.fling(if (done) -along else 0.0, strip.most(plan))
                    Hold.ZOOM -> {
                        val speed = inward / plan.reach
                        if (if (done) strip.zoom.value + Arranger.projected(inward) / plan.reach <= 0.5 else from <= 0.5) strip.near(speed)
                        else strip.zoom.to(1.0, speed, Glide.arrival(strip.zoom.value, 1.0, speed))
                    }

                    Hold.SET -> strip.lifted?.let { dropSet(hands, it, along, cancelled = !done || !strip.open) }
                    Hold.APP -> carry?.let { hands.drop(it, !done) }
                    // Stopped while it came back from past its end, it still has to come back.
                    Hold.STOPPED -> {
                        strip.run.to(hands.run.rest(strip.run.value), 0.0, RUN)
                        strip.roll.let { it.to(it.value.coerceIn(0.0, strip.most(plan)), 0.0) }
                        strip.rows.let { it.to(it.value.coerceIn(0.0, hands.mostRows()), 0.0) }
                    }
                    Hold.PAGE, null -> Unit
                }
            }
        }
    }
}

/** Android took the gesture away. Compose says so with a finger that goes up and is spoken for already. */
internal val PointerInputChange.cancelled: Boolean get() = !pressed && isConsumed

private suspend fun AwaitPointerEventScope.next(id: PointerId): PointerInputChange? =
    awaitPointerEvent(PointerEventPass.Initial).changes.let { all -> all.firstOrNull { it.id == id } ?: all.firstOrNull() }

/** Past its ends it only gives a little. */
private fun soft(at: Double, most: Double, by: Double): Double =
    if (at < 0) Glide.rubber(at, by) else if (at > most) most + Glide.rubber(at - most, by) else at

private fun Glide.fling(speed: Double, most: Double) {
    thrown = abs(speed) > AppRun.FLICK
    to((value + Arranger.projected(speed) * 0.5).coerceIn(0.0, most), speed)
}

internal fun carrySet(hands: Hands, lifted: Lifted, along: Double, across: Double, x: Double, y: Double) {
    val strip = hands.strip
    val area = hands.run.area
    val removing = across >= 24 && x in area.x..area.right && y in area.y..area.bottom
    if (removing != lifted.removing) {
        lifted.removing = removing
        hands.tick()
    }
    val at = (along - FarPlan.LEAD + strip.roll.value) / hands.plan.pitch
    if (!removing && strip.order.size > 1 && abs(at - strip.index(lifted.key)) > 0.55) {
        strip.reorder(lifted.key, Math.round(at).toInt())
        hands.tick()
    }
    lifted.along.set(along - strip.slot(lifted.key, hands.plan))
    lifted.across.set(if (across < 0) Glide.rubber(across, 40.0) else across)
}

internal fun dropSet(hands: Hands, lifted: Lifted, speed: Double, cancelled: Boolean) {
    val strip = hands.strip
    val plan = hands.plan
    val key = lifted.key
    val at = lifted.along.value + strip.slot(key, plan)
    if (cancelled || lifted.removing) strip.reorder(key, lifted.before.indexOf(key))
    // Thrown, it goes on as far as it would have slid.
    else strip.reorder(key, Math.round((at - FarPlan.LEAD + strip.roll.value + Arranger.projected(speed) * 0.4) / plan.pitch).toInt())
    lifted.held = false
    if (!cancelled && lifted.removing) {
        // While the edit lands, leave the preview where the finger let go, out of the strip.
        lifted.up.to(0.0)
        hands.remove(key)
        return
    }
    lifted.removing = false
    lifted.along.set(at - strip.slot(key, plan))
    lifted.along.to(0.0, if (cancelled) 0.0 else speed)
    lifted.across.to(0.0)
    lifted.up.to(0.0)
    strip.show(key, plan)
    if (strip.order != lifted.before) hands.reordered(key, strip.index(key))
}

private const val SLOP = 10.0

/** On the edge a press that slipped a little is still a press. */
private const val EDGE_SLOP = 16.0
private const val HOLD_APP_MS = 220L
private const val HOLD_SET_MS = 280L
private const val RUN = 0.42
