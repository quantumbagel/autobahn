// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The direction a split lays out its children: [ROW] start to end, [COLUMN] top to bottom. */
@Serializable
enum class Axis {
    @SerialName("row")
    ROW,

    @SerialName("column")
    COLUMN,
}

/** Which side of a pane a new or moved pane goes. */
@Serializable
enum class Side(val axis: Axis, val before: Boolean) {
    @SerialName("start")
    START(Axis.ROW, true),

    @SerialName("end")
    END(Axis.ROW, false),

    @SerialName("top")
    TOP(Axis.COLUMN, true),

    @SerialName("bottom")
    BOTTOM(Axis.COLUMN, false),
}

/**
 * The split tree of one arrangement. A [Split] divides its rectangle among its children along [Split.axis] in
 * proportion to their [weight]s; a [Leaf] names a pane by id. Position lives only here, never in the pane itself, so
 * a pane can move without losing its identity.
 */
@Serializable
sealed interface LayoutNode {
    /** This node's share of its parent split, relative to its siblings. Ignored at the root. */
    val weight: Double

    fun withWeight(weight: Double): LayoutNode

    @Serializable
    @SerialName("pane")
    data class Leaf(val pane: PaneId, override val weight: Double = 1.0) : LayoutNode {
        override fun withWeight(weight: Double): LayoutNode = copy(weight = weight)
    }

    @Serializable
    @SerialName("split")
    data class Split(val axis: Axis, val children: List<LayoutNode>, override val weight: Double = 1.0) : LayoutNode {
        override fun withWeight(weight: Double): LayoutNode = copy(weight = weight)
    }
}

/** The panes of this tree, depth first. */
fun LayoutNode.leaves(): List<PaneId> = when (this) {
    is LayoutNode.Leaf -> listOf(pane)
    is LayoutNode.Split -> children.flatMap { it.leaves() }
}

/** Split levels above the deepest leaf: a lone pane is 0, a row of panes is 1. */
fun LayoutNode.depth(): Int = when (this) {
    is LayoutNode.Leaf -> 0
    is LayoutNode.Split -> 1 + (children.maxOfOrNull { it.depth() } ?: 0)
}

/** Child indexes from the root to [pane]'s leaf, or null when it is not in this tree. */
fun LayoutNode.pathOf(pane: PaneId): List<Int>? = when (this) {
    is LayoutNode.Leaf -> if (this.pane == pane) emptyList() else null
    is LayoutNode.Split -> children.withIndex()
        .firstNotNullOfOrNull { (i, child) -> child.pathOf(pane)?.let { listOf(i) + it } }
}

/** The node at [path], or null when the path leaves the tree. */
fun LayoutNode.nodeAt(path: List<Int>): LayoutNode? {
    var node: LayoutNode = this
    for (i in path) node = (node as? LayoutNode.Split)?.children?.getOrNull(i) ?: return null
    return node
}

/** This tree with the node at [path] replaced by [replacement]. */
fun LayoutNode.replaceAt(path: List<Int>, replacement: LayoutNode): LayoutNode {
    if (path.isEmpty()) return replacement
    val split = this as? LayoutNode.Split ?: throw IllegalArgumentException("path $path leaves the tree")
    val i = path.first()
    require(i in split.children.indices) { "path $path leaves the tree" }
    val children = split.children.toMutableList()
    children[i] = children[i].replaceAt(path.drop(1), replacement)
    return split.copy(children = children)
}

/**
 * This tree without [pane]. A split left with one child collapses into it (the child takes the split's weight), so
 * no split ever has a single child. Null when nothing is left.
 */
fun LayoutNode.without(pane: PaneId): LayoutNode? = when (this) {
    is LayoutNode.Leaf -> if (this.pane == pane) null else this
    is LayoutNode.Split -> {
        val kept = children.mapNotNull { it.without(pane) }
        when (kept.size) {
            0 -> null
            1 -> kept[0].withWeight(weight)
            else -> copy(children = kept)
        }
    }
}

/**
 * A split of the tree shown without some panes ([without]), found again in the whole tree: its [path] there, and the indexes
 * of the [children] that are shown. The others belong to the panes left out.
 */
data class ShownSplit(val path: List<Int>, val children: List<Int>)

/**
 * The split at [path] of `without(hidden)`, in this whole tree; null when there is no split there. The two trees number
 * their nodes differently, because leaving a pane out can collapse the split it was in.
 */
fun LayoutNode.shownSplit(hidden: Collection<PaneId>, path: List<Int>): ShownSplit? {
    val whole = mutableListOf<Int>()
    var node = this
    var depth = 0
    while (true) {
        val split = node as? LayoutNode.Split ?: return null
        val shown = split.children.indices.filterNot { i -> hidden.containsAll(split.children[i].leaves()) }
        val next = when {
            // This split is not shown at all: its one remaining child stands in for it.
            shown.size == 1 -> shown[0]
            depth == path.size -> return ShownSplit(whole, shown)
            else -> shown.getOrNull(path[depth++]) ?: return null
        }
        whole += next
        node = split.children[next]
    }
}

