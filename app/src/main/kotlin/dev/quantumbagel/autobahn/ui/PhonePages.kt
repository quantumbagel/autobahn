// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.mounted.HomeApp
import dev.quantumbagel.autobahn.prefs.SettingsPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A settings page asked for on the phone's own screen, from outside the settings: by a window or by Talk. The request waits until
 * the phone shows it ([shown]). Nothing on the car display asks for one, because the phone is put away there. Main thread.
 */
class PhonePages {
    private val requested = MutableStateFlow<SettingsPage?>(null)

    /** The page to show, until [shown]. */
    val request: StateFlow<SettingsPage?> = requested.asStateFlow()

    fun open(page: SettingsPage) {
        requested.value = page
    }

    fun shown(page: SettingsPage) {
        requested.compareAndSet(page, null)
    }
}

/** Asks about a car while Autobahn isn't in front on the phone's own screen. */
internal class AndroidPhone(private val context: Context, private val homeApp: HomeApp) {
    private val notifications: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    /** As the launcher does it, so an activity that exists comes forward and no second one is made. */
    private fun launch(): Intent? =
        if (homeApp.held) HomeApp.goHome() else context.packageManager.getLaunchIntentForPackage(context.packageName)

    /** A car is connected of which the person hasn't said whether it may be used while the phone is locked: Autobahn asks. */
    fun offerCarQuestion() {
        val manager = notifications?.takeIf { it.areNotificationsEnabled() } ?: return
        val intent = launch() ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.phone_page_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_window)
            .setContentTitle(context.getString(R.string.car_locked_question))
            .setContentText(context.getString(R.string.car_locked_question_open))
            .setContentIntent(PendingIntent.getActivity(context, ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(ID, notification)
        } catch (e: SecurityException) {
            Log.w("Autobahn", "could not leave a notification: ${e.javaClass.simpleName}")
        }
    }

    fun forgetCarQuestion() {
        notifications?.cancel(ID)
    }

    private companion object {
        const val CHANNEL = "phone-steps"
        const val ID = 4204
    }
}
