// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/** From this font scale on, a value goes under its title: side by side neither keeps a whole word. */
private const val STACK_VALUES_FROM = 1.3f

/** The most a value takes beside its title; a long layout name ends in an ellipsis before the title wraps badly. */
private val VALUE_MAX_WIDTH = 168.dp

/**
 * Rows that belong together, on one raised surface. Only rows from this file go inside: each paints its own ground, and
 * the outline colour shows through the gaps between them as the hairlines.
 */
@Composable
internal fun SettingsGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(Dash.control).background(LocalPalette.current.outline.toColor()),
        verticalArrangement = Arrangement.spacedBy(1.dp),
        content = content,
    )
}

/**
 * A row that opens a page or does something: its title, and the current [value] in a word before [end]. [warning]: the
 * [detail] says what keeps it from working.
 */
@Composable
internal fun SettingRow(
    title: String,
    @DrawableRes icon: Int? = null,
    value: String? = null,
    detail: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
    end: @Composable () -> Unit = { OpensPage() },
    onClick: () -> Unit,
) {
    GroupRow(
        title, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick), icon, value, detail,
        enabled = enabled, warning = warning, end = end,
    )
}

/**
 * A group closed to one row with its current [value], which opens the rows of [content] in place. For what is chosen once
 * and seldom looked at again. Several choices put `Modifier.selectableGroup()` in [modifier].
 */
@Composable
internal fun FoldGroup(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    detail: String? = null,
    warning: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsGroup {
        SettingRow(title, value = value, detail = detail, warning = warning, end = { ExpandMark(open) }) { open = !open }
        if (open) Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
    }
}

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
        if (selected) {
            Icon(
                painterResource(R.drawable.ic_check), contentDescription = null,
                tint = LocalPalette.current.accent.toColor(), modifier = Modifier.size(24.dp),
            )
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
    ) { Switch(checked = checked, onCheckedChange = null, enabled = enabled) }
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
    end: @Composable () -> Unit = {},
) {
    val palette = LocalPalette.current
    val ink = (if (enabled) palette.onSurface else palette.onSurfaceMuted).toColor()
    val stacked = LocalDensity.current.fontScale >= STACK_VALUES_FROM
    Row(
        Modifier
            .fillMaxWidth()
            .background(palette.surfaceRaised.toColor())
            .then(modifier)
            .heightIn(min = Dash.TARGET)
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = (if (warning) palette.warning else palette.onSurfaceMuted).toColor(),
                )
            }
            if (value != null && stacked) RowState(value)
        }
        if (value != null && !stacked) RowState(value, Modifier.widthIn(max = VALUE_MAX_WIDTH))
        end()
    }
}
