// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// The numbers and roles of docs/DESIGN.md, which this module cannot read from `:app`.

internal val BUTTON = RoundedCornerShape(12.dp)
internal val GROUP = RoundedCornerShape(16.dp)

/** High contrast is the one look whose quiet edges are white: what has a tone elsewhere has an edge there. */
@Composable
internal fun Modifier.edged(shape: Shape): Modifier =
    if (MaterialTheme.colorScheme.outlineVariant == Color.White) border(1.5.dp, Color.White, shape) else this

/** The app's button: [primary] is the one way forward, in the green of the sign. */
@Composable
internal fun PageButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, ground: Color = MaterialTheme.colorScheme.surface,
) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier.heightIn(min = 56.dp).clip(BUTTON).background(if (primary) c.primaryContainer else ground)
            .then(if (primary) Modifier else Modifier.edged(BUTTON)).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        Alignment.Center,
    ) { Text(text, color = if (primary) c.onPrimaryContainer else c.onSurface, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }
}
