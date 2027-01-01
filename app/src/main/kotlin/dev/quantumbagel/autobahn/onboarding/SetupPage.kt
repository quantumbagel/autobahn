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
import dev.quantumbagel.autobahn.assistant.android.settings.NeedRow
import dev.quantumbagel.autobahn.assistant.android.settings.NeedStep
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.isSetUp
import dev.quantumbagel.autobahn.assistant.android.settings.needsWaiting
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.prefs.AppPrefs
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
    val prefs by container.prefs.state.collectAsState()
    val car = carSetup(certificate, prefs)
    val assistant = !state.isSetUp
    // Music comes with the notifications, so nobody who allows those is asked for it as well.
    val waiting = state.needsWaiting.sortedBy { it.need.id == "music" }
    val done = state.needs.filter { it.step == NeedStep.READY }
    val left = listOf(car == CarSetup.MISSING, assistant).count { it } + waiting.size
    // App windows is always done here: without it there is nothing but its own page.
    val all = 2 + state.needs.size + if (car == CarSetup.MISSING || car == CarSetup.DONE) 1 else 0
    if (car != null) Column(Modifier.padding(horizontal = Dash.space1), Arrangement.spacedBy(Dash.space2)) {
        Text(
            if (left == 0) stringResource(R.string.setup_all_ready) else stringResource(R.string.setup_progress, all - left, all),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, LocalPalette.current.onSurface.toColor(), style = MaterialTheme.typography.titleLarge,
        )
        LaneProgress(all - left, all)
    }
    if (left > 0) SettingsGroup {
        val setUp = stringResource(R.string.setup_do_set_up)
        if (car == CarSetup.MISSING) SettingRow(stringResource(R.string.setup_car), detail = stringResource(R.string.setup_car_why), action = setUp, next = true) { onOpen(SettingsPage.CAR_SCREEN) }
        if (assistant) SettingRow(stringResource(R.string.settings_assistant), detail = stringResource(R.string.setup_assistant_why), action = setUp, next = car != CarSetup.MISSING) {
            onOpen(SettingsPage.ASSISTANT)
        }
        for (row in waiting) key(row.need.id) {
            SettingRow(
                stringResource(row.need.title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                detail = stringResource(row.says), action = stringResource(row.step.button), next = car != CarSetup.MISSING && !assistant && row == waiting.first(),
                warning = row.step == NeedStep.RESTRICTED || row.step == NeedStep.STUCK,
            ) { if (row.step == NeedStep.ASK) ask(row.missing) else runtime.onSettingsIntent(SettingsIntent.OpenNeed(row.need.id)) }
        }
    }
    if (waiting.any { it.step == NeedStep.SWITCH }) Note(stringResource(R.string.setup_switch))
    if (car == CarSetup.OFFERED) {
        SectionTitle(stringResource(R.string.setup_if_you_like))
        SettingsGroup {
            SettingRow(stringResource(R.string.setup_car), detail = stringResource(R.string.setup_car_why), action = stringResource(R.string.setup_do_set_up)) {
                onOpen(SettingsPage.CAR_SCREEN)
            }
        }
    }
    SectionTitle(stringResource(R.string.setup_done))
    SettingsGroup {
        if (car == CarSetup.DONE) GroupRow(stringResource(R.string.setup_car), end = { DoneMark() })
        if (!assistant) GroupRow(stringResource(R.string.settings_assistant), end = { DoneMark() })
        for (row in done) key(row.need.id) { GroupRow(stringResource(row.need.title), end = { DoneMark() }) }
        val mode by container.windows.mode.collectAsState()
        SettingRow(
            stringResource(R.string.settings_app_windows), value = stringResource(SettingsLabels.appWindowsState(mode)),
            detail = stringResource(R.string.apps_windows_detail), end = { DoneMark() },
        ) { onOpen(SettingsPage.APP_WINDOWS) }
    }
}

/** What Setup says about the car. */
internal enum class CarSetup { DONE, MISSING, OFFERED, HIDDEN }

/**
 * Autobahn is complete without a car, so it is offered until somebody starts with it, and no longer once its line on Home was put away.
 * A certificate that was there and can't be used is missing. Null until both are known.
 */
internal fun carSetup(certificate: IdentityStatus?, prefs: AppPrefs?): CarSetup? = when {
    certificate == null || prefs == null -> null
    certificate is IdentityStatus.Ready -> CarSetup.DONE
    certificate != IdentityStatus.None -> CarSetup.MISSING
    prefs.carLineClosed -> CarSetup.HIDDEN
    else -> CarSetup.OFFERED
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
    val prefs by container.prefs.state.collectAsState()
    val car = carSetup(certificate, prefs) ?: return null
    return listOf(car == CarSetup.MISSING, !state.isSetUp).count { it } + state.needsWaiting.size
}

@get:StringRes
internal val NeedStep.button: Int
    get() = when (this) {
        NeedStep.READY, NeedStep.ASK, NeedStep.SWITCH -> R.string.setup_do_allow
        NeedStep.REFUSED, NeedStep.RESTRICTED, NeedStep.STUCK -> R.string.setup_do_open
    }

/** What it is for, or what the person does where the button leads, once they were there without it. */
@get:StringRes
internal val NeedRow.says: Int
    get() = when (step) {
        NeedStep.READY, NeedStep.ASK -> need.reason
        NeedStep.SWITCH -> need.switch?.how ?: need.reason
        NeedStep.REFUSED -> need.refused ?: R.string.setup_refused
        NeedStep.RESTRICTED -> R.string.setup_restricted_detail
        NeedStep.STUCK -> R.string.setup_stuck
    }
