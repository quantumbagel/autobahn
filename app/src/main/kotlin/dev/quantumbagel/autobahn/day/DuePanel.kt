// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.RoadPanel
import dev.quantumbagel.autobahn.ui.SecondaryButton

/**
 * A timer that is up, or a reminder, on either display: what it is, and both answers to it, for a finger and for the knob. In the car this is
 * all there is, because the phone is away.
 */
@Composable
internal fun DuePanel(due: DueNow, onDone: () -> Unit, onLater: () -> Unit, modifier: Modifier) {
    RoadPanel(due.words, modifier) {
        Text(
            due.words, Modifier.padding(vertical = Dash.space3).semantics { liveRegion = LiveRegionMode.Assertive },
            style = MaterialTheme.typography.titleLarge, maxLines = 3 + labelLines(), overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.padding(end = Dash.space3), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
            // There is nothing to add to a timer that ended hours ago.
            if (!(due.timer && due.call.late)) {
                SecondaryButton(stringResource(if (due.timer) R.string.day_more else R.string.day_later), onLater, Modifier.weight(1f), onCard = true)
            }
            PrimaryButton(stringResource(if (due.ringsForMs != null) R.string.day_stop else R.string.day_done), onDone, Modifier.weight(1f))
        }
    }
}
