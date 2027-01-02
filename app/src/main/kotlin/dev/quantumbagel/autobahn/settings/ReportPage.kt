// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.ExitReasons
import dev.quantumbagel.autobahn.app.ProblemReport
import dev.quantumbagel.autobahn.app.ReportFacts
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.appVersion
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The person can edit the whole report before sharing or copying it. Opening GitHub sends no report. */
@Composable
internal fun ReportPage(container: AppContainer) {
    val context = LocalContext.current
    val report = rememberTextFieldState()
    // As it was when the page was opened, with what the person made of it since.
    var written by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (written) return@LaunchedEffect
        val text = ProblemReport.text(facts(context, container))
        report.edit {
            replace(0, length, text)
            placeCursorBeforeCharAt(text.indexOf(ProblemReport.WHAT_HAPPENED) + ProblemReport.WHAT_HAPPENED.length)
        }
        written = true
    }
    var note by remember { mutableStateOf<Int?>(null) }
    val name = stringResource(R.string.report_text)
    val paper = LocalPalette.current.surface.toColor()
    val browser = LocalUriHandler.current
    val form = stringResource(R.string.about_source) + "/issues/new/choose"
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The editor scrolls its text. On short screens the whole page scrolls too, including the actions.
        val editorHeight = (maxHeight * 0.58f).coerceAtLeast(144.dp)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Dash.space4, vertical = Dash.space2),
            verticalArrangement = Arrangement.spacedBy(Dash.space3),
        ) {
            OutlinedTextField(
                report, Modifier.height(editorHeight).fillMaxWidth().semantics { contentDescription = name }, enabled = written,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), shape = Dash.control,
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = paper, focusedContainerColor = paper),
            )
            Note(stringResource(R.string.report_note))
            note?.let { Body(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dash.space2), verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                SecondaryButton(
                    stringResource(R.string.report_share), { note = share(context, report.text.toString()) },
                    enabled = written, icon = R.drawable.ic_share,
                )
                PrimaryButton(stringResource(R.string.report_post), {
                    note = copy(context, report.text.toString())
                    if (note == R.string.report_copied && runCatching { browser.openUri(form) }.isFailure) note = R.string.report_no_browser
                }, enabled = written)
            }
        }
    }
}

private suspend fun facts(context: Context, container: AppContainer): ReportFacts {
    val history = ConnectionHistory.of(context)
    val (failures, exits) = withContext(Dispatchers.IO) {
        history.load()
        container.recovery.log.read() to ExitReasons.recent(context, EXITS)
    }
    val source = container.carSources.value
    return ReportFacts(
        phone = "${Build.MANUFACTURER} ${Build.MODEL}", android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        appVersion = appVersion(context), safeStart = container.safeStart, windows = container.windows.mode.value,
        helper = (container.windowTurnOn.shizuku.state.value as? ShizukuState.Failed)?.failure,
        projection = source.state.value, overWireless = WirelessProjection.state.value.active, failures = failures, exits = exits, connections = history.records.value,
        load = container.carLoad.value, carData = source.sensorStatus.value,
    )
}

/** What to say afterwards. Android refuses a text that is too long by throwing. */
@StringRes
private fun copy(context: Context, text: String): Int = try {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    if (clipboard == null) R.string.report_copy_failed else {
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.report_text), text))
        R.string.report_copied
    }
} catch (_: SecurityException) {
    R.string.report_copy_failed
} catch (_: RuntimeException) {
    R.string.report_too_long
}

@StringRes
private fun share(context: Context, text: String): Int? = try {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.report_text)).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    null
} catch (_: ActivityNotFoundException) {
    R.string.report_no_app
} catch (_: SecurityException) {
    R.string.report_no_app
} catch (_: RuntimeException) {
    R.string.report_too_long
}

private const val EXITS = 10
