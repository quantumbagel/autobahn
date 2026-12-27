// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.StarterCapabilities
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts

/** One choice on the layout step. [key] is stable (saved state, test tags). */
sealed interface LayoutChoice {
    val key: String

    /** Leave the layout as it is: only offered when the person already has one of their own. */
    data object Keep : LayoutChoice {
        override val key: String get() = "keep"
    }

    data class Starter(val starter: StarterLayout) : LayoutChoice {
        override val key: String get() = starter.id
    }
}

/** What the layout step shows, best first, and which choice starts selected. */
data class LayoutOffer(val choices: List<LayoutChoice>, val preselected: LayoutChoice)

/**
 * Which starting layouts the first-launch flow offers. It never replaces someone's own layout by default: when the
 * stored layout is neither the fresh default nor one of the starters, "Keep my current layout" comes first and is
 * selected.
 */
object LayoutChoices {
    /**
     * [navigation]: an app on this device opens map locations; [car]: the person chose Car display; [appWindowsOn]:
     * App windows is on now.
     */
    fun capabilities(navigation: Boolean, car: Boolean, appWindowsOn: Boolean): StarterCapabilities =
        StarterCapabilities(navigation = navigation, car = car, appWindows = appWindowsOn)

    /**
     * The offer for a device with [capabilities]. [current] is the stored layout (null while unknown), [fresh] the
     * layout a fresh install starts with, [available] the tiles this build draws.
     */
    fun offer(
        capabilities: StarterCapabilities,
        current: ScreenLayout?,
        fresh: ScreenLayout,
        available: Set<String>,
    ): LayoutOffer {
        val recommended = StarterLayouts.recommended(capabilities)
        val offered = StarterLayouts.offered(capabilities)
        val starters = (listOf(recommended).filter { it in offered } + offered).distinct()
        val choices = starters.map { LayoutChoice.Starter(it) }
        val first = LayoutChoice.Starter(recommended)
        if (current == null || same(current, fresh)) return LayoutOffer(choices, first)
        // Back on this step after choosing: the starter already in place stays selected.
        starters.firstOrNull { same(StarterLayouts.layout(it, available), current) }
            ?.let { return LayoutOffer(choices, LayoutChoice.Starter(it)) }
        return LayoutOffer(listOf(LayoutChoice.Keep) + choices, LayoutChoice.Keep)
    }

    /** The layout [choice] puts in place, or null for [LayoutChoice.Keep]. */
    fun layoutOf(choice: LayoutChoice, available: Set<String>): ScreenLayout? = when (choice) {
        LayoutChoice.Keep -> null
        is LayoutChoice.Starter -> StarterLayouts.layout(choice.starter, available)
    }

    /**
     * Whether two layouts are the same arrangement of the same things. A tile's settings are left out: the editor
     * fills in a tile's defaults when it stores a layout.
     */
    fun same(a: ScreenLayout, b: ScreenLayout): Boolean = a.plain() == b.plain()

    private fun ScreenLayout.plain(): ScreenLayout = copy(
        panes = panes.map { p ->
            (p.content as? PaneContent.Tile)?.let { p.copy(content = PaneContent.Tile(it.tileId)) } ?: p
        },
    )
}

/** One window of a layout preview, as fractions of the area beside the rail (0 to 1). */
data class PreviewBlock(
    val pane: PaneId,
    val content: PaneContent?,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
)

/** The windows of a layout as plain blocks at their weights, for the small drawings on the layout step. */
object LayoutBlocks {
    fun of(layout: ScreenLayout, shape: DisplayShape): List<PreviewBlock> =
        blocks(layout.arrangementFor(shape), 0.0, 0.0, 1.0, 1.0).map { (id, r) ->
            PreviewBlock(id, layout.content(id), r[0], r[1], r[2], r[3])
        }

    private fun blocks(node: LayoutNode, x: Double, y: Double, w: Double, h: Double): List<Pair<PaneId, DoubleArray>> =
        when (node) {
            is LayoutNode.Leaf -> listOf(node.pane to doubleArrayOf(x, y, w, h))
            is LayoutNode.Split -> {
                val weights = node.children.map { it.weight.takeIf { w -> w.isFinite() && w > 0.0 } ?: 0.0 }
                val total = weights.sum()
                // Weights that say nothing share the space equally.
                val shares = if (total > 0.0) weights.map { it / total } else weights.map { 1.0 / weights.size }
                var at = 0.0
                node.children.zip(shares).flatMap { (child, share) ->
                    val start = at
                    at += share
                    when (node.axis) {
                        Axis.ROW -> blocks(child, x + start * w, y, share * w, h)
                        Axis.COLUMN -> blocks(
                            child,
                            x,
                            y + start * h,
                            w,
                            share * h
                        )
                    }
                }
            }
        }
}
