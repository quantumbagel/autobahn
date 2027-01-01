// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
import dev.quantumbagel.autobahn.settings.GroupRow
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SettingsLabels
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.LaneProgress
import dev.quantumbagel.autobahn.ui.SectionTitle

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
    val done = state.needs.filter { it.step == NeedStep.READY }
    val left = listOf(car, assistant).count { it } + waiting.size
    // App windows is always done here: without it there is nothing but its own page.
    val all = 3 + state.needs.size
    if (certificate != null) Column(Modifier.padding(horizontal = Dash.space1), Arrangement.spacedBy(Dash.space2)) {
        Text(
            if (left == 0) stringResource(R.string.setup_all_ready) else stringResource(R.string.setup_progress, all - left, all),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, LocalPalette.current.onSurface.toColor(), style = MaterialTheme.typography.titleLarge,
        )
        LaneProgress(all - left, all)
    }
    if (left > 0) SettingsGroup {
        val setUp = stringResource(R.string.setup_do_set_up)
        if (car) SettingRow(stringResource(R.string.setup_car), detail = stringResource(R.string.setup_car_why), action = setUp, next = true) { onOpen(SettingsPage.CAR_SCREEN) }
        if (assistant) SettingRow(stringResource(R.string.settings_assistant), detail = stringResource(R.string.setup_assistant_why), action = setUp, next = !car) {
            onOpen(SettingsPage.ASSISTANT)
        }
        for (row in waiting) key(row.need.id) {
            SettingRow(
                stringResource(row.need.title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                detail = stringResource(row.says), action = stringResource(row.step.button), next = !car && !assistant && row == waiting.first(),
                warning = row.step == NeedStep.RESTRICTED || row.step == NeedStep.STUCK,
            ) { if (row.step == NeedStep.ASK) ask(row.missing) else runtime.onSettingsIntent(SettingsIntent.OpenNeed(row.need.id)) }
        }
    }
    if (waiting.any { it.step == NeedStep.SWITCH }) Note(stringResource(R.string.setup_switch))
    SectionTitle(stringResource(R.string.setup_done))
    SettingsGroup {
        if (certificate != null && !car) GroupRow(stringResource(R.string.setup_car), end = { DoneMark() })
        if (!assistant) GroupRow(stringResource(R.string.settings_assistant), end = { DoneMark() })
        for (row in done) key(row.need.id) { GroupRow(stringResource(row.need.title), end = { DoneMark() }) }
        val mode by container.windows.mode.collectAsState()
        SettingRow(
            stringResource(R.string.settings_app_windows), value = stringResource(SettingsLabels.appWindowsState(mode)),
            detail = stringResource(R.string.apps_windows_detail), end = { DoneMark() },
        ) { onOpen(SettingsPage.APP_WINDOWS) }
    }
}

@Composable
private fun DoneMark() = Icon(painterResource(R.drawable.ic_check), contentDescription = stringResource(R.string.setup_done), Modifier.size(24.dp), LocalPalette.current.accent.toColor())

/** How much of Setup is still missing; null until that is known. */
@Composable
internal fun setupLeft(container: AppContainer): Int? {
    val certificate by container.certificate.collectAsState()
    val state by container.assistant.runtime.settings.collectAsState()
    // What Android allows may have changed since anybody looked.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { container.assistant.runtime.onSettingsIntent(SettingsIntent.Refresh) }
    LaunchedEffect(certificate) { container.assistant.runtime.onSettingsIntent(SettingsIntent.Refresh) }
    val known = certificate ?: return null
    return listOf(known !is IdentityStatus.Ready, !state.assistantReady).count { it } + state.needsWaiting.size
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
