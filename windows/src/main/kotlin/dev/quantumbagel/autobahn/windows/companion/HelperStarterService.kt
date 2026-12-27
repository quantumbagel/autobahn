// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log
import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.wire.IHelperStarter
import dev.quantumbagel.autobahn.windows.wire.Wire
import kotlin.system.exitProcess

/**
 * The Shizuku route's starter: a UserService that Shizuku creates, by class name, in a process of its own with its own
 * identity (the shell user when Shizuku was started with wireless debugging or adb). The app binds it when the person
 * taps Turn on, calls [start] once and unbinds with `remove = true`.
 *
 * [start] runs exactly what the computer command runs on the phone, `CLASSPATH=<apk> app_process / CompanionMain`
 * ([EnableGuide.deviceCommand], with a `ProcessBuilder`, no shell), after [StarterRules]: only the app's uid may ask,
 * only as the shell user, and only for the APK this class was loaded from. It returns the launcher's lines and exit
 * status and then ends this process, so nothing of the app's stays in Shizuku besides the companion itself, which
 * checks its uid, its caller and the app's signer as it always does.
 *
 * Shizuku 13 and later call the constructor with a [Context] for the app's package (the app requires 13).
 */
class HelperStarterService(private val context: Context) : IHelperStarter.Stub() {
    override fun start(apkPath: String?): Bundle {
        val info = context.applicationInfo
        val refusal = StarterRules.check(
            callerUid = Binder.getCallingUid(),
            appUid = info?.uid ?: -1,
            myUid = Process.myUid(),
            requested = apkPath,
            ownApk = info?.sourceDir,
        )
        if (refusal != null) {
            Log.w(Platform.LOG_TAG, "starter: refused ($refusal)")
            // A caller that is not the app does not end the starter for the app.
            if (refusal != StarterRefusal.NOT_THE_APP) exitSoon()
            return Bundle().apply { putString(Wire.STARTER_KEY_REFUSED, refusal.name) }
        }
        val command = EnableGuide.deviceCommand(apkPath!!)
        val report = LaunchRunner.run(command.argv(), mapOf("CLASSPATH" to command.classPath), LAUNCH_TIMEOUT_MS)
        Log.i(Platform.LOG_TAG, "starter: launcher ended with ${report.status} (timed out: ${report.timedOut})")
        exitSoon()
        return Bundle().apply {
            report.status?.let { putInt(Wire.STARTER_KEY_STATUS, it) }
            putStringArray(Wire.STARTER_KEY_LINES, report.lines.toTypedArray())
            putBoolean(Wire.STARTER_KEY_TIMED_OUT, report.timedOut)
        }
    }

    /** Shizuku's destroy transaction, sent when the app unbinds with `remove = true`. */
    override fun destroy() {
        exitProcess(0)
    }

    /** Ends this process shortly after the reply has gone out, in case the app never unbinds (it was closed). */
    private fun exitSoon() {
        Thread({
            Thread.sleep(EXIT_AFTER_MS)
            exitProcess(0)
        }, "windows-starter-exit").start()
    }

    private companion object {
        /** The launcher waits up to 20 s for the companion to report; this leaves room for its own start. */
        const val LAUNCH_TIMEOUT_MS = 30_000L
        const val EXIT_AFTER_MS = 3_000L
    }
}
