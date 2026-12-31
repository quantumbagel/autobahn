// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Keeps the phone's screen on while it charges or a car display runs ([carRuns]), unless the person turned that off, for as long as
 * this is composed and its window is on screen: the phone doesn't lock itself then, and the apps in the car go on. In the car's
 * picture that window is Autobahn's own on the car display, which holds the phone's screen on as well. Driving never matters.
 */
@Composable
internal fun KeepsScreenOn(carRuns: Boolean) {
    val context = LocalContext.current.applicationContext
    val wanted by remember(context) { DisplayPreferences.get(context) }.keepScreenOn.collectAsState()
    if (!wanted) return
    val charging by remember(context) { charging(context) }.collectAsState(initial = false)
    val on = carRuns || charging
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
