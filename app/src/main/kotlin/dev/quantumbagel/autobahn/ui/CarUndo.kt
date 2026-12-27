// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Notice
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/**
 * The Undo that stays on the car display: that of the latest change, until there is another one. Nobody has to be quick
 * about it while driving, and it can never undo anything but the change it was offered for.
 */
@Stable
internal class CarUndoState {
    var notice: Notice? by mutableStateOf(null)
        private set
    private var seen = 0L

    /** Looks at what the car display shows now. A notice without an Undo of its own leaves the one that is there. */
    fun follow(ui: HomeUiState) {
        val latest = ui.notice?.takeIf { it.id > seen }
        if (latest != null) {
            seen = latest.id
            if (latest.offerUndo) notice = latest
        }
        val since = notice?.revision ?: return
        val now = ui.document?.revision
        // The layout may be published a moment after its notice, so an older one says nothing yet.
        if (now == null || now > since || !ui.undoAvailable && now == since) notice = null
    }

    /** Pressed or put away. */
    fun drop() {
        notice = null
    }
}

@Composable
internal fun rememberCarUndo(ui: HomeUiState): CarUndoState {
    val state = remember { CarUndoState() }
    SideEffect { state.follow(ui) }
    return state
}

/** What is left once the sentence has gone: Undo, and a way to put it away. In the place the sentence had. */
@Composable
internal fun BoxScope.CarUndo(onUndo: () -> Unit, onClose: () -> Unit) {
    val palette = LocalPalette.current
    val ink = palette.surface.toColor()
    val close = stringResource(R.string.car_undo_close)
    Row(
        Modifier.align(Alignment.TopCenter).padding(Dash.space3).clip(Dash.control).background(palette.onSurface.toColor()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.heightIn(min = Dash.CAR_TARGET).widthIn(min = Dash.CAR_TARGET)
                .clickable(role = Role.Button, onClick = onUndo).padding(horizontal = Dash.space6),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.action_undo), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, color = ink,
            )
        }
        Box(
            Modifier.size(Dash.CAR_TARGET).clickable(role = Role.Button, onClick = onClose)
                .semantics { contentDescription = close },
            contentAlignment = Alignment.Center,
        ) { Icon(painterResource(R.drawable.ic_close), contentDescription = null, tint = ink, modifier = Modifier.size(28.dp)) }
    }
}
