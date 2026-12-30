// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.Display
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

/** Autobahn on the phone's own screen while it is not in front there: when charging starts, and an automation's notice. */
internal class AndroidPhone(private val context: Context, private val homeApp: HomeApp) {
    private val notifications: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    /** As the launcher does it, so an activity that exists comes forward and no second one is made. */
    private fun launch(): Intent? =
        if (homeApp.held) HomeApp.goHome() else context.packageManager.getLaunchIntentForPackage(context.packageName)

    /** Asks Android to bring Autobahn to the front on the phone's own screen. It may do nothing. */
    fun bringToFront() {
        val intent = launch() ?: return
        try {
            val onPhone = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            context.startActivity(intent, onPhone.toBundle())
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "could not come to the front: ${e.javaClass.simpleName}")
        }
    }

    /** Charging started, and Android did not let Autobahn open by itself. */
    fun offerDashboard() = leave(
        ID, launch(), context.getString(R.string.power_open_title), context.getString(R.string.power_open_text), OFFER_MS,
    )

    /** A car is connected of which the person hasn't said whether it may be used while the phone is locked: Autobahn asks. */
    fun offerCarQuestion() = leave(
        ID_CAR, launch(), context.getString(R.string.car_locked_question), context.getString(R.string.car_locked_question_open),
    )

    fun forgetCarQuestion() {
        notifications?.cancel(ID_CAR)
    }

    /** An automation's notice while no display shows the dashboard. False: notifications are off. */
    fun tell(text: String): Boolean = leave(ID_NOTICE, launch(), context.getString(R.string.automation_notice_title), text)

    private fun leave(id: Int, intent: Intent?, title: String, text: String, forMs: Long = 0): Boolean {
        val manager = notifications?.takeIf { it.areNotificationsEnabled() } ?: return false
        if (intent == null) return false
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.phone_page_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_window)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(forMs)
            .build()
        return try {
            manager.notify(id, notification)
            true
        } catch (e: SecurityException) {
            Log.w("Autobahn", "could not leave a notification: ${e.javaClass.simpleName}")
            false
        }
    }

    private companion object {
        const val CHANNEL = "phone-steps"
        const val ID = 4201
        const val ID_NOTICE = 4203
        const val ID_CAR = 4204

        /** That long after charging started nobody waits for Autobahn any more. */
        const val OFFER_MS = 10 * 60_000L
    }
}
