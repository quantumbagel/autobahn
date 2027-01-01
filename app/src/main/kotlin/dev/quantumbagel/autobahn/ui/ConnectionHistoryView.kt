// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.Context
import android.text.format.DateUtils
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.theme.Dash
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
 * The latest attempts to connect, behind one row once there was one. They are part of the one report, which [onReport] opens.
 */
@Composable
internal fun RecentConnections(onReport: () -> Unit) {
    val context = LocalContext.current
    val history = remember(context) { ConnectionHistory.of(context) }
    LaunchedEffect(history) { withContext(Dispatchers.IO) { history.load() } }
    val records by history.records.collectAsState()
    if (records.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    Paper {
        FoldRow(stringResource(R.string.history_title), open, { open = it }, icon = R.drawable.ic_cable)
        if (open) Folded { Connections(history, records, onReport) }
    }
}

@Composable
private fun Connections(history: ConnectionHistory, records: List<ConnectionRecord>, onReport: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var all by rememberSaveable { mutableStateOf(false) }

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
        )
    }
    if (!all && records.size > SHORT_LIST) {
        SecondaryButton(stringResource(R.string.history_all, records.size), { all = true }, Modifier.fillMaxWidth())
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
        SecondaryButton(stringResource(R.string.report_title), onReport, Modifier.weight(1f))
        SecondaryButton(stringResource(R.string.history_clear), { scope.launch(Dispatchers.IO) { history.clear() } })
    }
}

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
        // The person, the car or the cable ended it, which was no fault, and until then nothing had been shown.
        r.code?.failure == false -> stringResource(R.string.history_failed, r.code!!.code, after, stringResource(R.string.history_no_picture, sentence))
        else -> stringResource(R.string.history_failed, r.code!!.code, after, sentence)
    }
}

private const val SHORT_LIST = 5
