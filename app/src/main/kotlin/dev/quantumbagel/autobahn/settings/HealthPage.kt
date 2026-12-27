// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.CrashRecord
import dev.quantumbagel.autobahn.app.ExitKind
import dev.quantumbagel.autobahn.app.ExitReasons
import dev.quantumbagel.autobahn.app.HealthFacts
import dev.quantumbagel.autobahn.app.ProcessExit
import dev.quantumbagel.autobahn.app.SafeStartPage
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.loadLine
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.ReportPreview
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.healthReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** One line of the page's list: a failure Autobahn noted itself, or Android's word for how it ended. */
internal sealed interface HealthEvent {
    val atMillis: Long

    data class Failed(val record: CrashRecord) : HealthEvent {
        override val atMillis: Long get() = record.atMillis
    }

    data class Closed(val exit: ProcessExit) : HealthEvent {
        override val atMillis: Long get() = exit.atMillis
    }
}

/** Android's reasons that a person may want to do something about. The others are how every app ends. */
private val PROBLEMS = ExitKind.entries.filter { it.bad } + ExitKind.LOW_MEMORY + ExitKind.TOO_MUCH_POWER

/** What went wrong, newest first. A crash that Autobahn noted is not told a second time in Android's words. */
internal fun healthEvents(failures: List<CrashRecord>, exits: List<ProcessExit>): List<HealthEvent> {
    val noted = failures.filter { it.ended }
    val closed = exits.filter { e ->
        e.kind in PROBLEMS && (e.kind != ExitKind.CRASH || noted.none { abs(it.atMillis - e.atMillis) <= SAME_CRASH_MS })
    }
    return (failures.map { HealthEvent.Failed(it) } + closed.map { HealthEvent.Closed(it) }).sortedByDescending { it.atMillis }
}

/** The other times Autobahn ended: updates, a person, a permission, or Android without a complaint. */
internal fun usualEnds(exits: List<ProcessExit>): List<ProcessExit> = exits.filter { it.kind !in PROBLEMS }

/** How Autobahn is doing: what needs a hand, what is connected, what failed, and one report of all of it. */
@Composable
internal fun HealthPage(container: AppContainer, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    var looks by remember { mutableIntStateOf(0) }
    val facts = rememberHealthFacts(container, looks)
    val history = remember(context) { ConnectionHistory.of(context) }
    // Until then a report would say that there were no connections.
    val read by produceState(false, history) {
        withContext(Dispatchers.IO) { history.load() }
        value = true
    }
    val connections by history.records.collectAsState()
    var report by rememberSaveable { mutableStateOf(false) }

    if (container.safeStart) {
        SectionTitle(stringResource(R.string.safe_start_title))
        SafeStartPage(container::startNormally, R.string.safe_start_body)
    }

    SettingsGroup {
        facts?.stoppedTiles.orEmpty().forEach { id ->
            SettingRow(
                stringResource(R.string.tile_failed, stringResource(container.tiles[id].title)),
                icon = R.drawable.ic_warning, detail = stringResource(R.string.tile_failed_retry), warning = true, end = {},
            ) { container.recovery.tiles.retry(id) }
        }
        // A safe start writes no backups, and its page is closed.
        if (!container.safeStart) {
            val backup by container.automaticBackup.state.collectAsState()
            if (backup.failed) SettingRow(
                stringResource(R.string.backup_automatic), icon = R.drawable.ic_warning,
                detail = stringResource(R.string.health_backup_failed), warning = true,
            ) { onOpen(SettingsPage.BACKUP) }
        }
        SettingRow(
            stringResource(R.string.settings_page_car), icon = R.drawable.ic_car,
            value = facts?.let { stringResource(carWords(it.car)) },
        ) { onOpen(SettingsPage.CAR_SCREEN) }
        val mode by container.windows.mode.collectAsState()
        SettingRow(
            stringResource(R.string.settings_app_windows), icon = R.drawable.ic_window,
            value = stringResource(SettingsLabels.appWindowsState(mode)),
        ) { onOpen(SettingsPage.APP_WINDOWS) }
    }

    // The same line as in Control Center.
    facts?.load?.let(::loadLine)?.let { Body(stringResource(it)) }

    if (facts != null) Problems(container, facts) { looks++ }

    SettingsGroup {
        SettingRow(
            stringResource(R.string.health_report_look), icon = R.drawable.ic_share,
            detail = stringResource(R.string.health_report_detail), enabled = facts != null && read,
        ) { report = true }
        SettingRow(stringResource(R.string.settings_preview)) { onOpen(SettingsPage.PREVIEW) }
        if (container.developer != null) {
            SettingRow(stringResource(R.string.settings_developer)) { onOpen(SettingsPage.DEVELOPER) }
        }
    }

    if (report && facts != null && read) {
        ReportPreview(mayNameCar = connections.any { it.car != null }, onClose = { report = false }) { includeCar ->
            healthReport(context, facts, connections, includeCar)
        }
    }
}

