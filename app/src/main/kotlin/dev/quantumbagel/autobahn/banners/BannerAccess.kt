// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.UserManager
import android.provider.Settings
import androidx.core.content.edit

/** The manifest-disabled component is the opt-in. A package-wide grant could be for media alone. */
internal class BannerAccess(private val context: Context) {
    private val component = ComponentName(context, BannerListenerService::class.java)
    private val preferences get() = context.getSharedPreferences("home_banners", Context.MODE_PRIVATE)

    /** Whether Android may bind the listener at all: some use of it below is on. */
    val listening: Boolean
        get() = context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Banners. Before there were other uses, the enabled component alone meant this one. */
    val enabled: Boolean get() = listening && preferences.getBoolean(BANNERS, true)

    /** The caller card, with a consent of its own. */
    val calls: Boolean get() = listening && preferences.getBoolean(CALLS, false)

    /** The next turn of a running route, with a consent of its own. */
    val turns: Boolean get() = listening && preferences.getBoolean(TURNS, false)

    /** Reading, answering and marking messages when the person asks the assistant to, with a consent of its own. It shows none by itself. */
    val assistant: Boolean get() = listening && preferences.getBoolean(ASSISTANT, false)
    val granted: Boolean
        get() = try {
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component) == true
        } catch (_: SecurityException) {
            false
        }
    val previews: Boolean get() = preferences.getBoolean("previews", false)
    val includePrivate: Boolean get() = preferences.getBoolean("private_previews", false)

    /** What the car display shows, apart from the phone. */
    val onCar: CarBanners
        get() = CarBanners.entries.firstOrNull { it.name == preferences.getString(ON_CAR, null) } ?: CarBanners.SAME

    /** Whether the car display goes on showing [onCar] while the phone is locked, not only the app. It does until it is turned off. */
    val onCarLocked: Boolean get() = onCarSays && preferences.getBoolean(ON_CAR_LOCKED, true)

    /** The car display says more than which app: by its own choice, or because the phone does. */
    val onCarSays: Boolean get() = onCar.names || (onCar == CarBanners.SAME && previews)

    /** All that may stay in memory and on the car display while the phone is locked. */
    val lockedDetail: BannerDetail get() = if (onCarLocked) onCar.detail ?: BannerDetail.TEXT else BannerDetail.APP

    /** Apps the person let in although their alerts do not say what kind they are. */
    val allowedApps: Set<String> get() = preferences.getStringSet(ALLOWED, null).orEmpty().toSet()

    fun allowApp(packageName: String, value: Boolean) = preferences.edit {
        putStringSet(ALLOWED, if (value) allowedApps + packageName else allowedApps - packageName)
    }

    fun reach(): BannerReach = reach(enabled)

    /** The same for another [use] of the listener. */
    fun reach(use: Boolean): BannerReach {
        val guard = context.getSystemService(KeyguardManager::class.java) ?: return BannerReach.NONE
        return BannerPolicy.reach(
            use, granted,
            started = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true,
            unlocked = !guard.isKeyguardLocked && !guard.isDeviceLocked &&
                    context.getSystemService(PowerManager::class.java)?.isInteractive == true,
            carSession = homeBanners.carSession,
            // The phone's own screen shows none of it meanwhile: it is dark, or shows its lock.
            carGoesOn = homeBanners.carGoesOn && preferences.getBoolean(ON_CAR_LOCKED, true),
        )
    }

    fun canReceive(): Boolean = reach() == BannerReach.OPEN

    fun enable(value: Boolean) {
        if (!value) {
            showPreviews(false)
            showOnCar(CarBanners.SAME)
        }
        use(BANNERS, value)
    }

    fun showCalls(value: Boolean) = use(CALLS, value)

    fun showTurns(value: Boolean) = use(TURNS, value)

    fun forAssistant(value: Boolean) = use(ASSISTANT, value)

    /** Turns one use on or off. The listener is on while any of them is. */
    private fun use(name: String, value: Boolean) {
        val now = mapOf(BANNERS to enabled, CALLS to calls, TURNS to turns, ASSISTANT to assistant) + (name to value)
        // Each is written out: the component being on must not turn another one on with it.
        preferences.edit { for ((use, on) in now) putBoolean(use, on) }
        context.packageManager.setComponentEnabledSetting(
            component,
            if (now.values.any { it }) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
    }

    fun showPreviews(value: Boolean) {
        homeBanners.clearHistory()
        preferences.edit {
            putBoolean("previews", value)
            if (!value && !onCar.names) remove("private_previews")
        }
    }

    fun showOnCar(value: CarBanners) {
        homeBanners.clearHistory()
        preferences.edit {
            putString(ON_CAR, value.name)
            if (!value.names && !previews) remove("private_previews")
        }
    }

    fun showOnCarLocked(value: Boolean) = preferences.edit { putBoolean(ON_CAR_LOCKED, value) }

    fun showPrivate(value: Boolean) {
        homeBanners.clearHistory()
        preferences.edit { putBoolean("private_previews", (previews || onCar.names) && value) }
    }

    fun openAndroidSettings(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
            if (open(detail)) return true
        }
        return open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun open(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        const val BANNERS = "banners"
        const val CALLS = "calls"
        const val TURNS = "turns"
        const val ASSISTANT = "assistant"
        const val ON_CAR = "car"
        const val ON_CAR_LOCKED = "car_locked"
        const val ALLOWED = "allowed_apps"
    }
}
