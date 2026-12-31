// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager

/**
 * What timers, reminders and alarms need Android to allow, in one place for whichever page asks for it.
 *
 * Nothing has to be asked for them to come in time: `USE_EXACT_ALARM` comes with the installation, which Android has for apps whose timers and
 * alarms people rely on. [notifications] is only for the phone: there one shows what is due and has its Stop. In the car the display and the
 * speakers do that.
 */
class DayPermissions(private val context: Context) {
    val notifications: Boolean get() = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    /** Nothing at the volume of alarms can be heard on this phone. */
    val alarmsMuted: Boolean get() = context.getSystemService(AudioManager::class.java)?.getStreamVolume(AudioManager.STREAM_ALARM) == 0
}
