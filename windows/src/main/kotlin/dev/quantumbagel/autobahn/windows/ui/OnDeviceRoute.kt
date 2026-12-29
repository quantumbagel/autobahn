// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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

/** Something is under way: a spinner and one sentence. */
@Composable
internal fun Progress(text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.heightIn(min = 56.dp),
    ) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * Set up on this phone: one sentence for the state and at most one main action, with what it gives the helper in a line
 * above the button. [onAsked] is called before a press on it does anything.
 */
@Composable
internal fun OnDeviceRoute(state: ShizukuState, controller: ShizukuController, onAsked: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val sentence = sentence(state)
        if (state == ShizukuState.Checking || state == ShizukuState.Starting || state == ShizukuState.Started) {
            Progress(sentence)
        } else {
            Text(
                sentence,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        var noStore by remember(state) { mutableStateOf(false) }
        if (noStore) Text(stringResource(R.string.windows_shizuku_no_store), style = MaterialTheme.typography.bodyLarge)
        var notOpened by remember(state) { mutableStateOf(false) }
        if (notOpened) Text(stringResource(R.string.windows_shizuku_not_opened), style = MaterialTheme.typography.bodyLarge)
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
            Text(
                stringResource(R.string.windows_guide_access),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = {
                    onAsked()
                    onClick()
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text(stringResource(label)) }
        }
    }
}

@Composable
private fun sentence(state: ShizukuState): String = stringResource(
    when (state) {
        ShizukuState.Checking -> R.string.windows_shizuku_checking
        ShizukuState.NotInstalled -> R.string.windows_shizuku_not_installed
        ShizukuState.NotRunning -> R.string.windows_shizuku_not_running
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
            is StartFailure.CouldNotRun -> R.string.windows_shizuku_failed_could_not_run
            StartFailure.NotConnected -> R.string.windows_shizuku_failed_not_connected
        }
    },
)

/** The technical side of the on-device route, for the page's Details: status, the launcher's lines, a reason, a uid. */
@Composable
internal fun ShizukuDetails(state: ShizukuState) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val texts = ArrayList<String>()
    var lines: List<String> = emptyList()
    when (state) {
        is ShizukuState.OtherIdentity -> texts += stringResource(R.string.windows_shizuku_details_uid, state.uid)
        is ShizukuState.Failed -> {
            val f = state.failure
            if (f is StartFailure.HelperExited) {
                texts += stringResource(R.string.windows_shizuku_details_status, f.status)
                lines = f.lines
            }
            if (f is StartFailure.TimedOut) lines = f.lines
            f.detail?.let { texts += stringResource(R.string.windows_guide_details_reason, it) }
        }

        else -> Unit
    }
    texts.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
    if (lines.isNotEmpty()) {
        Text(
            lines.joinToString("\n"),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = muted,
        )
    }
}

/** Whether [ShizukuDetails] has anything to show for [state]. */
internal fun hasShizukuDetails(state: ShizukuState): Boolean = when (state) {
    is ShizukuState.OtherIdentity -> true
    is ShizukuState.Failed -> state.failure.let {
        it.detail != null || it is StartFailure.HelperExited || (it is StartFailure.TimedOut && it.lines.isNotEmpty())
    }

    else -> false
}
