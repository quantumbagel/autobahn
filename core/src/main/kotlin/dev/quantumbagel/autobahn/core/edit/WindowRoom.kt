// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.depth
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.withPaneBeside
import dev.quantumbagel.autobahn.core.screen.without
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles

/**
 * Makes room for windows on the displays an edit must fit: where a new one goes in each arrangement, and how far the
 * others give way, never below their minimum. The reference displays that nobody has are tried along with the real ones
 * and dropped when that is what it takes. Pure; sizes and minimums are the solver's and the fit check's own.
 */
internal class WindowRoom(private val fit: FitValidator, private val solver: LayoutSolver) {

    /** A new window: next to [beside] when that was asked for, else anywhere, [side] of the whole layout first. */
    data class Wanted(val pane: Pane, val beside: PaneId?, val side: Side)

    /**
     * [doc] with [wanted] in every arrangement, or null when one of [displays] has no room for it. An empty window gets
     * room for whatever may be put in it, as far as there is any.
     */
    fun add(doc: ScreenDocument, wanted: Wanted, displays: List<DisplayProfile>): ScreenDocument? =
        placed(doc, doc.layout, wanted, displays)?.let { doc.copy(layout = it, fullscreen = null) }

    /** Whether [pane] of [doc] could hold any content on all of [displays]. */
    fun holdsAnything(doc: ScreenDocument, pane: PaneId, displays: List<DisplayProfile>): Boolean {
        val min = fit.minimumFor(ANY_CONTENT.first(), doc.theme)
        val shown = doc.copy(layout = doc.layout.restored(), fullscreen = null)
        return displays.all { display ->
            solver.solve(shown, display).pane(pane)?.boundsDp?.let { it.width >= min.width && it.height >= min.height } == true
        }
    }

    /** [doc] with the sizes in its arrangements moved just enough that every window has its minimum on [displays], or null. */
    fun reflowed(doc: ScreenDocument, displays: List<DisplayProfile>): ScreenDocument? {
        var layout = doc.layout
        for (owner in owners(layout)) {
            val real = displays.filter { ownerOf(it.shape, layout) == owner }
            if (real.isEmpty()) continue
            val tree = layout.storedArrangementFor(owner)
            val sized = weighed(tree, doc, layout, real) ?: return null
            layout = layout.withArrangementFor(owner, sized.tree)
        }
        return doc.copy(layout = layout)
    }

    /**
     * The display without room for [wanted] and the window to close there: the smallest one whose place is enough, and the
     * one it was asked to go beside only when no other will do.
     */
    fun noRoom(doc: ScreenDocument, wanted: Wanted, displays: List<DisplayProfile>): Pair<DisplayProfile, Pane?>? {
        val full = displays.firstOrNull { add(doc, wanted, listOf(it)) == null }
            ?: displays.minByOrNull { it.widthDp * it.heightDp } ?: return null
        return full to smallestFirst(doc, full).sortedBy { it.id == wanted.beside }.firstOrNull { pane ->
            val left = closed(doc, pane.id) ?: return@firstOrNull false
            add(left, if (wanted.beside == pane.id) wanted.copy(beside = null) else wanted, listOf(full)) != null
        }
    }

    /** The windows shown on [display], the one that takes the least room first. */
    fun smallestFirst(doc: ScreenDocument, display: DisplayProfile): List<Pane> =
        solver.solve(doc.copy(fullscreen = null), display).panes
            .sortedBy { it.boundsDp.width * it.boundsDp.height }.map { Pane(it.id, it.content) }

    private fun closed(doc: ScreenDocument, pane: PaneId): ScreenDocument? {
        if (doc.layout.panes.size == 1) return null
        return doc.copy(
            layout = doc.layout.copy(
                panes = doc.layout.panes.filterNot { it.id == pane },
            ).restoring(pane).mapArrangements { it.without(pane) ?: it },
        )
    }

