// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.pathOf
import kotlinx.serialization.Serializable

/** The divider between children [index] and [index] + 1 of the split at [splitPath] (child indexes from the root). */
@Serializable
data class DividerRef(val splitPath: List<Int>, val index: Int)

/**
 * Where a pane's app or content surface goes inside its pane, and at what density. Per-app quirks implement this
 * (`compat.CompatProfiles`); the solver is the only caller, so quirks are applied in exactly one place.
 */
fun interface SurfaceQuirks {
    fun adjust(content: PaneContent, bounds: RectDp, densityDpi: Int): SurfaceAdjustment

    /**
     * The width [content] prefers when it shares an area of [areaWidthDp] × [areaHeightDp] with companions, or null
     * when it has no preference or the companions would not fit. Used only through [LayoutSolver.pairedWeights].
     */
    fun pairedWidth(content: PaneContent, areaWidthDp: Double, areaHeightDp: Double): Double? = null

    companion object {
        val NONE: SurfaceQuirks = SurfaceQuirks { _, bounds, dpi -> SurfaceAdjustment(bounds, dpi) }
    }
}

data class SurfaceAdjustment(val surface: RectDp, val densityDpi: Int)

data class RailSlot(val item: RailItem, val boundsDp: RectDp, val boundsPx: RectPx)

/**
 * [clockDp] is the host's status/notifications target, not a document command. [items] are the visible shortcuts
 * followed by Back and Home. Talk remains a logical command only. [pinLimit] is how many pins may be saved for this display;
 * a short rail shows fewer.
 */
data class RailLayout(
    val dock: DockPosition,
    val boundsDp: RectDp,
    val boundsPx: RectPx,
    val items: List<RailSlot>,
    val clockDp: RectDp,
    val pinLimit: Int = DisplayProfile.USUAL_PINS,
)

/**
 * One pane on screen. [boundsDp] is the pane's cell (what hit-testing and fit validation use); [surfaceDp] is where
 * its content is drawn after per-app quirks, at [densityDpi].
 */
data class PaneSlot(
    val id: PaneId,
    val content: PaneContent,
    val path: List<Int>,
    val boundsDp: RectDp,
    val boundsPx: RectPx,
    val surfaceDp: RectDp,
    val surfacePx: RectPx,
    val densityDpi: Int,
)

data class DividerSlot(val ref: DividerRef, val axis: Axis, val boundsDp: RectDp, val boundsPx: RectPx)

/** A split's rectangle, so edits can turn a divider drag in dp into weights. */
data class SplitSlot(val path: List<Int>, val axis: Axis, val boundsDp: RectDp)

/** What a point on the display is. */
sealed interface HitTarget {
    data class Rail(val item: RailItem) : HitTarget

    /** Rail space without a document command, including the host-owned status area. */
    data object RailBackground : HitTarget

    data class Divider(val ref: DividerRef) : HitTarget

    data class Pane(val id: PaneId, val content: PaneContent, val xDp: Double, val yDp: Double) : HitTarget

    data object Outside : HitTarget
}

