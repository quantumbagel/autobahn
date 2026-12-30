// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/**
 * An icon, a name and one plain sentence, centred: for every window that cannot show its content. In a short window the
 * title gets smaller and the sentence keeps at least its first line, because that is where the next step is.
 */
@Composable
internal fun ExplainedPane(title: String, body: String, @DrawableRes icon: Int) {
    val palette = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale
        val padding = if (minOf(maxWidth, maxHeight) < 180.dp) Dash.space3 else Dash.space6
        val room = (maxHeight - padding * 2).value
        val large = room >= 8f + (56f + 2 * 26f) * scale
        val gap = if (large) 8f else 4f
        val left = room - gap - (if (large) 56f else 48f) * scale
        Column(
            Modifier.padding(padding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap.dp),
        ) {
            if (room >= 44f + 142f * scale) {
                Icon(painterResource(icon), contentDescription = null, tint = palette.onSurfaceMuted.toColor(), modifier = Modifier.size(36.dp))
            }
            Text(
                title,
                style = MaterialTheme.typography.run { if (large) titleLarge else titleMedium },
                color = palette.onSurface.toColor(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                body,
                style = MaterialTheme.typography.run { if (large) bodyLarge else bodyMedium },
                color = palette.onSurfaceMuted.toColor(),
                textAlign = TextAlign.Center,
                maxLines = (left / ((if (large) 26f else 22f) * scale)).toInt().coerceIn(1, 3),
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
