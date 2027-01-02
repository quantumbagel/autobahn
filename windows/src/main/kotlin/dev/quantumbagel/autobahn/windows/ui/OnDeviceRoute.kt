// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.windows.R
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuClient
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuController
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuState
import dev.quantumbagel.autobahn.windows.shizuku.StartFailure

/**
 * A [ShizukuController] for this app, talking to the real Shizuku, tied to the calling composition (its coroutines
 * end when it leaves). [TurnOnAppWindowsPage] attaches and detaches it with the page.
 */
@Composable
fun rememberShizukuController(apkPath: String): ShizukuController {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(apkPath, scope) { ShizukuController(ShizukuClient(context), apkPath, scope) }
}

/** What is going on or wrong now. It is read out when it changes. */
@Composable
internal fun Says(text: String) =
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge)

/**
 * The way to the helper on this phone, as stops on a line ([HelperRoad]). The stop that is next says what to do and has the one button
 * for it. [onAsked] is called before a press on it does anything.
 */
@Composable
internal fun OnDeviceRoute(state: ShizukuState, controller: ShizukuController, again: Boolean, stop: StopDrawing, onAsked: () -> Unit) {
    val stops = HelperRoad.stops(state, again)
    val now: @Composable ColumnScope.() -> Unit = { NextStep(state, controller, again && stops.size == 2, onAsked) }
    Column {
        for ((_, it) in stops) stop(it) { if (it.progress == StopProgress.NOW) now() }
    }
    // All stops are behind, and only the helper itself is missing. Or nobody has looked yet.
    if (stops.none { it.second.progress == StopProgress.NOW }) Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = now)
}

@Composable
private fun ColumnScope.NextStep(state: ShizukuState, controller: ShizukuController, again: Boolean, onAsked: () -> Unit) {
    val firstStart = state == ShizukuState.NotRunning && !again
    if (firstStart) Pairing() else Says(if (state == ShizukuState.NotRunning) stringResource(R.string.windows_shizuku_start_again) else sentence(state))
    if (state is ShizukuState.Failed || state is ShizukuState.OtherIdentity) ShizukuDetails(state)
    // Said where it is decided. The rest is under "What is this?".
    if (state == ShizukuState.NeedsPermission || state is ShizukuState.Denied || state == ShizukuState.Ready ||
        state is ShizukuState.Failed || state == ShizukuState.NotRunning
    ) Detail(stringResource(R.string.windows_guide_access))
    var noStore by remember(state) { mutableStateOf(false) }
    if (noStore) Says(stringResource(R.string.windows_shizuku_no_store))
    var notOpened by remember(state) { mutableStateOf(false) }
    if (notOpened) Says(stringResource(R.string.windows_shizuku_not_opened))
    val openShizuku: () -> Unit = { notOpened = !controller.openShizuku() }
    val getShizuku: () -> Unit = { noStore = !controller.getShizuku() }
    val action: Pair<Int, () -> Unit>? = when (state) {
        ShizukuState.NotRunning, ShizukuState.RunsAsRoot, is ShizukuState.OtherIdentity ->
            R.string.windows_shizuku_open to openShizuku

        is ShizukuState.Denied ->
            if (state.canAskAgain) R.string.windows_shizuku_allow to controller::allow
            else R.string.windows_shizuku_open to openShizuku

        ShizukuState.NeedsPermission -> R.string.windows_shizuku_allow to controller::allow
        ShizukuState.Ready -> R.string.windows_shizuku_turn_on to controller::turnOn
        is ShizukuState.Failed -> R.string.windows_shizuku_try_again to controller::turnOn
        ShizukuState.NotInstalled -> R.string.windows_shizuku_get to getShizuku
        ShizukuState.TooOld -> R.string.windows_shizuku_update to getShizuku
        ShizukuState.Checking, ShizukuState.Starting, ShizukuState.Started -> null
    }
    action?.let { (label, onClick) ->
        PageButton(
            stringResource(label),
            {
                onAsked()
                onClick()
            },
            Modifier.fillMaxWidth(), primary = true,
        )
    }
    if (firstStart) ShizukuGuide()
    else if (again && HelperRoad.next(state) == Milestone.RUNNING) {
        var pairing by rememberSaveable { mutableStateOf(false) }
        Disclosure(stringResource(R.string.windows_pair_help), pairing, { pairing = it }) {
            Pairing()
            ShizukuGuide()
        }
    }
}

