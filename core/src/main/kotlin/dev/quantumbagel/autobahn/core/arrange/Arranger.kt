// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.arrange

import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver.Companion.GAP_DP
import dev.quantumbagel.autobahn.core.geometry.PaneMinimums
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.LayoutNode.Leaf
import dev.quantumbagel.autobahn.core.screen.LayoutNode.Split
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.pathOf
import dev.quantumbagel.autobahn.core.screen.replaceAt
import dev.quantumbagel.autobahn.core.screen.swapped
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The room windows have on one display, and the lengths a line comes to rest at.
 *
 * @param edge the side of the display Autobahn's own strip is on. What you bring in comes from there.
 * @param stops how far from the edge a line between the edge's window and the rest settles, the shortest first.
 * @param home the one of them a second window starts at.
 * @param most how many windows there may be.
 */
data class ArrangeRoom(val area: RectDp, val edge: Side, val stops: List<Double>, val home: Double, val most: Int) {
    /** How long the windows' area is away from the edge. */
    val length: Double get() = if (edge.axis == Axis.ROW) area.width else area.height

    /** How far something at [start], [size] long, is from the edge. */
    internal fun inward(start: Double, size: Double): Double = when (edge) {
        Side.START -> start - area.x
        Side.TOP -> start - area.y
        Side.END -> area.right - start - size
        Side.BOTTOM -> area.bottom - start - size
    }
}

/** Windows that went into the edge together. [was] is how all of them stood before; null when nobody knows. */
data class Tuck(val ids: List<PaneId>, val was: LayoutNode? = null)

/**
 * The windows of one set, as they stand on one display.
 *
 * @param ground the one that stays put while others come and go.
 * @param order who came first, and so makes room first.
 * @param work how far from the edge the first neighbour comes.
 * @param tucked what the line at the edge brings back, the latest last.
 */
data class Standing(
    val tree: LayoutNode,
    val ground: PaneId,
    val work: Double,
    val order: List<PaneId> = tree.leaves(),
    val tucked: List<Tuck> = emptyList(),
)

/** What a change comes down to, for the words beside the finger. */
sealed interface Outcome {
    data object Here : Outcome

    data class Beside(val side: Side, val on: List<PaneId>) : Outcome

    /** Takes the place of a window, which goes on out of sight. */
    data class Instead(val of: PaneId) : Outcome

    data class Swap(val with: PaneId) : Outcome

    data class Only(val left: List<PaneId>) : Outcome

    data class Without(val gone: List<PaneId>) : Outcome

    data class More(val of: List<PaneId>) : Outcome

    data class Less(val of: PaneId) : Outcome

    data object Even : Outcome
}

/** Why something else happens than what was asked for. */
sealed interface Lack {
    /** No room on the [side] of [on]. With [another], for one more window at all. */
    data class NoRoom(val side: Side, val on: PaneId, val another: Boolean) : Lack

    data class Full(val most: Int) : Lack
}

data class Seat(val next: Standing, val outcome: Outcome)

/** A size as somebody asks for it in words. The places where lines rest say what it is. */
enum class WindowSize { SMALLER, BIGGER, SMALLEST, BIGGEST, EVEN }

/** A line between windows, or the one at the edge that brings a window back ([ref] is null). */
data class Line(
    val ref: DividerRef?,
    val axis: Axis,
    val bounds: RectDp,
    val before: List<PaneId>,
    val after: List<PaneId>,
    /** Where it stands: from the edge for a line along it, else from the start of the area. */
    val at: Double,
    /** The one that sets how much room the ground has. */
    val main: Boolean,
)

/**
 * A place a line can come to rest, with what that gives. [brink] is where the window that would go is as small as it can be; null
 * when nobody goes.
 */
data class Rest(val at: Double, val outcome: Outcome, val next: Standing, val brink: Double? = null)

