// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.onboarding.SetupDevice
import dev.quantumbagel.autobahn.onboarding.rememberNotificationPermission
import dev.quantumbagel.autobahn.settings.FoldGroup
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SwitchRow

/** The two ways Autobahn opens without a tap, together: what the closed row says. */
internal enum class StartupState(@get:StringRes val label: Int) {
    OFF(R.string.mounted_off),
    ON(R.string.mounted_on),

    /** Something is turned on that Android does not do yet, so nothing would happen. */
    UNFINISHED(R.string.mounted_unfinished);

    companion object {
        fun of(home: HomeAppState, onPower: Boolean, way: OpenWay): StartupState = when {
            home == HomeAppState.OFFERED || (onPower && way == OpenWay.NONE) -> UNFINISHED
            home == HomeAppState.HELD || onPower -> ON
            else -> OFF
        }
    }
}

/**
 * Autobahn as the home app, and opening it when charging starts. Both say on their own row what Android really does with
 * them, and in the warning colour when that is nothing yet.
 */
@Composable
internal fun MountedSection(homeApp: HomeApp, power: OpenOnPower) {
    val context = LocalContext.current
    var home by remember { mutableStateOf(homeApp.state) }
    var looks by remember { mutableIntStateOf(0) }
    var noSettings by remember { mutableStateOf(false) }
    // Android's dialogs and pages change all of this behind our back.
    LifecycleResumeEffect(homeApp) {
        home = homeApp.state
        looks++
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { home = homeApp.state }
    // The same question, or Android's page for it, as in Setup.
    val askNotifications = rememberNotificationPermission { looks++ }
    val on by power.on.collectAsState()

    val way = remember(looks, home) { power.way }
    val startup = StartupState.of(home, on, way)
    val unfinished = startup == StartupState.UNFINISHED

    FoldGroup(
        stringResource(R.string.mounted_title),
        value = if (unfinished) null else stringResource(startup.label),
        detail = if (unfinished) stringResource(startup.label) else null, warning = unfinished,
    ) {
        val note = when {
            noSettings -> R.string.mounted_home_none
            home == HomeAppState.HELD -> null
            home == HomeAppState.OFFERED -> R.string.mounted_home_offered
            else -> R.string.mounted_home_off
        }
        SwitchRow(
            stringResource(R.string.mounted_home), home != HomeAppState.OFF,
            detail = note?.let { stringResource(it) }, warning = home == HomeAppState.OFFERED,
        ) { wanted ->
            noSettings = false
            if (wanted) homeApp.offer()?.let(ask::launch) else homeApp.withdraw()
            home = homeApp.state
        }
        if (home == HomeAppState.OFFERED) SettingRow(stringResource(R.string.mounted_home_choose)) {
            noSettings = !open(context, HomeApp.settings())
        }
        val opens = when (way) {
            OpenWay.BY_ITSELF -> R.string.mounted_power_home
            OpenWay.NOTIFICATION -> R.string.mounted_power_notification
            OpenWay.NONE -> R.string.mounted_power_none
        }
        SwitchRow(
            stringResource(R.string.mounted_power), on,
            detail = if (on) stringResource(opens) else null, warning = on && way == OpenWay.NONE,
            onChange = power::set,
        )
        if (on && way == OpenWay.NONE) SettingRow(stringResource(R.string.mounted_notifications)) {
            if (!askNotifications()) SetupDevice(context).notificationSettings()
        }
    }
}

private fun open(context: Context, page: Intent): Boolean = try {
    context.startActivity(page)
    true
} catch (_: ActivityNotFoundException) {
    false
}
