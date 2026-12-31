// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Immutable
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Something that can have a window, as the set view shows it: an app, or one of Autobahn's own. [where] says where it is, when it is open. */
@Immutable
data class DeskApp(
    val content: PaneContent, val label: String, val open: Boolean = false, val where: String? = null,
    /** Autobahn itself, which has no window here. */
    val own: Boolean = false,
) {
    val key: String get() = content.key
}

/** The same for the same app, whatever it is called. */
val PaneContent.key: String
    get() = when (this) {
        is PaneContent.App -> packageName
        is PaneContent.Tile -> "tile:$tileId"
        else -> ""
    }

/**
 * All apps lie in one run that begins beside the sets and goes on away from them: first the picked ones, then the rest from A to Z, down
 * and then across. The last column in sight is cut in half, so it is plain that there is more. Moving along it takes the sets out of the
 * way; with the edge along the foot they lie below it and stay. [foot] is left free under it.
 *
 * [apps] are in the order of their names, [first] the ones to pick from, most wanted first. All of it is in dp of the display.
 */
@Immutable
internal class AppRun(plan: FarPlan, apps: List<DeskApp>, first: List<String>, sets: Boolean, head: Double, foot: Double = 0.0) {
    /** Where the run and the list of open apps go. */
    val view: RectDp

    /** From the start of [view] a whole display further along: the sets are out of sight then. */
    val sets: Double
    val cellWidth: Double
    val cellHeight: Double
    val cells: List<Cell>

    /** Where it can come to rest: a column stands at the edge there. */
    val rests: List<Double>
    val end: Double get() = rests.last()

    /** How much of the run is in sight beside the sets. */
    val seen: Double

    @Immutable
    data class Cell(val app: DeskApp, val x: Double, val y: Double)

    init {
        val upright = plan.upright
        val beside = if (!sets) FarPlan.INSET else FarPlan.INSET + plan.small * plan.long + if (upright) ICONS + SHUT + 32 else SHUT + 8
        val box = plan.at(beside, if (upright) 0.0 else 4.0, plan.long - beside - 8, if (upright) plan.cross else plan.cross - 8)
        view = RectDp(box.x, box.y + head, box.width, (box.height - head - UNDER - foot).coerceAtLeast(1.0))
        val start = view.x - plan.content.x
        seen = if (plan.dock == DockPosition.END) view.width + 8 else plan.content.width - start
        val rows = floor(view.height / if (upright) 118 else 88).toInt().coerceIn(1, 5)
        cellHeight = minOf(150.0, view.height / rows)
        val columns = maxOf(2, floor((seen - PART) / (if (upright) 108 else 84) - 0.5).toInt())
        cellWidth = (seen - PART) / (columns + 0.5)
        val some = rows * maxOf(1, (PICKED / rows).roundToInt())
        val near = if (apps.size <= some) apps.map { it.key }.toSet()
        else (first.filter { key -> apps.any { it.key == key } } + apps.map { it.key }).distinct().take(some).toSet()
        val (picked, rest) = apps.partition { it.key in near }
        val cut = ceil(picked.size / rows.toDouble()).toInt()
        val all = cut + ceil(rest.size / rows.toDouble()).toInt()
        fun column(c: Int) = c * cellWidth + if (c >= cut && cut > 0) PART else 0.0
        fun lay(apps: List<DeskApp>, from: Int) =
            apps.mapIndexed { i, app -> Cell(app, column(from + i / rows), (i % rows) * cellHeight) }
        cells = lay(picked, 0) + lay(rest, cut)
        val long = column(all)
        val more = long > seen - 8
        this.sets = if (upright && sets) (plan.content.width - seen - 8).coerceAtLeast(0.0) else 0.0
        val last = if (upright) maxOf(this.sets, this.sets + long + 16 - plan.content.width) else long + 8 - seen
        rests = if (!more) listOf(0.0)
        else (listOf(0.0, this.sets) + (0 until all).map { this.sets + column(it) }.filter { it > this.sets && it < last - 8 } + last).distinct().sorted()
    }

    fun rest(at: Double): Double = rests.minBy { abs(it - at) }

    /** Where it goes when a finger that took it at [from] lets go at [speed]. A flick always turns at least one column. */
    fun thrown(from: Double, at: Double, speed: Double): Double {
        val start = rest(from)
        val to = rest(at + Arranger.projected(speed) * 0.75)
        if (abs(speed) <= FLICK || to != start) return to
        return rests[(rests.indexOf(start) + if (speed > 0) 1 else -1).coerceIn(rests.indices)]
    }

    companion object {
        /** Beside a set's picture its apps' icons, and the button that closes it. */
        const val ICONS = 84.0
        const val SHUT = 60.0
        const val FLICK = 250.0
        private const val UNDER = 10.0
        private const val PART = 24.0

        /** How many are picked, or as near to it as whole columns come. */
        private const val PICKED = 12.0
    }
}
