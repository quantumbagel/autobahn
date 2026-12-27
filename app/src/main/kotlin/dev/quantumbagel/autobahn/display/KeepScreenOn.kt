// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.annotation.StringRes
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.prefs.PreloadedAppPrefs
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.settings.ChoiceRow
import dev.quantumbagel.autobahn.settings.FoldGroup
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** When Autobahn keeps the phone's screen from turning off by itself. The person's choice; driving never matters. */
internal enum class KeepScreenOn(@get:StringRes val label: Int) {
    OFF(R.string.keep_screen_off),
    WHILE_CHARGING(R.string.keep_screen_charging),
    ALWAYS(R.string.keep_screen_always);

    fun holds(charging: Boolean): Boolean = this == ALWAYS || (this == WHILE_CHARGING && charging)

    companion object {
        /**
         * What was [chosen], else what suits the place: a device that is the dashboard stays on while it is plugged in.
         * A phone that feeds a car display is mostly in a pocket or a tray, so there it is asked for.
         */
        fun of(chosen: KeepScreenOn?, usedOn: StartChoice?): KeepScreenOn =
            chosen ?: if (usedOn == StartChoice.THIS_DEVICE) WHILE_CHARGING else OFF
    }
}

/**
 * Keeps the screen on, as the setting says, while this is composed and its window is on screen. In the car's picture
 * that window is Autobahn's own on the car display, which holds the phone's screen on as well.
 */
@Composable
internal fun KeepsScreenOn(prefs: PreloadedAppPrefs) {
    val context = LocalContext.current.applicationContext
    val chrome by remember(context) { DisplayPreferences.get(context) }.chrome.collectAsState()
    val answer by prefs.answer.collectAsState()
    val setting = KeepScreenOn.of(chrome.keepScreenOn, answer?.choice)
    if (setting == KeepScreenOn.OFF) return
    val charging by remember(context) { charging(context) }.collectAsState(initial = false)
    val on = setting.holds(charging)
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** Whether the phone is plugged in, now and at every change. */
private fun charging(context: Context): Flow<Boolean> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(intent.action == Intent.ACTION_POWER_CONNECTED)
        }
    }
    val changes = IntentFilter(Intent.ACTION_POWER_CONNECTED).apply { addAction(Intent.ACTION_POWER_DISCONNECTED) }
    ContextCompat.registerReceiver(context, receiver, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
    // The system keeps the last battery report; asking for it registers nothing.
    val now = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    trySend((now?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
    awaitClose { context.unregisterReceiver(receiver) }
}.conflate()

/** The setting, for the Dashboard page: closed to its present value. */
@Composable
internal fun KeepScreenOnSetting(prefs: DisplayPreferences, usedOn: StartChoice?) {
    val chrome by prefs.chrome.collectAsState()
    val current = KeepScreenOn.of(chrome.keepScreenOn, usedOn)
    FoldGroup(
        stringResource(R.string.keep_screen_title), Modifier.selectableGroup(), value = stringResource(current.label),
    ) {
        for (choice in KeepScreenOn.entries) {
            val detail = when (choice) {
                KeepScreenOn.OFF -> R.string.keep_screen_off_detail
                KeepScreenOn.WHILE_CHARGING -> null
                KeepScreenOn.ALWAYS -> R.string.keep_screen_always_detail
            }
            ChoiceRow(
                stringResource(choice.label), selected = choice == current, detail = detail?.let { stringResource(it) },
            ) {
                prefs.updateChrome { it.copy(keepScreenOn = choice) }
            }
        }
    }
}