/** Where a window in the hand would go. [on] and [want] are what the finger is over, which [lack] may have changed. */
data class Drop(
    val next: Standing,
    val outcome: Outcome,
    val on: PaneId,
    val want: Side?,
    val lack: Lack? = null,
) {
    /** The same change, whatever part of a window it was asked for from. */
    fun sameAs(other: Drop?): Boolean = other != null && next.tree.sameShapeAs(other.next.tree) && outcome.javaClass == other.outcome.javaClass
}

/**
 * The rules for windows on one display: where an app goes that was only tapped, where a line can rest, and what a finger over a
 * window means. The hand, the knob, a tap and the assistant ask the same rules. Pure.
 */
class Arranger(val room: ArrangeRoom, private val least: (PaneId) -> DpSize = { PaneMinimums.APP }) {
    private val area get() = room.area
    private val edge get() = room.edge
    private val length get() = room.length
    private val inwards = edge.axis

    /** The edge comes after the windows, so lengths along it are measured from the other end. */
    private val flip = !edge.before

    /** A window by itself leaves room at the edge for the line that brings another one back. */
    private fun areaOf(tree: LayoutNode) = if (tree is Split) area else strip(GAP_DP, length - GAP_DP)

    private fun solve(tree: LayoutNode) = tree.solve(areaOf(tree), least)

    /** Where the windows of [s] stand. */
    fun places(s: Standing): Map<PaneId, RectDp> = solve(s.tree).at

    /** Whether [id] has the room in [s] that somebody who asked for it needs. On a smaller display all of its width or height is enough. */
    fun usable(s: Standing, id: PaneId): Boolean {
        val whole = areaOf(Leaf(id))
        val at = places(s)[id] ?: return false
        return listOf(PaneMinimums.ASKED, PaneMinimums.ASKED_LYING).any {
            at.width >= minOf(it.width, whole.width) - 0.5 && at.height >= minOf(it.height, whole.height) - 0.5
        }
    }

    /**
     * Where an app goes that somebody asked for by name: as [seat], but not into less than it can be used in, and not in the place of another.
     * Beside a single window there may be room the other way. Null when it takes a set of its own.
     */
    fun seatAsked(s: Standing, id: PaneId): Seat? {
        seat(s, id).takeIf { it.outcome !is Outcome.Instead && usable(it.next, id) }?.let { return it }
        val on = (s.tree as? Leaf)?.pane ?: return null
        return s.with(s.tree.beside(on, Side.END, id)).takeIf { fits(it) && usable(it, id) && usable(it, on) }?.let { Seat(it, Outcome.Beside(Side.END, listOf(on))) }
    }

    /** [id] where the largest window stands, and that one where [id] was. Null when it is the largest itself. */
    fun enlarged(s: Standing, id: PaneId): Seat? {
        val largest = places(s).maxByOrNull { it.value.size() }?.key?.takeIf { it != id } ?: return null
        return Seat(s.with(s.tree.swapped(id, largest), ground = if (s.ground == largest) id else s.ground), Outcome.Swap(largest))
    }

    fun fits(s: Standing): Boolean = s.tree.leaves().size <= room.most && s.tree.fitsIn(areaOf(s.tree), least)

    /** [tree] on this display. The lengths, the order and the ground follow from it. */
    fun standing(tree: LayoutNode, ground: PaneId? = null, tucked: List<Tuck> = emptyList()): Standing =
        Standing(tree, ground ?: tree.leaves().first(), room.home, tucked = tucked).with(tree)

    private fun Standing.with(
        tree: LayoutNode, ground: PaneId = this.ground, work: Double = this.work, tucked: List<Tuck> = this.tucked,
    ): Standing {
        val ids = tree.leaves()
        val solved = solve(tree)
        return Standing(
            tree = solved.tree,
            ground = if (ground in ids) ground else solved.at.entries.reduce { a, b -> if (b.value.size() > a.value.size()) b else a }.key,
            work = work,
            order = order.filter { it in ids } + ids.filter { it !in order },
            tucked = tucked.map { t -> if (t.ids.none { it in ids }) t else t.copy(ids = t.ids - ids.toSet()) }.filter { it.ids.isNotEmpty() },
        )
    }

