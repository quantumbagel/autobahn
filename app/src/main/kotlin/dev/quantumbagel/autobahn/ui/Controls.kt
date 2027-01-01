// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LARGE_TEXT_FROM
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/** Whether what is drawn here stands on paper (a window, a sheet, a group of rows) or on the field of a page. */
val LocalOnPaper = staticCompositionLocalOf { true }

/** The tone of a quiet control: one step off what it stands on. */
@Composable
internal fun controlTone(): Color = LocalPalette.current.let { if (LocalOnPaper.current) it.surfaceRaised else it.surface }.toColor()

/** In high contrast tones are too close to tell apart, so what has a tone elsewhere has an edge there. */
@Composable
internal fun Modifier.edged(shape: Shape): Modifier =
    if (LocalPalette.current.appearance == Appearance.HIGH_CONTRAST) border(1.5.dp, LocalPalette.current.outline.toColor(), shape) else this

/** One sheet of paper on the field of a page, for what belongs together and isn't only rows. */
@Composable
internal fun Paper(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    CompositionLocalProvider(LocalOnPaper provides true) {
        Column(modifier.fillMaxWidth().clip(Dash.group).background(p.surface.toColor()).edged(Dash.group), content = content)
    }
}

/** A button gives a little under the finger. */
@Composable
internal fun Modifier.givesUnder(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(0.7f, 900f), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** On or off. It only shows it: the row around it is the switch. The place and the tone of the knob say it, the green only underlines it. */
@Composable
internal fun Toggle(checked: Boolean, enabled: Boolean = true) {
    val p = LocalPalette.current
    val track by animateColorAsState((if (!enabled) p.sunk else if (checked) p.signal else p.control).toColor(), label = "track")
    val knob by animateColorAsState((if (!enabled) p.onSurfaceMuted else if (checked) p.onSignal else p.surface).toColor(), label = "knob")
    val at by animateDpAsState(if (checked) 26.dp else 4.dp, spring(0.8f, 700f), label = "at")
    Box(Modifier.size(54.dp, 32.dp).clip(RoundedCornerShape(10.dp)).background(track)) {
        Box(Modifier.offset(at, 4.dp).size(24.dp).clip(RoundedCornerShape(7.dp)).background(knob))
    }
}

/**
 * A text field: its label stays inside, above what is typed, and [note] (or what is wrong with it) is below the frame.
 */
@Composable
internal fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    error: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    suffix: String? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val edge = (if (error) p.warning else if (focused) p.accent else p.control).toColor()
    val quiet = p.onSurfaceMuted.toColor()
    Column(modifier) {
        TextField(
            value, onValueChange, Modifier.fillMaxWidth().border(if (focused || error) 2.5.dp else 1.5.dp, edge, Dash.control),
            enabled = enabled, readOnly = readOnly, textStyle = textStyle, label = { Text(label) }, suffix = suffix?.let { { Text(it) } }, trailingIcon = trailing, isError = error,
            visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            singleLine = singleLine, minLines = minLines, maxLines = maxLines, interactionSource = source, shape = Dash.control,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = p.surface.toColor(), unfocusedContainerColor = p.surface.toColor(),
                disabledContainerColor = p.surface.toColor(), errorContainerColor = p.surface.toColor(),
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                focusedLabelColor = quiet, unfocusedLabelColor = quiet,
            ),
        )
        if (note != null) Text(
            note, Modifier.padding(start = Dash.space1, top = Dash.space1), style = MaterialTheme.typography.bodyMedium,
            color = if (error) p.warning.toColor() else quiet,
        )
    }
}

/**
 * A question over the page, with two real buttons side by side: [dismiss] changes nothing, and so does Back or a press beside it, unless
 * [onAway] says otherwise. [deletes]: [confirm] can't be taken back.
 */
@Composable
internal fun Question(
    title: String,
    confirm: String,
    dismiss: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onAway: () -> Unit = onDismiss,
    deletes: Boolean = false,
    body: @Composable ColumnScope.() -> Unit,
) = Dialog(onAway) {
    val p = LocalPalette.current
    CompositionLocalProvider(LocalOnPaper provides true) { Column(
        Modifier.widthIn(max = 440.dp).fillMaxWidth().clip(Dash.panel).background(p.surface.toColor()).edged(Dash.panel)
            .semantics { paneTitle = title }.padding(start = 20.dp, end = 20.dp, top = Dash.space6, bottom = 20.dp),
    ) {
        Text(title, Modifier.semantics { heading() }, p.onSurface.toColor(), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
        Spacer(Modifier.height(Dash.space2))
        // The buttons stay in sight, however long the words or large the letters are.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(Dash.space2), content = body)
        Spacer(Modifier.height(20.dp))
        val yes: @Composable (Modifier) -> Unit =
            { if (deletes) DeleteButton(confirm, onConfirm, it) else PrimaryButton(confirm, onConfirm, it) }
        if (LocalDensity.current.fontScale >= LARGE_TEXT_FROM) Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            yes(Modifier.fillMaxWidth())
            SecondaryButton(dismiss, onDismiss, Modifier.fillMaxWidth())
        } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton(dismiss, onDismiss, Modifier.weight(1f))
            yes(Modifier.weight(1f))
        }
    } }
}

/** A [Question] that is explained in a sentence. */
@Composable
internal fun Question(
    title: String,
    text: String,
    confirm: String,
    dismiss: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onAway: () -> Unit = onDismiss,
    deletes: Boolean = false,
) = Question(title, confirm, dismiss, onConfirm, onDismiss, onAway, deletes) { QuestionText(text) }

@Composable
internal fun QuestionText(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = LocalPalette.current.onSurfaceMuted.toColor())
