// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.roundToInt

// The road line is Autobahn's own sign. It stands only where things are joined or follow each other: the phone and the car, the steps of a
// setup, what starts an automation and what it does. Dashes are what is still ahead and green is what is done. It moves when something
// has happened and never to pass the time.

private val DASH = 16.dp
private val GAP = 11.dp

/** A green line never runs ahead of what it stands for, but it is seen on its way. */
@Composable
private fun followed(done: Float): Float = animateFloatAsState(done.coerceIn(0f, 1f), tween(320), label = "road").value

/** Whole dashes from one end to the other, the first [done] of them green. With everything done it is one solid line. */
private fun DrawScope.road(done: Float, ahead: Color, green: Color, across: Boolean, from: Float = 0f, dash: Dp = DASH, gap: Dp = GAP) {
    val thick = if (across) size.height else size.width
    val length = (if (across) size.width else size.height) - from
    if (length <= 0f) return
    val round = CornerRadius(thick / 2)
    fun piece(at: Float, long: Float, color: Color) = drawRoundRect(
        color, if (across) Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - from - at - long else from + at, 0f) else Offset(0f, from + at), if (across) Size(long, thick) else Size(thick, long), round,
    )
    if (done >= 1f) return piece(0f, length, green)
    val count = ((length + gap.toPx()) / (dash + gap).toPx()).roundToInt().coerceAtLeast(1)
    val step = (length + gap.toPx()) / count
    val long = (step - gap.toPx()).coerceAtLeast(thick)
    repeat(count) { piece(it * step, long, if ((it + 0.5f) / count <= done) green else ahead) }
}

/** The line from side to side. [done] from 0 to 1. */
@Composable
internal fun RoadLine(done: Float, modifier: Modifier = Modifier, ahead: Color = LocalPalette.current.lane.toColor(), dash: Dp = DASH, gap: Dp = GAP) {
    val green = LocalPalette.current.signal.toColor()
    val at = followed(done)
    Canvas(modifier.fillMaxWidth().height(6.dp)) { road(at, ahead, green, across = true, dash = dash, gap = gap) }
}

/** How far along a [Stop] is. */
internal enum class StopState { DONE, NOW, LATER }

/** [Stop]s under each other on one line. */
@Composable
internal fun Route(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth(), content = content)

/**
 * One stop of a [Route]: a mark on the line, a heading and what belongs to it. The line goes on from it unless it is the [last].
 * [optional]: nothing is missing when it is left empty.
 */
@Composable
internal fun Stop(
    title: String,
    state: StopState,
    modifier: Modifier = Modifier,
    number: Int? = null,
    @DrawableRes icon: Int? = null,
    optional: Boolean = false,
    last: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val p = LocalPalette.current
    val done = followed(if (state == StopState.DONE) 1f else 0f)
    val lane = p.lane.toColor()
    val green = p.signal.toColor()
    val description = listOfNotNull(
        number?.let { stringResource(R.string.setup_step_number, it) },
        when {
            state == StopState.DONE -> stringResource(R.string.setup_step_done)
            optional -> stringResource(R.string.setup_step_optional)
            state == StopState.NOW -> stringResource(R.string.setup_step_now)
            else -> stringResource(R.string.setup_step_later)
        },
    ).joinToString(", ")
    Row(
        modifier.fillMaxWidth().then(
            if (last) Modifier else Modifier.drawBehind {
                // Under the marks' middle, from this one to the next.
                val from = 38.dp.toPx()
                val to = size.height - 4.dp.toPx()
                if (to <= from) return@drawBehind
                val wide = 5.dp.toPx()
                val x = (if (layoutDirection == LayoutDirection.Rtl) size.width - 17.dp.toPx() else 17.dp.toPx()) - wide / 2
                val dash = 12.dp.toPx()
                val step = 20.dp.toPx()
                var y = from
                while (y < to) {
                    drawRoundRect(lane, Offset(x, y), Size(wide, minOf(dash, to - y)), CornerRadius(wide / 2))
                    y += step
                }
                if (done > 0f) drawRoundRect(green, Offset(x, from), Size(wide, (to - from) * done), CornerRadius(wide / 2))
            },
        ),
    ) {
        StopMark(state, number, icon, optional)
        Spacer(Modifier.width(Dash.space3))
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else Dash.space4), Arrangement.spacedBy(Dash.space2)) {
            Box(Modifier.heightIn(min = 34.dp), Alignment.CenterStart) {
                Text(
                    title, Modifier.semantics { heading(); stateDescription = description }, (if (state == StopState.LATER) p.onSurfaceMuted else p.onSurface).toColor(),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            content()
        }
    }
}

