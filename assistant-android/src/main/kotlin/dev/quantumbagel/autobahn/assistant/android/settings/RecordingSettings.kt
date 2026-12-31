// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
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
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.journal.JournalLimits
import dev.quantumbagel.autobahn.assistant.android.journal.RecordingProblem

@Composable
internal fun recordingSummary(state: AssistantSettingsUiState): String = stringResource(
    when {
        state.recordingProblem != null -> R.string.assistant_recording_ended
        state.settings.record -> R.string.assistant_recording_on
        else -> R.string.assistant_state_off
    }
)

/** What is written down, how much of it there is, and what can be done with it. */
@Composable
internal fun Recordings(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val limits = JournalLimits()
    Note(stringResource(R.string.assistant_recording_what))
    Note(stringResource(R.string.assistant_recording_where, limits.days, size(limits.bytes)))
    Rows {
        SwitchRow(
            stringResource(R.string.assistant_recording_switch), stringResource(R.string.assistant_recording_switch_detail), state.settings.record,
        ) { onIntent(SettingsIntent.SetRecording(it)) }
    }
    Announced {
        when (state.recordingProblem) {
            RecordingProblem.FULL -> Note(stringResource(R.string.assistant_recording_full), warning = true)
            RecordingProblem.FAILED -> Note(stringResource(R.string.assistant_recording_failed), warning = true)
            null -> Unit
        }
    }
    val all = state.recordings
    if (all.isEmpty()) return
    Section(stringResource(R.string.assistant_recording_share))
    Announced { Note(pluralStringResource(R.plurals.assistant_recording_kept, all.size, all.size, date(all.minOf { it.sinceMs }), size(all.sumOf { it.bytes }))) }
    Note(stringResource(R.string.assistant_recording_share_note))
    var shown by remember { mutableStateOf(FIRST) }
    Rows {
        all.take(shown).forEach { recording ->
            val title = date(recording.sinceMs)
            val spoken = stringResource(R.string.assistant_recording_share_one, title)
            PlainRow(
                title,
                Modifier.clickable(role = Role.Button) { onIntent(SettingsIntent.ShareRecording(recording.id)) }.semantics { contentDescription = spoken },
                size(recording.bytes),
            )
        }
        if (all.size > shown) PlainRow(stringResource(R.string.assistant_recording_more), Modifier.clickable(role = Role.Button) { shown += FIRST })
    }
    var deleting by remember { mutableStateOf(false) }
    Rows { PlainRow(stringResource(R.string.assistant_recording_delete), Modifier.clickable(role = Role.Button) { deleting = true }) { TrashMark() } }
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
