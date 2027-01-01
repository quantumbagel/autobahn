// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The assistant UI reads only `MaterialTheme.colorScheme` and typography, so it follows the app's palette and accent.

/** The number of docs/DESIGN.md, which this module cannot read from `:app`. */
internal val CONTROL_CORNER = 12.dp
internal val GROUP_CORNER = 16.dp

/** Whether this stands on paper (Talk, a group of rows) or on the field of a settings page: a quiet button is one step off either. */
internal val LocalPaper = staticCompositionLocalOf { true }

/** With large text a name takes a second line instead of being cut off, as on the app's own pages. */
@Composable
internal fun labelLines(): Int = labelLines(LocalDensity.current.fontScale)

internal fun labelLines(fontScale: Float): Int = if (fontScale > 1.3f) 2 else 1

/** The least size of a control on a phone page and on the car display. */
internal val PHONE_TARGET = 56.dp
internal val CAR_TARGET = 76.dp

private val ButtonShape = RoundedCornerShape(CONTROL_CORNER)

/** High contrast is the one look whose quiet edges are white. Tones are too close there, so what has a tone elsewhere has an edge. */
@Composable
internal fun Modifier.edged(shape: Shape): Modifier =
    if (MaterialTheme.colorScheme.outlineVariant == Color.White) border(1.5.dp, Color.White, shape) else this

/** As the app's own fields: a frame, with the label inside above what is typed. */
@Composable
internal fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    error: Boolean = false,
    readOnly: Boolean = false,
    secret: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val c = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(modifier) {
        TextField(
            value, onValueChange,
            Modifier.fillMaxWidth().border(
                if (focused || error) 2.5.dp else 1.5.dp, if (error) c.error else if (focused) c.primary else c.outline, ButtonShape,
            ),
            readOnly = readOnly, textStyle = MaterialTheme.typography.bodyLarge, label = { Text(label) }, isError = error,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = keyboardOptions, singleLine = true, interactionSource = source, shape = ButtonShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = c.surface, unfocusedContainerColor = c.surface, errorContainerColor = c.surface,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                focusedLabelColor = c.onSurfaceVariant, unfocusedLabelColor = c.onSurfaceVariant,
            ),
        )
        if (note != null) Text(
            note, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.bodyMedium,
            color = if (error) c.error else c.onSurfaceVariant,
        )
    }
}

/** On or off, for a row that is the switch. */
@Composable
internal fun Toggle(checked: Boolean, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    val track by animateColorAsState(if (!enabled) c.surfaceDim else if (checked) c.primaryContainer else c.outline, label = "track")
    val knob by animateColorAsState(if (!enabled) c.onSurfaceVariant else if (checked) c.onPrimaryContainer else c.surface, label = "knob")
    val at by animateDpAsState(if (checked) 26.dp else 4.dp, spring(0.8f, 700f), label = "at")
    Box(Modifier.size(54.dp, 32.dp).clip(RoundedCornerShape(10.dp)).background(track)) {
        Box(Modifier.offset(at, 4.dp).size(24.dp).clip(RoundedCornerShape(7.dp)).background(knob))
    }
}

/** A flat block, one tone off what it stands on. A warning is said by its text, not by a frame. */
@Composable
internal fun Block(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(GROUP_CORNER))
            .background(if (LocalPaper.current) c.surfaceVariant else c.surface).edged(RoundedCornerShape(GROUP_CORNER))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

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
 * A labelled button, at least [minHeight] dp tall: [primary] is in the green of the sign (one per screen), [deletes] can't be taken back, and
 * anything else is one step off what it stands on.
 */
@Composable
internal fun BigButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    deletes: Boolean = false,
    minHeight: Int = 56,
    padding: Dp = 16.dp,
    description: String? = null,
    enabled: Boolean = true,
) {
    val c = MaterialTheme.colorScheme
    val (container, content) = when {
        !enabled -> c.surfaceDim to c.onSurfaceVariant
        primary -> c.primaryContainer to c.onPrimaryContainer
        deletes -> c.errorContainer to c.onErrorContainer
        else -> (if (LocalPaper.current) c.surfaceVariant else c.surface) to c.onSurface
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(0.7f, 900f), label = "press")
    Row(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .heightIn(min = minHeight.dp)
            .clip(ButtonShape)
            .background(container)
            .then(if (enabled && (primary || deletes)) Modifier else Modifier.edged(ButtonShape))
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = padding, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = if (minHeight >= 76) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.labelLarge,
            color = content,
            textAlign = TextAlign.Center,
            maxLines = labelLines(),
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * An icon-only button: a full-size target ([size], 56 dp by default) and a content description. [onClickLabel] says
 * what a press does when the description alone does not ("Close", and it keeps the conversation). [filled] is ink,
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
            .clip(ButtonShape)
            .then(if (filled) Modifier.background(c.inverseSurface) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon), contentDescription = null,
            tint = if (filled) c.inverseOnSurface else if (enabled) c.onSurface else c.onSurfaceVariant,
            modifier = Modifier.size(if (size >= CAR_TARGET) 32.dp else 24.dp),
        )
    }
}
