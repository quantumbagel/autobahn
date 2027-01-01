// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.givesUnder

/** A few choices that can be shown: a small picture of each with its name under it, and a ring around the chosen one. */
@Composable
internal fun PictureChoices(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, picture: @Composable BoxScope.(Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        // With large letters two beside each other, so that no name breaks inside a word.
        val columns = if (maxWidth / labels.size >= CELL * LocalDensity.current.fontScale.coerceAtLeast(1f)) labels.size else 2
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            labels.indices.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { i -> PictureChoice(labels[i], i == selected, { onSelect(i) }, Modifier.weight(1f)) { picture(i) } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PictureChoice(label: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier, picture: @Composable BoxScope.() -> Unit) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    Column(
        modifier.givesUnder(source).clip(Dash.group).selectable(chosen, source, LocalIndication.current, role = Role.RadioButton, onClick = onClick)
            .padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The ring has its room before, so nothing moves when it comes.
        Box(
            Modifier.fillMaxWidth().then(if (chosen) Modifier.border(3.dp, p.onSurface.toColor(), RoundedCornerShape(17.dp)) else Modifier).padding(6.dp)
                .height(80.dp).clip(FRAME).border(1.5.dp, p.lane.toColor(), FRAME),
            Alignment.Center, content = picture,
        )
        Text(
            label, Modifier.padding(top = 2.dp, bottom = Dash.space1), (if (chosen) p.onSurface else p.onSurfaceMuted).toColor(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = if (chosen) FontWeight.Bold else FontWeight.SemiBold),
        )
    }
}

private val FRAME = RoundedCornerShape(11.dp)

/** The least width of a choice: two words under each other at Android's usual size. */
private val CELL = 76.dp

/** Home in small: two windows on the field and the edge at [dock], by day, by night, or half of each where [appearance] is null. */
@Composable
internal fun HomePicture(appearance: Appearance?, dock: DockPosition = DockPosition.BOTTOM) {
    Canvas(Modifier.fillMaxSize()) {
        home(ThemeResolver.palette(appearance ?: Appearance.DAY), dock)
        if (appearance != null) return@Canvas
        val night = Path().apply {
            moveTo(size.width, 0f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        clipPath(night) { home(ThemeResolver.palette(Appearance.NIGHT), dock) }
    }
}

private fun DrawScope.home(p: Palette, dock: DockPosition) {
    drawRect(p.background.toColor())
    val m = 7.dp.toPx()
    val gap = 4.dp.toPx()
    val edge = 12.dp.toPx()
    fun window(x: Float, y: Float, w: Float, h: Float) {
        val round = CornerRadius(4.dp.toPx())
        drawRoundRect((if (p.appearance == Appearance.NIGHT) p.surfaceRaised else p.surface).toColor(), Offset(x, y), Size(w, h), round)
        if (p.appearance == Appearance.HIGH_CONTRAST) drawRoundRect(p.outline.toColor(), Offset(x, y), Size(w, h), round, Stroke(1.5.dp.toPx()))
    }
    fun mark(x: Float, y: Float, w: Float) = drawRoundRect(p.onSurface.toColor(), Offset(x, y), Size(w, 5.dp.toPx()), CornerRadius(2.dp.toPx()))
    val dot = 5.dp.toPx()
    val clock = 11.dp.toPx()
    if (dock == DockPosition.BOTTOM) {
        val high = (size.height - m - edge - gap - m / 2) / 2
        window(m, m, size.width - 2 * m, high)
        window(m, m + high + gap, size.width - 2 * m, high)
        mark(m, size.height - m / 2 - dot, clock)
        mark(size.width - m - dot, size.height - m / 2 - dot, dot)
    } else {
        val left = if (dock == DockPosition.START) m / 2 + edge + gap else m
        val wide = (size.width - m / 2 - edge - gap - m - gap) / 2
        window(left, m, wide, size.height - 2 * m)
        window(left + wide + gap, m, wide, size.height - 2 * m)
        val at = if (dock == DockPosition.START) m / 2 else size.width - m / 2 - clock
        mark(at, m + 2.dp.toPx(), clock)
        mark(at + (clock - dot) / 2, size.height - m - 2 * dot - 4.dp.toPx(), dot)
        mark(at + (clock - dot) / 2, size.height - m - dot, dot)
    }
}

/** Two letters as large as [scale] makes them beside the others, whatever Android's own size is. */
@Composable
internal fun LettersPicture(scale: Double) {
    val p = LocalPalette.current
    val fixed = Density(LocalDensity.current.density, 1f)
    Box(Modifier.fillMaxSize().background(p.surface.toColor()), Alignment.Center) {
        CompositionLocalProvider(LocalDensity provides fixed) {
            Text("Aa", color = p.onSurface.toColor(), style = MaterialTheme.typography.titleLarge.copy(fontSize = (22 * scale * scale).sp, fontWeight = FontWeight.Bold))
        }
    }
}
