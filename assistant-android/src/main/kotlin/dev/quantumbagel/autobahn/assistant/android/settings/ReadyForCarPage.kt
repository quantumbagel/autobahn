// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.PHONE_TARGET
import dev.quantumbagel.autobahn.assistant.android.ui.Title
import dev.quantumbagel.autobahn.assistant.port.OwnPage

/** How many features still wait for something. */
val AssistantSettingsUiState.needsWaiting: Int get() = needs.count { it.step != NeedStep.READY }

@Composable
internal fun needsSummary(state: AssistantSettingsUiState): String {
    val waiting = state.needsWaiting
    return if (waiting == 0) stringResource(R.string.assistant_ready_all)
    else pluralStringResource(R.plurals.assistant_ready_waiting, waiting, waiting)
}

/**
 * All that Android has to allow, in one place. First a card for each thing that is missing, with what it is for and one button; below them
 * what is there already, in one line that opens.
 */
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
    state.needs.waiting().forEach { rows ->
        key(rows.first().need.id) {
            NeedCard(rows) { ids ->
                if (rows.first().step == NeedStep.ASK) ask(rows.flatMap { it.missing }) else onIntent(SettingsIntent.OpenNeeds(ids))
            }
        }
    }
    val allowed = state.needs.filter { it.step == NeedStep.READY }
    val names = allowed.map { stringResource(it.need.title) }
    if (allowed.isNotEmpty()) Disclosure(stringResource(R.string.assistant_ready_allowed), names.joinToString(", ")) {
        allowed.forEach { row ->
            Column(Modifier.padding(horizontal = 16.dp).semantics(mergeDescendants = true) {}) {
                Title(stringResource(row.need.title))
                BodyText(stringResource(row.need.reason), muted = true)
            }
        }
        Note(stringResource(R.string.assistant_ready_take_back))
        BigButton(stringResource(R.string.assistant_assisted_app_info), null, { onIntent(SettingsIntent.OpenAppInfo) }, Modifier.fillMaxWidth())
    }
    NavRow(stringResource(R.string.assistant_ready_apps), stringResource(R.string.assistant_ready_apps_why)) { onIntent(SettingsIntent.SetUp(OwnPage.APPS)) }
}

/** [rows] have one access of Android's in common. If there are several, the person picks which of them they want with it. */
@Composable
private fun NeedCard(rows: List<NeedRow>, onPress: (ids: Set<String>) -> Unit) {
    val one = rows.singleOrNull()?.need
    val title = stringResource(one?.title ?: R.string.assistant_ready_notifications)
    var left by remember { mutableStateOf(emptySet<String>()) }
    val wanted = rows.map { it.need.id }.toSet() - left
    val (state, button) = when (rows.first().step) {
        NeedStep.READY -> null to null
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
            BodyText(stringResource(one?.reason ?: R.string.assistant_ready_notifications_why), muted = true)
            Announced { state?.let { BodyText(stringResource(it)) } }
        }
        if (one == null) rows.forEach { row ->
            val id = row.need.id
            // What comes with any of the others is nobody's to leave out.
            if (row.need.switch?.forAll == false) Column(Modifier.semantics(mergeDescendants = true) {}) {
                Title(stringResource(row.need.title))
                BodyText(stringResource(row.need.reason), muted = true)
            } else CheckRow(stringResource(row.need.title), stringResource(row.need.reason), id in wanted) { left = if (it) left - id else left + id }
        }
        button?.let {
            val label = stringResource(it)
            BigButton(
                label, null, { onPress(wanted) }, enabled = wanted.isNotEmpty(),
                description = stringResource(R.string.assistant_ready_button_for, label, title), onCard = true,
            )
        }
    }
}

@Composable
private fun CheckRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = PHONE_TARGET).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(checked = checked, onCheckedChange = null)
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
        Title(title)
        BodyText(detail, muted = true)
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
