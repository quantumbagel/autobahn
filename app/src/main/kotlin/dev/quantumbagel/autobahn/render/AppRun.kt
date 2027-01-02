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

/** Something that can have a window, as the set view shows it: an app, or one of Autobahn's own. [where] says where it is, when it is open. */
@Immutable
data class DeskApp(
    val content: PaneContent, val label: String, val open: Boolean = false, val where: String? = null, val canAddHere: Boolean = false,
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

/** Natural widths in display dp, measured once using the dashboard's font and language. */
@Immutable
internal data class PickerText(val tab: Double, val newSet: Double, val names: Map<String, Double>)

/**
 * One layout for Apps, Open and their touch targets. On a tall display app rows scroll vertically.
 * On a wide one they fill columns and scroll horizontally, taking side previews along with them.
 */
@Immutable
internal class AppRun(
    plan: FarPlan, apps: List<DeskApp>, first: List<String>, sets: Boolean, line: Double, foot: Double = 0.0,
    font: Float = 1f, hint: Double = 0.0, val controls: Double = 0.0, text: PickerText? = null,
) {
    val twoLines: Boolean
    val compactHeader: Boolean
    val head: Double
    val lineHeight: Double
    val hint: Double
    val tab: Double
    val newWidth: Double

    /** The whole drop target and the scrolling part below its header. */
    val area: RectDp
    val view: RectDp
    val grid = !plan.upright && plan.content.height > plan.content.width
    val cellWidth: Double
    val cells: List<Cell>
    val icon: Double
    val listed: Double
    val actionWidth: Double
    fun openActions(app: DeskApp): Double = actionWidth * if (app.canAddHere) 2 else 1

    /** Vertical range, horizontal stops and the stop where side previews leave the screen. */
    val tall: Double
    val rests: List<Double>
    val end: Double get() = rests.last()
    val sets: Double
    val seen: Double

    @Immutable
    data class Cell(val app: DeskApp, val x: Double, val y: Double, val height: Double, val lines: Int)

    init {
        val upright = plan.upright
        val beside = if (sets) FarPlan.INSET + plan.small * plan.long + plan.buttons + 8 else FarPlan.INSET
        val room = (plan.long - beside - 8).coerceAtLeast(1.0)
        area = plan.at(beside, if (upright) 0.0 else 4.0, room, if (upright) plan.cross else plan.cross - 8)
        val wanted = maxOf(FarPlan.TARGET, text?.tab ?: (60.0 * font + 12))
        // A split-screen phone may have only 280 dp for five controls and one row of apps.
        val compact = area.height < 2 * line + 100
        val add = if (compact) FarPlan.COMPACT else NEW_SET
        val actions = controls + if (sets) add else 0.0
        // On a short display keep one line for controls so the name under the first icon fits.
        val narrow = area.width < 2 * FarPlan.COMPACT + actions
        twoLines = (narrow || area.width < 2 * wanted + actions && area.height >= 2 * line + 198) && (sets || apps.any { it.open })
        lineHeight = if (compact || twoLines && area.height < 2 * line + 198) FarPlan.COMPACT else line
        tab = minOf(wanted, (area.width - if (twoLines) 0.0 else actions).coerceAtLeast(0.0) / 2)
        val expanded = text?.newSet ?: (96.0 * font + 52)
        compactHeader = area.width < 2 * tab + expanded + controls || twoLines
        newWidth = if (compactHeader) add else expanded
        val header = if (twoLines) 2 * lineHeight else lineHeight
        this.hint = hint.takeIf { area.height - header - it - foot - UNDER >= 100 * font } ?: 0.0
        head = header + this.hint
        view = RectDp(area.x, area.y + head, area.width, (area.height - head - UNDER - foot).coerceAtLeast(1.0))
        val start = view.x - plan.content.x
        seen = if (plan.dock == DockPosition.END) view.width + 8 else plan.content.width - start
        actionWidth = if (view.width >= 320) CLOSE else FarPlan.COMPACT
        listed = minOf(view.height, maxOf(FarPlan.TARGET, 92.0 * font + 8))
        // Let longer names wrap before taking a column away. One unusually long name cannot consume the whole screen.
        val measured = text?.names?.values?.maxOrNull() ?: 0.0
        val width = maxOf((if (upright) 108 else 84) * maxOf(1.0, font * 0.7), minOf(measured / 2 + 12, 104.0 * font))
        val columns = if (grid) maxOf(1, floor(view.width / width).toInt())
        else maxOf(1, floor((seen - PART) / width - 0.5).toInt())
        cellWidth = if (grid) view.width / columns else maxOf(width, (seen - PART) / (columns + 0.5))
        fun lines(app: DeskApp) = when {
            view.height < 24 + GAPS + 2 * NAME * font -> 1
            (text?.names?.get(app.key) ?: 0.0) > cellWidth - 8 -> 2
            else -> labelLines(font)
        }
        val lineCount = apps.maxOfOrNull(::lines) ?: 1
        val preferred = (if (cellWidth < 96) 48.0 else 56.0) * iconScale(font)
        val label = NAME * font * lineCount
        // Keep both the name and the open mark, even with a home shortcut below the grid.
        icon = minOf(preferred, cellWidth - 8, (view.height - label - GAPS).coerceAtLeast(24.0))
        val byKey = apps.associateBy { it.key }
        val picked = first.mapNotNull(byKey::get)
        val rest = apps.filterNot { it.key in first }
        if (grid) {
            var y = 0.0
            fun lay(apps: List<DeskApp>) = apps.chunked(columns).flatMap { row ->
                val height = minOf(view.height, icon + 33 + NAME * font * row.maxOf(::lines))
                row.mapIndexed { i, app -> Cell(app, i * cellWidth, y, height, lines(app)) }.also { y += height }
            }
            cells = lay(picked) + if (picked.isEmpty()) lay(rest) else { y += PART; lay(rest) }
            tall = (y - view.height).coerceAtLeast(0.0)
            this.sets = 0.0
            rests = listOf(0.0)
        } else {
            tall = 0.0
            val whole = icon + GAPS + label
            val rows = floor(view.height / maxOf(if (upright) 118.0 else 88.0, whole)).toInt().coerceIn(1, 5)
            val cellHeight = minOf(maxOf(150.0, whole), view.height / rows)
            val cut = ceil(picked.size / rows.toDouble()).toInt()
            val all = cut + ceil(rest.size / rows.toDouble()).toInt()
            fun column(c: Int) = c * cellWidth + if (c >= cut && cut > 0 && rest.isNotEmpty()) PART else 0.0
            fun lay(apps: List<DeskApp>, from: Int) =
                apps.mapIndexed { i, app -> Cell(app, column(from + i / rows), (i % rows) * cellHeight, cellHeight, lines(app)) }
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
        const val SHUT = FarPlan.TARGET
        const val CLOSE = FarPlan.TARGET
        const val FLICK = 250.0
        const val NEW_SET = FarPlan.TARGET
        private const val UNDER = 10.0
        private const val PART = 24.0
        private const val NAME = 22.0
        private const val GAPS = 17.0
    }
}
