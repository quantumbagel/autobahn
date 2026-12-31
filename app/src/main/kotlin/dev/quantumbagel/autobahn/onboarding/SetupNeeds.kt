// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.R as AssistantR
import dev.quantumbagel.autobahn.assistant.android.settings.AndroidSwitch
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.day.DayPermissions
import dev.quantumbagel.autobahn.places.LocationAccess

/** What the app's own features need from Android, a card each on Setup. [forCar]: there is a car. [restricted]: this copy came from no store. */
internal fun setupNeeds(context: Context, forCar: () -> Boolean, restricted: () -> Boolean): List<CarNeed> = listOfNotNull(
    notificationNeed(context, restricted),
    CarNeed("location", R.string.setup_location, R.string.setup_location_why, LocationAccess.PRECISE) { it },
    CarNeed("own_notifications", R.string.setup_own, R.string.setup_own_why, listOf(Manifest.permission.POST_NOTIFICATIONS)) { it || forCar() }
        .takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
    exactAlarmNeed(context),
    batteryNeed(context, forCar),
)

/** The one consent to other apps' notifications, whose owner is [BannerAccess]. */
private fun notificationNeed(context: Context, restricted: () -> Boolean): CarNeed {
    val access = BannerAccess(context)
    return CarNeed(
        "notifications", R.string.setup_notifications, BannerAccess.ASKS,
        switch = object : AndroidSwitch {
            override fun on() = access.on

            override fun open() {
                access.allow()
            }

            override val how = AssistantR.string.assistant_need_switch
            override val restricted get() = restricted()
        },
    )
}

/** Android 12 has a switch for alarms that come to the minute, which is on until somebody turns it off. */
private fun exactAlarmNeed(context: Context): CarNeed? {
    val permissions = DayPermissions(context)
    val page = permissions.exactAlarmPage() ?: return null
    return CarNeed(
        "exact_alarms", R.string.day_reminders_and_timers, R.string.setup_exact_why,
        switch = object : AndroidSwitch {
            override fun on() = permissions.exactAlarms

            override fun open() {
                context.openAndroid(page)
            }

            override val how = AssistantR.string.assistant_need_switch
            override val restricted = false
        },
    ) { it }
}

/**
 * Only a car session lasts long enough in the background for Android's limits to end it. "Restricted", which a person or the phone's maker
 * can have set, ends everything there, timers too.
 */
private fun batteryNeed(context: Context, forCar: () -> Boolean): CarNeed {
    fun barred() = context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
    return CarNeed(
        "battery", R.string.setup_battery, R.string.setup_battery_why,
        switch = object : AndroidSwitch {
            override fun on() =
                !barred() && context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) != false

            /** The one question Android asks for this; a store would not allow it, and this app is in none. */
            @SuppressLint("BatteryLife")
            override fun open() {
                if (barred()) context.openAppInfo()
                else if (!context.openAndroid(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null)))) {
                    context.openAndroid(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }

            override val how get() = R.string.setup_battery_how.takeIf { barred() }
            override val restricted = false
        },
    ) { forCar() || barred() }
}