/** The solved geometry of one document on one display, in dp and px. Pure data: equal inputs give equal results. */
data class SolvedLayout(
    val profile: DisplayProfile,
    val sizeClass: SizeClass,
    val rail: RailLayout,
    /** Where the windows go. With a running app on screen it stops short of the rail ([LayoutSolver.HOSTED_SIDE_DP]). */
    val contentDp: RectDp,
    val panes: List<PaneSlot>,
    val dividers: List<DividerSlot>,
    val splits: List<SplitSlot>,
    /** Panes that are open but not drawn because another is full screen. */
    val hidden: List<PaneId>,
    /** The display's shape, which chose the arrangement and (unless the document chose an edge) the rail position. */
    val shape: DisplayShape = profile.shape,
) {
    fun pane(id: PaneId): PaneSlot? = panes.firstOrNull { it.id == id }

    /** The target under pixel ([xPx], [yPx]): rail items first, then dividers, then panes. */
    fun hitTest(xPx: Int, yPx: Int): HitTarget {
        if (rail.boundsPx.contains(xPx, yPx)) {
            return rail.items.firstOrNull { it.boundsPx.contains(xPx, yPx) }?.let { HitTarget.Rail(it.item) }
                ?: HitTarget.RailBackground
        }
        dividers.firstOrNull { it.boundsPx.contains(xPx, yPx) }?.let { return HitTarget.Divider(it.ref) }
        panes.firstOrNull { it.boundsPx.contains(xPx, yPx) }?.let {
            val xDp = profile.pxToDp(xPx + 0.5) - it.boundsDp.x
            val yDp = profile.pxToDp(yPx + 0.5) - it.boundsDp.y
            return HitTarget.Pane(it.id, it.content, xDp, yDp)
        }
        // Panes and dividers cover the whole content area, so what is left of the display is the strip beside the rail.
        val onDisplay = xPx in 0 until profile.widthPx && yPx in 0 until profile.heightPx
        return if (onDisplay) HitTarget.RailBackground else HitTarget.Outside
    }
}

/**
 * Turns a document and a display into rectangles: the rail on its dock edge, the arrangement for the display's size
 * class in the rest, [GAP_DP] dividers between split children. Pure and deterministic.
 */
class LayoutSolver(private val quirks: SurfaceQuirks = SurfaceQuirks.NONE) {
    fun solve(doc: ScreenDocument, profile: DisplayProfile): SolvedLayout {
        val density = profile.density
        val display = RectDp(0.0, 0.0, profile.widthDp, profile.heightDp)
        // The rail edge and the arrangement come from the display's shape here and nowhere else, so every caller that
        // solves (renderer, hit-testing, fit, edit planning) sees the same geometry for the same display.
        val dock = doc.rail.dockFor(profile.shape, profile.driverOnRight)
        val railRect = railRect(display, dock)
        val content = contentFor(doc, profile)
        val sizeClass = profile.sizeClass
        val arrangement = doc.layout.arrangementFor(profile.shape)
        val panes = mutableListOf<PaneSlot>()
        val dividers = mutableListOf<DividerSlot>()
        val splits = mutableListOf<SplitSlot>()
        val full = doc.fullscreen?.takeIf { doc.layout.content(it) != null }
        if (full != null) {
            panes += slot(doc, full, arrangement.pathOf(full) ?: emptyList(), content, profile)
        } else {
            place(doc, arrangement, emptyList(), content, profile, panes, dividers, splits)
        }

        return SolvedLayout(
            profile = profile,
            sizeClass = sizeClass,
            rail = railLayout(railRect, dock, doc.rail, density, profile.isLarge),
            contentDp = content,
            panes = panes,
            dividers = dividers,
            splits = splits,
            hidden = if (full != null) doc.layout.ids - full else emptyList(),
        )
    }

    /** Where the windows of [doc] go on [profile] ([SolvedLayout.contentDp]), which does not depend on how they are arranged. */
    internal fun contentFor(doc: ScreenDocument, profile: DisplayProfile): RectDp = contentRect(
        RectDp(0.0, 0.0, profile.widthDp, profile.heightDp),
        doc.rail.dockFor(profile.shape, profile.driverOnRight),
        hosted = doc.layout.shownPanes.any { runsAnApp(it.content) },
    )

