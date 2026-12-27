// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.profiles.AutomaticBackup
import dev.quantumbagel.autobahn.profiles.DocumentBackupFolder
import dev.quantumbagel.autobahn.profiles.LayoutUndo
import dev.quantumbagel.autobahn.profiles.ProfileCodec
import dev.quantumbagel.autobahn.profiles.ProfileFiles
import dev.quantumbagel.autobahn.profiles.ProfilePreview
import dev.quantumbagel.autobahn.profiles.ProfileStage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate

internal val OPEN_TYPES = arrayOf("application/json", "text/plain", "application/octet-stream")

/** What went wrong with a file, said until the next try. [detail] is technical. */
private data class FileProblem(@param:StringRes val text: Int, val detail: String? = null)

private val SAID = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/**
 * Backup and restore: save everything that makes the dashboard yours (never secrets) to a file the person creates; restore
 * one the person picks, with a preview before anything changes; and go back to the setup from before it, again with a
 * preview. A preview has the page to itself. Every change goes through the edit pipeline, which rechecks the interaction policy.
 */
@Composable
internal fun BackupPage(container: AppContainer, ui: HomeUiState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profiles = container.profiles
    val state by profiles.state.collectAsState()
    var problem by remember { mutableStateOf<FileProblem?>(null) }
    LaunchedEffect(Unit) { profiles.refresh() }

    val exportTo =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                problem = try {
                    val bytes = profiles.export()
                    withContext(Dispatchers.IO) { ProfileFiles.write(context.contentResolver, uri, bytes) }
                    profiles.exported()
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    FileProblem(R.string.profiles_io_problem, e.message)
                } catch (e: SecurityException) {
                    FileProblem(R.string.profiles_io_problem, e.message)
                } catch (e: IllegalStateException) {
                    FileProblem(R.string.profiles_not_ready)
                }
            }
        }

    val importProfile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ProfileFiles.readCapped(context.contentResolver, uri, ProfileCodec.MAX_BYTES) }.getOrNull()
            }
            if (bytes == null) problem = FileProblem(R.string.profiles_read_failed) else profiles.openProfile(bytes)
        }
    }

    /** What the last file said goes when the next one starts. The result of a restore stays until something replaces it. */
    fun begin(action: () -> Unit) {
        problem = null
        if (state.stage == ProfileStage.Exported) profiles.dismiss()
        try {
            action()
        } catch (e: ActivityNotFoundException) {
            problem = FileProblem(R.string.profiles_no_files_app)
        }
    }

    val stage = state.stage
    if (stage is ProfileStage.ProfileReady) {
        var replace by remember(stage) { mutableStateOf(false) }
        ProfilePreviewView(stage.preview, stage.fromBackup, replace) { replace = it }
        ConfirmRow(
            onConfirm = { profiles.confirm(replace) }, onCancel = profiles::dismiss,
        )
        return
    }

    when (stage) {
        is ProfileStage.Refused -> {
            SectionTitle(stringResource(R.string.profiles_refused_title))
            Body(stage.reason, SAID)
            SecondaryButton(stringResource(R.string.action_ok), onClick = profiles::dismiss)
        }

        is ProfileStage.Applied -> Result(
            stage,
            // Once anything else changed there, going back would take that along.
            canUndo = (stage.undo as? LayoutUndo.Offered)?.let { it.change.after == ui.document?.revision } == true,
            onUndo = profiles::undoLayout, onDone = profiles::dismiss,
        )

        else -> Unit
    }

    val idle = stage != ProfileStage.Working
    SettingsGroup {
        SettingRow(
            stringResource(R.string.profiles_export),
            icon = R.drawable.ic_backup,
            detail = stringResource(R.string.profiles_export_detail),
            enabled = idle,
            end = {},
        ) { begin { exportTo.launch("autobahn-backup-${LocalDate.now()}.json") } }
        SettingRow(
            stringResource(R.string.profiles_import),
            icon = R.drawable.ic_replace,
            detail = stringResource(R.string.profiles_import_detail),
            enabled = idle,
            end = {},
        ) { begin { importProfile.launch(OPEN_TYPES) } }
        if (state.backupAvailable) {
            SettingRow(
                stringResource(R.string.profiles_restore_backup),
                icon = R.drawable.ic_undo,
                detail = stringResource(R.string.profiles_restore_backup_detail),
                enabled = idle,
                end = {},
            ) { begin(profiles::openBackup) }
        }
    }
    if (!idle) Body(stringResource(R.string.profiles_working), muted = true)
    if (stage == ProfileStage.Exported && problem == null) Body(stringResource(R.string.profiles_exported), SAID)
    problem?.let {
        Body(stringResource(it.text), SAID)
        if (!it.detail.isNullOrBlank()) DetailsStep(it.detail)
    }

    BackupContents()

    AutomaticBackupSettings(container.automaticBackup)
}

