// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign

/** Where a set is drawn: the corner of its picture on the display, and how large that is. */
@Immutable
internal data class Spot(val x: Double, val y: Double, val scale: Double)

/**
 * The picker puts previews along the short side so the apps have room to open beside them.
 * [rail] keeps the physical edge for pulls and for switching sets with the picker closed.
 */
@Immutable
internal data class FarPlan(
    val content: RectDp, private val requested: DockPosition, val members: Int = 1, private val adapt: Boolean = true,
) {
    val dock = when {
        !adapt -> requested
        content.height > content.width -> DockPosition.BOTTOM
        requested == DockPosition.BOTTOM && content.height < 600 -> DockPosition.START
        else -> requested
    }
    val rail: FarPlan = if (dock == requested) this else FarPlan(content, requested, members, adapt = false)
    val upright: Boolean get() = dock != DockPosition.BOTTOM
    val long: Double get() = if (upright) content.width else content.height
    val cross: Double get() = if (upright) content.height else content.width

    // A short display has room for just one header line. Leave the tabs and shortcuts their full width.
    private val forApps = when {
        !upright -> 360.0
        cross < 360 -> 420.0
        else -> 224.0
    }
    // Reserve the list and a selectable preview first. Wrap the buttons into the space between them.
    private val minimum = COMPACT * long / cross
    private val space = long - INSET - minimum - 24 - forApps
    private val rows = floor(space / COMPACT).coerceAtLeast(1.0)
    private val needed = ceil((members + 1) / rows).coerceAtLeast(2.0)
    val pitch = maxOf(cross / 3, minOf(needed * COMPACT, cross))
    private val across = floor(pitch / COMPACT).toInt().coerceAtLeast(1)
    private val buttonRows = ceil((members + 1).toDouble() / across)
    private val button = minOf(TARGET, pitch / across, (space / buttonRows).coerceAtLeast(COMPACT))
    val buttons = 8 + button * buttonRows
    private val depth = (long - INSET - buttons - 16 - forApps).coerceAtLeast(minimum)
    val small = minOf((pitch - INSET) / cross, depth / long, 1.0)
    val lead = (pitch - small * cross) / 2

    /** From one set to the next at full scale, always along the physical edge. */
    val far: Double get() = rail.cross + 3 * INSET

    /** How far a hand pulls away from the edge to see everything. */
    val reach: Double get() = long * 0.32

    /** What is [u] from the edge and [v] along it, [l] long and [t] across, on the display. */
    fun at(u: Double, v: Double, l: Double, t: Double): RectDp = when (dock) {
        DockPosition.START -> RectDp(content.x + u, content.y + v, l, t)
        DockPosition.END -> RectDp(content.right - u - l, content.y + v, l, t)
        DockPosition.BOTTOM -> RectDp(content.x + v, content.bottom - u - l, t, l)
    }

    /** How far a movement goes away from the edge. */
    fun inward(dx: Double, dy: Double): Double = when (dock) {
        DockPosition.START -> dx
        DockPosition.END -> -dx
        DockPosition.BOTTOM -> -dy
    }

    fun along(dx: Double, dy: Double): Double = if (upright) dy else dx

    /** The whole strip beside a preview accepts a drop, including buttons wider than the picture. */
    fun buttonArea(spot: Spot): RectDp = when (dock) {
        DockPosition.START -> RectDp(spot.x + long * spot.scale, spot.y - lead, buttons, pitch)
        DockPosition.END -> RectDp(spot.x - buttons, spot.y - lead, buttons, pitch)
        DockPosition.BOTTOM -> RectDp(spot.x - lead, spot.y - buttons, pitch, buttons)
    }

    /** Member actions and the bin share the same grid. Only member cells can start an app drag. */
    fun iconCells(count: Int, shut: Boolean): List<RectDp> = buttonCells(count, shut).take(count)

    fun buttonCells(count: Int, shut: Boolean): List<RectDp> {
        val total = count + if (shut) 1 else 0
        if (total == 0) return emptyList()
        // A held app can join the preview before it joins the document.
        val side = minOf(button, (buttons - 8) / ceil(total.toDouble() / across))
        return List(total) { index ->
            val row = index / across
            val inRow = minOf(across, total - row * across)
            val along = (cross * small - side * inRow) / 2 + index % across * side
            val away = 8 + row * side
            when (dock) {
                DockPosition.START -> RectDp(long * small + away, along, side, side)
                DockPosition.END -> RectDp(-away - side, along, side, side)
                DockPosition.BOTTOM -> RectDp(along, -away - side, side, side)
            }
        }
    }

    internal companion object {
        /** Between the edge and a set's picture, and between two of them. */
        const val INSET = 16.0
        const val LEAD = 8.0
        const val TARGET = 76.0
        const val COMPACT = 56.0
    }
}

