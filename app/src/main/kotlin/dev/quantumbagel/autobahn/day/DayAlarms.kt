// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.assistant.day.Wakeups
import kotlinx.coroutines.launch

/**
 * Wakes the app for the next thing that is due, with one alarm of Android's for all of them. It is an alarm clock's (`setAlarmClock`), which
 * Android delivers on time in any battery mode and shows in the status bar. Without the permission it comes when Android finds the time.
 */
internal class DayAlarms(private val context: Context) : Wakeups {
    override fun set(atMs: Long?) {
        // Nobody has to be started with the phone, or by a changed clock, while nothing waits.
        ClockReceiver.enable(context, atMs != null)
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val wake = PendingIntent.getBroadcast(
            context, 0, Intent(context, DayReceiver::class.java).setAction(DayReceiver.WAKE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (atMs == null) return manager.cancel(wake)
        try {
            manager.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, openApp(context)), wake)
        } catch (e: SecurityException) {
            Log.w("Autobahn", "no exact alarms: ${e.javaClass.simpleName}")
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, wake)
        }
    }

    companion object {
        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Runs [work] on the app's own things, for as long as Android gives a receiver. */
private fun BroadcastReceiver.handle(context: Context, work: suspend DayOnPhone.() -> Unit) {
    val app = context.applicationContext as? AutobahnApplication ?: return
    val pending = goAsync()
    app.container.scope.launch {
        try {
            app.container.day.work()
        } finally {
            pending.finish()
        }
    }
}

/** Something is due, or a button of its notification was pressed. Only Autobahn's own intents reach it. */
class DayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(ID, 0)
        when (intent.action) {
            WAKE -> handle(context) { wake() }
            DONE -> handle(context) { answered(id, later = false) }
            LATER -> handle(context) { answered(id, later = true) }
        }
    }

    companion object {
        internal const val WAKE = "dev.quantumbagel.autobahn.day.WAKE"
        internal const val DONE = "dev.quantumbagel.autobahn.day.DONE"
        internal const val LATER = "dev.quantumbagel.autobahn.day.LATER"
        internal const val ID = "id"
    }
}

/**
 * The phone was started, Autobahn was updated, or the clock, the time zone or the permission changed: all of that loses or moves Android's
 * alarms. What passed meanwhile is told, and the next one is set. On only while something waits.
 */
class ClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in ACTIONS) handle(context) { wake() }
    }

    companion object {
        /** As in the manifest. Any other intent, which only Autobahn itself could send, does nothing. */
        private val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
        )

        internal fun enable(context: Context, on: Boolean) {
            val wanted = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            val receiver = ComponentName(context, ClockReceiver::class.java)
            val packages = context.packageManager
            if (packages.getComponentEnabledSetting(receiver) != wanted) packages.setComponentEnabledSetting(receiver, wanted, PackageManager.DONT_KILL_APP)
        }
    }
}
