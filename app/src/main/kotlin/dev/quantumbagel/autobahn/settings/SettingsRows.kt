// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.LocalOnPaper
import dev.quantumbagel.autobahn.ui.Toggle
import dev.quantumbagel.autobahn.ui.edged

/** From this font scale on, a value goes under its title: side by side neither keeps a whole word. */
private const val STACK_VALUES_FROM = 1.3f

/** The most a value takes beside its title; a long layout name ends in an ellipsis before the title wraps badly. */
private val VALUE_MAX_WIDTH = 168.dp

/** Where a group's words begin: after the margin, and after the icon where its rows have one. */
internal val PLAIN_ROWS = Dash.space4
internal val ICON_ROWS = Dash.space4 + 24.dp + Dash.space3
internal val FROM_TO_ROWS = Dash.space4 + 74.dp + Dash.space3

/** The least height of a row. */
private val ROW = 58.dp

/**
 * Rows that belong together, on one sheet of paper. Only rows from this file go inside: each paints its own ground, and a hairline shows
 * through the gaps between them, from where the words begin ([inset]).
 */
@Composable
internal fun SettingsGroup(modifier: Modifier = Modifier, inset: Dp = PLAIN_ROWS, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    val line = (if (palette.appearance == Appearance.HIGH_CONTRAST) palette.outline else palette.surfaceRaised).toColor()
    CompositionLocalProvider(LocalOnPaper provides true) {
        Column(
            modifier.fillMaxWidth().clip(Dash.group).edged(Dash.group).drawBehind {
                drawRect(line)
                drawRect(palette.surface.toColor(), size = Size(inset.toPx(), size.height))
            },
            verticalArrangement = Arrangement.spacedBy(1.dp),
            content = content,
        )
    }
}

/**
 * A row that opens a page or does something: its title, and the current [value] in a word before [end]. With an [action] it has
 * that word at its side as a button, which only shows what a press anywhere on the row does; [next]: it is the one to press now. [warning]: the [detail] says what keeps it
 * from working.
 */
@Composable
internal fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    value: String? = null,
    detail: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
    action: String? = null,
    next: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    end: @Composable () -> Unit = { if (action == null) OpensPage() },
    onClick: () -> Unit,
) {
    GroupRow(
        title, modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick), icon, value, detail,
        enabled = enabled, warning = warning, action = action, next = next, leading = leading, end = end,
    )
}

/**
 * A row that opens the rows of [content] in place, with its current [value]. For what is chosen once and seldom looked at again. Several
 * choices put `Modifier.selectableGroup()` in [modifier].
 */
@Composable
internal fun FoldRow(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    @DrawableRes icon: Int? = null,
    detail: String? = null,
    /** Three quick taps. They always leave the row open. */
    onTripleTap: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    var tappedAt by remember { mutableLongStateOf(0) }
    SettingRow(title, icon = icon, value = value, detail = detail, end = { ExpandMark(open) }) {
        open = !open
        val now = SystemClock.uptimeMillis()
        taps = if (now - tappedAt <= QUICK_TAP_MS) taps + 1 else 1
        tappedAt = now
        if (taps == 3 && onTripleTap != null) {
            open = true
            onTripleTap()
        }
    }
    if (open) Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
}

private const val QUICK_TAP_MS = 500L

/** A sentence among the rows of a [SettingsGroup], about those it stands with. */
@Composable
internal fun RowNote(text: String) = Note(
    text, Modifier.fillMaxWidth().background(LocalPalette.current.surface.toColor()).padding(horizontal = Dash.space3, vertical = Dash.space2),
)

/** One of several choices; the chosen one has the check. Put `Modifier.selectableGroup()` on the group around them. */
@Composable
internal fun ChoiceRow(
    title: String,
    selected: Boolean,
    @DrawableRes icon: Int? = null,
    detail: String? = null,
    role: Role = Role.RadioButton,
    end: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    GroupRow(title, Modifier.selectable(selected, role = role, onClick = onClick), icon, detail = detail) {
        end()
        // Its room is there before, so that no text moves under the finger.
        Box(Modifier.size(24.dp)) {
            if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = LocalPalette.current.accent.toColor())
        }
    }
}

/** A setting that is on or off. The whole row is the switch. [warning]: it is on, and [detail] says why nothing happens. */
@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    detail: String? = null,
    warning: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    GroupRow(
        title,
        Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        detail = detail,
        enabled = enabled,
        warning = warning,
    ) { Toggle(checked, enabled) }
}

/** What every row in a [SettingsGroup] looks like. [modifier] makes it a control; without one the row only informs. */
@Composable
internal fun GroupRow(
    title: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    value: String? = null,
    detail: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
    action: String? = null,
    next: Boolean = false,
    deletes: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    end: @Composable () -> Unit = {},
) {
    val palette = LocalPalette.current
    val ink = (if (!enabled) palette.onSurfaceMuted else if (deletes) palette.dangerInk else palette.onSurface).toColor()
    val stacked = LocalDensity.current.fontScale >= STACK_VALUES_FROM
    Row(
        Modifier
            .fillMaxWidth()
            .background(palette.surface.toColor())
            .then(modifier)
            .heightIn(min = ROW)
            .padding(horizontal = Dash.space4),
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) leading()
        else if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        }
        // Only the words keep clear of the hairlines, so that a row with a button of its own is no higher than the others.
        Column(Modifier.weight(1f).padding(vertical = Dash.space2)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = (if (warning) palette.warning else palette.onSurfaceMuted).toColor(),
                )
            }
            if (value != null && stacked) RowState(value)
            if (action != null && stacked) ActionWord(action, next, Modifier.padding(vertical = Dash.space2))
        }
        if (value != null && !stacked) RowState(value, Modifier.widthIn(max = VALUE_MAX_WIDTH))
        if (action != null && !stacked) ActionWord(action, next)
        end()
    }
}

@Composable
private fun ActionWord(text: String, next: Boolean, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    val (ground, ink) = if (next) palette.signal to palette.onSignal else palette.surfaceRaised to palette.onSurface
    Text(
        text,
        modifier.clip(Dash.control).background(ground.toColor()).edged(Dash.control).padding(horizontal = Dash.space4, vertical = Dash.space2),
        style = MaterialTheme.typography.labelLarge, color = ink.toColor(),
    )
}