    /**
     * The weights for the children of the row split at [splitPath] of the arrangement [profile] shows, so that an app
     * with a width preference beside companions (a compatibility profile's pairing rule, e.g. Amazon Music) gets exactly
     * that width and the other children share the rest in their present proportions. Null when the split is not a row,
     * no child is such an app, or the rule does not apply at this size (the companions would not fit). This is the one
     * place a pairing preference is applied, whichever edit put the app and its companions in the row.
     */
    fun pairedWeights(doc: ScreenDocument, profile: DisplayProfile, splitPath: List<Int>): List<Double>? {
        val arrangement = doc.layout.arrangementFor(profile.shape)
        val split = arrangement.nodeAt(splitPath) as? LayoutNode.Split ?: return null
        if (split.axis != Axis.ROW) return null
        val rect = solve(doc.copy(fullscreen = null), profile).splits.firstOrNull { it.path == splitPath }?.boundsDp
            ?: return null
        val available = rect.width - GAP_DP * (split.children.size - 1)
        for ((i, child) in split.children.withIndex()) {
            val content = (child as? LayoutNode.Leaf)?.let { doc.layout.content(it.pane) } ?: continue
            val wanted = quirks.pairedWidth(content, rect.width, rect.height) ?: continue
            val others = split.children.filterIndexed { j, _ -> j != i }
            val othersWeight = others.sumOf { it.weight }
            val rest = available - wanted
            if (rest <= 0.0 || othersWeight <= 0.0) return null
            return split.children.mapIndexed { j, c -> if (j == i) wanted else rest * c.weight / othersWeight }
        }
        return null
    }

    private fun place(
        doc: ScreenDocument,
        node: LayoutNode,
        path: List<Int>,
        rect: RectDp,
        profile: DisplayProfile,
        panes: MutableList<PaneSlot>,
        dividers: MutableList<DividerSlot>,
        splits: MutableList<SplitSlot>,
    ) {
        when (node) {
            is LayoutNode.Leaf -> panes += slot(doc, node.pane, path, rect, profile)
            is LayoutNode.Split -> {
                splits += SplitSlot(path, node.axis, rect)
                val row = node.axis == Axis.ROW
                val start = if (row) rect.x else rect.y
                val total = if (row) rect.width else rect.height
                val end = start + total
                val n = node.children.size
                val available = maxOf(0.0, total - GAP_DP * (n - 1))
                val weights = node.children.sumOf { it.weight }
                var pos = start
                node.children.forEachIndexed { i, child ->
                    val length = if (i == n - 1) maxOf(0.0, end - pos) else available * child.weight / weights
                    val childRect =
                        if (row) RectDp(pos, rect.y, length, rect.height) else RectDp(rect.x, pos, rect.width, length)
                    place(doc, child, path + i, childRect, profile, panes, dividers, splits)
                    pos += length
                    if (i < n - 1) {
                        val gap = if (row) RectDp(pos, rect.y, GAP_DP, rect.height) else RectDp(
                            rect.x,
                            pos,
                            rect.width,
                            GAP_DP
                        )
                        dividers += DividerSlot(DividerRef(path, i), node.axis, gap, gap.toPx(profile.density))
                        pos += GAP_DP
                    }
                }
            }
        }
    }

    private fun slot(
        doc: ScreenDocument,
        id: PaneId,
        path: List<Int>,
        bounds: RectDp,
        profile: DisplayProfile
    ): PaneSlot {
        val content = doc.layout.content(id) ?: PaneContent.Empty
        val adjusted = quirks.adjust(content, bounds, profile.densityDpi)
        return PaneSlot(
            id = id,
            content = content,
            path = path,
            boundsDp = bounds,
            boundsPx = bounds.toPx(profile.density),
            surfaceDp = adjusted.surface,
            surfacePx = adjusted.surface.toPx(profile.density),
            densityDpi = adjusted.densityDpi,
        )
    }

    private fun railRect(display: RectDp, dock: DockPosition): RectDp = when (dock) {
        DockPosition.START -> RectDp(0.0, 0.0, minOf(RAIL_SIDE_DP, display.width), display.height)
        DockPosition.END -> RectDp(
            maxOf(0.0, display.width - RAIL_SIDE_DP),
            0.0,
            minOf(RAIL_SIDE_DP, display.width),
            display.height
        )

        DockPosition.TOP -> RectDp(0.0, 0.0, display.width, minOf(RAIL_BAR_DP, display.height))
        DockPosition.BOTTOM -> RectDp(
            0.0,
            maxOf(0.0, display.height - RAIL_BAR_DP),
            display.width,
            minOf(RAIL_BAR_DP, display.height)
        )
    }

