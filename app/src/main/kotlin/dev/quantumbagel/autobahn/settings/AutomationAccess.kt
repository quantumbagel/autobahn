// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import dev.quantumbagel.autobahn.onboarding.button
import dev.quantumbagel.autobahn.onboarding.says
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/** Android's leave to start and stop music, the one permission that an automation can need, as Setup knows it. */
internal class MusicAccess(private val need: NeedRow, private val allow: () -> Unit) {
    private val given: Boolean get() = need.step == NeedStep.READY

    /**
     * In a [SettingsGroup], under an action that plays or pauses: Allow, and once that was done here, that it's done. Nothing for
     * whoever allowed it before.
     */
    @Composable
    fun Row() {
        var asked by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(given) { if (!given) asked = true }
        val spoken = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        if (!given) {
            val helps = need.step == NeedStep.RESTRICTED || need.step == NeedStep.STUCK
            SettingRow(
                stringResource(R.string.automation_needs_music), spoken, detail = if (helps) stringResource(need.says) else null, warning = helps,
                action = stringResource(need.step.button), onClick = allow,
            )
        } else if (asked) GroupRow(
            stringResource(R.string.automation_has_music), spoken,
            end = { Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(24.dp), LocalPalette.current.accent.toColor()) },
        )
    }
}

/** [MusicAccess] as it is now, also after a visit to Android's settings, and with it what the automations say about it. */
@Composable
internal fun musicAccess(container: AppContainer): MusicAccess? {
    val runtime = container.assistant.runtime
    val settings by runtime.settings.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        runtime.onSettingsIntent(SettingsIntent.Refresh)
        container.assistant.refreshAutomations()
    }
    val need = settings.needs.firstOrNull { it.need.id == "music" } ?: return null
    return remember(runtime, need) { MusicAccess(need) { runtime.onSettingsIntent(SettingsIntent.OpenNeed(need.need.id)) } }
}
