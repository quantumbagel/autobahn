// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.settings.rememberPermissionQuestions
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.SecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The part of the Car display page about the parking spot. Turning it on asks for the precise position, which nothing else needs. */
@Composable
internal fun ParkingSettings(parking: Parking, access: LocationAccess, openAppInfo: () -> Unit) {
    // Null until the file has been read; the switch waits for it rather than showing a guess.
    var on by remember { mutableStateOf<Boolean?>(null) }
    var precise by remember { mutableStateOf(access.precise) }
    val scope = rememberCoroutineScope()
    val ask = rememberPermissionQuestions { refused ->
        access.refresh()
        precise = access.precise
        // Android didn't ask: there it can still be allowed.
        if (refused.isNotEmpty()) openAppInfo()
    }
    LaunchedEffect(parking) { on = withContext(Dispatchers.IO) { parking.on } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { precise = access.precise }
    SectionTitle(stringResource(R.string.parking_settings))
    SettingsGroup {
        SwitchRow(stringResource(R.string.parking_note), on == true, enabled = on != null) {
            on = it
            scope.launch { parking.turn(it) }
            if (it && !precise) ask(LocationAccess.PRECISE)
        }
    }
    if (on == true && !precise) {
        Body(stringResource(R.string.parking_needs_precise))
        SecondaryButton(stringResource(R.string.parking_allow), onClick = { ask(LocationAccess.PRECISE) })
    } else Body(stringResource(R.string.parking_note_detail), muted = true)
}
