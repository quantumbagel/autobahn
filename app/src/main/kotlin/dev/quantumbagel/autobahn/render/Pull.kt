// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/** An inward pull previews the same placement as opening the app by name. */
@Stable
internal class Pull(
    glides: Glides, val plan: FarPlan, val content: PaneContent.App, val id: PaneId, val edit: EditIntent, val long: Double,
) {
    val by = Glide(glides, 0.0)
    var held by mutableStateOf(true)
    /** Where its window is now. */
    val rect: RectDp get() = plan.at(minOf(0.0, by.value - long), 0.0, maxOf(long, by.value), plan.cross)

    fun drag(to: Double) = by.set(to.coerceIn(0.0, plan.long - 8))

    /** Speed can help a short flick open the window. It never changes the destination. */
    fun drop(speed: Double): Boolean = by.value + Arranger.projected(speed) * 0.5 >= long / 2
}

/** The window that comes, until it is one, and what letting go would do. */
@Composable
internal fun PulledWindow(pull: Pull, images: DashboardImages, hint: String?) {
    val palette = LocalPalette.current
    val c = pull.plan.content
    val paper = palette.surface.toColor()
    val field = palette.background.toColor()
    Box(
        Modifier.layoutId(c).clearAndSetSemantics { }.drawBehind {
            val r = pull.rect
            val gap = 8.dp.toPx()
            val at = Offset(((r.x - c.x) * density).toFloat(), ((r.y - c.y) * density).toFloat())
            val size = Size((r.width * density).toFloat(), (r.height * density).toFloat())
            if (pull.by.value < 0.5) return@drawBehind
            // The ground makes way as for any window.
            drawRect(field, Offset(at.x - if (pull.plan.upright) gap else 0f, at.y - if (pull.plan.upright) 0f else gap), if (pull.plan.upright) Size(size.width + 2 * gap, size.height) else Size(size.width, size.height + 2 * gap))
            drawRoundRect(paper, at, size, CornerRadius(WINDOW_CORNER.toPx()))
        },
    ) {
        Column(
            Modifier.graphicsLayer {
                val r = pull.rect
                translationX = ((r.x - c.x + r.width / 2) * density).toFloat() - size.width / 2
                translationY = ((r.y - c.y + r.height / 2) * density).toFloat() - size.height / 2
                alpha = (pull.by.value / (pull.long * 0.4)).coerceIn(0.0, 1.0).toFloat()
            },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ContentIcon(pull.content, images, 72.dp)
            Text(nameOf(pull.content), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = palette.onSurface.toColor())
        }
        if (pull.held && hint != null) Text(
            hint,
            Modifier.graphicsLayer {
                val r = pull.rect
                translationX = ((maxOf(0.0, r.x - c.x) + 12) * density).toFloat()
                translationY = ((minOf(c.height, r.bottom - c.y) - 12) * density).toFloat() - size.height
                alpha = ((pull.by.value / pull.long - 0.4) / 0.2).coerceIn(0.0, 1.0).toFloat()
            }.clip(RoundedCornerShape(14.dp)).background(field).padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = palette.onSurface.toColor(), maxLines = 1,
        )
    }
}

/** A window that a line brings back, until the app itself is there: how it looked last, or which app it is. */
@Composable
internal fun ComingWindow(id: PaneId, app: PaneContent?, desk: Desk, content: RectDp, last: Pictures.Picture?, images: DashboardImages) {
    val palette = LocalPalette.current
    val paper = palette.surface.toColor()
    val field = palette.background.toColor()
    Box(
        Modifier.layoutId(content).clearAndSetSemantics { }.clipToBounds().drawBehind {
            val r = desk.pose(id) ?: return@drawBehind
            if (r.width < 1 || r.height < 1) return@drawBehind
            val at = Rect(Offset(((r.x - content.x) * density).toFloat(), ((r.y - content.y) * density).toFloat()), Size((r.width * density).toFloat(), (r.height * density).toFloat()))
            picture(at, last, paper)
            val shade = desk.shade(id)
            if (shade > 0.004f) drawRect(field.copy(alpha = shade), at.topLeft, at.size)
        },
    ) {
        if (last == null && app != null) Column(
            Modifier.graphicsLayer {
                val r = desk.pose(id) ?: return@graphicsLayer
                translationX = ((r.x - content.x + r.width / 2) * density).toFloat() - size.width / 2
                translationY = ((r.y - content.y + r.height / 2) * density).toFloat() - size.height / 2
            },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ContentIcon(app, images, 72.dp)
            Text(nameOf(app), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = palette.onSurface.toColor())
        }
    }
}