/** A set's place on the strip, to which it slides when the order changes, and how much of it is there. */
@Stable
internal class Stand(glides: Glides, index: Int, shown: Boolean) {
    val at = Glide(glides, index.toDouble(), SLIDE, 0.0005)
    val on = Glide(glides, if (shown) 1.0 else 0.0, 0.26, 0.004)
}

/** A set in the hand: how far it is from its place along the strip and across it, and how far it is lifted. */
@Stable
internal class Lifted(glides: Glides, val key: Int, val before: List<Int>) {
    var held by mutableStateOf(true)
    var removing by mutableStateOf(false)
    val along = Glide(glides, 0.0, 0.3, 0.2)
    val across = Glide(glides, 0.0, 0.3, 0.2)
    val up = Glide(glides, 0.0, 0.2, 0.004)
    val moving: Boolean get() = along.moving || across.moving || up.moving
}

/** Which of the sets is seen, from how far, and what is on its way. There is one for as long as the display is shown. Main thread. */
@Stable
internal class Strip(private val glides: Glides) {
    /** 0 close by, 1 from afar. */
    val zoom = Glide(glides, 0.0, SLIDE, 0.0005)

    /** Which set fills the display, in sets. */
    val focus = Glide(glides, 0.0, SLIDE, 0.0005)

    /** How far the sets have been scrolled along the strip, and the list of open apps. */
    val roll = Glide(glides, 0.0, 0.3, 0.3)
    val rows = Glide(glides, 0.0, 0.3, 0.3)

    /** How far along the run of apps. */
    val run = Glide(glides, 0.0, 0.42, 0.3)

    var order by mutableStateOf(listOf(1))
        private set
    var current by mutableStateOf(1)
        private set

    /** A set expanded under a held app. The document stays put until the drop is accepted. */
    var placingIn by mutableStateOf<Int?>(null)
        private set

    /** One gesture, even if the next one asks for the same set before its picture was taken. */
    class Visit(val key: Int)
    private var going: Visit? = null
    private val stands = mutableStateMapOf<Int, Stand>()

    /** The outgoing set borrows the slot beside the destination. Its neighbour takes the vacated slot. */
    private data class Leap(val from: Int, val to: Int, val slot: Int)
    private var leap by mutableStateOf<Leap?>(null)

    var lifted by mutableStateOf<Lifted?>(null)

    /** Open apps are listed instead of all of them. */
    var listing by mutableStateOf(false)

    /** The next app pressed starts a set. */
    var picking by mutableStateOf(false)
    /** The selected gap while picking an app for New set. Null uses the usual position. */
    var insertBefore: Int? by mutableStateOf(null)

    /** Nothing is open, so there is nothing near to go back to: the apps stay in sight. */
    var bare by mutableStateOf(false)
        private set

    /** The first window is on its way out of them. Until it is there they stay where they are. */
    var leaving by mutableStateOf(false)
        private set

    val away: Boolean by derivedStateOf { placingIn != null || zoom.value > 0.0005 || zoom.target > 0 || abs(focus.value - index(current)) > 0.0005 }

    /** Seen from afar, or about to be. */
    val open: Boolean by derivedStateOf { zoom.target > 0.5 }
    val seen: Boolean by derivedStateOf { zoom.value > 0.01 }

    /** The empty dashboard shows the grid too, but its edge still opens apps. */
    val setsOpen: Boolean get() = open && !bare