    private fun RectDp.size() = width * height

    /** A side of the display as it is measured from the edge: the near one is first. */
    private fun <T> nearFirst(list: List<T>) = if (flip) list.reversed() else list

    /**
     * Where a plain tap puts an app. The ground stays put while there is room beside it. Then it gives some, and after that whoever
     * came first makes room and goes on out of sight.
     */
    fun seat(s: Standing, id: PaneId): Seat {
        if (id in s.tree) return Seat(s, Outcome.Here)
        val t = s.tree
        val g = s.ground
        fun ok(tree: LayoutNode, outcome: Outcome): Seat? = s.with(tree).takeIf(::fits)?.let { Seat(it, outcome) }
        if (t.leaves().size < room.most) {
            if (t !is Split) {
                for (m in listOf(s.work) + room.stops) ok(t.outer(edge, Leaf(id), m, length), Outcome.Beside(edge, listOf(g)))?.let { return it }
            } else if (t.axis == inwards) {
                val others = nearFirst(t.children.indices.toList()).filter { g !in t.children[it] }
                if (inwards == Axis.COLUMN) {
                    val all = others.sumOf { t.children[it].weight + GAP_DP } - GAP_DP
                    val each = (all - GAP_DP * others.size) / (others.size + 1)
                    val kept = t.children.mapIndexed { i, k -> if (i in others) k.withWeight(each) else k }
                    val new = listOf(Leaf(id, each))
                    val on = if (flip) t.leaves().last() else t.leaves().first()
                    ok(t.copy(children = if (flip) kept + new else new + kept), Outcome.Beside(edge, listOf(on)))?.let { return it }
                } else {
                    for (i in others) {
                        val k = t.children[i]
                        val own = if (k is Split && k.axis == Axis.COLUMN) k.children else listOf(k)
                        val column = Split(Axis.COLUMN, (own + Leaf(id)).map { it.withWeight(1.0) }, k.weight)
                        ok(t.replaceAt(listOf(i), column).tidy(), Outcome.Beside(Side.BOTTOM, listOf(own.last().leaves().last())))?.let { return it }
                    }
                    if (others.size < t.children.size) {
                        val n = others.size + 1
                        val min = least(id).width
                        val each = maxOf(min, minOf(room.home, (length * COLUMNS_SHARE - GAP_DP * n) / n))
                        val kept = t.children.mapIndexed { i, k ->
                            k.withWeight(if (i in others) each else maxOf(min, length - n * (each + GAP_DP)))
                        }
                        val new = listOf(Leaf(id, each))
                        val on = t.along(Axis.ROW, end = flip).first()
                        ok(t.copy(children = if (flip) kept + new else new + kept), Outcome.Beside(edge, listOf(on)))?.let { return it }
                    }
                }
            }
            for (on in listOf(g) + t.leaves()) for (side in listOf(Side.BOTTOM, Side.END, Side.START, Side.TOP)) {
                ok(t.beside(on, side, id), Outcome.Beside(side, listOf(on)))?.let { return it }
            }
        }
        val old = s.order.firstOrNull { it != g && it in t } ?: g
        return Seat(s.with(t.replacing(old, id), ground = if (old == g) id else g), Outcome.Instead(old))
    }

    /** Where a plain tap puts a second app beside the only one in [s], as [seat] does. Null when there is no such room, or something is tucked. */
    fun placeForSecond(s: Standing): RectDp? {
        if (s.tree !is Leaf || s.tucked.isNotEmpty()) return null
        val second = PaneId("second")
        return seat(s, second).takeIf { it.outcome is Outcome.Beside }?.let { places(it.next)[second] }
    }

    /** [s] without [id], which leaves the set, or null when it was the only one. */
    fun without(s: Standing, id: PaneId): Standing? = s.tree.leaving(id)?.let { s.with(it) }

