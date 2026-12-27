// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.theme.AccentChoice
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body

/** From this window width on, settings show the list beside the page instead of one after the other. */
val SETTINGS_TWO_PANE_FROM: Dp = 840.dp

/** The width of the list column in the two-column settings. */
internal val SETTINGS_LIST_WIDTH: Dp = 300.dp

/**
 * Whether settings show two columns (the list beside the page) in this window. The activity's Back and the settings
 * screen both ask this, so they always agree on what the list level is.
 */
@Composable
fun settingsTwoPane(): Boolean {
    val width = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { width.toDp() } >= SETTINGS_TWO_PANE_FROM
}

/** The chevron at the end of a row that opens a page. */
@Composable
internal fun OpensPage() {
    Icon(
        painterResource(R.drawable.ic_chevron_right),
        contentDescription = null,
        tint = LocalPalette.current.onSurfaceMuted.toColor(),
        modifier = Modifier.size(24.dp),
    )
}

/** The chevron at the end of a row that opens something below it: down while [open]. */
@Composable
internal fun ExpandMark(open: Boolean) {
    Icon(
        painterResource(R.drawable.ic_chevron_right),
        contentDescription = stringResource(if (open) R.string.row_open else R.string.row_closed),
        tint = LocalPalette.current.onSurfaceMuted.toColor(),
        modifier = Modifier.size(24.dp).rotate(if (open) 90f else 0f),
    )
}

/** A state in a word at the end of a row: plain muted text, never a badge. */
@Composable
internal fun RowState(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = LocalPalette.current.onSurfaceMuted.toColor(),
        maxLines = labelLines(),
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Labelled steps in one row (text size, icon size): the chosen step is filled with the accent, the others sit in the
 * raised tone. Each step is a full-height target.
 */
@Composable
internal fun StepRow(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
        labels.forEachIndexed { i, label ->
            val chosen = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = Dash.TARGET)
                    .clip(Dash.control)
                    .background((if (chosen) palette.accent else palette.surfaceRaised).toColor())
                    .selectable(selected = chosen, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = Dash.space2, vertical = Dash.space3),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = (if (chosen) palette.onAccent else palette.onSurface).toColor(),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * [StepRow]s for any number of labels, up to four in a row: whole targets wrap instead of shrinking below [minimum] times
 * the font size.
 */
@Composable
internal fun StepGrid(labels: List<String>, selected: Int, minimum: Dp, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val cell = minimum * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val room = maxWidth
        fun fits(columns: Int) = room >= cell * columns + Dash.space2 * (columns - 1)
        val most = labels.size.coerceIn(1, 4)
        val columns = if (fits(most)) most else if (fits(2)) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            labels.chunked(columns).forEachIndexed { i, row ->
                val start = i * columns
                StepRow(row, selected - start) { onSelect(start + it) }
            }
        }
    }
}

/** One accent colour: a 56 dp target, named for screen readers, ringed when chosen. */
@Composable
internal fun Swatch(accent: AccentChoice, name: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val color = ThemeResolver.parseHex(accent.hex)?.toColor() ?: Color.Gray

    Box(
        Modifier
            .size(Dash.TARGET)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name }
            .then(if (selected) Modifier.border(3.dp, palette.onSurface.toColor(), CircleShape) else Modifier)
            .padding(Dash.space2)
            .clip(CircleShape)
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = if (color.luminance() > 0.5f) Color.Black else Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * One fact: a short title and one sentence. [more] is longer detail behind one "Details" step, for a fact that does
 * not fit in a sentence.
 */
@Composable
internal fun Fact(title: String, text: String, more: String? = null) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dash.space1)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = palette.onSurface.toColor())
        Body(text, muted = true)
        if (more != null) DetailsStep(more)
    }
}

/**
 * Longer or technical detail, one tap away. Closed at first; [label] says what opens.
 */
@Composable
internal fun DetailsStep(
    text: String,
    label: String = stringResource(R.string.settings_details),
    openLabel: String = stringResource(R.string.settings_hide_details),
) {
    val palette = LocalPalette.current
    var open by rememberSaveable(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .heightIn(min = Dash.TARGET)
                .clip(Dash.control)
                .clickable(role = Role.Button) { open = !open }
                .padding(end = Dash.space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = palette.onSurfaceMuted.toColor(),
                modifier = Modifier.size(24.dp).rotate(if (open) 90f else 0f),
            )
            Spacer(Modifier.width(Dash.space2))
            Text(
                if (open) openLabel else label,
                style = MaterialTheme.typography.titleSmall,
                color = palette.onSurface.toColor(),
            )
        }
        if (open) Body(text, modifier = Modifier.padding(start = Dash.space8), muted = true)
    }
}