    private fun contentRect(display: RectDp, dock: DockPosition, hosted: Boolean): RectDp {
        val side = minOf(if (hosted) HOSTED_SIDE_DP else RAIL_SIDE_DP, display.width)
        val bar = minOf(if (hosted) HOSTED_BAR_DP else RAIL_BAR_DP, display.height)
        return when (dock) {
            DockPosition.START -> RectDp(side, 0.0, display.width - side, display.height)
            DockPosition.END -> RectDp(0.0, 0.0, display.width - side, display.height)
            DockPosition.TOP -> RectDp(0.0, bar, display.width, display.height - bar)
            DockPosition.BOTTOM -> RectDp(0.0, 0.0, display.width, display.height - bar)
        }
    }

    /** A shortcut is Autobahn's own icon; every other mode shows the app itself. */
    private fun runsAnApp(content: PaneContent): Boolean =
        content is PaneContent.App && content.mode != HostingMode.SHORTCUT

    private fun railLayout(rail: RectDp, dock: DockPosition, config: RailConfig, density: Double, large: Boolean): RailLayout {
        val vertical = dock == DockPosition.START || dock == DockPosition.END
        val length = if (vertical) rail.height else rail.width
        // Size the fixed controls for this display, not today's pins. Overflow stays in the document for wider rails.
        // A large display has more pins only where every item keeps its full slot.
        val pinLimit = if (!large) DisplayProfile.USUAL_PINS
        else ((length / RAIL_SLOT_DP).toInt() - FIXED).coerceIn(DisplayProfile.USUAL_PINS, ScreenLimits.MAX_SHORTCUTS)
        val capacity = (length / PaneMinimums.TOUCH_TARGET_DP).toInt().coerceIn(FIXED, FIXED + pinLimit)
        val slot = minOf(RAIL_SLOT_DP, length / capacity)
        val pins = config.shortcuts.take(capacity - FIXED)
        val first = slot + (length - (pins.size + FIXED) * slot) / 2
        fun rect(at: Double) = if (vertical) RectDp(rail.x, rail.y + at, rail.width, slot)
            else RectDp(rail.x + at, rail.y, slot, rail.height)
        fun target(item: RailItem, at: Double): RailSlot {
            val bounds = rect(at)
            return RailSlot(item, bounds, bounds.toPx(density))
        }
        val items = buildList {
            pins.forEachIndexed { i, pin -> add(target(RailItem.App(pin), first + i * slot)) }
            add(target(RailItem.Back, length - 2 * slot))
            add(target(RailItem.Home, length - slot))
        }
        return RailLayout(dock, rail, rail.toPx(density), items, clockDp = rect(0.0), pinLimit)
    }

    companion object {
        /** A rail on the start or end edge. */
        const val RAIL_SIDE_DP: Double = 96.0

        /** A rail along the top or bottom edge: 64 dp targets with 6 dp above and below. */
        const val RAIL_BAR_DP: Double = 76.0

        /**
         * What a side rail takes from the windows while a third-party app runs in one of them: the width of the rail
         * that hosted apps were measured beside. Amazon Music's rules hold for those sizes only,
         * and on a 480 dp car a pane just over 800 dp wide would lose the inset that keeps its controls clear.
         */
        const val HOSTED_SIDE_DP: Double = 112.0

        /** The same for a rail along the top or bottom edge. */
        const val HOSTED_BAR_DP: Double = 88.0

        /** The length of one rail item when there is room. */
        const val RAIL_SLOT_DP: Double = 80.0

        /** The divider between panes, which is also its touch target. */
        const val GAP_DP: Double = 8.0

        /** Status, Back and Home. */
        private const val FIXED = 3
    }
}
