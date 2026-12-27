// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.AlarmClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue

/**
 * What keeps the `:app` suite safe on a device you use. The suite runs inside the real app process on the app's
 * real data: clear Autobahn's own data (`pm clear dev.quantumbagel.autobahn`) by hand before
 * [S1a_FirstLaunchBlockedTest], and only that package's; nothing in the suite clears, stops,
 * uninstalls or disables any other package, changes a setting, a permission or the lock, or copies pixels or text of a
 * third-party app.
 *
 * Home needs App windows, so [Device.launch] needs the companion running. S1a and S5a start without it. S1a, S5a, S5b and
 * S5c start it themselves, with the app's own command, and leave it running (`adb shell pkill autobahn-appwin` ends it).
 *
 * Instrumentation arguments (`-e name value`):
 * - `clockPackage`: the Clock app to use (default: whoever handles `ACTION_SHOW_ALARMS`, else AOSP DeskClock).
 * - `matrixTap true`: allow a tap to be forwarded into the content area of a **third-party** app. Off by default: a tap
 *   into the real Clock could toggle one of your alarms. Every tap-accuracy check uses `:probe`.
 */
object Args {
    fun string(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    fun flag(name: String, default: Boolean = false): Boolean = string(name)?.equals("true", true) ?: default
}

object ClockApp {
    const val AOSP = "com.android.deskclock"

    /** The Clock app of this device, found the way an app would: whoever shows the alarms. */
    fun resolve(): String {
        Args.string("clockPackage")?.let { return it }
        val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
        val candidates = pm.queryIntentActivities(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0)
            .map { it.activityInfo.packageName }
            .filter { it != "android" && pm.getLaunchIntentForPackage(it) != null }
            .distinct()
        return candidates.firstOrNull() ?: AOSP
    }
}

object ThirdParty {
    /** A tap forwarded into a third-party app's content only with `-e matrixTap true`. */
    fun tapsAllowed(): Boolean = Args.flag("matrixTap")
}

object Probe {
    const val PACKAGE = "dev.quantumbagel.autobahn.probe"

    fun installed(): Boolean = try {
        InstrumentationRegistry.getInstrumentation().targetContext.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun assumeInstalled() = assumeTrue("install :probe first (adb install -r probe-debug.apk)", installed())
}

object DeviceLock {
    private fun keyguard() =
        InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(KeyguardManager::class.java)

    val isSecure: Boolean get() = keyguard().isDeviceSecure

    /** Fails at once, with the reason, when the device is locked; a test never enters a PIN or changes the lock. */
    fun requireUnlocked() {
        val k = keyguard()
        val end = SystemClock.uptimeMillis() + 2_000
        while (k.isKeyguardLocked && SystemClock.uptimeMillis() < end) SystemClock.sleep(100)
        if (k.isKeyguardLocked || k.isDeviceLocked) {
            fail(
                "The device is locked (isKeyguardLocked=${k.isKeyguardLocked} isDeviceLocked=${k.isDeviceLocked} " +
                        "secure=${k.isDeviceSecure}). Unlock it by hand and start the run again; " +
                        "a test never enters a PIN and never changes the lock."
            )
        }
    }
}
