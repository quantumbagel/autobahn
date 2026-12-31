// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Line
import dev.quantumbagel.autobahn.core.arrange.Outcome
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.abs
import kotlin.math.ceil

/** One place a line can stand, drawn as what you will have. [on]: it stands there now. */
internal class SizeChoice(val word: String, val next: Standing, val windows: List<RectDp>, val on: Boolean)

internal fun sizeChoices(rules: Arranger, standing: Standing, line: Line, words: (outcome: Outcome, mostly: Boolean) -> String, swap: String): List<SizeChoice> {
    val rests = rules.rests(standing, line).map { it to rules.places(it.next) }
    fun room(outcome: Outcome.More, places: Map<PaneId, RectDp>) = outcome.of.sumOf { id -> places[id]?.let { it.width * it.height } ?: 0.0 }
    return rests.map { (rest, places) ->
        val outcome = rest.outcome
        val mostly = outcome is Outcome.More && rests.any { (other, there) -> other.outcome == outcome && room(outcome, there) < room(outcome, places) }
        SizeChoice(words(outcome, mostly), rest.next, places.values.toList(), abs(rest.at - line.at) < 1)
    } + listOfNotNull(line.ref?.let { rules.traded(standing, line) }?.takeIf(rules::fits)?.let { SizeChoice(swap, it, rules.places(it).values.toList(), false) })
}

/** Rows and columns with the largest drawings that still leave a finger's room and two lines of words. */
private class Grid(val columns: Int, val cellWidth: Double, val cellHeight: Double, val scale: Double, val rows: Int)

private fun gridFor(count: Int, room: RectDp, content: RectDp, target: Double): Grid? = (2..4).mapNotNull { columns ->
    val rows = ceil(count / columns.toDouble()).toInt()
    val w = (room.width - 16) / columns
    val h = minOf(132.0, (room.height - 16) / rows)
    val upright = content.height > content.width
    val scale = minOf((if (upright) 70.0 else 132.0).coerceAtMost(w - 16) / content.width, (if (upright) 70.0 else 62.0).coerceAtMost(h - 56) / content.height)
    if (w < target || h < target || scale * content.height < 24) null else Grid(columns, w, h, scale, rows)
}.maxByOrNull { it.scale }

/**
 * The drawings stand on one window at the edge, exactly as large as it, so the line and the other windows stay in sight and nothing moves
 * for them. Where none has the room they have a page of their own.
 */
internal fun sizesAt(count: Int, places: Collection<RectDp>, plan: FarPlan, target: Double): RectDp {
    val c = plan.content
    val side = plan.at(0.0, 0.0, minOf(if (plan.upright) 376.0 else 414.0, plan.long), plan.cross)
    val near = places.filter { r ->
        when (plan.dock) {
            DockPosition.START -> r.x < c.x + 1
            DockPosition.END -> r.right > c.right - 1
            DockPosition.BOTTOM -> r.bottom > c.bottom - 1
        }
    }.sortedByDescending { if (plan.upright) it.y else it.x }
    for (r in near) {
        val room = when {
            plan.dock == DockPosition.START && r.width > side.width + 24 -> r.copy(width = side.width)
            plan.dock == DockPosition.END && r.width > side.width + 24 -> r.copy(x = r.right - side.width, width = side.width)
            else -> r
        }
        if (gridFor(count, room, c, target) != null) return room
    }
    return side
}

/** A line, pressed: every place it can stand. It comes out of the edge, over [at]. */
@Composable
internal fun SizesPage(at: RectDp, choices: List<SizeChoice>, plan: FarPlan, target: Double, leaving: Boolean, onGone: () -> Unit, onChoose: (SizeChoice) -> Unit) {
    val palette = LocalPalette.current
    val out = remember { Animatable(0f) }
    LaunchedEffect(leaving) {
        out.animateTo(if (leaving) 0f else 1f, androidx.compose.animation.core.spring(stiffness = 305f))
        if (leaving) onGone()
    }
    val grid = gridFor(choices.size, at, plan.content, target) ?: Grid(3, (at.width - 16) / 3, (at.height - 16) / ceil(choices.size / 3.0), 0.05, ceil(choices.size / 3.0).toInt())
    val label = stringResource(R.string.edge_size)
    val inside = remember { FocusRequester() }
    if (!leaving) FocusSurface(inside)
    Box(Modifier.layoutId(at).clipToBounds().focusRequester(inside).focusGroup()) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val by = 1 - out.value
                when (plan.dock) {
                    DockPosition.START -> translationX = -by * size.width
                    DockPosition.END -> translationX = by * size.width
                    DockPosition.BOTTOM -> translationY = by * size.height
                }
            }.background(palette.background.toColor()).clip(RoundedCornerShape(16.dp)).background(palette.surface.toColor())
                .pointerInput(Unit) { detectTapGestures { } }.semantics { paneTitle = label }.testTag("page_sizes"),
        ) {
            val top = (at.height - grid.cellHeight * grid.rows) / 2
            choices.forEachIndexed { i, choice ->
                val source = remember { MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                val shape = RoundedCornerShape(16.dp)
                Box(
                    Modifier.offset((8 + (i % grid.columns) * grid.cellWidth).dp, (top + (i / grid.columns) * grid.cellHeight).dp)
                        .size(grid.cellWidth.dp, grid.cellHeight.dp).padding(2.dp).clip(shape)
                        .background(if (pressed) palette.surfaceRaised.toColor() else Color.Transparent)
                        .touchPress(source) { onChoose(choice) }
                        .semantics { contentDescription = choice.word; selected = choice.on }
                        .keyboardPress(shape) { onChoose(choice) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlanDrawing(choice.windows, plan.content, grid.scale, if (choice.on) palette.onSurface.toColor() else palette.control.toColor())
                        Text(
                            choice.word, color = palette.onSurface.toColor(), textAlign = TextAlign.Center, minLines = 2, maxLines = 2,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (choice.on) FontWeight.SemiBold else FontWeight.Medium),
                        )
                    }
                }
            }
        }
    }
}

/** An arrangement, drawn: its own windows, in proportion. */
@Composable
internal fun PlanDrawing(windows: List<RectDp>, content: RectDp, scale: Double, ink: Color) = Box(
    Modifier.size((content.width * scale).dp, (content.height * scale).dp).drawBehind {
        for (r in windows) {
            val s = (scale * density).toFloat()
            drawRoundRect(
                ink, Offset((r.x - content.x).toFloat() * s, (r.y - content.y).toFloat() * s),
                Size(r.width.toFloat() * s - 1.dp.toPx(), r.height.toFloat() * s - 1.dp.toPx()), CornerRadius(3.dp.toPx()),
            )
        }
    },
)

/** Which line is asked about, until its drawings have gone back into the edge. */
internal class Asked(val line: Line, val at: RectDp, val choices: List<SizeChoice>, val revision: Long) {
    var leaving by mutableStateOf(false)
}
