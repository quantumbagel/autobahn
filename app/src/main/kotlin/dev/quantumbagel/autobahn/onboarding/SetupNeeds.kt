// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.settings.AndroidSwitch
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.places.LocationAccess

/** What the app's own features need from Android, a row each on Setup. [forCar]: there is a car. [restricted]: this copy came from no store. */
internal fun setupNeeds(context: Context, forCar: () -> Boolean, restricted: () -> Boolean): List<CarNeed> = listOf(
    notificationNeed(context, restricted),
    CarNeed("location", R.string.setup_location, R.string.setup_location_why, LocationAccess.PRECISE) { it },
    CarNeed("own_notifications", R.string.setup_own, R.string.setup_own_why, listOf(Manifest.permission.POST_NOTIFICATIONS)) { forCar() },
    batteryNeed(context, forCar),
)

/** The one consent to other apps' notifications, whose owner is [BannerAccess]. */
private fun notificationNeed(context: Context, restricted: () -> Boolean): CarNeed {
    val access = BannerAccess(context)
    return CarNeed(
        "notifications", R.string.setup_notifications, BannerAccess.ASKS,
        switch = object : AndroidSwitch {
            override fun on() = access.on

            override fun open() = if (access.allow()) null else R.string.notifications_unavailable

            override val restricted get() = restricted()
        },
    )
}

/**
 * Only a car session lasts long enough in the background for Android's limits to end it. "Restricted", which a person or the phone's maker
 * can have set, ends everything there.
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
            override fun open(): Int? {
                val opened = if (barred()) context.openAppInfo() else {
                    context.openAndroid(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))) ||
                            context.openAndroid(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
                return if (opened) null else R.string.setup_battery_unavailable
            }

            override val how get() = R.string.setup_battery_how.takeIf { barred() }
            override val restricted = false
        },
    ) { forCar() || barred() }
}