@Composable
private fun StopMark(state: StopState, number: Int?, @DrawableRes icon: Int?, optional: Boolean) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(11.dp)
    val open = optional || state == StopState.LATER
    val ground = if (open) p.background else if (state == StopState.DONE) p.signal else p.onSurface
    val ink = (if (optional) p.onSurface else if (open) p.onSurfaceMuted else if (state == StopState.DONE) p.onSignal else p.surface).toColor()
    Box(
        Modifier.size(34.dp).clearAndSetSemantics { }.clip(shape).background(ground.toColor())
            .then(if (open) Modifier.border(2.5.dp, (if (state == StopState.DONE) p.signal else p.lane).toColor(), shape) else Modifier),
        Alignment.Center,
    ) {
        val drawing = icon ?: R.drawable.ic_check.takeIf { state == StopState.DONE || number == null }
        if (drawing != null) Icon(painterResource(drawing), contentDescription = null, Modifier.size(20.dp), ink)
        else Text(number.toString(), color = ink, style = MaterialTheme.typography.titleSmall)
    }
}

/** What starts something and what it does, in two small marks on a line. */
@Composable
internal fun FromTo(@DrawableRes from: Int, @DrawableRes to: Int, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun mark(@DrawableRes icon: Int, ground: Int, ink: Int) = Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(ground.toColor()), Alignment.Center,
        ) { Icon(painterResource(icon), contentDescription = null, Modifier.size(18.dp), ink.toColor()) }
        mark(from, p.surfaceRaised, p.onSurface)
        Box(Modifier.size(14.dp, 4.dp).background(p.lane.toColor()))
        mark(to, p.onSurface, p.surface)
    }
}

/** How a [Milestone] went. */
internal enum class Went { WORKED, BROKE, AHEAD }

/** One named step under a [CarLink]: a check where it worked and a cross where it broke, so the color only underlines it. [said] is for a screen reader. */
@Composable
internal fun Milestone(name: String, went: Went, said: String) {
    val p = LocalPalette.current
    val mark = when (went) {
        Went.WORKED -> R.drawable.ic_check to p.accent
        Went.BROKE -> R.drawable.ic_close to p.warning
        Went.AHEAD -> null
    }
    Row(Modifier.clearAndSetSemantics { contentDescription = said }, Arrangement.spacedBy(Dash.space1), Alignment.CenterVertically) {
        mark?.let { (icon, ink) -> Icon(painterResource(icon), contentDescription = null, Modifier.size(18.dp), ink.toColor()) }
        val ink = if (went == Went.WORKED) p.onSurface else if (went == Went.BROKE) p.warning else p.onSurfaceMuted
        Text(name, color = ink.toColor(), style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * The phone and the car's display, and the line between them: [done] from 0 (only dashes) to 1 (one solid line). [there]: there is a car
 * to draw in ink. [broken]: it came as far as [done] and stopped there, which a cross says too.
 */
@Composable
internal fun CarLink(done: Float, there: Boolean, modifier: Modifier = Modifier, broken: Boolean = false) {
    val p = LocalPalette.current
    val ink = p.onSurface.toColor()
    val car = (if (there) p.onSurface else p.control).toColor()
    Row(modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
        Box(Modifier.size(38.dp, 70.dp).border(3.dp, ink, RoundedCornerShape(10.dp)).padding(8.dp), Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(ink))
        }
        Spacer(Modifier.width(Dash.space3))
        if (broken) Row(Modifier.weight(1f, fill = false).widthIn(max = 150.dp), Arrangement.spacedBy(Dash.space2), Alignment.CenterVertically) {
            if (done > 0f) RoadLine(1f, Modifier.weight(done))
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(10.dp)).background(p.warning.toColor()), Alignment.Center) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = null, Modifier.size(20.dp), p.surface.toColor())
            }
            if (done < 1f) RoadLine(0f, Modifier.weight(1f - done))
        } else RoadLine(done, Modifier.weight(1f, fill = false).widthIn(max = 150.dp), if (there) ink else p.lane.toColor())
        Spacer(Modifier.width(Dash.space3))
        Row(Modifier.size(128.dp, 70.dp).border(3.dp, car, RoundedCornerShape(11.dp)).padding(7.dp), Arrangement.spacedBy(4.dp)) {
            Box(Modifier.width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(car))
            val window = if (done >= 1f) p.signal else if (there) p.surfaceRaised else p.sunk
            repeat(2) { Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(window.toColor())) }
        }
    }
}
