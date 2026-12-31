// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.os.Build
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.carlink.CarRule
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.KeepScreenOn
import dev.quantumbagel.autobahn.panes.CarNow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.wire.Capability

/**
 * All that the car display shows until this car may be used ([CarNow.open]). [CarDashboard] isn't there meanwhile, so for the rest
 * of the app no car display is: nothing is shown, said or heard on it.
 */
@Composable
internal fun CarLocked(now: CarNow) {
    val dark = isSystemInDarkTheme()
    val palette = remember(dark) { ThemeResolver.resolve(ThemeRef(), dark) }
    AutobahnTheme(palette) {
        Box(Modifier.fillMaxSize().background(palette.background.toColor()).padding(Dash.space6), contentAlignment = Alignment.Center) {
            // Still finding out: a known car is through this in a moment.
            if (now.open == null) return@Box
            Column(Modifier.widthIn(max = 720.dp), Arrangement.spacedBy(Dash.space3), Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.window_phone_locked), style = MaterialTheme.typography.headlineMedium,
                    color = palette.onSurface.toColor(), textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() },
                )
                val why = when {
                    now.barred -> R.string.car_locked_android
                    now.leave == Leave.ASK -> R.string.car_locked_then_asks
                    now.leave == Leave.EACH_TIME -> R.string.car_locked_each_connection
                    now.leave == Leave.NO -> R.string.car_locked_not_allowed
                    else -> R.string.car_locked_android
                }
                Text(
                    stringResource(why), style = MaterialTheme.typography.titleLarge, color = palette.onSurfaceMuted.toColor(),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Apps go on behind the lock in an allowed car. */
@Composable
private fun appsGoOn(container: AppContainer): Boolean {
    val answer by container.prefs.answer.collectAsState()
    return answer?.appsWhileLocked == true && appsCanGoOn(container)
}

/** The one switch for apps, below the cars. Off at first, and it says why. */
@Composable
internal fun AppsWhileLocked(container: AppContainer) {
    val answer by container.prefs.answer.collectAsState()
    val on = answer?.appsWhileLocked ?: return
    val known by container.carsWhileLocked.state.collectAsState()
    if (!appsCanGoOn(container) || !on && known?.rules.orEmpty().none { it.allowed }) return
    SettingsGroup {
        SwitchRow(stringResource(R.string.car_locked_apps), on, detail = stringResource(R.string.car_locked_apps_detail)) { container.prefs.appsWhileLocked = it }
    }
}

/** Android here lets apps go on behind the lock, as far as the companion has said. */
@Composable
private fun appsCanGoOn(container: AppContainer): Boolean {
    val mode by container.windows.mode.collectAsState()
    return (mode as? ModeState.On)?.let { Capability.WHILE_LOCKED in it.capabilities } ?: (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
}

/** Asks about the car that is connected, once, over whatever the phone shows. Put off, it comes again with the next connection. */
@Composable
internal fun AskAboutCar(container: AppContainer) {
    val now by container.carWhileLocked.state.collectAsState()
    val putOff by container.carWhileLocked.putOff.collectAsState()
    val mark = now.mark?.takeIf { now.leave == Leave.ASK && now.open == true && now.stay != putOff } ?: return
    val apps = appsGoOn(container)
    val afterNo = stringResource(R.string.car_locked_after_no)
    AlertDialog(
        onDismissRequest = container.carWhileLocked::putOff,
        title = { Text(stringResource(R.string.car_locked_question)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                mark.name?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                Text(stringResource(if (apps) R.string.car_locked_means else R.string.car_locked_means_without_apps))
            }
        },
        confirmButton = { TextButton({ container.carsWhileLocked.answer(mark, true) }) { Text(stringResource(R.string.car_locked_allow)) } },
        dismissButton = {
            TextButton({
                container.carsWhileLocked.answer(mark, false)
                container.controller.tell(afterNo, onCar = false)
            }) { Text(stringResource(R.string.car_locked_deny)) }
        },
    )
}

/** Said in the setup, before there is a car. Nothing is answered beforehand: the first car could be a rental. */
@Composable
internal fun FirstCarWhileLocked(container: AppContainer) {
    val known = container.carsWhileLocked.state.collectAsState().value ?: return
    if (known.rules.isEmpty() && known.earlier.isEmpty()) Body(stringResource(R.string.car_locked_first))
}

/** The switches of the car called [key] on the Car display page. [connected]: it is the one that is connected. */
@Composable
internal fun CarLockSwitches(container: AppContainer, key: String?, connected: Boolean) {
    CarLockAnswers(container, key, connected)
    AppsOnACable(container)
}

/** What keeps the apps in a car going, where nothing else does. */
@Composable
private fun AppsOnACable(container: AppContainer) {
    val context = LocalContext.current
    val chrome by remember(context) { DisplayPreferences.get(context) }.chrome.collectAsState()
    if (KeepScreenOn.of(chrome.keepScreenOn) != KeepScreenOn.OFF && !appsGoOn(container)) Body(stringResource(R.string.car_apps_on_cable), muted = true)
}

@Composable
private fun CarLockAnswers(container: AppContainer, key: String?, connected: Boolean) {
    val cars = container.carsWhileLocked
    val known = cars.state.collectAsState().value ?: return
    val now by container.carWhileLocked.state.collectAsState()
    val mark = now.mark.takeIf { connected }
    if (mark != null) {
        if (mark.id == null) return Body(stringResource(R.string.car_locked_nameless), muted = true)
        val rule = cars.ruleFor(mark)
        if (rule != null) Switches(container, rule, certified = mark.certified) else SettingsGroup {
            AllowRow(now.leave == Leave.EACH_TIME, appsGoOn(container)) { cars.answer(mark, it) }
        }
        return
    }
    val rules = known.rules.filter { it.key != null && it.key == key }
    // The same names twice: two cars of a kind, or one whose certificate changed. Only when it was here tells them apart.
    for (rule in rules) Switches(container, rule, dated = rules.size > 1)
    if (rules.isEmpty() && key != null) known.earlier[key]?.let { allowed ->
        SettingsGroup { AllowRow(allowed, appsGoOn(container)) { cars.carryOver(it, setOf(key)) } }
    }
}

@Composable
private fun Switches(container: AppContainer, rule: CarRule, certified: Boolean = true, dated: Boolean = false) {
    val cars = container.carsWhileLocked
    val context = LocalContext.current
    if (dated) Body(
        stringResource(R.string.car_locked_last_used, DateUtils.formatDateTime(context, rule.lastUsedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)),
        muted = true,
    )
    SettingsGroup {
        AllowRow(rule.allowed, appsGoOn(container)) { cars.change(rule.copy(allowed = it)) }
        if (rule.allowed) SwitchRow(
            stringResource(R.string.car_locked_each), rule.eachTime || !certified, enabled = certified,
            detail = if (certified) null else stringResource(R.string.car_locked_unproven),
        ) { cars.change(rule.copy(eachTime = it)) }
    }
}

@Composable
private fun AllowRow(allowed: Boolean, apps: Boolean, onChange: (Boolean) -> Unit) = SwitchRow(
    stringResource(R.string.car_locked_setting), allowed,
    detail = stringResource(
        when {
            !allowed -> R.string.car_locked_detail_off
            apps -> R.string.car_locked_detail
            else -> R.string.car_locked_detail_without_apps
        },
    ),
    onChange = onChange,
)