    /** Without [id], which goes into the edge: the line there brings it back. Null when it was the only one. */
    fun putAway(s: Standing, id: PaneId): Standing? = s.tree.leaving(id)?.let { s.with(it, tucked = s.tucked + Tuck(listOf(id), s.tree)) }

    /**
     * What was tucked last, or [id] of it, at the place and size it had. If the others stand differently by now, it gets a place as anything
     * new, and the window that makes room for it in a full set is tucked instead. Null when there is nothing.
     */
    fun broughtBack(s: Standing, id: PaneId? = null): Standing? {
        val t = s.tucked.lastOrNull { id == null || id in it.ids } ?: return null
        val ids = if (id == null) t.ids else listOf(id)
        asItWas(s, t, ids)?.let { return it }
        return ids.fold(s) { now, one ->
            val seat = seat(now, one)
            val gone = (seat.outcome as? Outcome.Instead)?.of ?: return@fold seat.next
            seat.next.copy(tucked = seat.next.tucked + Tuck(listOf(gone), now.tree))
        }
    }

    private fun asItWas(s: Standing, t: Tuck, ids: List<PaneId>): Standing? {
        val was = t.was?.keeping(s.tree.leaves() + ids) ?: return null
        return s.with(was).takeIf { was.leaves().size == s.tree.leaves().size + ids.size && was.keeping(s.tree.leaves())?.sameShapeAs(s.tree) == true && fits(it) }
    }

    // ---- Sizes that are asked for in words -----------------------------------------------------------------------------

    /** All windows as even as they can be. */
    fun evened(s: Standing): Standing {
        fun even(n: LayoutNode): LayoutNode = if (n is Split) n.copy(children = n.children.map { even(it).withWeight(1.0) }) else n
        return s.with(even(s.tree))
    }

    /**
     * [id] at the next place where one of the lines beside it rests, or as far as they go. The lines are those of the group it stands in.
     * One step can be seen: a place that gives less than a quarter more or takes less than a fifth is passed over for the next, if there is one.
     * Null when it has that size already, or stands alone. No window goes by it.
     */
    fun sized(s: Standing, id: PaneId, to: WindowSize): Standing? {
        val path = s.tree.pathOf(id)?.takeIf { it.isNotEmpty() } ?: return null
        val axis = (s.tree.nodeAt(path.dropLast(1)) as Split).axis
        fun length(of: Standing) = places(of).getValue(id).let { if (axis == Axis.ROW) it.width else it.height }
        val now = length(s)
        val rests = lines(s).filter { it.ref?.splitPath == path.dropLast(1) && (it.ref.index == path.last() || it.ref.index == path.last() - 1) }
            .flatMap { rests(s, it) }.filter { it.brink == null }
        val sizes = rests.map { it.next to length(it.next) }.filter { abs(it.second - now) >= 1 }
        val (less, more) = sizes.partition { it.second < now }
        return when (to) {
            WindowSize.SMALLER -> less.sortedByDescending { it.second }.let { all -> all.firstOrNull { it.second <= now / SEEN } ?: all.lastOrNull() }
            WindowSize.SMALLEST -> less.minByOrNull { it.second }
            WindowSize.BIGGER -> more.sortedBy { it.second }.let { all -> all.firstOrNull { it.second >= now * SEEN } ?: all.lastOrNull() }
            WindowSize.BIGGEST -> more.maxByOrNull { it.second }
            WindowSize.EVEN -> rests.filter { it.outcome == Outcome.Even }.map { it.next to length(it.next) }.firstOrNull { abs(it.second - now) >= 1 }
        }?.first
    }

    // ---- Lines ---------------------------------------------------------------------------------------------------------

