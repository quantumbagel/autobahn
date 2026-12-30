// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.theme.Dash

/** The few questions that are asked over the windows. [onCar]: on the car display, which shows no settings. */
@Composable
internal fun HomeSheet(ui: HomeUiState, onIntent: (HomeIntent) -> Unit, onCar: Boolean) {
    val close = { onIntent(ShellIntent.CloseSheet) }
    when (val sheet = ui.sheetFor(onCar)) {
        // The set view answers this one.
        null, Sheet.HomeMenu -> Unit

        Sheet.AssistantOff -> SheetFrame(stringResource(R.string.talk_off_sheet_title), close) {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                Body(stringResource(if (onCar) R.string.menu_settings_on_phone else R.string.talk_off_sheet_body))
                Body(stringResource(R.string.talk_off_sheet_mic), muted = true)
                PrimaryButton(stringResource(R.string.action_ok), close, Modifier.fillMaxWidth())
            }
        }

        is Sheet.OpenOnPhone -> SheetFrame(stringResource(R.string.open_on_phone_title, sheet.label), close) {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                Body(stringResource(R.string.open_on_phone_detail), muted = true)
                PrimaryButton(
                    stringResource(R.string.open_on_phone_confirm), { onIntent(ShellIntent.LaunchOnPhone(sheet.packageName, sheet.label)) },
                    Modifier.fillMaxWidth(), icon = R.drawable.ic_phone,
                )
                SecondaryButton(stringResource(R.string.action_cancel), close, Modifier.fillMaxWidth())
            }
        }
    }
}