/**
 * The first start of Shizuku, by its own guide (https://shizuku.rikka.app/guide/setup/, read on 1 January 2027) and the labels in its app.
 * The code has to be typed into its notification, because Android's page with the code has to stay open.
 */
@Composable
private fun Pairing() {
    Says(stringResource(R.string.windows_pair_intro))
    Steps(
        listOf(
            R.string.windows_pair_developer, R.string.windows_pair_wireless, R.string.windows_pair_open,
            R.string.windows_pair_code, R.string.windows_pair_start,
        ).map { stringResource(it) },
    ) { Text(it, style = MaterialTheme.typography.bodyLarge) }
}

/** What some makers' phones need besides is on Shizuku's own page. */
@Composable
private fun ShizukuGuide() {
    val browser = LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    // The handler throws where no app opens web pages.
    PageButton(
        stringResource(R.string.windows_pair_guide), { failed = runCatching { browser.openUri(SHIZUKU_GUIDE) }.isFailure }, Modifier.fillMaxWidth(),
    )
    if (failed) Says(stringResource(R.string.windows_pair_guide_failed))
}

private const val SHIZUKU_GUIDE = "https://shizuku.rikka.app/guide/setup/"

/** Things to do one after the other, numbered. */
@Composable
internal fun Steps(steps: List<String>, step: @Composable (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    steps.forEachIndexed { index, text ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "${index + 1}", Modifier.widthIn(min = 16.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { step(text) }
        }
    }
}

@Composable
private fun sentence(state: ShizukuState): String = stringResource(
    when (state) {
        ShizukuState.Checking -> R.string.windows_shizuku_checking
        ShizukuState.NotInstalled -> R.string.windows_shizuku_not_installed
        ShizukuState.NotRunning -> R.string.windows_shizuku_start_again
        ShizukuState.TooOld -> R.string.windows_shizuku_too_old
        ShizukuState.NeedsPermission -> R.string.windows_shizuku_needs_permission
        is ShizukuState.Denied ->
            if (state.canAskAgain) R.string.windows_shizuku_denied else R.string.windows_shizuku_denied_final

        ShizukuState.RunsAsRoot -> R.string.windows_shizuku_root
        is ShizukuState.OtherIdentity -> R.string.windows_shizuku_other_identity
        ShizukuState.Ready -> R.string.windows_shizuku_ready
        ShizukuState.Starting -> R.string.windows_shizuku_starting
        ShizukuState.Started -> R.string.windows_shizuku_started
        is ShizukuState.Failed -> when (state.failure) {
            is StartFailure.HelperExited, is StartFailure.Refused -> R.string.windows_shizuku_failed_exited
            is StartFailure.TimedOut -> R.string.windows_shizuku_failed_timed_out
            StartFailure.ShizukuStopped -> R.string.windows_shizuku_failed_stopped
            is StartFailure.NoAnswer -> R.string.windows_shizuku_failed_no_answer
            is StartFailure.CouldNotRun -> R.string.windows_shizuku_failed_could_not_run
            StartFailure.NotConnected -> R.string.windows_shizuku_failed_not_connected
        }
    },
)

/** The reason right under the sentence: a status, the launcher's own lines or a uid. */
@Composable
private fun ShizukuDetails(state: ShizukuState) {
    var lines: List<String> = emptyList()
    when (state) {
        is ShizukuState.OtherIdentity -> Detail(stringResource(R.string.windows_shizuku_details_uid, state.uid))
        is ShizukuState.Failed -> {
            val f = state.failure
            if (f is StartFailure.HelperExited) {
                Detail(stringResource(R.string.windows_shizuku_details_status, f.status))
                lines = f.lines
            }
            if (f is StartFailure.TimedOut) lines = f.lines
            f.detail?.let { Detail(stringResource(R.string.windows_guide_details_reason, it)) }
        }

        else -> Unit
    }
    if (lines.isNotEmpty()) Text(
        lines.joinToString("\n"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodyMedium,
    )
}
