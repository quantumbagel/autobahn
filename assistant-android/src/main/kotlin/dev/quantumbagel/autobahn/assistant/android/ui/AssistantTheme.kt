// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The assistant UI reads only `MaterialTheme.colorScheme` and typography, so inside the app's `AutobahnTheme` it
 * follows the app's day, night or high-contrast palette and accent exactly. For a host without that theme,
 * [AssistantTheme] supplies the same token values.
 */
enum class AssistantAppearance { DAY, NIGHT, HIGH_CONTRAST }

object AssistantSchemes {
    /** For a host that gives no accent: it can be read as text on every ground of [of] (4.5:1). */
    fun accent(appearance: AssistantAppearance): Color =
        if (appearance == AssistantAppearance.DAY) Color(0xFF2A5FD2) else Color(0xFF6C9BFF)

    fun onAccent(appearance: AssistantAppearance): Color =
        if (appearance == AssistantAppearance.DAY) Color.White else Color.Black

    // Outline is the edge of a text field, so it is seen on every ground (3:1); nothing here draws hairlines in it.
    fun of(appearance: AssistantAppearance, accent: Color, onAccent: Color): ColorScheme = when (appearance) {
        AssistantAppearance.DAY -> lightColorScheme(
            primary = accent, onPrimary = onAccent, secondary = accent, onSecondary = onAccent,
            background = Color(0xFFF2F3F5), onBackground = Color(0xFF111418),
            surface = Color(0xFFFFFFFF), onSurface = Color(0xFF111418),
            surfaceVariant = Color(0xFFE6E8EC), onSurfaceVariant = Color(0xFF4A5260),
            outline = Color(0xFF747981), error = Color(0xFF9A4A00),
        )

        AssistantAppearance.NIGHT -> darkColorScheme(
            primary = accent, onPrimary = onAccent, secondary = accent, onSecondary = onAccent,
            background = Color(0xFF0A0C0F), onBackground = Color(0xFFE8EAED),
            surface = Color(0xFF171A1F), onSurface = Color(0xFFE8EAED),
            surfaceVariant = Color(0xFF242830), onSurfaceVariant = Color(0xFFA9B0BB),
            outline = Color(0xFF757C86), error = Color(0xFFFFB86B),
        )

        AssistantAppearance.HIGH_CONTRAST -> darkColorScheme(
            primary = accent, onPrimary = onAccent, secondary = accent, onSecondary = onAccent,
            background = Color(0xFF000000), onBackground = Color(0xFFFFFFFF),
            surface = Color(0xFF000000), onSurface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFF1C1C1C), onSurfaceVariant = Color(0xFFE6E6E6),
            outline = Color(0xFFFFFFFF), error = Color(0xFFFFD54F),
        )
    }
}

@Composable
fun AssistantTheme(
    appearance: AssistantAppearance,
    accent: Color = AssistantSchemes.accent(appearance),
    onAccent: Color = AssistantSchemes.onAccent(appearance),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = AssistantSchemes.of(appearance, accent, onAccent),
        // The app's three corner sizes (docs/DESIGN.md): 14 dp rows and buttons, 20 dp sheets.
        shapes = Shapes(
            small = RoundedCornerShape(CONTROL_CORNER),
            medium = RoundedCornerShape(CONTROL_CORNER),
            large = RoundedCornerShape(SHEET_CORNER),
            extraLarge = RoundedCornerShape(SHEET_CORNER),
        ),
        content = content,
    )
}

/** The numbers of docs/DESIGN.md, which this module cannot read from `:app`. */
internal val CONTROL_CORNER = 14.dp
internal val SHEET_CORNER = 20.dp

/** With large text a name takes a second line instead of being cut off, as on the app's own pages. */
@Composable
internal fun labelLines(): Int = labelLines(LocalDensity.current.fontScale)

internal fun labelLines(fontScale: Float): Int = if (fontScale > 1.3f) 2 else 1

/** The least size of a control on a phone page and on the car display. */
internal val PHONE_TARGET = 56.dp
internal val CAR_TARGET = 76.dp

private val Row14 = RoundedCornerShape(CONTROL_CORNER)

/** A flat raised block, as the app's rows: one tone, no border. A warning is said by its text, not by a frame. */
@Composable
internal fun Block(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .clip(Row14)
            .background(c.surfaceVariant)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
internal fun Title(text: String, modifier: Modifier = Modifier) =
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
    )

@Composable
internal fun BodyText(
    text: String,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
    warning: Boolean = false,
) = Text(
    text,
    modifier = modifier,
    style = MaterialTheme.typography.bodyMedium,
    color = when {
        warning -> MaterialTheme.colorScheme.error
        muted -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    },
)

/**
 * A labelled button with an optional icon, at least [minHeight] dp tall: [primary] is filled with the accent (one per
 * screen), anything else is in the raised tone. Not Material's own button, which has no ring for the knob and keys, only a paler tone.
 */
@Composable
internal fun BigButton(
    label: String,
    icon: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    minHeight: Int = 56,
    padding: Dp = 16.dp,
    description: String? = null,
    enabled: Boolean = true,
    /** It stands on a raised row, whose color it would otherwise have. */
    onCard: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val (container, content) = when {
        !enabled -> c.surfaceVariant.copy(alpha = 0.5f) to c.onSurfaceVariant
        primary -> c.primary to c.onPrimary
        else -> (if (onCard) c.surface else c.surfaceVariant) to c.onSurface
    }
    Row(
        modifier
            .heightIn(min = minHeight.dp)
            .clip(Row14)
            .background(container)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = padding, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp), tint = content)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            label,
            style = if (minHeight >= 76) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
            color = content,
            textAlign = TextAlign.Center,
            maxLines = labelLines(),
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * An icon-only button: a full-size target ([size], 56 dp by default) and a content description. [onClickLabel] says
 * what a press does when the description alone does not ("Close", and it keeps the conversation). [filled] is the accent,
 * for a microphone that is open.
 */
@Composable
internal fun IconButtonLabelled(
    icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = PHONE_TARGET,
    onClickLabel: String? = null,
    filled: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .then(if (filled) Modifier.background(c.primary) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon), contentDescription = null,
            tint = if (filled) c.onPrimary else if (enabled) c.onSurface else c.onSurfaceVariant,
            modifier = Modifier.size(if (size >= CAR_TARGET) 32.dp else 24.dp),
        )
    }
}
