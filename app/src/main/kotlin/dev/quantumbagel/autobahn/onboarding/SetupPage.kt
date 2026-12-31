// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsUiState
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.NeedRow
import dev.quantumbagel.autobahn.assistant.android.settings.NeedStep
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.needsWaiting
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.ui.Body

/**
 * Setup: a row for each thing that is still missing, with what it is for and a button, and gone once it is there. The car's
 * certificate and the assistant have pages of their own, and what Android has to allow is allowed here. In the car nobody can be asked,
 * so all of it is here beforehand, as far as something would use it ([dev.quantumbagel.autobahn.assistant.android.settings.CarNeed]).
 */
@Composable
internal fun SetupPage(container: AppContainer, onOpen: (SettingsPage) -> Unit) {
    val runtime = container.assistant.runtime
    val certificate by container.certificate.collectAsState()
    val state by runtime.settings.collectAsState()
    // Back from Android's settings, and once it is known whether there is a car.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { runtime.onSettingsIntent(SettingsIntent.Refresh) }
    LaunchedEffect(certificate) { runtime.onSettingsIntent(SettingsIntent.Refresh) }
    val ask = rememberPermissionQuestions { runtime.onSettingsIntent(SettingsIntent.PermissionsAnswered(it)) }
    val car = certificate != null && certificate !is IdentityStatus.Ready
    val assistant = !state.assistantReady
    // Music comes with the notifications, so nobody who allows those is asked for it as well.
    val waiting = state.needsWaiting.sortedBy { it.need.id == "music" }
    if (car || assistant || waiting.isNotEmpty()) SettingsGroup {
        val setUp = stringResource(R.string.setup_do_set_up)
        if (car) SettingRow(stringResource(R.string.setup_car), detail = stringResource(R.string.setup_car_why), action = setUp) { onOpen(SettingsPage.CAR_SCREEN) }
        if (assistant) SettingRow(stringResource(R.string.settings_assistant), detail = stringResource(R.string.setup_assistant_why), action = setUp) {
            onOpen(SettingsPage.ASSISTANT)
        }
        for (row in waiting) key(row.need.id) {
            SettingRow(
                stringResource(row.need.title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                detail = stringResource(row.says), action = stringResource(row.step.button),
                warning = row.step == NeedStep.RESTRICTED || row.step == NeedStep.STUCK,
            ) { if (row.step == NeedStep.ASK) ask(row.missing) else runtime.onSettingsIntent(SettingsIntent.OpenNeed(row.need.id)) }
        }
    }
    if (waiting.any { it.step == NeedStep.SWITCH }) Note(stringResource(R.string.setup_switch))
    if (certificate != null && !car && !assistant && waiting.isEmpty()) {
        Body(stringResource(R.string.setup_all_ready), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** It has a service and a key. Whether it is on is the person's choice, on its own page. */
private val AssistantSettingsUiState.assistantReady: Boolean
    get() = settings.provider.target() != null && credentials[CredentialField.PROVIDER_KEY] is VaultState.Configured

@get:StringRes
private val NeedStep.button: Int
    get() = when (this) {
        NeedStep.READY, NeedStep.ASK, NeedStep.SWITCH -> R.string.setup_do_allow
        NeedStep.REFUSED, NeedStep.RESTRICTED, NeedStep.STUCK -> R.string.setup_do_open
    }

/** What it is for, or what the person does where the button leads, once they were there without it. */
@get:StringRes
private val NeedRow.says: Int
    get() = when (step) {
        NeedStep.READY, NeedStep.ASK -> need.reason
        NeedStep.SWITCH -> need.switch?.how ?: need.reason
        NeedStep.REFUSED -> need.refused ?: R.string.setup_refused
        NeedStep.RESTRICTED -> R.string.setup_restricted_detail
        NeedStep.STUCK -> R.string.setup_stuck
    }
