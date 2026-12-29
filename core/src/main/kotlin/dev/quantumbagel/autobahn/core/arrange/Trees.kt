// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.arrange

import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver.Companion.GAP_DP
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.LayoutNode.Leaf
import dev.quantumbagel.autobahn.core.screen.LayoutNode.Split
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.depth
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.replaceAt

// The split tree while it is being arranged on one display. A child's weight here is its length in dp, as it last stood, so
// that a line can move without everything behind it moving too. `LayoutSolver` reads the same weights as shares.

/** The least size of each window. */
internal typealias Least = (PaneId) -> DpSize

private fun DpSize.along(axis: Axis) = if (axis == Axis.ROW) width else height

private fun RectDp.along(axis: Axis) = if (axis == Axis.ROW) width else height

private fun List<LayoutNode>.total() = sumOf { it.weight }

internal operator fun LayoutNode.contains(id: PaneId): Boolean = id in leaves()

/** No split with one child, and none inside another of the same axis: then every gap belongs to exactly one split. */
internal fun LayoutNode.tidy(): LayoutNode {
    if (this !is Split) return this
    val flat = children.map { it.tidy() }.flatMap { k ->
        if (k is Split && k.axis == axis) k.children.map { it.withWeight(it.weight * k.weight / k.children.total()) } else listOf(k)
    }
    return if (flat.size == 1) flat[0].withWeight(weight) else copy(children = flat)
}

internal fun LayoutNode.leaving(id: PaneId): LayoutNode? {
    fun cut(n: LayoutNode): LayoutNode? = when (n) {
        is Leaf -> n.takeIf { it.pane != id }
        is Split -> n.children.mapNotNull(::cut).takeIf { it.isNotEmpty() }?.let { n.copy(children = it) }
    }
    return cut(this)?.tidy()
}

internal fun LayoutNode.renamed(f: (PaneId) -> PaneId): LayoutNode = when (this) {
    is Leaf -> copy(pane = f(pane))
    is Split -> copy(children = children.map { it.renamed(f) })
}

internal fun LayoutNode.replacing(old: PaneId, id: PaneId): LayoutNode = renamed { if (it == old) id else it }

private fun <T> pair(side: Side, new: T, old: T): List<T> = if (side.before) listOf(new, old) else listOf(old, new)

/** A window on one side of another, which gives it half of its own room. */
internal fun LayoutNode.beside(on: PaneId, side: Side, id: PaneId): LayoutNode = when (this) {
    is Leaf -> if (pane != on) this else Split(side.axis, pair(side, Leaf(id), Leaf(on)), weight)
    is Split -> {
        val i = if (axis == side.axis) children.indexOfFirst { it is Leaf && it.pane == on } else -1
        if (i < 0) copy(children = children.map { it.beside(on, side, id) })
        else {
            val half = children[i].weight / 2
            copy(children = children.take(i) + pair(side, Leaf(id, half), Leaf(on, half)) + children.drop(i + 1))
        }
    }
}

/** A window on one side of the whole group at [path]. */
internal fun LayoutNode.besideGroup(path: List<Int>, side: Side, id: PaneId): LayoutNode {
    val node = nodeAt(path)!!
    val parts = if (node is Split && node.axis == side.axis) node.children.size.toDouble() else 1.0
    return replaceAt(path, Split(side.axis, pair(side, Leaf(id), node.withWeight(parts)), node.weight)).tidy()
}

/** [node] along one [side] of everything, [want] long, where all of it is [total] long. */
internal fun LayoutNode.outer(side: Side, node: LayoutNode, want: Double, total: Double): LayoutNode {
    val rest = maxOf(1.0, total - want - GAP_DP)
    val others = if (this is Split && axis == side.axis) children.map { it.withWeight(it.weight * rest / children.total()) }
    else listOf(withWeight(rest))
    val one = listOf(node.withWeight(want))
    return Split(side.axis, if (side.before) one + others else others + one, weight).tidy()
}

internal fun LayoutNode.least(of: Least): DpSize {
    if (this !is Split) return of((this as Leaf).pane)
    val k = children.map { it.least(of) }
    val gaps = GAP_DP * (k.size - 1)
    return if (axis == Axis.ROW) DpSize(k.sumOf { it.width } + gaps, k.maxOf { it.height })
    else DpSize(k.maxOf { it.width }, k.sumOf { it.height } + gaps)
}

internal fun LayoutNode.fitsIn(area: RectDp, of: Least): Boolean {
    val m = least(of)
    return m.width <= area.width + SLACK && m.height <= area.height + SLACK && depth() <= ScreenLimits.MAX_DEPTH
}

/** By weight, but nobody below their minimum: what is missing comes from those who have more. Not [strict]: by weight alone. */
private fun share(total: Double, kids: List<LayoutNode>, axis: Axis, of: Least, strict: Boolean): List<Double> {
    val min = kids.map { if (strict) it.least(of).along(axis) else 0.0 }
    val out = DoubleArray(kids.size)
    var open = kids.indices.toList()
    var left = total
    while (true) {
        val weight = open.sumOf { kids[it].weight }.takeIf { it != 0.0 } ?: 1.0
        val short = open.filter { left * kids[it].weight / weight < min[it] - 0.01 }
        if (short.isEmpty() || short.size == open.size) {
            val least = open.sumOf { min[it] }.takeIf { it != 0.0 } ?: 1.0
            for (i in open) out[i] = if (short.isEmpty()) left * kids[i].weight / weight else left * min[i] / least
            return out.toList()
        }
        for (i in short) {
            out[i] = min[i]
            left -= min[i]
        }
        open = open - short.toSet()
    }
}