    /** Every line there is: those between windows, and the one at the edge if something is tucked there. */
    fun lines(s: Standing): List<Line> {
        val solved = solve(s.tree)
        val main = solved.gaps.firstOrNull { it.axis == inwards && (s.ground in it.before || s.ground in it.after) }
        return solved.gaps.map { Line(it.ref, it.axis, it.bounds, it.before, it.after, position(it), it == main) } +
                if (s.tucked.isEmpty()) emptyList() else listOf(edgeLine(s))
    }

    private fun position(gap: Gap): Double {
        val (start, size) = if (gap.axis == Axis.ROW) gap.bounds.x to gap.bounds.width else gap.bounds.y to gap.bounds.height
        return if (gap.axis == inwards) room.inward(start, size) else start - if (gap.axis == Axis.ROW) area.x else area.y
    }

    private fun edgeLine(s: Standing): Line {
        val at = when (edge) {
            Side.START -> area.copy(width = GAP_DP)
            Side.TOP -> area.copy(height = GAP_DP)
            Side.END -> area.copy(x = area.right - GAP_DP, width = GAP_DP)
            Side.BOTTOM -> area.copy(y = area.bottom - GAP_DP, height = GAP_DP)
        }
        return Line(null, inwards, at, emptyList(), s.tree.leaves(), 0.0, main = s.tree !is Split)
    }

    /** What comes back from the edge next, as it stood among itself. */
    private fun bringable(s: Standing): LayoutNode? = s.tucked.lastOrNull()?.let { t ->
        t.was?.keeping(t.ids) ?: t.ids.map { Leaf(it) }.let { it.singleOrNull() ?: Split(Axis.COLUMN, it) }
    }

    /** Every place [line] can rest, from the least [Rest.at] to the most. The hand, the drawings and the knob all use this list. */
    fun rests(s: Standing, line: Line): List<Rest> {
        val ref = line.ref ?: return edgeRests(s)
        val tree = solve(s.tree).tree
        val n = tree.nodeAt(ref.splitPath) as? Split ?: return emptyList()
        if (ref.index !in 0 until n.children.lastIndex) return emptyList()
        val (a, b) = n.children[ref.index] to n.children[ref.index + 1]
        val all = a.weight + b.weight
        val flipped = n.axis == inwards && flip
        fun at(len: Double) = line.at + if (flipped) a.weight - len else len - a.weight
        val outermost = ref.splitPath.isEmpty() && n.axis == inwards
        val near = outermost && ref.index == if (flipped) n.children.size - 2 else 0
        val lo = a.floor(n.axis, true, least)
        val hi = all - b.floor(n.axis, false, least)
        val root = outermost && n.children.size == 2
        val marks = if (root) room.stops.map { if (flipped) all - it else it } else listOf(lo, all / 2, hi)
        val lengths = mutableListOf(a.weight)
        for (m in marks) if (m > lo - 0.5 && m < hi + 0.5 && lengths.all { abs(it - m) > APART }) lengths += m
        val between = lengths.map { len ->
            val more = when {
                abs(len - all / 2) < EVEN -> Outcome.Even
                else -> Outcome.More((if (len > all / 2) a else b).leaves())
            }
            val next = s.with(tree.pulled(ref, len), work = if (root) (if (flipped) all - len else len) else s.work)
            Rest(at(len), more, next) to (len == a.weight)
        }.filter { (rest, now) -> now || fits(rest.next) }.map { it.first }
        fun without(i: Int, j: Int): Pair<Standing, Outcome> {
            val out = n.children[i]
            val kept = n.children.mapIndexed { x, k -> if (x == j) k.withWeight(all + GAP_DP) else k }.filterIndexed { x, _ -> x != i }
            val left = tree.replaceAt(ref.splitPath, n.copy(children = kept)).tidy()
            val rest = left.leaves()
            return s.with(left, tucked = s.tucked + Tuck(out.leaves(), tree)) to
                    if (rest.size == 1) Outcome.Only(rest) else Outcome.Without(out.leaves())
        }
        fun end(lowest: Boolean): Rest {
            val first = lowest != flipped
            val (next, outcome) = if (first) without(ref.index, ref.index + 1) else without(ref.index + 1, ref.index)
            val position = when {
                near && lowest -> 0.0
                first -> at(-GAP_DP)
                else -> at(all + GAP_DP)
            }
            return Rest(position, outcome, next, brink = at(if (first) lo else hi))
        }
        return (listOf(end(lowest = true)) + between + end(lowest = false)).sortedBy { it.at }
    }

