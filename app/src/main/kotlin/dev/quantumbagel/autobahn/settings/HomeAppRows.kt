// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.content.ActivityNotFoundException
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
import dev.quantumbagel.autobahn.home.HomeApp
import dev.quantumbagel.autobahn.home.HomeAppState
import dev.quantumbagel.autobahn.onboarding.openAndroid

/**
 * Autobahn as the home app, among the rows of Display. The row says what Android really does with it, in the warning colour while that is nothing yet.
 */
@Composable
internal fun HomeAppRows(homeApp: HomeApp) {
    val context = LocalContext.current
    var home by remember { mutableStateOf(homeApp.state) }
    var noSettings by remember { mutableStateOf(false) }
    // Android's dialog and page change this behind our back.
    LifecycleResumeEffect(homeApp) {
        home = homeApp.state
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { home = homeApp.state }
    val note = when {
        noSettings -> R.string.home_app_none
        home == HomeAppState.HELD -> null
        home == HomeAppState.OFFERED -> R.string.home_app_offered
        else -> R.string.home_app_off
    }
    SwitchRow(
        stringResource(R.string.home_app), home != HomeAppState.OFF,
        detail = note?.let { stringResource(it) }, warning = home == HomeAppState.OFFERED,
    ) { wanted ->
        noSettings = false
        if (wanted) {
            try {
                homeApp.offer()?.let(ask::launch)
            } catch (_: ActivityNotFoundException) {
                noSettings = true
            } catch (_: SecurityException) {
                noSettings = true
            }
        } else homeApp.withdraw()
        home = homeApp.state
    }
    if (home == HomeAppState.OFFERED) SettingRow(stringResource(R.string.home_app_choose)) {
        noSettings = !context.openAndroid(HomeApp.settings())
    }
}