    /** Back dismisses the grid, then cancels a placement still in progress. */
    val handlesBack: Boolean get() = setsOpen || placingIn != null

    /** An interrupted launch turns toward the set preview from exactly where the window is. */
    data class Opening(val app: String, val icon: RectDp, val reversedAt: Double? = null)
    var opening: Opening? by mutableStateOf(null)

    fun windowSpot(app: String?, home: RectDp, plan: FarPlan): Spot {
        val launch = opening?.takeIf { it.app == app } ?: return spot(current, plan)
        val z = zoom.value.coerceIn(0.0, 1.0)
        val from = launch.icon
        val s = mix(1.0, minOf(from.width / home.width, from.height / home.height), z)
        val x = mix(home.x + home.width / 2, from.x + from.width / 2, z)
        val y = mix(home.y + home.height / 2, from.y + from.height / 2, z)
        val icon = Spot(x - (home.x - plan.content.x + home.width / 2) * s,
            y - (home.y - plan.content.y + home.height / 2) * s, s)
        val turn = launch.reversedAt ?: return icon
        if (z <= turn) return icon
        val preview = spot(current, plan)
        val t = (z - turn) / (1 - turn)
        return Spot(mix(icon.x, preview.x, t), mix(icon.y, preview.y, t), mix(icon.scale, preview.scale, t))
    }

    fun index(key: Int): Int = order.indexOf(key)

    private fun position(key: Int) = stands[key]?.at?.value ?: index(key).toDouble()

    fun stand(key: Int): Double {
        val jump = leap ?: return position(key)
        return when (key) {
            jump.from -> jump.slot.toDouble()
            order.getOrNull(jump.slot) -> position(jump.from)
            else -> position(key)
        }
    }

    private val dropped: Int? get() = lifted?.takeIf { !it.held && it.removing }?.key

    fun shown(key: Int): Float = if (key == dropped) 0f else stands[key]?.on?.value?.toFloat() ?: 1f

    /** Every set there is a picture of, also those that are leaving. */
    val keys: List<Int> get() = order + stands.keys.filter { it !in order }

    private var known = false

    /** The document has these sets now, and [now] on screen. */
    fun follow(ids: List<Int>, now: Int, animate: Boolean, fromPull: Boolean = false) {
        val was = current
        val stood = index(was)
        val calm = zoom.value > 0.5 && zoom.target > 0.5
        val fromApps = now !in order && (seen || opening != null || listing)
        val said = going?.key
        going = null
        if (order != ids) leap = null
        order = ids
        current = now
        ids.forEachIndexed { i, id ->
            val stand = stands[id]
            when {
                stand == null -> {
                    val seen = calm && known && animate
                    stands[id] = Stand(glides, i, !seen).also { if (seen) it.on.to(1.0) }
                }

                calm && animate && lifted?.key != id -> stand.at.to(i.toDouble())
                else -> stand.at.set(i.toDouble())
            }
            stands[id]?.on?.takeIf { it.target < 1 }?.to(1.0)
        }
        // A set dropped into Apps has already left its place. Don't flash it there again for the fade.
        for (id in stands.keys.filter { it !in ids }) {
            if (id != dropped && calm && animate) stands[id]?.on?.to(0.0) else stands.remove(id)
        }
        if (dropped != null) lifted = null
        val to = ids.indexOf(now)
        when {
            !known || !animate || placingIn != null || fromApps || fromPull -> focus.set(to.toDouble())
            // The user could have turned around while the visit was being saved.
            now == said && focus.target == to.toDouble() -> Unit
            now == was || was !in ids || calm -> {
                // The same set, at another place in the row.
                if (now == was && focus.moving && focus.target == stood.toDouble()) focus.shift((to - stood).toDouble())
                else focus.set(to.toDouble())
            }

            else -> slide(was, now, 0.0)
        }
        known = true
        placingIn = null
        if (!focus.moving && focus.value == to.toDouble()) leap = null
    }

