// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaFeed
import dev.quantumbagel.autobahn.theme.Dash

/** The few questions that are asked over the windows. [onCar]: on the car display, which shows no settings. */
@Composable
internal fun HomeSheet(ui: HomeUiState, onIntent: (HomeIntent) -> Unit, feed: MediaFeed, onCar: Boolean) {
    val close = { onIntent(ShellIntent.CloseSheet) }
    when (val sheet = ui.sheetFor(onCar)) {
        // The set view answers this one.
        null, Sheet.HomeMenu -> Unit

        Sheet.Players -> {
            val snapshot by feed.state.collectAsState()
            val available = snapshot?.takeIf { it.consent == MediaConsent.GRANTED }
            if (available == null || available.sessions.isEmpty()) {
                LaunchedEffect(sheet) { close() }
                return
            }
            SheetFrame(stringResource(R.string.choose_player), close) {
                Body(stringResource(R.string.choose_player_help), muted = true)
                for (session in available.sessions) key(session.token) {
                    ListRow(
                        session.appLabel,
                        detail = listOfNotNull(session.title, session.artist).distinct().joinToString(" · ").ifBlank { null },
                        selected = session.token == available.current?.token,
                        onClick = { feed.select(session); close() },
                    )
                }
            }
        }

        is Sheet.Window -> {
            val doc = ui.document
            val sets = doc?.allSets.orEmpty()
            val set = sets.firstOrNull { it.id == sheet.set }
            if (doc == null || doc.revision != sheet.revision || set == null || sheet.pane !in set.layout.ids) {
                LaunchedEffect(sheet) { close() }
                return
            }
            val count = sets.count { sheet.pane in it.layout.ids }
            SheetFrame(sheet.label, close) {
                Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    ListRow(
                        stringResource(R.string.sets_remove),
                        detail = if (count > 1) stringResource(R.string.sets_remove_shared_detail, sets.indexOf(set) + 1)
                        else stringResource(R.string.sets_remove_detail),
                        onClick = { close(); onIntent(EditIntent.TakeOut(sheet.pane, set.id, sheet.revision)) },
                    )
                    ListRow(
                        if (count > 1) pluralStringResource(R.plurals.sets_close_everywhere, count, count)
                        else stringResource(R.string.sets_app_close, sheet.label),
                        detail = stringResource(R.string.sets_close_detail), icon = R.drawable.ic_close,
                        onClick = { close(); onIntent(EditIntent.CloseApp(sheet.pane, sheet.revision)) },
                    )
                }
            }
        }

        Sheet.AssistantOff -> SheetFrame(stringResource(R.string.talk_off_sheet_title), close) {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                Body(stringResource(if (onCar) R.string.menu_settings_on_phone else R.string.talk_off_sheet_body))
                Body(stringResource(R.string.talk_off_sheet_mic), muted = true)
                PrimaryButton(stringResource(R.string.action_ok), close, Modifier.fillMaxWidth())
            }
        }
    }
}
