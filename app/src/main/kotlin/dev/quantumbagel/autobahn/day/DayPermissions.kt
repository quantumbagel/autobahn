// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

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

    /** Android's page with the switch for [exactAlarms]. Null where there is none. */
    fun exactAlarmPage(): Intent? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2) null
    else Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))
}