/** The windows of this node that touch a line on one side of it. */
private fun LayoutNode.touching(axis: Axis, end: Boolean): List<PaneId> = when {
    this !is Split -> leaves()
    this.axis == axis -> (if (end) children.last() else children.first()).touching(axis, end)
    else -> children.flatMap { it.touching(axis, end) }
}

internal fun LayoutNode.along(axis: Axis, end: Boolean): List<PaneId> = touching(axis, end)

/** A gap between two windows or groups, which is a line that can be pulled. [before] and [after] are the windows that touch it. */
data class Gap(val ref: DividerRef, val axis: Axis, val bounds: RectDp, val before: List<PaneId>, val after: List<PaneId>)

/** Where everything goes. [tree] is the same tree with the lengths it got. */
internal class Solved(val at: Map<PaneId, RectDp>, val gaps: List<Gap>, val tree: LayoutNode)

/** Not [strict]: also below the minimum, for a line that is being pulled. */
internal fun LayoutNode.solve(area: RectDp, of: Least, strict: Boolean = true): Solved {
    val at = LinkedHashMap<PaneId, RectDp>()
    val gaps = mutableListOf<Gap>()
    fun go(n: LayoutNode, r: RectDp, path: List<Int>): LayoutNode {
        if (n !is Split) {
            at[(n as Leaf).pane] = r
            return n
        }
        val row = n.axis == Axis.ROW
        val sizes = share(r.along(n.axis) - GAP_DP * (n.children.size - 1), n.children, n.axis, of, strict)
        var p = if (row) r.x else r.y
        return n.copy(children = n.children.mapIndexed { i, k ->
            val own = if (row) r.copy(x = p, width = sizes[i]) else r.copy(y = p, height = sizes[i])
            p += sizes[i] + GAP_DP
            val done = go(k, own, path + i).withWeight(sizes[i])
            if (i < n.children.size - 1) gaps += Gap(
                DividerRef(path, i), n.axis,
                if (row) r.copy(x = p - GAP_DP, width = GAP_DP) else r.copy(y = p - GAP_DP, height = GAP_DP),
                k.touching(n.axis, true), n.children[i + 1].touching(n.axis, false),
            )
            done
        })
    }
    val tree = go(this, area, emptyList())
    return Solved(at, gaps, tree)
}

/** Only the child at the line gives or takes; whatever lies behind it keeps its length. */
private fun LayoutNode.stretched(axis: Axis, end: Boolean, length: Double): LayoutNode {
    if (this !is Split) return this
    if (this.axis != axis) return copy(children = children.map { it.stretched(axis, end, length) })
    val k = if (end) children.lastIndex else 0
    val own = length - children.withIndex().sumOf { (i, c) -> if (i == k) 0.0 else c.weight + GAP_DP }
    return copy(children = children.mapIndexed { i, c -> if (i == k) c.stretched(axis, end, own).withWeight(own) else c })
}

/** How short this can become from the line on one side of it. */
internal fun LayoutNode.floor(axis: Axis, end: Boolean, of: Least): Double {
    if (this !is Split) return of((this as Leaf).pane).along(axis)
    if (this.axis != axis) return children.maxOf { it.floor(axis, end, of) }
    val k = if (end) children.lastIndex else 0
    return children[k].floor(axis, end, of) + children.withIndex().sumOf { (i, c) -> if (i == k) 0.0 else c.weight + GAP_DP }
}

/** One line somewhere else: [length] is the length before it. */
internal fun LayoutNode.pulled(line: DividerRef, length: Double): LayoutNode {
    val s = nodeAt(line.splitPath) as Split
    val i = line.index
    val rest = s.children[i].weight + s.children[i + 1].weight - length
    return replaceAt(line.splitPath, s.copy(children = s.children.mapIndexed { j, k ->
        when (j) {
            i -> k.stretched(s.axis, true, length).withWeight(length)
            i + 1 -> k.stretched(s.axis, false, rest).withWeight(rest)
            else -> k
        }
    }))
}

/** The two sides of a line in each other's place, which keep their sizes. */
internal fun LayoutNode.traded(line: DividerRef): LayoutNode {
    val s = nodeAt(line.splitPath) as Split
    val i = line.index
    val (p, q) = s.children[i] to s.children[i + 1]
    return replaceAt(line.splitPath, s.copy(children = s.children.toMutableList().also {
        it[i] = q.withWeight(p.weight)
        it[i + 1] = p.withWeight(q.weight)
    }))
}

/** The same places for the same windows, whatever their sizes. */
internal fun LayoutNode.sameShapeAs(other: LayoutNode): Boolean = when (this) {
    is Leaf -> other is Leaf && other.pane == pane
    is Split -> other is Split && other.axis == axis && other.children.size == children.size &&
            children.indices.all { children[it].sameShapeAs(other.children[it]) }
}

private const val SLACK = 0.5
