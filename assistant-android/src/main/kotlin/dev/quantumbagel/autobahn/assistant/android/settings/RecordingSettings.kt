// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.journal.JournalFiles
import dev.quantumbagel.autobahn.assistant.android.journal.JournalLimits
import dev.quantumbagel.autobahn.assistant.android.journal.Recording
import dev.quantumbagel.autobahn.assistant.android.journal.RecordingProblem
import dev.quantumbagel.autobahn.assistant.android.journal.ReviewedRecording
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun recordingSummary(state: AssistantSettingsUiState): String = when {
    state.recordingProblem != null -> stringResource(R.string.assistant_recording_ended)
    state.settings.record -> stringResource(R.string.assistant_recording_on)
    state.recordings.isNotEmpty() -> pluralStringResource(R.plurals.assistant_recording_saved, state.recordings.size, state.recordings.size)
    else -> stringResource(R.string.assistant_state_off)
}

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
    Section(stringResource(R.string.assistant_recording_review))
    Announced { Note(pluralStringResource(R.plurals.assistant_recording_kept, all.size, all.size, date(all.minOf { it.sinceMs }), size(all.sumOf { it.bytes }))) }
    Note(stringResource(R.string.assistant_recording_share_note))
    if (state.recordingChanged) Announced { Note(stringResource(R.string.assistant_recording_changed), warning = true) }
    var reviewing by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf(FIRST) }
    Rows {
        all.take(shown).forEach { recording ->
            val title = date(recording.sinceMs)
            val spoken = stringResource(R.string.assistant_recording_review_one, title)
            PlainRow(
                title,
                Modifier.clickable(role = Role.Button) {
                    onIntent(SettingsIntent.Refresh)
                    reviewing = recording.id
                }.semantics { contentDescription = spoken },
                size(recording.bytes),
            )
        }
        if (all.size > shown) PlainRow(stringResource(R.string.assistant_recording_more), Modifier.clickable(role = Role.Button) { shown += FIRST })
    }
    all.firstOrNull { it.id == reviewing }?.let { recording ->
        key(recording) {
            RecordingReview(recording, state.settings.record, onDismiss = { reviewing = null }) { reviewed ->
                reviewing = null
                onIntent(SettingsIntent.ShareRecording(reviewed))
            }
        }
    }
    var deleting by remember { mutableStateOf(false) }
    Rows { PlainRow(stringResource(R.string.assistant_recording_delete), Modifier.clickable(role = Role.Button) { deleting = true }) { TrashMark() } }
    if (deleting) ConfirmForget(
        stringResource(R.string.assistant_recording_delete_title), stringResource(R.string.assistant_recording_delete_body),
        onDismiss = { deleting = false }, onConfirm = { onIntent(SettingsIntent.DeleteRecordings) }, confirm = R.string.assistant_recording_delete_yes,
    )
}

/** Only the open dialog holds the file contents. Nothing goes into saved state or the share folder on a preview. */
@Composable
private fun RecordingReview(recording: Recording, active: Boolean, onDismiss: () -> Unit, onShare: (ReviewedRecording) -> Unit) {
    val context = LocalContext.current
    var contents by remember(recording) { mutableStateOf<ReviewedRecording.Preview?>(null) }
    var loading by remember(recording) { mutableStateOf(true) }
    LaunchedEffect(recording) {
        contents = withContext(Dispatchers.IO) {
            ReviewedRecording.preview(File(context.noBackupFilesDir, JournalFiles.FOLDER), recording)
        }
        loading = false
    }
    val preview = contents
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { BodyText(date(recording.sinceMs)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    loading -> Note(stringResource(R.string.assistant_recording_loading))
                    preview == null -> Note(stringResource(R.string.assistant_recording_unavailable), warning = true)
                    else -> {
                        Note(stringResource(if (active) R.string.assistant_recording_stop_first else R.string.assistant_recording_whole))
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(preview.blocks) { BodyText(it) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            BigButton(stringResource(R.string.assistant_recording_share), { preview?.let { onShare(it.reviewed) } }, enabled = !active && preview != null)
        },
        dismissButton = { BigButton(stringResource(R.string.assistant_back), onDismiss) },
    )
}

@Composable
private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable
private fun date(ms: Long): String =
    DateUtils.formatDateTime(LocalContext.current, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

/** So many recordings are listed at first, and with every press on "Show more". */
private const val FIRST = 8