    private fun edgeRests(s: Standing): List<Rest> {
        val node = bringable(s) ?: return emptyList()
        val g = s.ground
        val ids = node.leaves()
        val latest = s.tucked.last()
        val back = asItWas(s, latest, ids) ?: broughtBack(s).takeIf { s.tree is Split }
        // A wide one need not be pulled out all the way: from the narrowest place it goes on by itself.
        val between = if (back != null) reach(back, ids).let { listOf(minOf(it, room.stops.first()), it) }.distinct().map { Rest(it, Outcome.Beside(edge, s.tree.leaves()), back) } else room.stops.map { m ->
            val share = when {
                m < length * 0.45 -> Outcome.More(listOf(g))
                m > length * 0.55 -> Outcome.Less(g)
                else -> Outcome.Even
            }
            Rest(m, share, s.with(s.tree.outer(edge, node, m, length), work = m))
        }.filter { fits(it.next) }
        val stay = Rest(0.0, Outcome.Only(s.tree.leaves()), s)
        if (s.tree is Split) return listOf(stay) + between
        val min = least(g).let { if (inwards == Axis.ROW) it.width else it.height }
        return listOf(stay) + between + Rest(
            length - GAP_DP, if (ids.size > 1) Outcome.Without(listOf(g)) else Outcome.Only(ids),
            s.with(node, ground = ids.first(), tucked = s.tucked + Tuck(listOf(g), (back ?: between.firstOrNull()?.next)?.tree)), brink = length - GAP_DP - min,
        )
    }

    /** How long [ids] are away from the edge in [s], if they stand at it. Else as long as something new is at first. */
    private fun reach(s: Standing, ids: List<PaneId>): Double {
        val at = places(s).filterKeys { it in ids }.values.map { r ->
            val size = if (inwards == Axis.ROW) r.width else r.height
            room.inward(if (inwards == Axis.ROW) r.x else r.y, size).let { it to it + size }
        }
        return if (at.minOf { it.first } < 1) at.maxOf { it.second } else room.home
    }

    /** Where [line] rests next, for a press on it: one place further from the edge, and after the last the first. Null when it has only one. Nobody goes. */
    fun further(s: Standing, line: Line): Rest? {
        val rests = rests(s, line).filter { it.brink == null }
        val now = rests.indexOfFirst { abs(it.at - line.at) < 1 }
        return rests.getOrNull((now + 1) % rests.size.coerceAtLeast(1))?.takeIf { rests.size > 1 }
    }

    /**
     * Between sizes, the nearest to where the speed was aimed. An app goes only when less than half of the least it needs would be left
     * of it, and a throw counts for at most a quarter of that: from a small size a light flick must not lose it.
     */
    fun choose(rests: List<Rest>, at: Double, speed: Double): Rest {
        val aimed = at + projected(speed)
        rests.firstOrNull { r ->
            val brink = r.brink ?: return@firstOrNull false
            val some = abs(r.at - brink) / 4
            val reached = at + projected(speed).coerceIn(-some, some)
            if (r.at < brink) reached < (r.at + brink) / 2 else reached > (r.at + brink) / 2
        }?.let { return it }
        return rests.filter { it.brink == null }.ifEmpty { rests }.minBy { abs(it.at - aimed) }
    }