/** Everything a backup holds and leaves out, closed until asked for. The first row says what matters most. */
@Composable
private fun BackupContents() {
    FoldGroup(stringResource(R.string.backup_contents)) {
        GroupRow(stringResource(R.string.backup_included), detail = BACKED_UP.map { stringResource(it) }.joinToString("\n"))
        GroupRow(stringResource(R.string.backup_left_out), detail = LEFT_OUT.map { stringResource(it) }.joinToString("\n"))
    }
}

/** What was restored, what was not and why, and the one step that takes back the layout on Home. */
@Composable
private fun Result(applied: ProfileStage.Applied, canUndo: Boolean, onUndo: () -> Unit, onDone: () -> Unit) {
    val live = stringResource(R.string.profiles_live)
    SectionTitle(
        stringResource(if (applied.complete) R.string.profiles_applied_title else R.string.profiles_partly_title),
    )
    if (applied.done.isNotEmpty()) {
        Body(stringResource(R.string.profiles_done_line, applied.done.joinToString { it.ifEmpty { live } }), SAID)
    }
    if (applied.kept.isNotEmpty()) Body(stringResource(R.string.profiles_kept, applied.kept.joinToString()))
    if (applied.refused.isNotEmpty()) SettingsGroup {
        applied.refused.forEach {
            GroupRow(
                stringResource(R.string.profiles_not_restored, it.name.ifEmpty { live }), detail = it.reason, warning = true,
            )
        }
    }
    if (applied.stopped) Body(stringResource(R.string.profiles_stopped))
    if (applied.toApprove) Body(stringResource(R.string.profiles_approve))
    when (applied.undo) {
        LayoutUndo.Done -> Body(stringResource(R.string.profiles_undone), SAID)
        LayoutUndo.TooLate -> Body(stringResource(R.string.profiles_undo_late), SAID)
        else -> Unit
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Dash.space3), modifier = Modifier.fillMaxWidth()) {
        if (canUndo) SecondaryButton(stringResource(R.string.profiles_undo_layout), onUndo, Modifier.weight(1f))
        SecondaryButton(stringResource(R.string.action_done), onDone, Modifier.weight(1f))
    }
}

/** What is in a backup and what is not, a line each: the fields of `ProfileFile`, and what its documentation leaves out. */
private val BACKED_UP = listOf(
    R.string.backup_in_layouts, R.string.backup_in_look, R.string.backup_in_cars, R.string.backup_in_automations,
    R.string.backup_in_places, R.string.backup_in_apps, R.string.backup_in_assistant,
)
private val LEFT_OUT = listOf(
    R.string.backup_out_secrets, R.string.backup_out_assistant, R.string.backup_out_recent, R.string.backup_out_cars,
    R.string.backup_out_photo, R.string.backup_out_device,
)

/** The same file by itself, in a folder the person picks. Says when the last one was written, and when it could not be. */
@Composable
private fun AutomaticBackupSettings(backup: AutomaticBackup) {
    val context = LocalContext.current
    val state by backup.state.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            DocumentBackupFolder.keepAccess(context.contentResolver, folder)
            backup.use(folder.toString())
        }
    }
    val choose = {
        try {
            pick.launch(null)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.backup_folder_none, Toast.LENGTH_LONG).show()
        }
    }
    SectionTitle(stringResource(R.string.backup_automatic))
    val folder = state.folder
    SettingsGroup {
        if (folder == null) {
            SettingRow(
                stringResource(R.string.backup_folder_choose), icon = R.drawable.ic_backup,
                detail = stringResource(R.string.backup_folder_detail), end = {}, onClick = choose,
            )
        } else {
            val written = state.writtenAtMillis?.let {
                stringResource(
                    R.string.backup_written,
                    DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
                )
            }
            SettingRow(
                stringResource(R.string.backup_folder), value = folder.ifEmpty { stringResource(R.string.backup_folder_unnamed) },
                detail = if (state.failed) listOfNotNull(stringResource(R.string.backup_folder_failed), written).joinToString(" ")
                else written ?: stringResource(R.string.backup_never),
                warning = state.failed,
                onClick = choose,
            )
            SettingRow(
                stringResource(R.string.backup_automatic_off), icon = R.drawable.ic_close,
                detail = stringResource(R.string.backup_automatic_off_detail), end = {},
            ) {
                backup.turnOff()
                DocumentBackupFolder.release(context.contentResolver)
            }
        }
    }
}