    private fun placed(
        doc: ScreenDocument, layout: ScreenLayout, wanted: Wanted, displays: List<DisplayProfile>,
    ): ScreenLayout? {
        var next = layout.copy(panes = layout.panes + wanted.pane)
        for (owner in owners(layout)) {
            val tree = layout.storedArrangementFor(owner)
            val real = displays.filter { ownerOf(it.shape, layout) == owner }
            val usual = DisplayProfiles.ALL.filter { ownerOf(it.shape, layout) == owner }
            val found = best(doc, layout, tree, wanted, real, usual)
            next = next.withArrangementFor(
                owner,
                found ?: if (real.isEmpty()) tree.withPaneBeside(wanted.beside, wanted.pane.id, wanted.side)
                else return placed(doc, divided(layout, real) ?: return null, wanted, displays),
            )
        }
        return next
    }

    /** Displays of two shapes that share an arrangement no single place fits: the more particular one gets its own. */
    private fun divided(layout: ScreenLayout, sharing: List<DisplayProfile>): ScreenLayout? {
        val shapes = sharing.map { it.shape }.distinct()
        if (shapes.size < 2) return null
        return if (DisplayShape.PORTRAIT in shapes) {
            layout.copy(portrait = layout.storedArrangementFor(DisplayShape.PORTRAIT))
        } else {
            layout.copy(compact = layout.storedArrangementFor(DisplayShape.COMPACT_LANDSCAPE))
        }
    }

    private fun best(
        doc: ScreenDocument, layout: ScreenLayout, tree: LayoutNode, wanted: Wanted,
        real: List<DisplayProfile>, usual: List<DisplayProfile>,
    ): LayoutNode? {
        val contents = if (wanted.pane.content == PaneContent.Empty) ANY_CONTENT else listOf(wanted.pane.content)
        val asked = tree.withPaneBeside(wanted.beside, wanted.pane.id, wanted.side)
        val places = places(tree, wanted)
        for (content in contents) {
            val filled = layout.copy(panes = layout.panes + wanted.pane.copy(content = content))
            for (displays in listOf(real + usual, real).filter { it.isNotEmpty() }.distinct()) {
                weighed(asked, doc, filled, displays)?.takeIf { it.tree == asked }?.let { return asked }
                val fitting = places.mapNotNull { weighed(it, doc, filled, displays) }
                fitting.firstOrNull()?.takeIf { it.tree.leaves() == asked.leaves() && it.slack >= COMFORTABLE }
                    ?.let { return it.tree }
                fitting.maxByOrNull { it.slack }?.let { return it.tree }
            }
        }
        return null
    }

    /** Every place for the window worth trying, the one asked for first, each with a fair share of the room. */
    private fun places(tree: LayoutNode, wanted: Wanted): List<LayoutNode> {
        val id = wanted.pane.id
        fun outer(side: Side): LayoutNode {
            val siblings = (tree as? LayoutNode.Split)?.takeIf { it.axis == side.axis }?.children?.size ?: 1
            return tree.withPaneBeside(null, id, side, share = 1.0 / (siblings + 1))
        }
        if (wanted.beside != null) return listOf(tree.withPaneBeside(wanted.beside, id, wanted.side))
        val across = if (wanted.side.axis == Axis.ROW) Side.BOTTOM else Side.END
        return buildList {
            add(outer(wanted.side))
            add(outer(across))
            for (leaf in tree.leaves()) for (side in listOf(Side.BOTTOM, Side.END)) add(tree.withPaneBeside(leaf, id, side))
        }.filter { it.depth() <= ScreenLimits.MAX_DEPTH }
    }

    /** [slack]: how much more than its minimum the tightest window has, 1 when it has just that. */
    private class Sized(val tree: LayoutNode, val slack: Double)

    /**
     * [tree] with each split's weights moved as little as possible so that every window has its minimum on all of
     * [displays] at once; the same tree when it does already, null when it cannot. The minimized windows count, so they
     * still fit once they are restored.
     */
    private fun weighed(
        tree: LayoutNode, doc: ScreenDocument, layout: ScreenLayout, displays: List<DisplayProfile>,
    ): Sized? {
        val whole = doc.copy(layout = layout.restored(), fullscreen = null)
        val least = layout.panes.associate { it.id to fit.minimumFor(it.content, doc.theme) }
        // The windows' area depends on the display, the rail and whether an app runs, not on the arrangement.
        val rooms = displays.map { d -> solver.contentFor(whole, d).size }
        return sized(tree, rooms, least)
    }