    /**
     * Where every window is while [line] is at [at], in the hand and after it. Only the windows that touch it change. One at the edge
     * that is already as small as it can be isn't squeezed: it leaves, into the edge.
     */
    fun pulled(s: Standing, line: Line, at: Double): Map<PaneId, RectDp> {
        val solved = solve(s.tree)
        val ref = line.ref
        if (ref == null) {
            val node = bringable(s) ?: return solved.at
            val shown = maxOf(at, room.stops.first())
            // The gap opens with the pull: at rest a window by itself reaches the edge.
            val from = maxOf(0.0, at).let { it + minOf(it, GAP_DP) }
            val beyond = strip(from, maxOf(0.0, length - from))
            return s.tree.solve(beyond, least, strict = false).at + node.solve(strip(at - shown, shown), least, strict = false).at
        }
        val n = solved.tree.nodeAt(ref.splitPath) as Split
        val (a, b) = n.children[ref.index] to n.children[ref.index + 1]
        val all = a.weight + b.weight
        val flipped = n.axis == inwards && flip
        val len = (a.weight + if (flipped) line.at - at else at - line.at).coerceIn(0.0, all)
        val now = solved.tree.pulled(ref, len).solve(area, least, strict = false).at
        val near = ref.splitPath.isEmpty() && n.axis == inwards && ref.index == if (flipped) n.children.size - 2 else 0
        if (!near) return now
        val group = if (flipped) b else a
        val floor = group.floor(n.axis, !flipped, least)
        val left = if (flipped) all - len else len
        if (left >= floor) return now
        val held = solved.tree.pulled(ref, if (flipped) all - floor else floor).solve(area, least, strict = false).at
        return now + group.leaves().associateWith { held.getValue(it).moved(left - floor) }
    }

    /** A strip along the edge, [from] it and [size] deep. */
    private fun strip(from: Double, size: Double): RectDp = when (edge) {
        Side.START -> area.copy(x = area.x + from, width = size)
        Side.TOP -> area.copy(y = area.y + from, height = size)
        Side.END -> area.copy(x = area.right - from - size, width = size)
        Side.BOTTOM -> area.copy(y = area.bottom - from - size, height = size)
    }

    /** This, [by] further from the edge. */
    private fun RectDp.moved(by: Double): RectDp = when (edge) {
        Side.START -> copy(x = x + by)
        Side.TOP -> copy(y = y + by)
        Side.END -> copy(x = x - by)
        Side.BOTTOM -> copy(y = y - by)
    }

    // ---- A window in the hand ------------------------------------------------------------------------------------------

    /**
     * [id] taken up. It may be one of the windows or not. Null when it is the only window, which has nowhere else to go. [inPlace]: the windows
     * are seen as they stand with it, so that is what the finger aims at, and over its own place it stays.
     */
    fun take(s: Standing, id: PaneId, inPlace: Boolean = false): Hand? {
        val inside = id in s.tree
        val base = if (inside) without(s, id) ?: return null else s
        return Hand(s, id, base, inside, if (inPlace) s else base)
    }