@Composable
private fun ConfirmRow(onConfirm: () -> Unit, onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dash.space3), modifier = Modifier.fillMaxWidth()) {
        PrimaryButton(
            stringResource(R.string.profiles_confirm), onClick = onConfirm,
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(stringResource(R.string.action_cancel), onClick = onCancel, modifier = Modifier.weight(1f))
    }
}

/** Everything restoring [p] changes, then what of it will not work here. Nothing has changed yet. */
@Composable
private fun ProfilePreviewView(p: ProfilePreview, fromBackup: Boolean, replace: Boolean, onReplace: (Boolean) -> Unit) {
    val live = stringResource(R.string.profiles_live)
    fun where(screen: String) = screen.ifEmpty { live }
    SectionTitle(stringResource(if (fromBackup) R.string.profiles_backup_title else R.string.profiles_preview_title))
    Body(stringResource(if (fromBackup) R.string.profiles_backup_replaced else R.string.profiles_live_replaced), SAID)
    val settings = replacedSettings(p)
    val changes = p.added.isNotEmpty() || p.replaced.isNotEmpty() || p.automations.isNotEmpty() || p.places > 0 ||
        settings.isNotEmpty()
    if (changes) SettingsGroup {
        if (p.added.isNotEmpty()) GroupRow(stringResource(R.string.profiles_added), detail = p.added.joinToString())
        if (p.replaced.isNotEmpty()) {
            val names = p.replaced.joinToString()
            if (fromBackup) GroupRow(stringResource(R.string.profiles_replaced), detail = names)
            else SwitchRow(
                stringResource(R.string.profiles_replace_switch), replace,
                detail = stringResource(R.string.profiles_replace_detail, names), onChange = onReplace,
            )
        }
        if (p.automations.isNotEmpty()) GroupRow(
            stringResource(R.string.profiles_automations),
            detail = stringResource(R.string.profiles_automations_detail, p.automations.joinToString()),
        )
        if (p.places > 0) GroupRow(
            pluralStringResource(R.plurals.profiles_places, p.places, p.places),
            detail = stringResource(R.string.profiles_places_detail),
        )
        if (settings.isNotEmpty()) GroupRow(stringResource(R.string.profiles_settings), detail = settings.joinToString())
    }

    val tight = p.fit.map { it.screen }.toSet()
    val (noFit, noRoom) = p.skipped.partition { it in tight }
    val limits = p.skipped.isNotEmpty() || ProfilePreview.LIVE in tight || p.missingApps.isNotEmpty() ||
        p.unsupported.isNotEmpty() || p.missingWallpaper != null
    if (!limits) return
    SectionTitle(stringResource(R.string.profiles_limits))
    SettingsGroup {
        if (ProfilePreview.LIVE in tight) {
            GroupRow(stringResource(R.string.profiles_fit_live), detail = stringResource(R.string.profiles_fit_live_detail))
        }
        if (noFit.isNotEmpty()) GroupRow(stringResource(R.string.profiles_skipped_fit), detail = noFit.joinToString())
        if (noRoom.isNotEmpty()) GroupRow(
            stringResource(R.string.profiles_skipped_room),
            detail = stringResource(R.string.profiles_skipped_room_detail, noRoom.joinToString()),
        )
        if (p.missingApps.isNotEmpty()) GroupRow(
            stringResource(R.string.profiles_missing_apps, p.missingApps.map { it.label }.distinct().joinToString()),
            detail = stringResource(R.string.profiles_missing_detail),
        )
        p.unsupported.forEach {
            GroupRow(stringResource(R.string.profiles_unsupported, it.label, where(it.screen)), detail = it.reason)
        }
        if (p.missingWallpaper != null) GroupRow(
            stringResource(R.string.profiles_missing_wallpaper),
            detail = stringResource(R.string.profiles_missing_wallpaper_detail),
        )
    }
    if (p.fit.isNotEmpty()) {
        DetailsStep(p.fit.map { stringResource(R.string.profiles_fit_line, where(it.screen), it.display, it.detail) }.joinToString("\n"))
    }
}

/** The settings of the person's that a restore writes over, each in a word or two. */
@Composable
private fun replacedSettings(p: ProfilePreview): List<String> = buildList {
    if (p.cars > 0) add(pluralStringResource(R.plurals.profiles_cars, p.cars, p.cars))
    if (p.apps > 0) add(pluralStringResource(R.plurals.profiles_apps, p.apps, p.apps))
    p.units?.let {
        val words = when (it) {
            UnitChoice.AUTOMATIC -> R.string.units_automatic
            UnitChoice.METRIC -> R.string.units_metric
            UnitChoice.US -> R.string.units_us
            UnitChoice.UK -> R.string.units_uk
        }
        add(stringResource(R.string.profiles_units, stringResource(words)))
    }
    if (p.assistant) add(stringResource(R.string.profiles_assistant))
}
