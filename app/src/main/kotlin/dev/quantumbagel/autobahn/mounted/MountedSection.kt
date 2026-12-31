// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow

/**
 * Autobahn as the home app. The row says what Android really does with it, in the warning colour while that is nothing yet.
 */
@Composable
internal fun MountedSection(homeApp: HomeApp) {
    val context = LocalContext.current
    var home by remember { mutableStateOf(homeApp.state) }
    var noSettings by remember { mutableStateOf(false) }
    // Android's dialog and page change this behind our back.
    LifecycleResumeEffect(homeApp) {
        home = homeApp.state
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { home = homeApp.state }
    SettingsGroup {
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
    }
}

private fun open(context: Context, page: Intent): Boolean = try {
    context.startActivity(page)
    true
} catch (_: ActivityNotFoundException) {
    false
}
