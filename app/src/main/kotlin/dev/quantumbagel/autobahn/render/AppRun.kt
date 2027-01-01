// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Immutable
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.theme.iconScale
import dev.quantumbagel.autobahn.theme.labelLines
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
 * On an upright display it is an ordinary [grid] instead: from left to right and then down, from the top, and what doesn't fit is scrolled to. In large
 * letters ([font]) there are fewer columns, so that names have room, and the icons are larger too.
 *
 * Over it is a line [line] high with the two tabs and New set, or two of them where those don't fit beside each other. [hint]: and how
 * much room the words under it need.
 *
 * [apps] are in the order of their names, [first] the ones to pick from, most wanted first. All of it is in dp of the display.
 */
@Immutable
internal class AppRun(plan: FarPlan, apps: List<DeskApp>, first: List<String>, sets: Boolean, line: Double, foot: Double = 0.0, font: Float = 1f, val hint: Double = 0.0) {
    /** New set has a line of its own, over the tabs. */
    val twoLines: Boolean

    /** How high what stands over the apps is, and how wide each tab. */
    val head: Double
    val tab: Double

    /** Where the run and the list of open apps go. */
    val view: RectDp

    /** From the start of [view] a whole display further along: the sets are out of sight then. */
    val sets: Double
    val cellWidth: Double
    val cells: List<Cell>

    /** How large each app's icon is. */
    val icon: Double

    /** How high a row is in the list of open apps: two lines of words. */
    val listed: Double = maxOf(72.0, 46.0 * font + 6)

    val grid: Boolean = !plan.upright && plan.content.height > plan.content.width

    /** How far the [grid] can be scrolled. */
    val tall: Double

    /** Where it can come to rest: a column stands at the edge there. */
    val rests: List<Double>
    val end: Double get() = rests.last()

    /** How much of the run is in sight beside the sets. */
    val seen: Double

    @Immutable
    data class Cell(val app: DeskApp, val x: Double, val y: Double, val height: Double)

    init {
        val upright = plan.upright
        val beside = if (!sets) FarPlan.INSET else FarPlan.INSET + plan.small * plan.long + if (upright) ICONS + SHUT + 32 else SHUT + 8
        val box = plan.at(beside, if (upright) 0.0 else 4.0, plan.long - beside - 8, if (upright) plan.cross else plan.cross - 8)
        val wanted = TAB * font.coerceIn(1f, 1.4f)
        twoLines = box.width < 2 * wanted + NEW_SET
        head = (if (twoLines) 2 * line else line) + hint
        tab = if (twoLines) wanted.coerceAtMost(maxOf(box.width / 2, LEAST_TAB * font.coerceIn(1f, 1.4f))) else wanted
        view = RectDp(box.x, box.y + head, box.width, (box.height - head - UNDER - foot).coerceAtLeast(1.0))
        val start = view.x - plan.content.x
        seen = if (plan.dock == DockPosition.END) view.width + 8 else plan.content.width - start
        val wider = maxOf(1.0, font * 0.7)
        fun usual(width: Double) = if (width < 96) 48.0 else 56.0
        fun iconIn(width: Double) = maxOf(usual(width), minOf(usual(width) * iconScale(font), width - 20))
        /** Which come first: as many as whole lines of [line] come nearest to [PICKED] with. */
        fun near(line: Int): Set<String> {
            val some = line * maxOf(1, (PICKED / line).roundToInt())
            return if (apps.size <= some) apps.map { it.key }.toSet()
            else (first.filter { key -> apps.any { it.key == key } } + apps.map { it.key }).distinct().take(some).toSet()
        }
        if (grid) {
            val columns = maxOf(2, floor(view.width / (84 * wider)).toInt())
            cellWidth = view.width / columns
            icon = iconIn(cellWidth)
            val (picked, rest) = near(columns).let { near -> apps.partition { it.key in near } }
            var y = 0.0
            fun lay(apps: List<DeskApp>) = apps.chunked(columns).flatMap { row ->
                val height = NAMELESS + icon - usual(cellWidth) + NAME * font * if (labelLines(font) > 1 && row.any { ' ' in it.label.trim() }) 2 else 1
                row.mapIndexed { i, app -> Cell(app, i * cellWidth, y, height) }.also { y += height }
            }
            // A step in the order of the names, unless there is none.
            cells = lay(picked) + if (picked == apps.take(picked.size)) lay(rest) else { y += PART; lay(rest) }
            tall = (y - view.height).coerceAtLeast(0.0)
            this.sets = 0.0
            rests = listOf(0.0)
        } else {
            tall = 0.0
            val columns = maxOf(2, floor((seen - PART) / ((if (upright) 108 else 84) * wider) - 0.5).toInt())
            // Where little is left beside the sets less of it is in sight, and moving along it shows the rest.
            cellWidth = maxOf(NARROWEST, (seen - PART) / (columns + 0.5))
            icon = iconIn(cellWidth)
            // Large letters take a row less rather than being made small again.
            val whole = if (font > 1) icon + AROUND + NAME * font * labelLines(font) else 0.0
            val rows = floor(view.height / maxOf(if (upright) 118.0 else 88.0, whole)).toInt().coerceIn(1, 5)
            val cellHeight = minOf(maxOf(150.0, whole), view.height / rows)
            val (picked, rest) = near(rows).let { near -> apps.partition { it.key in near } }
            val cut = ceil(picked.size / rows.toDouble()).toInt()
            val all = cut + ceil(rest.size / rows.toDouble()).toInt()
            fun column(c: Int) = c * cellWidth + if (c >= cut && cut > 0) PART else 0.0
            fun lay(apps: List<DeskApp>, from: Int) =
                apps.mapIndexed { i, app -> Cell(app, column(from + i / rows), (i % rows) * cellHeight, cellHeight) }
            cells = lay(picked, 0) + lay(rest, cut)
            val long = column(all)
            val more = long > seen - 8
            this.sets = if (upright && sets) (plan.content.width - seen - 8).coerceAtLeast(0.0) else 0.0
            val last = if (upright) maxOf(this.sets, this.sets + long + 16 - plan.content.width) else long + 8 - seen
            rests = if (!more) listOf(0.0)
            else (listOf(0.0, this.sets) + (0 until all).map { this.sets + column(it) }.filter { it > this.sets && it < last - 8 } + last).distinct().sorted()
        }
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

        /** New set as an icon alone. */
        const val NEW_SET = 72.0
        private const val TAB = 84.0
        private const val LEAST_TAB = 60.0
        private const val NARROWEST = 84.0
        private const val UNDER = 10.0
        private const val PART = 24.0

        /** Of a row in the grid what isn't its names: the icon, the mark of an open app and the room around them. One line of a name in normal letters. */
        private const val NAMELESS = 89.0
        private const val NAME = 20.0

        /** The same without the icon, where rows are no higher than they have to be. */
        private const val AROUND = 24.0

        /** How many are picked, or as near to it as whole columns come. */
        private const val PICKED = 12.0
    }
}
