// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue

/**
 * What keeps these suites safe on a device you use, in one place. Instrumentation arguments (`-e name value`):
 *
 * - `clockPackage`: the Clock app to use (default: whoever handles `ACTION_SHOW_ALARMS`, else AOSP DeskClock).
 * - `matrixTap true`: allow a tap to be forwarded into the content area of a **third-party** app (the real Clock, Maps,
 *   a music app). Off by default: a tap in a real app can toggle an alarm, start playback or navigate. Every
 *   tap-accuracy check uses the probe instead.
 * - `matrixBack true`: allow Back into a third-party app.
 * - `allowScreenOff true`: allow the tests that turn the screen off (they leave a PIN-locked device locked; run alone, last).
 * - `allowRotation false`: refuse tests that rotate the screen (default: they run and restore auto-rotation as found).
 */
object Args {
    fun string(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    fun flag(name: String, default: Boolean = false): Boolean = string(name)?.let { it.equals("true", true) } ?: default

    fun int(name: String, default: Int): Int = string(name)?.toIntOrNull() ?: default
}

object ClockApp {
    const val AOSP = "com.android.deskclock"

    /** The Clock app of this device, found the way an app would: whoever shows the alarms. */
    fun resolve(context: Context): String {
        Args.string("clockPackage")?.let { return it }
        val pm = context.packageManager
        val candidates = pm.queryIntentActivities(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0)
            .map { it.activityInfo.packageName }
            .filter { it != "android" && pm.getLaunchIntentForPackage(it) != null }
            .distinct()
        return candidates.firstOrNull() ?: AOSP
    }
}

object ThirdParty {
    /** Taps may be forwarded into a third-party app's content only with `-e matrixTap true`. */
    fun tapsAllowed(): Boolean = Args.flag("matrixTap")

    fun backAllowed(): Boolean = Args.flag("matrixBack")

    /** For a test that needs a tap into the real Clock to mean anything. */
    fun assumeTapsAllowed(what: String) =
        assumeTrue("$what forwards a tap into a third-party app: run with -e matrixTap true", tapsAllowed())
}

object DeviceLock {
    private fun keyguard(): KeyguardManager = Harness.context.getSystemService(KeyguardManager::class.java)

    val isSecure: Boolean get() = keyguard().isDeviceSecure

    /** Fails at once, with the reason, when the device is locked: no PIN is ever entered by a test. */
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

    /**
     * Tests that turn the screen off. On a device with a secure keyguard they leave it locked, so they run only with
     * `-e allowScreenOff true`, alone and last.
     */
    fun assumeScreenOffAllowed() {
        assumeTrue(
            "turns the screen off and leaves a secure device locked: run alone, last, with -e allowScreenOff true",
            Args.flag("allowScreenOff") || !isSecure,
        )
    }
}

/**
 * Rotation through `UiAutomation.setRotation`, which freezes rotation (it writes the user's auto-rotate and rotation
 * settings). Always [restore]d in a `finally`; the original is read first and the restore is verified. A run that dies
 * between [set] and [restore] leaves auto-rotate off: check `settings get system accelerometer_rotation` after any
 * aborted run.
 */
class RotationSession {
    private val resolver = Harness.context.contentResolver
    private val autoBefore = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1)
    private val userBefore = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, 0)
    private var touched = false

    init {
        assumeTrue("rotation tests disabled with -e allowRotation false", Args.flag("allowRotation", true))
    }

    val describeOriginal: String get() = "autoRotate=$autoBefore userRotation=$userBefore"

    fun set(rotation: Int) {
        touched = true
        check(Harness.ui.setRotation(rotation)) { "UiAutomation.setRotation($rotation) was refused" }
    }

    /** Puts rotation back as found and verifies it; fails loudly (the owner must then re-enable auto-rotate). */
    fun restore() {
        if (!touched) return
        fun rotationIs(auto: Int) = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, -1) == userBefore &&
                Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, -1) == auto
        // Letting go keeps the angle of that moment, which on a tablet that lies flat is the test's. So the old one comes first.
        try {
            set(userBefore)
            val displays = Harness.context.getSystemService(android.hardware.display.DisplayManager::class.java)
            Harness.await("the old angle") {
                rotationIs(0) && displays.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation == userBefore
            }
        } finally {
            if (autoBefore == 1) check(Harness.ui.setRotation(UiAutomation.ROTATION_UNFREEZE)) { "auto-rotation was not restored: turn it on in the quick settings" }
        }
        Harness.await("rotation as it was ($describeOriginal); else set it in the device's quick settings") { rotationIs(autoBefore) }
        touched = false
    }
}

/** Reads a diagnostic from a shell command and never throws: "unknown" when the command or its format fails. */
object Diag {
    fun shell(command: String, pick: (List<String>) -> Any?): String = try {
        pick(Harness.shell(command).lines())?.toString() ?: "unknown"
    } catch (e: Exception) {
        "unknown (${e.javaClass.simpleName})"
    }
}
