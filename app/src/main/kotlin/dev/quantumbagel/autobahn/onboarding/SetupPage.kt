// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SecondaryButton

/**
 * Setup: a card for each thing that is still missing, with what it is for and one button, and gone once it is there. The car's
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
    if (car) SetupCard(R.string.setup_car, R.string.setup_car_why, R.string.setup_do_set_up) { onOpen(SettingsPage.CAR_SCREEN) }
    if (assistant) SetupCard(R.string.settings_assistant, R.string.setup_assistant_why, R.string.setup_do_set_up) { onOpen(SettingsPage.ASSISTANT) }
    // Music comes with the notifications, so nobody who allows those is asked for it as well.
    for (row in state.needsWaiting.sortedBy { it.need.id == "music" }) key(row.need.id) {
        SetupCard(row.need.title, row.need.reason, row.step.button, row.todo) {
            if (row.step == NeedStep.ASK) ask(row.missing) else runtime.onSettingsIntent(SettingsIntent.OpenNeed(row.need.id))
        }
    }
    if (certificate != null && !car && !assistant && state.needsWaiting.isEmpty()) {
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
        NeedStep.REFUSED, NeedStep.RESTRICTED -> R.string.setup_do_restricted
        NeedStep.STUCK -> R.string.setup_do_android
    }

/** What the person does there, where the page that opens doesn't say it itself. */
@get:StringRes
private val NeedRow.todo: Int?
    get() = when (step) {
        NeedStep.READY, NeedStep.ASK -> null
        NeedStep.SWITCH -> need.switch?.how
        NeedStep.REFUSED -> R.string.setup_refused
        NeedStep.RESTRICTED -> R.string.setup_restricted_detail
        NeedStep.STUCK -> R.string.setup_stuck
    }

@Composable
private fun SetupCard(@StringRes title: Int, @StringRes reason: Int, @StringRes button: Int, @StringRes todo: Int? = null, onPress: () -> Unit) {
    val palette = LocalPalette.current
    val name = stringResource(title)
    val label = stringResource(button)
    val spoken = stringResource(R.string.setup_button_for, label, name)
    Column(
        Modifier.fillMaxWidth().clip(Dash.control).background(palette.surfaceRaised.toColor()).padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(Dash.space1)) {
            Text(
                name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(),
            )
            Body(stringResource(reason), muted = true)
            todo?.let { Body(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
        SecondaryButton(label, onPress, Modifier.semantics { contentDescription = spoken }, onCard = true)
    }
}
