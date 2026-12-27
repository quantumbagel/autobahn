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
import dev.quantumbagel.autobahn.panes.storeIntent
import dev.quantumbagel.autobahn.prefs.SettingsPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Opens a settings page on the phone from anywhere, for a press on the car display above all. The request waits until
 * the phone shows it ([shown]), so it is not lost when Autobahn is not in front there or has no activity at all.
 *
 * While nobody has shown it, Autobahn is first asked to the front, and because Android may refuse that to an app in the
 * background without saying so, a notification then stands in for it. Main thread.
 */
class PhonePages(private val scope: CoroutineScope, private val phone: Phone) {
    interface Phone {
        /** Asks Android to bring Autobahn to the front on the phone's own screen. It may do nothing. */
        fun bringToFront()

        /** Leaves a notification that opens Autobahn. */
        fun remind()

        fun forgetReminder()
    }

    private val requested = MutableStateFlow<SettingsPage?>(null)
    private var waiting: Job? = null

    /** The page to show, until [shown]. */
    val request: StateFlow<SettingsPage?> = requested.asStateFlow()

    fun open(page: SettingsPage) {
        requested.value = page
        waiting?.cancel()
        waiting = scope.launch {
            delay(IN_FRONT_MS) // In front already, the phone has shown it by now.
            phone.bringToFront()
            delay(REFUSED_MS)
            phone.remind()
        }
    }

    fun shown(page: SettingsPage) {
        if (!requested.compareAndSet(page, null)) return
        waiting?.cancel()
        waiting = null
        phone.forgetReminder()
    }

    companion object {
        const val IN_FRONT_MS = 200L
        const val REFUSED_MS = 1_500L
    }
}

/** [PhonePages.Phone] on Android. */
internal class AndroidPhone(private val context: Context, private val homeApp: HomeApp) : PhonePages.Phone {
    private val notifications: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    /** As the launcher does it, so an activity that exists comes forward and no second one is made. */
    private fun launch(): Intent? =
        if (homeApp.held) HomeApp.goHome() else context.packageManager.getLaunchIntentForPackage(context.packageName)

    override fun bringToFront() {
        val intent = launch() ?: return
        try {
            val onPhone = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            context.startActivity(intent, onPhone.toBundle())
        } catch (e: RuntimeException) {
            Log.w("Autobahn", "could not come to the front: ${e.javaClass.simpleName}")
        }
    }

    override fun remind() {
        leave(ID, launch(), context.getString(R.string.phone_page_windows_title), context.getString(R.string.phone_page_windows_text))
    }

    /** Charging started, and Android did not let Autobahn open by itself. */
    fun offerDashboard() = leave(
        ID, launch(), context.getString(R.string.power_open_title), context.getString(R.string.power_open_text), OFFER_MS,
    )

    /** Android keeps an app in the background from opening another one, so the person opens [packageName] from here. */
    fun offerApp(packageName: String, label: String) = leave(
        ID_APP, context.packageManager.getLaunchIntentForPackage(packageName),
        context.getString(R.string.phone_app_title, label), context.getString(R.string.phone_app_text), OFFER_MS,
    )

    /** The same for the store page of an app that is not installed. */
    fun offerStore(packageName: String, label: String) = leave(
        ID_APP, storeIntent(packageName),
        context.getString(R.string.phone_store_title, label), context.getString(R.string.phone_store_text), OFFER_MS,
    )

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

    override fun forgetReminder() {
        notifications?.cancel(ID)
    }

    private companion object {
        const val CHANNEL = "phone-steps"
        const val ID = 4201
        const val ID_APP = 4202
        const val ID_NOTICE = 4203

        /** An app asked for longer ago is hardly wanted any more. */
        const val OFFER_MS = 10 * 60_000L
    }
}
