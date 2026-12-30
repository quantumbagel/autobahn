// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.settings.AndroidSwitch
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed

/**
 * What timers, reminders and alarms need Android to allow, in one place for whichever page asks for it.
 *
 * From Android 13 on nothing has to be asked for them to come in time: [exactAlarms] comes with the installation (`USE_EXACT_ALARM`), which
 * Android has for apps whose timers and alarms people rely on. Android 12 has a switch for it, which is on until somebody turns it off.
 * [notifications] is only for the phone: there one shows what is due and has its Stop. In the car the display and the speakers do that.
 */
class DayPermissions(private val context: Context) {
    val exactAlarms: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    val notifications: Boolean get() = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    /** Nothing at the volume of alarms can be heard on this phone. */
    val alarmsMuted: Boolean get() = context.getSystemService(AudioManager::class.java)?.getStreamVolume(AudioManager.STREAM_ALARM) == 0

    /**
     * Its row on the page "Ready for the car". What rings in the car needs none of this. It is for what is still to come when the person has
     * left the car and has only the phone.
     */
    fun needs(): List<CarNeed> {
        val asked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        val page = exactAlarmPage()
        if (asked.isEmpty() && page == null) return emptyList()
        val switch = page?.let {
            object : AndroidSwitch {
                override fun on() = exactAlarms
                override fun open() {
                    runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }

                override val restricted = false
            }
        }
        return listOf(CarNeed("day", R.string.day_reminders_and_timers, if (page == null) R.string.day_need_notifications else R.string.day_need_exact, asked, switch))
    }

    /** Android's page with the switch for [exactAlarms]. Null where there is none. */
    fun exactAlarmPage(): Intent? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2) null
    else Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))
}
