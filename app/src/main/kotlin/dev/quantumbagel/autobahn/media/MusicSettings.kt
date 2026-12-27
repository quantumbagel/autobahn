// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The part of the Car screen page about music. */
@Composable
internal fun MusicSettings(preferences: MusicPreferences) {
    // Null until the file has been read; the switch waits for it rather than showing a guess.
    var on by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(preferences) { on = withContext(Dispatchers.IO) { preferences.onConnect } }
    SectionTitle(stringResource(R.string.music_settings))
    SettingsGroup {
        SwitchRow(stringResource(R.string.music_on_connect), on == true, enabled = on != null) {
            on = it
            preferences.onConnect = it
        }
    }
    Body(stringResource(R.string.music_on_connect_detail), muted = true)
}
