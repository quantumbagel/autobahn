// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/** Why Android says a process of Autobahn ended. */
enum class ExitKind(val bad: Boolean = false) {
    CRASH(bad = true),
    NATIVE_CRASH(bad = true),
    NOT_RESPONDING(bad = true),
    COULD_NOT_START(bad = true),
    LOW_MEMORY,
    TOO_MUCH_POWER,
    STOPPED_BY_PERSON,
    PERMISSION_CHANGED,
    UPDATED,
    CLOSED_ITSELF,
    ENDED_BY_ANDROID,
    OTHER,
}

data class ProcessExit(val atMillis: Long, val pid: Int, val kind: ExitKind)

/** Android's own record of how Autobahn's processes ended; it keeps one since Android 11. */
object ExitReasons {
    val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** Newest first; empty where Android keeps none or does not answer. */
    fun recent(context: Context, max: Int): List<ProcessExit> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) read(context, 0, max) else emptyList()

    /** Whether the process of [start] crashed or hung. A process id can be used again, so the time counts too. */
    fun endedBadly(context: Context, start: RunningStart): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                read(context, start.pid, 4).any { it.kind.bad && it.atMillis >= start.atMillis }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun read(context: Context, pid: Int, max: Int): List<ProcessExit> = try {
        context.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(context.packageName, pid, max).orEmpty()
            .map { ProcessExit(it.timestamp, it.pid, kind(it.reason)) }
    } catch (e: RuntimeException) {
        emptyList()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun kind(reason: Int): ExitKind = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> ExitKind.CRASH
        ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitKind.NATIVE_CRASH
        ApplicationExitInfo.REASON_ANR -> ExitKind.NOT_RESPONDING
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> ExitKind.COULD_NOT_START
        ApplicationExitInfo.REASON_LOW_MEMORY -> ExitKind.LOW_MEMORY
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> ExitKind.TOO_MUCH_POWER
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> ExitKind.STOPPED_BY_PERSON
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> ExitKind.PERMISSION_CHANGED
        ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> ExitKind.UPDATED
        ApplicationExitInfo.REASON_EXIT_SELF -> ExitKind.CLOSED_ITSELF
        ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_FREEZER -> ExitKind.ENDED_BY_ANDROID

        else -> ExitKind.OTHER
    }
}
