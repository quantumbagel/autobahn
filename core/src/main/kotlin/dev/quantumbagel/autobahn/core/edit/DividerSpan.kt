// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.shownSplit
import dev.quantumbagel.autobahn.core.tile.TileRegistry

/**
 * Where a divider is on one display and how far it can go, in dp along its [axis]. A drag preview reads this and the
 * editor commits by it, so what the finger shows is what is saved.
 *
 * @param pairDp what the two sides share, without the gap between them.
 * @param firstDp the start or top side now; [minDp] and [maxDp] are the least and the most it can be.
 */
data class DividerSpan(
    val ref: DividerRef,
    val axis: Axis,
    val pairDp: Double,
    val firstDp: Double,
    val minDp: Double,
    val maxDp: Double,
) {
    /** False when the two sides do not both have their minimum here, wherever the divider goes. */
    val movable: Boolean get() = minDp <= maxDp

    /** The first side's part of the pair, 0 to 1. */
    val share: Double get() = firstDp / pairDp

    /** The first side after a drag of [deltaDp] from where it is now, stopped at the limits. */
    fun after(deltaDp: Double): Double = limit(firstDp + deltaDp)

    /** The first side when both are equal, or as near to it as the limits allow. */
    val balancedDp: Double get() = limit(pairDp / 2)

    private fun limit(first: Double): Double = if (movable) first.coerceIn(minDp, maxDp) else firstDp
}

/** Measures [DividerSpan]s with the solver and minimums the editor uses. Pure: safe on any thread. */
class DividerSpans internal constructor(private val fit: FitValidator, private val solver: LayoutSolver) {
    constructor(registry: TileRegistry, compat: CompatProfiles = CompatProfiles.builtIn()) :
            this(FitValidator(registry, LayoutSolver(compat)), LayoutSolver(compat))

    /** The span of [ref] as [doc] is arranged on [profile], or null when there is no such divider. */
    fun of(doc: ScreenDocument, profile: DisplayProfile, ref: DividerRef): DividerSpan? {
        val split = doc.layout.arrangementFor(profile.shape).nodeAt(ref.splitPath) as? LayoutNode.Split ?: return null
        if (ref.index !in 0 until split.children.size - 1) return null
        val shown = room(doc, profile, ref.splitPath, ref.index, ref.index + 1) ?: return null
        var min = shown.minFirst
        var max = shown.pair - shown.minSecond
        // The same shares must also leave room once the minimized windows are back, or they could not be restored.
        restoredRoom(doc, profile, ref)?.takeIf { it.pair >= it.minFirst + it.minSecond }?.let {
            min = maxOf(min, shown.pair * it.minFirst / it.pair)
            max = minOf(max, shown.pair * (1 - it.minSecond / it.pair))
        }
        return DividerSpan(ref, split.axis, shown.pair, shown.first, min, max)
    }

    private class Room(val first: Double, val pair: Double, val minFirst: Double, val minSecond: Double)

    private fun restoredRoom(doc: ScreenDocument, profile: DisplayProfile, ref: DividerRef): Room? {
        val hidden = doc.layout.minimizedPanes.ifEmpty { return null }
        val whole = doc.layout.storedArrangementFor(profile.shape).shownSplit(hidden, ref.splitPath) ?: return null
        val restored = doc.copy(layout = doc.layout.restored())
        return room(restored, profile, whole.path, whole.children[ref.index], whole.children[ref.index + 1])
    }

    private fun room(doc: ScreenDocument, profile: DisplayProfile, path: List<Int>, first: Int, second: Int): Room? {
        val split = doc.layout.arrangementFor(profile.shape).nodeAt(path) as? LayoutNode.Split ?: return null
        val rect = solver.solve(doc.copy(fullscreen = null), profile).splits.firstOrNull { it.path == path }?.boundsDp
            ?: return null
        val total = if (split.axis == Axis.ROW) rect.width else rect.height
        val available = total - LayoutSolver.GAP_DP * (split.children.size - 1)
        val weights = split.children.sumOf { it.weight }
        val a = split.children[first]
        val b = split.children[second]
        val length = available * a.weight / weights
        return Room(
            first = length,
            pair = length + available * b.weight / weights,
            minFirst = fit.minimumAlong(a, split.axis, doc.layout, doc.theme),
            minSecond = fit.minimumAlong(b, split.axis, doc.layout, doc.theme),
        )
    }
}