    private fun sized(node: LayoutNode, rooms: List<DpSize>, least: Map<PaneId, DpSize>): Sized? = when (node) {
        is LayoutNode.Leaf -> {
            val min = least.getValue(node.pane)
            val slack = rooms.minOf { minOf(it.width / min.width, it.height / min.height) }
            Sized(node, slack).takeIf { slack >= 1 - TOLERANCE }
        }

        is LayoutNode.Split -> {
            val row = node.axis == Axis.ROW
            val lengths = rooms.map { (if (row) it.width else it.height) - LayoutSolver.GAP_DP * (node.children.size - 1) }
            val needs = node.children.map { child ->
                val need = minimumAlong(child, node.axis, least)
                lengths.maxOf { if (it > 0) need / it else Double.POSITIVE_INFINITY }
            }
            shares(node.children.map { it.weight }, needs)?.let { shares ->
                val children = node.children.mapIndexed { i, child ->
                    val inner = rooms.mapIndexed { r, room ->
                        if (row) DpSize(lengths[r] * shares[i], room.height) else DpSize(room.width, lengths[r] * shares[i])
                    }
                    sized(child, inner, least) ?: return null
                }
                val kept = node.children.sumOf { it.weight }.let { sum -> node.children.map { it.weight / sum } } == shares
                Sized(
                    node.copy(
                        children = children.mapIndexed { i, c ->
                            if (kept) c.tree else c.tree.withWeight(shares[i] * node.children.size)
                        },
                    ),
                    children.minOf { it.slack },
                )
            }
        }
    }

    private fun minimumAlong(node: LayoutNode, axis: Axis, least: Map<PaneId, DpSize>): Double = when (node) {
        is LayoutNode.Leaf -> least.getValue(node.pane).let { if (axis == Axis.ROW) it.width else it.height }
        is LayoutNode.Split -> {
            val mins = node.children.map { minimumAlong(it, axis, least) }
            if (node.axis == axis) mins.sum() + LayoutSolver.GAP_DP * (mins.size - 1) else mins.max()
        }
    }

    /** [weights] as parts of 1, with those under their need raised to it and the rest sharing what is left as before. */
    private fun shares(weights: List<Double>, needs: List<Double>): List<Double>? {
        if (needs.sum() > 1 + TOLERANCE) return null
        val total = weights.sum()
        val present = weights.map { it / total }
        val held = BooleanArray(weights.size)
        var shares = present
        while (true) {
            val short = shares.indices.filter { !held[it] && shares[it] < needs[it] - TOLERANCE }
            if (short.isEmpty()) return shares
            short.forEach { held[it] = true }
            val left = 1 - needs.indices.filter { held[it] }.sumOf { needs[it] }
            val free = present.indices.filterNot { held[it] }.sumOf { present[it] }
            shares = present.indices.map { if (held[it]) needs[it] else present[it] * left / free }
        }
    }

    private fun owners(layout: ScreenLayout): List<DisplayShape> =
        DisplayShape.entries.filter { ownerOf(it, layout) == it }

    /** The shape whose arrangement displays of [shape] show. */
    private fun ownerOf(shape: DisplayShape, layout: ScreenLayout): DisplayShape = when {
        shape == DisplayShape.PORTRAIT && layout.portrait != null -> DisplayShape.PORTRAIT
        shape != DisplayShape.WIDE && layout.compact != null -> DisplayShape.COMPACT_LANDSCAPE
        else -> DisplayShape.WIDE
    }

    private companion object {
        /** Of a window's part: far below a pixel on any display, and inside the fit check's own tolerance. */
        const val TOLERANCE = 1e-6

        /** From here on the place that was asked for is good enough, even if another would leave more room. */
        const val COMFORTABLE = 1.1

        /** What may be put in an empty window, the most demanding first, down to nothing. */
        val ANY_CONTENT: List<PaneContent> = listOf(
            PaneContent.App("any.app", HostingMode.EMBEDDED),
            PaneContent.Tile(BuiltInTiles.MEDIA),
            PaneContent.Tile(BuiltInTiles.CLOCK),
            PaneContent.Empty,
        )
    }
}
