// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.panes.CarNow
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.render.KeyFocusHost
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor

/**
 * Until this car may be used ([CarNow.open]), it can end projection without gaining access to the dashboard.
 */
@Composable
internal fun CarLocked(container: AppContainer, now: CarNow) {
    val dark = isSystemInDarkTheme()
    val palette = remember(dark) { ThemeResolver.resolve(ThemeRef(), dark) }
    AutobahnTheme(palette) {
        KeyFocusHost(Modifier.fillMaxSize().background(palette.background.toColor()).padding(Dash.space6)) {
            // Still finding out: a known car is through this in a moment.
            if (now.open == null) return@KeyFocusHost
            Column(Modifier.align(Alignment.Center).widthIn(max = 720.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    Arrangement.spacedBy(Dash.space3), Alignment.CenterHorizontally,
                ) {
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
                // As on the App windows gate, a knob press meant for the previous screen only lights Exit.
                val exit = remember { FocusRequester() }
                FocusSurface(exit, asks = true)
                CompositionLocalProvider(
                    LocalDashSurface provides DashSurface.CAR,
                    LocalEdgeHost provides EdgeHost(stopSimulated = container.developer?.stopSimulated),
                ) {
                    Box(Modifier.padding(top = Dash.space6).widthIn(max = PAGE_WIDTH).focusRequester(exit).focusGroup()) {
                        ExitButton(container)
                    }
                }
            }
        }
    }
}

/** Asks about the car that is connected, once, over whatever the phone shows. Put off, it comes again with the next connection. */
@Composable
internal fun AskAboutCar(container: AppContainer) {
    val now by container.carWhileLocked.state.collectAsState()
    val putOff by container.carWhileLocked.putOff.collectAsState()
    val mark = now.mark?.takeIf { now.leave == Leave.ASK && now.open == true && now.stay != putOff } ?: return
    val afterNo = stringResource(R.string.car_locked_after_no)
    Question(
        stringResource(R.string.car_locked_question),
        confirm = stringResource(R.string.car_locked_allow), dismiss = stringResource(R.string.car_locked_deny),
        onConfirm = { container.carsWhileLocked.answer(mark, true) },
        onDismiss = {
            container.carsWhileLocked.answer(mark, false)
            container.controller.tell(afterNo, onCar = false)
        },
        onAway = container.carWhileLocked::putOff,
    ) {
        mark.name?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        QuestionText(stringResource(R.string.car_locked_means))
    }
}

/** The switches of the car called [key] on the Car page. [connected]: it is the one that is connected. */
@Composable
internal fun CarLockSwitches(container: AppContainer, key: String?, connected: Boolean) {
    CarLockAnswers(container, key, connected)
    // What keeps the apps in a car going, and that the phone isn't locked meanwhile.
    val context = LocalContext.current
    val screenOn by remember(context) { DisplayPreferences.get(context) }.keepScreenOn.collectAsState()
    Note(stringResource(if (screenOn) R.string.car_apps_screen_on else R.string.car_apps_screen_off))
}

@Composable
private fun CarLockAnswers(container: AppContainer, key: String?, connected: Boolean) {
    val cars = container.carsWhileLocked
    val known = cars.state.collectAsState().value ?: return
    val now by container.carWhileLocked.state.collectAsState()
    val mark = now.mark.takeIf { connected }
    if (mark != null) {
        if (mark.id == null) return Note(stringResource(R.string.car_locked_nameless))
        val rule = cars.ruleFor(mark)
        SettingsGroup { AllowRow(rule?.allowed == true) { if (rule == null) cars.answer(mark, it) else cars.change(rule.copy(allowed = it)) } }
        if (rule?.allowed == true && !mark.certified) Note(stringResource(R.string.car_locked_unproven))
        return
    }
    val rules = known.rules.filter { it.key != null && it.key == key }
    // The same names twice: two cars of a kind, or one whose certificate changed. Only when it was here tells them apart.
    for (rule in rules) {
        if (rules.size > 1) {
            val at = DateUtils.formatDateTime(LocalContext.current, rule.lastUsedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
            Note(stringResource(R.string.car_locked_last_used, at))
        }
        SettingsGroup { AllowRow(rule.allowed) { cars.change(rule.copy(allowed = it)) } }
    }
}

@Composable
private fun AllowRow(allowed: Boolean, onChange: (Boolean) -> Unit) = SwitchRow(
    stringResource(R.string.car_locked_setting), allowed,
    detail = stringResource(if (allowed) R.string.car_locked_detail else R.string.car_locked_detail_off),
    onChange = onChange,
)