    /** What has faded out is gone. */
    fun sweep() {
        for (id in stands.keys.filter { it !in order && stands[it]?.on?.moving == false }) stands.remove(id)
        // Grabbing a moving strip stops its spring, but both sets must stay under the finger.
        if (leap != null && !focus.moving && focus.value == index(current).toDouble()) leap = null
        if (zoom.value == 1.0 && zoom.target == 1.0) opening = null
        // It opens with all apps, which take longest to make: they are there before that.
        if (zoom.value == 0.0 && zoom.target == 0.0) {
            opening = null
            if (listing) rows.set(0.0)
            listing = false
            leaving = false
        }
    }

    /** From set [from] to [key] at [speed], in sets a second. */
    private fun slide(from: Int, key: Int, speed: Double) {
        val to = index(key)
        val source = index(from)
        val slot = to - (to - source).sign
        // Keep the outgoing set exactly where it was, including when a jump reverses.
        val offset = stand(from) - focus.value
        leap = if (slot == source) null else Leap(from, key, slot)
        focus.set(slot - offset)
        focus.to(to.toDouble(), speed, Glide.arrival(focus.value, to.toDouble(), speed))
    }

    /** On the way to set [key]. The document follows. */
    fun visit(key: Int, speed: Double = 0.0): Visit? {
        if (key == current || key !in order) {
            back(speed)
            near()
            return null
        }
        if (zoom.value > 0.02) {
            leap = null
            focus.set(index(key).toDouble())
        } else slide(current, key, if (speed != 0.0) speed else focus.speed)
        val visit = Visit(key)
        going = visit
        near()
        return visit
    }

    /** A picture can finish after the finger has already chosen a different destination. */
    fun pending(visit: Visit): Boolean = going === visit

    fun afar(plan: FarPlan, speed: Double = 0.0) {
        if (going != null) back()
        placingIn = null
        if (!open) opening = opening?.takeIf { zoom.value > 0 && zoom.value < 1 }?.copy(reversedAt = zoom.value)
        picking = false
        leaving = false
        begin(plan)
        zoom.to(1.0, speed, Glide.arrival(zoom.value, 1.0, speed))
    }

    /** Before the first look from afar: the set you are in is among those in sight. */
    fun begin(plan: FarPlan) {
        if (zoom.value >= 0.02) return
        roll.set((index(current) * plan.pitch - (plan.cross - plan.pitch) / 2).coerceIn(0.0, most(plan)))
        if (listing) {
            rows.set(0.0)
            run.set(0.0)
        }
        listing = false
    }

    /** Whether the document has nothing open. The first window comes out of the apps, and after the last one they are back. */
    fun empty(now: Boolean, animate: Boolean) {
        if (now == bare) return
        bare = now
        leaving = !now && animate
        if (now && zoom.target < 1) {
            rows.set(0.0)
            run.set(0.0)
            listing = false
        }
        if (now && !animate) zoom.set(1.0) else near()
    }

    fun near(speed: Double = 0.0, placingIn: Int? = null) {
        this.placingIn = placingIn
        picking = false
        val to = if (bare) 1.0 else 0.0
        zoom.to(to, speed, Glide.arrival(zoom.value, to, speed))
        if (!focus.moving && going == null) focus.to(index(current).toDouble())
    }

    /** While carrying an app you can scroll one place farther, even when three sets fill the strip. */
    fun most(plan: FarPlan, carrying: Boolean = false): Double =
        ((order.size + if (carrying) 1 else 0) * plan.pitch - plan.cross).coerceAtLeast(0.0)

    /** Set [key] in sight. */
    fun show(key: Int, plan: FarPlan) {
        val at = index(key) * plan.pitch
        roll.to(roll.target.coerceAtLeast(at + plan.pitch - plan.cross).coerceAtMost(at).coerceIn(0.0, most(plan)))
    }

    // A finger along the edge.

    fun drag(from: Double, by: Double, plan: FarPlan) {
        going = null
        val raw = from - by / plan.far
        val last = (order.size - 1).toDouble()
        focus.set(if (raw < 0) Glide.rubber(raw, 0.35) else if (raw > last) last + Glide.rubber(raw - last, 0.35) else raw)
    }

