// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.StringRes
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import dev.quantumbagel.autobahn.settings.RowNote
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SettingsLabels
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.SectionTitle

/** Home already has what it needs. Offer the other features here before the phone goes into a pocket. */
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
    val mode by container.windows.mode.collectAsState()
    Text(
        stringResource(R.string.setup_all_ready), Modifier.padding(horizontal = Dash.space1),
        LocalPalette.current.onSurface.toColor(), style = MaterialTheme.typography.titleLarge,
    )
    SettingsGroup {
        SettingRow(
            stringResource(R.string.settings_app_windows), value = stringResource(SettingsLabels.appWindowsState(mode)),
            detail = stringResource(R.string.apps_windows_detail),
        ) { onOpen(SettingsPage.APP_WINDOWS) }
    }

    // A certificate that stopped working deserves attention even though a car is optional.
    if (car == CarSetup.DONE) SettingsGroup {
        SettingRow(stringResource(R.string.setup_car), detail = stringResource(R.string.certificate_state_ready)) { onOpen(SettingsPage.CAR_SCREEN) }
    }
    if (car == CarSetup.MISSING) SettingsGroup {
        SettingRow(
            stringResource(R.string.setup_car), detail = stringResource(R.string.setup_car_repair), warning = true,
            action = stringResource(R.string.setup_do_open),
        ) { onOpen(SettingsPage.CAR_SCREEN) }
    }
    if (car == CarSetup.OFFERED || !state.isSetUp) {
        SectionTitle(stringResource(R.string.setup_if_you_like))
        SettingsGroup {
            val setUp = stringResource(R.string.setup_do_set_up)
            if (car == CarSetup.OFFERED) SettingRow(
                stringResource(R.string.setup_car), detail = stringResource(R.string.setup_car_why), action = setUp,
            ) { onOpen(SettingsPage.CAR_SCREEN) }
            if (!state.isSetUp) SettingRow(
                stringResource(R.string.settings_assistant), detail = stringResource(R.string.setup_assistant_why), action = setUp,
            ) { onOpen(SettingsPage.ASSISTANT) }
        }
    }

    // Notification access includes music. Keep the narrower choice available on its own.
    val waiting = state.needsWaiting.sortedBy { it.need.id == "music" }
    if (waiting.isNotEmpty()) {
        SectionTitle(stringResource(R.string.setup_optional_permissions))
        SettingsGroup {
            for (row in waiting) key(row.need.id) {
                SettingRow(
                    stringResource(row.need.title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    detail = stringResource(row.says), action = stringResource(row.step.button),
                    warning = row.step == NeedStep.RESTRICTED || row.step == NeedStep.STUCK,
                ) {
                    if (row.step == NeedStep.ASK) ask(row.request)
                    else runtime.onSettingsIntent(SettingsIntent.OpenNeed(row.need.id))
                }
                row.openFailure?.let { RowNote(stringResource(it)) }
                if (row.upgradingLocation && row.step == NeedStep.ASK) {
                    val context = LocalContext.current
                    var failed by remember { mutableStateOf(false) }
                    SettingRow(
                        stringResource(R.string.setup_do_restricted),
                        detail = stringResource(if (failed) R.string.setup_info_unavailable else R.string.setup_location_info),
                        warning = failed,
                    ) { failed = !context.openAppInfo() }
                }
            }
        }
        if (waiting.any { it.step == NeedStep.SWITCH && it.openFailure == null }) Note(stringResource(R.string.setup_switch))
    }

    val done = state.needs.filter { it.step == NeedStep.READY }
    if (done.isNotEmpty() || state.isSetUp) {
        SectionTitle(stringResource(R.string.setup_done))
        SettingsGroup {
            if (state.isSetUp) SettingRow(
                stringResource(R.string.settings_assistant),
                value = stringResource(if (state.settings.enabled) R.string.apps_state_on else R.string.apps_state_off),
            ) { onOpen(SettingsPage.ASSISTANT) }
            for (row in done) key(row.need.id) {
                if (row.need.id == "notifications" || row.need.id == "music") {
                    SettingRow(stringResource(row.need.title), detail = stringResource(R.string.setup_manage_access)) { onOpen(SettingsPage.APPS) }
                } else GroupRow(stringResource(row.need.title), end = { DoneMark() })
            }
        }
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
        NeedStep.READY, NeedStep.ASK -> if (upgradingLocation) R.string.setup_location_precise else need.reason
        NeedStep.SWITCH -> need.switch?.how ?: need.reason
        NeedStep.REFUSED -> if (upgradingLocation) R.string.setup_location_refused else need.refused ?: R.string.setup_refused
        NeedStep.RESTRICTED -> R.string.setup_restricted_detail
        NeedStep.STUCK -> R.string.setup_stuck
    }
