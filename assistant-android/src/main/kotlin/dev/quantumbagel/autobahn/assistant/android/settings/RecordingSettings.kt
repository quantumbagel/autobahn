// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.journal.JournalLimits
import dev.quantumbagel.autobahn.assistant.android.journal.RecordingProblem
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.Title

@Composable
internal fun recordingSummary(state: AssistantSettingsUiState): String = stringResource(
    when {
        state.recordingProblem != null -> R.string.assistant_recording_ended
        state.settings.record -> R.string.assistant_recording_on
        else -> R.string.assistant_state_off
    }
)

/** What is written down, how much of it there is, and what can be done with it. Only the phone has this page. */
@Composable
internal fun RecordingPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val limits = JournalLimits()
    SwitchRow(
        stringResource(R.string.assistant_recording_switch), stringResource(R.string.assistant_recording_switch_detail), state.settings.record,
    ) { onIntent(SettingsIntent.SetRecording(it)) }
    Announced {
        when (state.recordingProblem) {
            RecordingProblem.FULL -> Note(stringResource(R.string.assistant_recording_full), warning = true)
            RecordingProblem.FAILED -> Note(stringResource(R.string.assistant_recording_failed), warning = true)
            null -> Unit
        }
    }
    Note(stringResource(R.string.assistant_recording_what))
    Note(stringResource(R.string.assistant_recording_never))
    Note(stringResource(R.string.assistant_recording_where, limits.days, size(limits.bytes)))
    val all = state.recordings
    if (all.isEmpty()) {
        Note(stringResource(R.string.assistant_recording_none))
        return
    }
    Section(stringResource(R.string.assistant_recording_share))
    Announced { Note(pluralStringResource(R.plurals.assistant_recording_kept, all.size, all.size, date(all.minOf { it.sinceMs }), size(all.sumOf { it.bytes }))) }
    Note(stringResource(R.string.assistant_recording_share_note))
    var shown by remember { mutableStateOf(FIRST) }
    all.take(shown).forEach { recording ->
        val title = date(recording.sinceMs)
        val spoken = stringResource(R.string.assistant_recording_share_one, title)
        Column(
            Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.Button) { onIntent(SettingsIntent.ShareRecording(recording.id)) }
                .semantics { contentDescription = spoken }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Title(title)
            BodyText(size(recording.bytes), muted = true)
        }
    }
    if (all.size > shown) BigButton(stringResource(R.string.assistant_recording_more), null, { shown += FIRST }, Modifier.fillMaxWidth())
    var deleting by remember { mutableStateOf(false) }
    BigButton(stringResource(R.string.assistant_recording_delete), null, { deleting = true }, Modifier.fillMaxWidth())
    if (deleting) ConfirmForget(
        stringResource(R.string.assistant_recording_delete_title), stringResource(R.string.assistant_recording_delete_body),
        onDismiss = { deleting = false }, onConfirm = { onIntent(SettingsIntent.DeleteRecordings) }, confirm = R.string.assistant_recording_delete_yes,
    )
}

@Composable
private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable
private fun date(ms: Long): String =
    DateUtils.formatDateTime(LocalContext.current, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

/** So many recordings are listed at first, and with every press on "Show more". */
private const val FIRST = 8