    /**
     * A window in the hand over the others. Everything is judged against the windows as they stand at rest, in [seen], so what gives way
     * for the preview never changes what the finger is over.
     */
    inner class Hand internal constructor(val from: Standing, val id: PaneId, val base: Standing, val moved: Boolean, seen: Standing) {
        private val at = places(seen)

        /** What letting go at ([x], [y]) would do. [last] is what it was a moment ago, whose place is a little larger than the others. */
        fun over(x: Double, y: Double, last: Drop? = null): Drop {
            fun far(r: RectDp) = hypot(maxOf(r.x - x, 0.0, x - r.right), maxOf(r.y - y, 0.0, y - r.bottom))
            val (on, r) = at.entries.minBy { (pane, r) -> far(r) - if (last?.on == pane) 12 else 0 }
            if (on == id) return Drop(from, Outcome.Here, on, null)
            val fx = ((x - r.x) / r.width).coerceIn(0.0, 1.0)
            val fy = ((y - r.y) / r.height).coerceIn(0.0, 1.0)
            val depth = linkedMapOf(Side.START to fx, Side.TOP to fy, Side.BOTTOM to 1 - fy, Side.END to 1 - fx)
            val mine = last?.takeIf { it.on == on }
            mine?.want?.let { depth[it] = depth.getValue(it) - 0.06 }
            val (side, d) = depth.entries.minBy { it.value }
            val middle = if (mine != null && mine.want == null) 0.26 else 0.31
            return if (d > middle) instead(on, null)
            else beside(on, side, if (fx < 0.5) Side.START else Side.END, if (fy < 0.5) Side.TOP else Side.BOTTOM)
        }

        /** Every place there is, one after another, for a tap and for the knob. */
        fun all(): List<Drop> = buildList {
            for (on in base.tree.leaves()) for (want in listOf(Side.START, Side.TOP, null, Side.BOTTOM, Side.END)) {
                val drop = if (want == null) instead(on, null) else beside(on, want, Side.START, Side.TOP)
                if (drop.lack == null && none { it.sameAs(drop) }) add(drop)
            }
        }

        /** Whether [drop] puts it anywhere else than where it stands. Beside the same neighbours on the same side nothing is taken from anybody's size. */
        fun changes(drop: Drop): Boolean = !drop.next.tree.sameShapeAs(from.tree)

        /** The places a window that is on screen can go to, each arrangement once, for the knob and for a screen reader. */
        fun elsewhere(): List<Drop> = all().filter(::changes).fold(emptyList()) { some, drop ->
            if (some.any { it.next.tree.sameShapeAs(drop.next.tree) }) some else some + drop
        }

        /** Instead of a window, which goes on out of sight. An app that was on screen itself trades places with it. */
        private fun instead(on: PaneId, want: Side?, lack: Lack? = null): Drop =
            if (moved) Drop(from.with(from.tree.swapped(id, on)), Outcome.Swap(on), on, want, lack)
            else Drop(base.with(base.tree.replacing(on, id), ground = if (base.ground == on) id else base.ground), Outcome.Instead(on), on, want, lack)

        /**
         * One side of a window. Without room there, the same side of the group it stands in. Then the side that does fit, on the half the
         * finger is in, and then the window itself. Whatever differs from what was asked is said.
         */
        private fun beside(on: PaneId, want: Side, halfX: Side, halfY: Side): Drop {
            val t = base.tree
            if (t.leaves().size >= room.most) return instead(on, want, Lack.Full(room.most))
            fun put(path: List<Int>, side: Side) = base.with(t.besideGroup(path, side, id)).takeIf(::fits)
            val path = t.pathOf(on)!!
            for (i in path.size downTo 0) {
                val group = t.nodeAt(path.take(i))!!
                // Only a group whose own edge this is.
                if (i < path.size && on !in group.along(want.axis, end = !want.before)) continue
                put(path.take(i), want)?.let { return Drop(it, Outcome.Beside(want, group.leaves()), on, want) }
            }
            val lack = Lack.NoRoom(want, on, another = false)
            val sides = if (want.axis == Axis.ROW) listOf(halfY, if (halfY == Side.TOP) Side.BOTTOM else Side.TOP)
            else listOf(halfX, if (halfX == Side.START) Side.END else Side.START)
            for (side in sides) put(path, side)?.let { return Drop(it, Outcome.Beside(side, listOf(on)), on, want, lack) }
            return instead(on, want, lack.copy(another = !moved))
        }
    }

    companion object {
        /** How far something thrown at [speed] (dp a second) would still go. */
        fun projected(speed: Double): Double = speed / 1000 * RATE / (1 - RATE)

        private const val RATE = 0.998

        /** Two resting places closer than this would be one. */
        private const val APART = 24.0
        private const val EVEN = 14.0

        /** How many times as long a window has to get for somebody to see it at once. */
        private const val SEEN = 1.25

        /** How much of the display columns beside the ground may take together. */
        private const val COLUMNS_SHARE = 0.64
    }
}
