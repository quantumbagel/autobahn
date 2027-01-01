// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import kotlin.math.pow
import kotlin.math.roundToInt

// The road line of the app's own pages (docs/DESIGN.md), which this module cannot read from `:app`: dashes are what is still ahead and green is
// what is done. It moves when something has happened and never to pass the time.

/** From side to side, [done] of it green. All of it is one solid line. */
@Composable
internal fun RoadLine(done: Float, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val at by animateFloatAsState(done.coerceIn(0f, 1f), tween(320), label = "road")
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val round = CornerRadius(size.height / 2)
        if (at >= 1f) return@Canvas drawRoundRect(c.primaryContainer, cornerRadius = round)
        val gap = 11.dp.toPx()
        val count = ((size.width + gap) / 27.dp.toPx()).roundToInt().coerceAtLeast(1)
        val step = (size.width + gap) / count
        repeat(count) {
            drawRoundRect(if ((it + 0.5f) / count <= at) c.primaryContainer else c.inversePrimary, Offset(it * step, 0f), Size(step - gap, size.height), round)
        }
    }
}

/**
 * How far the line is for what the microphone has heard: a good piece for the first word and less for each one after it, so it never runs out while
 * somebody speaks. Only words that can no longer change make it whole.
 */
internal fun heardSoFar(words: String?, settled: Boolean): Float {
    val count = words?.trim()?.split(Regex("\\s+"))?.count { it.isNotEmpty() } ?: 0
    return if (count == 0) 0f else if (settled) 1f else 1f - 0.84f.pow(count)
}

/** The room between two things on a settings page. */
private val BETWEEN = 12.dp

/** How far along a [Stop] is. */
internal enum class StopState { DONE, NOW, LATER }

/**
 * One step of a setup: its number on the line, or a check once it is done, and what belongs to it. The line goes on to the
 * next, across the room between the two on a page ([BETWEEN]), unless it is the [last].
 */
@Composable
internal fun Stop(number: Int, title: String, state: StopState, last: Boolean = false, content: @Composable ColumnScope.() -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    val done by animateFloatAsState(if (state == StopState.DONE) 1f else 0f, tween(320), label = "stop")
    Row(
        Modifier.fillMaxWidth().then(
            if (last) Modifier else Modifier.drawBehind {
                val from = 38.dp.toPx()
                val to = size.height + (BETWEEN - 4.dp).toPx()
                if (to <= from) return@drawBehind
                val wide = 5.dp.toPx()
                val x = 17.dp.toPx() - wide / 2
                val dash = 12.dp.toPx()
                var y = from
                while (y < to) {
                    drawRoundRect(c.inversePrimary, Offset(x, y), Size(wide, minOf(dash, to - y)), CornerRadius(wide / 2))
                    y += 20.dp.toPx()
                }
                if (done > 0f) drawRoundRect(c.primaryContainer, Offset(x, from), Size(wide, (to - from) * done), CornerRadius(wide / 2))
            },
        ),
    ) {
        val shape = RoundedCornerShape(11.dp)
        val later = state == StopState.LATER
        Box(
            Modifier.size(34.dp).clip(shape)
                .background(if (later) c.background else if (state == StopState.DONE) c.primaryContainer else c.onSurface)
                .then(if (later) Modifier.border(2.5.dp, c.inversePrimary, shape) else Modifier),
            Alignment.Center,
        ) {
            if (state == StopState.DONE) Icon(painterResource(R.drawable.assistant_ic_check), contentDescription = null, Modifier.size(20.dp), c.onPrimaryContainer)
            else Text(number.toString(), color = if (later) c.onSurfaceVariant else c.surface, style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else 4.dp), Arrangement.spacedBy(8.dp)) {
            Box(Modifier.heightIn(min = 34.dp), Alignment.CenterStart) {
                Text(
                    title, Modifier.semantics { heading() }, if (later) c.onSurfaceVariant else c.onSurface, style = MaterialTheme.typography.titleMedium,
                )
            }
            content()
        }
    }
}