    /** The set a finger that let go at [speed] (dp a second) goes to. */
    fun drop(from: Double, speed: Double, plan: FarPlan): Int {
        val thrown = focus.value - Arranger.projected(speed) / plan.far
        leap?.let { return if (abs(thrown - it.slot) < abs(thrown - index(it.to))) it.from else it.to }
        val start = from.roundToInt()
        val by = thrown - start
        val to = (start + if (by > TURN) 1 else if (by < -TURN) -1 else 0).coerceIn(0, order.size - 1)
        return order[to]
    }

    fun back(speed: Double = 0.0) {
        going = null
        leap?.takeIf { it.from == current }?.let { return slide(it.to, current, speed) }
        val to = index(current).toDouble()
        focus.to(to, speed, Glide.arrival(focus.value, to, speed))
    }

    /** While a finger carries set [key], the others make room at once. */
    fun reorder(key: Int, to: Int) {
        val next = order.toMutableList().apply { remove(key); add(to.coerceIn(0, size), key) }
        if (next == order) return
        order = next
        leap = null
        next.forEachIndexed { i, id -> stands[id]?.at?.let { if (id == key) it.set(i.toDouble()) else it.to(i.toDouble()) } }
        focus.set(index(current).toDouble())
    }

    /** The hit target and the insertion mark between two previews, identified by the set after it. */
    fun gapBefore(key: Int, plan: FarPlan): RectDp? {
        val i = index(key)
        if (!open || i <= 0) return null
        val middle = i * plan.pitch - roll.value
        if (middle !in 0.0..plan.cross) return null
        val size = (plan.pitch - FarPlan.COMPACT).coerceIn(FarPlan.COMPACT, FarPlan.TARGET)
        val rect = plan.at(FarPlan.INSET, middle - size / 2, plan.long * plan.small, size)
        return rect.copy(x = rect.x + aside(plan))
    }

    /** Empty space after the last picture belongs to New set. Keep it clear of the app list. */
    fun emptyTail(plan: FarPlan): RectDp? {
        val start = order.size * plan.pitch - roll.value
        if (start >= plan.cross || !open) return null
        val depth = FarPlan.INSET + plan.small * plan.long + plan.buttons
        val tail = plan.at(0.0, start, depth, plan.cross - start)
        return tail.copy(x = tail.x + aside(plan))
    }

    fun slot(key: Int, plan: FarPlan): Double = FarPlan.LEAD + index(key) * plan.pitch - roll.value

    fun spot(key: Int, plan: FarPlan): Spot {
        val z = zoom.value.coerceIn(0.0, 1.0)
        val s = mix(1.0, plan.small, z)
        val hand = lifted?.takeIf { it.key == key }
        val more = if (hand != null) 0.04 * hand.up.value else 0.0
        val l = plan.long * s
        val t = plan.cross * s
        val centre = placingIn?.let { index(it).toDouble() } ?: focus.value
        val off = if (hand != null) slot(key, plan) + hand.along.value else FarPlan.LEAD + position(key) * plan.pitch - roll.value
        val near = plan.rail.at(0.0, (stand(key) - centre) * plan.far, plan.rail.long, plan.rail.cross)
        val preview = plan.at(
            u = FarPlan.INSET + (hand?.across?.value ?: 0.0) - l * more / 2,
            v = off + plan.lead - FarPlan.LEAD - t * more / 2,
            l = plan.long * plan.small * (1 + more), t = plan.cross * plan.small * (1 + more),
        )
        return Spot(mix(near.x, preview.x + aside(plan), z), mix(near.y, preview.y, z), s * (1 + more))
    }

    /** How far the sets have gone out of the way of the apps, to their own side. */
    fun aside(plan: FarPlan): Double = when (plan.dock) {
        DockPosition.START -> -minOf(run.value, plan.content.width)
        DockPosition.END -> run.value.coerceIn(0.0, plan.content.width)
        else -> 0.0
    }

    private companion object {
        /** So much of the way to the next set and it goes there. */
        const val TURN = 0.28
    }
}

internal fun mix(a: Double, b: Double, t: Double): Double = a + (b - a) * t

private const val SLIDE = Glide.CARRY