/**
 * This whole tree with the children of the split at [path] of `without(hidden)` given [weights]. A hidden sibling keeps
 * its share of the split, whatever scale [weights] are in.
 */
fun LayoutNode.reweighted(hidden: Collection<PaneId>, path: List<Int>, weights: List<Double>): LayoutNode {
    val at = requireNotNull(shownSplit(hidden, path)) { "path $path is not a split" }
    require(weights.size == at.children.size) { "${at.children.size} parts, ${weights.size} weights" }
    val split = nodeAt(at.path) as LayoutNode.Split
    val scale = if (at.children.size == split.children.size) 1.0
    else at.children.sumOf { split.children[it].weight } / weights.sum()
    val children = split.children.toMutableList()
    at.children.forEachIndexed { i, child -> children[child] = children[child].withWeight(weights[i] * scale) }
    return replaceAt(at.path, split.copy(children = children))
}

/** Whether [pane] takes up the whole of this tree's [edge]. */
fun LayoutNode.spans(pane: PaneId, edge: Side): Boolean =
    this is LayoutNode.Split && axis == edge.axis && paneAlong(edge) == pane

/** The pane that is the outermost child on [edge], or null when that child is a split. */
private fun LayoutNode.Split.paneAlong(edge: Side): PaneId? = (childAlong(edge) as? LayoutNode.Leaf)?.pane

private fun LayoutNode.Split.childAlong(edge: Side): LayoutNode = if (edge.before) children.first() else children.last()

/**
 * The ways to put [pane] along the whole of this tree's outer [edge], the one that changes least first:
 *
 * 1. a window already spans that edge, or the one opposite: the two trade places and every slot keeps its size (for the
 *    opposite edge the root is mirrored). Of two windows side by side, [pane] gets the larger slot;
 * 2. [pane] takes half and the others are stacked across it;
 * 3. [pane] takes half and the others stay as they are.
 *
 * The caller picks the first that fits. Needs another pane in the tree.
 */
fun LayoutNode.dockings(pane: PaneId, edge: Side): List<LayoutNode> {
    val rest = requireNotNull(without(pane)) { "pane $pane is the only one" }
    val root = this as LayoutNode.Split
    return buildList {
        if (root.axis == edge.axis) {
            val mirrored = root.copy(children = root.children.reversed())
            val open = listOf(root, mirrored).filter { it.paneAlong(edge) != null }
            val slots = if (root.children.size == 2) open.maxByOrNull { it.childAlong(edge).weight } else open.firstOrNull()
            if (slots != null) add(slots.swapped(pane, slots.paneAlong(edge)!!))
        }
        if (rest is LayoutNode.Split && rest.axis == edge.axis) {
            val across = if (edge.axis == Axis.ROW) Axis.COLUMN else Axis.ROW
            add(rest.copy(axis = across).withPaneBeside(null, pane, edge))
        }
        add(rest.withPaneBeside(null, pane, edge))
    }
}

/** This tree with the leaves of [first] and [second] exchanged; each position keeps its weight. */
fun LayoutNode.swapped(first: PaneId, second: PaneId): LayoutNode = when (this) {
    is LayoutNode.Leaf -> when (pane) {
        first -> copy(pane = second)
        second -> copy(pane = first)
        else -> this
    }

    is LayoutNode.Split -> copy(children = children.map { it.swapped(first, second) })
}

/**
 * This tree with a new leaf for [pane] on [side] of [target] (of the whole tree when [target] is null), taking
 * [share] of the space the target had. Beside a sibling in a split of the same axis the target's weight is divided;
 * otherwise the target is wrapped in a new two-child split.
 */
fun LayoutNode.withPaneBeside(target: PaneId?, pane: PaneId, side: Side, share: Double = 0.5): LayoutNode {
    require(share > 0.0 && share < 1.0) { "share must be between 0 and 1: $share" }
    if (target == null) return wrap(this, pane, side, share)
    val path = requireNotNull(pathOf(target)) { "pane $target is not in this arrangement" }
    if (path.isEmpty()) return wrap(this, pane, side, share)
    val parentPath = path.dropLast(1)
    val index = path.last()
    val parent = nodeAt(parentPath) as LayoutNode.Split
    val targetNode = parent.children[index]
    if (parent.axis != side.axis) return replaceAt(path, wrap(targetNode, pane, side, share))
    val children = parent.children.toMutableList()
    children[index] = targetNode.withWeight(targetNode.weight * (1 - share))
    children.add(if (side.before) index else index + 1, LayoutNode.Leaf(pane, targetNode.weight * share))
    return replaceAt(parentPath, parent.copy(children = children))
}

private fun wrap(node: LayoutNode, pane: PaneId, side: Side, share: Double): LayoutNode {
    if (node is LayoutNode.Split && node.axis == side.axis) {
        val total = node.children.sumOf { it.weight }
        val added = LayoutNode.Leaf(pane, total * share / (1 - share))
        return node.copy(children = if (side.before) listOf(added) + node.children else node.children + added)
    }
    val inner = node.withWeight(1 - share)
    val added = LayoutNode.Leaf(pane, share)
    return LayoutNode.Split(side.axis, if (side.before) listOf(added, inner) else listOf(inner, added), node.weight)
}
