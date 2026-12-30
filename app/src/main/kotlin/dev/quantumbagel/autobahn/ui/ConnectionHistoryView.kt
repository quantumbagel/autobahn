// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.HealthFacts
import dev.quantumbagel.autobahn.app.HealthReport
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.ConnectionReport
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.settings.rememberHealthFacts
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long an attempt lasted, as a string with one number: seconds up to two minutes, then minutes, then hours. */
internal fun lasted(ms: Long): Pair<Int, Int> = when {
    ms < 120_000 -> R.string.age_seconds to (ms / 1_000).toInt()
    ms < 7_200_000 -> R.string.age_minutes to (ms / 60_000).toInt()
    else -> R.string.age_hours to (ms / 3_600_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** What a wireless setup that never became a session is told as; null when the code's own sentence says it. */
@StringRes
internal fun setupOutcome(r: ConnectionRecord): Int? {
    if (r.wirelessProblem == null && r.code != null) return null
    val step = r.setup.lastOrNull()?.first ?: WirelessStage.SESSION
    return wirelessDetail(WirelessStatus(WirelessStage.IDLE, step, r.wirelessProblem), Phase.ENDED)
}

/**
 * The latest attempts to connect. One can be copied or shared by itself, all of them as part of the one report about
 * Autobahn ([healthReport]), each after seeing exactly what goes out.
 */
@Composable
internal fun ConnectionHistorySection(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history = remember(context) { ConnectionHistory.of(context) }
    LaunchedEffect(history) { withContext(Dispatchers.IO) { history.load() } }
    val records by history.records.collectAsState()
    var all by rememberSaveable { mutableStateOf(false) }
    var one by remember { mutableStateOf<ConnectionRecord?>(null) }
    var report by remember { mutableStateOf(false) }
    val facts = rememberHealthFacts(container)

    SectionTitle(stringResource(R.string.history_title))
    if (records.isEmpty()) {
        Body(stringResource(R.string.history_empty), muted = true)
        return
    }
    (if (all) records else records.take(SHORT_LIST)).forEach { r ->
        ListRow(
            title = stringResource(
                if (r.transport == Transport.USB) R.string.history_usb else R.string.history_wireless,
                DateUtils.formatDateTime(
                    context, r.startedAt,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
                ),
            ),
            detail = outcome(r),
            icon = if (r.transport == Transport.USB) R.drawable.ic_cable else R.drawable.ic_car,
            onClick = { one = r },
        )
    }
    if (!all && records.size > SHORT_LIST) {
        SecondaryButton(stringResource(R.string.history_all, records.size), { all = true }, Modifier.fillMaxWidth())
    }
    SecondaryButton(stringResource(R.string.health_report_look), { report = true }, Modifier.fillMaxWidth(), enabled = facts != null)
    SecondaryButton(
        stringResource(R.string.history_clear), { scope.launch(Dispatchers.IO) { history.clear() } }, Modifier.fillMaxWidth(),
        icon = R.drawable.ic_trash,
    )
    one?.let { r ->
        ReportPreview(mayNameCar = r.car != null, onClose = { one = null }) { includeCar ->
            ConnectionReport.lines(listOf(r), includeCar, appVersion(context), Build.VERSION.SDK_INT)
        }
    }
    if (report && facts != null) {
        ReportPreview(mayNameCar = records.any { it.car != null }, onClose = { report = false }) { includeCar ->
            healthReport(context, facts, records, includeCar)
        }
    }
}

/** How Autobahn is doing and the connections, as the one text that is shown and then given away. */
internal fun healthReport(
    context: Context, facts: HealthFacts, connections: List<ConnectionRecord>, includeCar: Boolean,
): List<String> = HealthReport.lines(facts, connections, includeCar, appVersion(context), Build.VERSION.SDK_INT)

internal fun appVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

@Composable
private fun outcome(r: ConnectionRecord): String {
    val (unit, n) = lasted(r.durationMs)
    val after = stringResource(unit, n)
    // The Stop that followed a picture this phone could not make is not what happened.
    val picture = r.pictureProblem?.let { UsbExplainer.outputFailed(OutputProblem(it, null, "")) }
    if (picture != null) return stringResource(R.string.history_failed, picture.code, after, picture.sentence)
    val sentence = setupOutcome(r)?.let { stringResource(it) } ?: r.code?.sentence(null).orEmpty()
    return when {
        r.code == null -> stringResource(R.string.history_setup, after, sentence)
        r.expectedEnd -> stringResource(R.string.history_ended, after, sentence)
        else -> stringResource(R.string.history_failed, r.code!!.code, after, sentence)
    }
}

/** Exactly the text that Copy and Share give away, and the one choice about it: whether it names the car. */
@Composable
internal fun ReportPreview(mayNameCar: Boolean, onClose: () -> Unit, report: (includeCar: Boolean) -> List<String>) {
    val context = LocalContext.current
    val palette = LocalPalette.current
    var includeCar by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Int?>(null) }
    // As it was when it was opened: what is read is what is sent.
    val lines = remember(includeCar) { report(includeCar) }
    fun text() = lines.joinToString("\n", postfix = "\n")
    val title = stringResource(R.string.history_preview_title)
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(palette.surface.toColor()).safeDrawingPadding().padding(Dash.space4)
                .semantics { paneTitle = title },
            verticalArrangement = Arrangement.spacedBy(Dash.space3),
        ) {
            SectionTitle(title)
            Body(stringResource(R.string.history_preview_note), muted = true)
            if (mayNameCar) {
                SwitchRow(stringResource(R.string.history_include_car), includeCar) {
                    includeCar = it
                    note = null
                }
            }
            SelectionContainer(
                Modifier.weight(1f).fillMaxWidth().clip(Dash.control).background(palette.surfaceRaised.toColor()),
            ) {
                LazyColumn(Modifier.fillMaxSize().padding(Dash.space3)) {
                    items(lines) { line ->
                        Text(
                            line, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace,
                            color = palette.onSurface.toColor(),
                        )
                    }
                }
            }
            note?.let { Body(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                SecondaryButton(stringResource(R.string.history_copy), { note = copy(context, text()) }, Modifier.weight(1f))
                PrimaryButton(stringResource(R.string.history_share), { note = share(context, text()) }, Modifier.weight(1f))
            }
            SecondaryButton(stringResource(R.string.action_close), onClose, Modifier.fillMaxWidth())
        }
    }
}

/** What to say afterwards. Android refuses a text that is too long by throwing. */
@StringRes
private fun copy(context: Context, text: String): Int = try {
    val label = context.getString(R.string.history_title)
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    R.string.history_copied
} catch (_: RuntimeException) {
    R.string.history_too_long
}

@StringRes
private fun share(context: Context, text: String): Int? = try {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    null
} catch (_: ActivityNotFoundException) {
    R.string.history_no_app
} catch (_: RuntimeException) {
    R.string.history_too_long
}

private const val SHORT_LIST = 5
