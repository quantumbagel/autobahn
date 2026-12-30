// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.Title
import dev.quantumbagel.autobahn.assistant.gate.Grant

/** How many features still wait for something. */
val AssistantSettingsUiState.needsWaiting: Int get() = needs.count { it.step != NeedStep.READY }

@Composable
internal fun needsSummary(state: AssistantSettingsUiState): String {
    val waiting = state.needsWaiting
    return if (waiting == 0) stringResource(R.string.assistant_ready_all)
    else pluralStringResource(R.plurals.assistant_ready_waiting, waiting, waiting)
}

/** One row per feature with what it is for, how it stands and one button; and one button for all that Android can ask here. */
@Composable
internal fun ReadyForCarPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val ask = rememberPermissionQuestions { onIntent(SettingsIntent.PermissionsAnswered(it)) }
    Note(stringResource(R.string.assistant_ready_intro))
    Announced { if (state.needsWaiting == 0) Note(stringResource(R.string.assistant_ready_all)) }
    // The same for each of them, so it is said once.
    if (state.needs.any { it.step == NeedStep.SWITCH }) Note(stringResource(R.string.assistant_ready_switch))
    val questions = state.needs.filter { it.step == NeedStep.ASK }
    if (questions.size > 1) BigButton(
        stringResource(R.string.assistant_ready_allow_all), null,
        { ask(questions.flatMap { it.missing }.distinct()) }, Modifier.fillMaxWidth(), primary = true,
    )
    state.needs.forEach { row ->
        key(row.need.id) {
            NeedCard(row) { if (row.step == NeedStep.ASK) ask(row.missing) else onIntent(SettingsIntent.OpenNeed(row.need.id)) }
        }
    }
    AppsBeforehand(state, onIntent)
}

/** The one question per app, answered here instead of on the way. On is what a yes to it allows. */
@Composable
private fun AppsBeforehand(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val allowed = state.apps.count { it.controlGranted && it.shareGranted }
    val summary = if (allowed == 0) stringResource(R.string.assistant_ready_apps_none)
    else pluralStringResource(R.plurals.assistant_ready_apps_allowed, allowed, allowed)
    Disclosure(stringResource(R.string.assistant_ready_apps), summary) {
        Note(stringResource(R.string.assistant_ready_apps_why))
        AppList(state) { app ->
            SwitchRow(app.label, null, app.controlGranted && app.shareGranted) { on ->
                listOf(Grant.CONTROL, Grant.SHARE_SCREEN).forEach { onIntent(SettingsIntent.SetGrant(app.packageName, it, on)) }
            }
        }
    }
}

@Composable
private fun NeedCard(row: NeedRow, onPress: () -> Unit) {
    val title = stringResource(row.need.title)
    val (state, button) = when (row.step) {
        NeedStep.READY -> R.string.assistant_ready_allowed to null
        NeedStep.ASK -> null to R.string.assistant_ready_allow
        NeedStep.REFUSED -> R.string.assistant_ready_refused to R.string.assistant_assisted_app_info
        NeedStep.SWITCH -> null to R.string.assistant_ready_open
        NeedStep.RESTRICTED -> R.string.assistant_ready_restricted to R.string.assistant_assisted_app_info
        NeedStep.STUCK -> R.string.assistant_ready_stuck to R.string.assistant_assisted_open
    }
    Column(
        Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Title(title)
            BodyText(stringResource(row.need.reason), muted = true)
            Announced { state?.let { BodyText(stringResource(it)) } }
        }
        button?.let {
            val label = stringResource(it)
            BigButton(label, null, onPress, description = stringResource(R.string.assistant_ready_button_for, label, title), onCard = true)
        }
    }
}

/**
 * Asks for permissions, one question of Android's after another. [onAnswer] gets those that were refused without a question: Android
 * stops asking after the second no, and then only App info helps.
 */
@Composable
fun rememberPermissionQuestions(onAnswer: (refusedSilently: Set<String>) -> Unit): (List<String>) -> Unit {
    val activity: Activity? = LocalActivity.current
    fun explains(permission: String) = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    var refusedBefore by remember { mutableStateOf(emptyList<String>()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        onAnswer(answers.filter { (permission, granted) -> !granted && permission !in refusedBefore && !explains(permission) }.keys)
    }
    return remember(launcher, activity) {
        { permissions ->
            refusedBefore = permissions.filter(::explains)
            launcher.launch(permissions.toTypedArray())
        }
    }
}
