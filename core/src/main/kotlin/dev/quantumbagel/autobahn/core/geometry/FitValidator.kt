// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.screen.Axis

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenProblem
import dev.quantumbagel.autobahn.core.screen.ScreenRules
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.tile.TileRegistry

/**
 * The least room each kind of pane needs, in dp. Tiles take theirs from the tile registry instead, scaled by the
 * theme's text scale.
 */
object PaneMinimums {
    /** An app running in a pane, split window or mirror: the measured usable minimum. */
    val APP: DpSize = DpSize(280.0, 200.0)

    /**
     * An app somebody asked for by name, so that it can be used and not only seen: as large as a small phone, upright or [ASKED_LYING] on its side.
     * That is the least screen Android's own rules for apps know, 426 × 320 dp, upright as narrow as [APP] was measured to work.
     */
    val ASKED: DpSize = DpSize(APP.width, 426.0)
    val ASKED_LYING: DpSize = DpSize(426.0, 320.0)

    /** A shortcut pane: one large icon and its name. */
    val SHORTCUT: DpSize = DpSize(120.0, 120.0)

    /** A third-party widget: Android's 2 × 2 cell is about 180 × 120 dp at car text sizes. */
    val WIDGET: DpSize = DpSize(180.0, 120.0)

    /** An empty pane is still a "tap to fill" target. */
    val EMPTY: DpSize = DpSize(96.0, 96.0)

    /** The smallest touch target on a car display; rail items below it make the rail crowded. */
    const val TOUCH_TARGET_DP: Double = 64.0
}

/**
 * Checks that a document can be shown on each of a set of displays: the document rules ([ScreenRules]), tiles known
 * to the registry, every pane at least its minimum size in the arrangement that display uses, and rail items no
 * smaller than a touch target. Problems name the pane and the display, in words.
 */
class FitValidator(private val registry: TileRegistry, private val solver: LayoutSolver = LayoutSolver()) {

    fun minimumFor(content: PaneContent, theme: ThemeRef): DpSize = when (content) {
        is PaneContent.Tile -> registry[content.tileId]?.minSize?.let {
            DpSize(
                it.width * theme.textScale,
                it.height * theme.textScale
            )
        }
            ?: PaneMinimums.EMPTY

        is PaneContent.App -> if (content.mode == HostingMode.SHORTCUT) PaneMinimums.SHORTCUT else PaneMinimums.APP
        is PaneContent.Widget -> PaneMinimums.WIDGET
        PaneContent.Empty -> PaneMinimums.EMPTY
    }

    /** The least length [node] needs along [axis]: sums along a split's own axis, the largest child across it. */
    fun minimumAlong(node: LayoutNode, axis: Axis, layout: ScreenLayout, theme: ThemeRef): Double = when (node) {
        is LayoutNode.Leaf -> {
            val min = minimumFor(layout.content(node.pane) ?: PaneContent.Empty, theme)
            if (axis == Axis.ROW) min.width else min.height
        }

        is LayoutNode.Split -> {
            val mins = node.children.map { minimumAlong(it, axis, layout, theme) }
            if (node.axis == axis) mins.sum() + LayoutSolver.GAP_DP * (mins.size - 1) else mins.maxOrNull() ?: 0.0
        }
    }

    /** Every problem with [doc] on any of [profiles]; empty when it can be shown on all of them. */
    fun validate(doc: ScreenDocument, profiles: List<DisplayProfile>): List<ScreenProblem> {
        val structural = ScreenRules.check(doc) + registryProblems(doc)
        if (structural.isNotEmpty()) return structural
        val arranged = doc.copy(fullscreen = null)
        return profiles.flatMap { profileProblems(arranged, it) }
    }

    fun label(content: PaneContent): String = when (content) {
        is PaneContent.Tile -> registry[content.tileId]?.title ?: content.tileId
        is PaneContent.App -> content.label ?: content.packageName
        is PaneContent.Widget -> content.label ?: "Widget from ${content.provider.packageName}"
        PaneContent.Empty -> "Empty window"
    }

    private fun registryProblems(doc: ScreenDocument): List<ScreenProblem> = doc.layout.panes.mapNotNull { pane ->
        val tile = pane.content as? PaneContent.Tile ?: return@mapNotNull null
        if (registry[tile.tileId] != null) null
        else ScreenProblem(
            ProblemCode.UNKNOWN_TILE,
            "There's no tile called ${tile.tileId}.",
            pane.id
        )
    }

    private fun profileProblems(doc: ScreenDocument, profile: DisplayProfile): List<ScreenProblem> = buildList {
        val solved = solver.solve(doc, profile)
        if (doc.layout.panes.size > profile.maxWindows) {
            add(
                ScreenProblem(
                    ProblemCode.TOO_MANY_PANES,
                    "A layout holds at most ${profile.maxWindows} windows on ${profile.name}.",
                    profile = profile.name,
                ),
            )
        }
        for (slot in solved.panes) {
            val min = minimumFor(slot.content, doc.theme)
            val b = slot.boundsDp
            if (b.width + TOLERANCE < min.width || b.height + TOLERANCE < min.height) {
                add(
                    ScreenProblem(
                        ProblemCode.TOO_SMALL,
                        "${label(slot.content)} needs more room on ${profile.name}.",
                        slot.id,
                        profile.name,
                    ),
                )
            }
        }
        // Keep documents that used to fit by omitting Back valid. On a narrow rail the last pin now yields
        // that one slot instead. All targets, including status, have the same dimensions.
        val status = solved.rail.clockDp
        val overflow = doc.rail.shortcuts.size - solved.rail.items.count { it.item is RailItem.App }
        if (doc.rail.shortcuts.size > solved.rail.pinLimit) {
            add(
                ScreenProblem(
                    ProblemCode.RAIL_CROWDED,
                    "At most ${solved.rail.pinLimit} apps can be pinned on ${profile.name}.",
                    profile = profile.name,
                ),
            )
        } else if (overflow > 1 || minOf(status.width, status.height) + TOLERANCE < PaneMinimums.TOUCH_TARGET_DP) {
            add(
                ScreenProblem(
                    ProblemCode.RAIL_CROWDED,
                    "Too many shortcuts for ${profile.name}. Unpin one.",
                    profile = profile.name,
                ),
            )
        }
    }

    private companion object {
        const val TOLERANCE: Double = 0.01
    }
}