/** What failed lately, or one line that nothing did. How Autobahn otherwise ended is closed until asked for. */
@Composable
private fun Problems(container: AppContainer, facts: HealthFacts, onCleared: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var all by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var notCleared by remember { mutableStateOf(false) }
    val events = healthEvents(facts.failures, facts.exits.orEmpty())
    val usual = usualEnds(facts.exits.orEmpty())

    if (events.isEmpty()) {
        // One line for both, where Android's record is empty too. Without a record there is nothing to say about closings.
        val nothing = facts.exits?.isEmpty() == true
        Body(stringResource(if (nothing) R.string.health_nothing_recorded else R.string.health_no_problems), muted = true)
    } else {
        SectionTitle(stringResource(R.string.health_problems))
        SettingsGroup {
            (if (all) events else events.take(SHORT)).forEach {
                val title = when (it) {
                    is HealthEvent.Failed -> problemTitle(it.record, container)
                    is HealthEvent.Closed -> stringResource(exitWords(it.exit.kind))
                }
                GroupRow(title, detail = moment(context, it.atMillis))
            }
            if (!all && events.size > SHORT) {
                SettingRow(stringResource(R.string.history_all, events.size), end = {}) { all = true }
            }
        }
    }
    if (usual.isNotEmpty()) FoldGroup(stringResource(R.string.health_ended)) {
        usual.forEach { GroupRow(stringResource(exitWords(it.kind)), detail = moment(context, it.atMillis)) }
    }
    if (facts.failures.isNotEmpty()) SecondaryButton(
        stringResource(R.string.health_clear), { asking = true }, Modifier.fillMaxWidth(), icon = R.drawable.ic_trash,
    )
    if (notCleared) Body(stringResource(R.string.health_not_cleared))

    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.health_clear_title)) },
        text = { Text(stringResource(R.string.health_clear_body)) },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                scope.launch {
                    notCleared = !withContext(Dispatchers.IO) { container.recovery.log.clear() }
                    onCleared()
                }
            }) { Text(stringResource(R.string.health_clear_confirm)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Null until the files and Android were asked. [looks]: ask them again when it changes. */
@Composable
internal fun rememberHealthFacts(container: AppContainer, looks: Int = 0): HealthFacts? {
    val context = LocalContext.current
    val kept by produceState<Pair<List<CrashRecord>, List<ProcessExit>?>?>(null, looks) {
        value = withContext(Dispatchers.IO) {
            container.recovery.log.read() to (if (ExitReasons.available) ExitReasons.recent(context, EXITS) else null)
        }
    }
    val stopped by container.recovery.tiles.stopped.collectAsState()
    val mode by container.windows.mode.collectAsState()
    val car by container.car.state.collectAsState()
    val load by container.carLoad.collectAsState()
    return kept?.let { (failures, exits) ->
        HealthFacts(container.safeStart, stopped, failures, exits, mode, car.phase, load)
    }
}

@StringRes
private fun carWords(phase: CarLinkPhase): Int = when (phase) {
    CarLinkPhase.NONE -> R.string.health_car_none
    CarLinkPhase.CONNECTED -> R.string.health_car_connected
    CarLinkPhase.LOST -> R.string.health_car_lost
}

@Composable
private fun problemTitle(r: CrashRecord, container: AppContainer): String {
    val tile = r.tile?.let { stringResource(container.tiles[it].title) }
    return when {
        tile != null && r.ended -> stringResource(R.string.health_tile_closed, tile)
        tile != null -> stringResource(R.string.health_tile_failed, tile)
        r.ended -> stringResource(R.string.health_closed)
        else -> stringResource(R.string.health_went_on)
    }
}

@StringRes
internal fun exitWords(kind: ExitKind): Int = when (kind) {
    ExitKind.CRASH -> R.string.exit_crash
    ExitKind.NATIVE_CRASH -> R.string.exit_native_crash
    ExitKind.NOT_RESPONDING -> R.string.exit_not_responding
    ExitKind.COULD_NOT_START -> R.string.exit_could_not_start
    ExitKind.LOW_MEMORY -> R.string.exit_low_memory
    ExitKind.TOO_MUCH_POWER -> R.string.exit_too_much_power
    ExitKind.STOPPED_BY_PERSON -> R.string.exit_by_person
    ExitKind.PERMISSION_CHANGED -> R.string.exit_permission
    ExitKind.UPDATED -> R.string.exit_updated
    ExitKind.CLOSED_ITSELF -> R.string.exit_itself
    ExitKind.ENDED_BY_ANDROID -> R.string.exit_by_android
    ExitKind.OTHER -> R.string.exit_other
}

private fun moment(context: Context, millis: Long): String = DateUtils.formatDateTime(
    context, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
)

/** How far apart Autobahn and Android may note the same crash. */
private const val SAME_CRASH_MS = 10_000L
private const val SHORT = 5
private const val EXITS = 10
