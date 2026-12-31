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
import androidx.annotation.StringRes
import androidx.core.content.edit
import dev.quantumbagel.autobahn.R

/**
 * The one consent to the phone's notifications, and its only owner. One yes covers all that [ASKS] names: who has a message, calls, the
 * next turn, messages for the assistant, and seeing and controlling what plays, which Android gives with the same access. Whoever asks for
 * it shows [ASKS] in the row with the button, and that calls [allow].
 *
 * The component is off in the manifest, and turning it on is the yes. A grant for the whole package could be for media alone.
 */
internal class BannerAccess(private val context: Context) {
    private val component = ComponentName(context, BannerListenerService::class.java)
    private val preferences get() = context.getSharedPreferences("home_banners", Context.MODE_PRIVATE)

    /** The person said yes in Autobahn. */
    val enabled: Boolean
        get() = context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Android lets it look, too. */
    val granted: Boolean
        get() = try {
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component) == true
        } catch (_: SecurityException) {
            false
        }

    /** All that the consent covers works. */
    val on: Boolean get() = enabled && granted

    /** How much of a message the displays show. Only the app, until the person chooses more. */
    var shows: BannerDetail
        get() = BannerDetail.entries.firstOrNull { it.name == preferences.getString(SHOWS, null) } ?: BannerDetail.APP
        set(value) {
            homeBanners.clearHistory()
            preferences.edit { putString(SHOWS, value.name) }
        }

    fun reach(): BannerReach {
        val guard = context.getSystemService(KeyguardManager::class.java) ?: return BannerReach.NONE
        return BannerPolicy.reach(
            enabled, granted,
            started = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true,
            unlocked = !guard.isKeyguardLocked && !guard.isDeviceLocked &&
                    context.getSystemService(PowerManager::class.java)?.isInteractive == true,
            carSession = homeBanners.carSession,
            // The phone's own screen shows none of it meanwhile: it is dark, or shows its lock.
            carGoesOn = homeBanners.carGoesOn,
        )
    }

    /** The yes, from the button beside [ASKS]. Opens Android's switch unless that is on. False: this phone has no such page. */
    fun allow(): Boolean {
        use(true)
        return granted || openAndroidSettings()
    }

    /** Ends all of it. The next yes starts with only the app again. */
    fun turnOff() {
        preferences.edit { remove(SHOWS) }
        use(false)
    }

    private fun use(on: Boolean) = context.packageManager.setComponentEnabledSetting(
        component,
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
        PackageManager.DONT_KILL_APP,
    )

    private fun openAndroidSettings(): Boolean {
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

    companion object {
        /** What the yes covers, in plain words. It stands beside every button that asks for it. */
        @StringRes
        val ASKS: Int = R.string.notifications_consent
        private const val SHOWS = "shows"
    }
}
