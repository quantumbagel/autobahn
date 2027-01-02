// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How far this device is with Autobahn, which is not part of the screen document: layout, rail and theme live there and change only
 * through the editor. None of this moves to a new phone, where App windows is set up anew.
 */
data class AppPrefs(
    /** Start with an existing Shizuku grant when a dashboard needs the helper. Turn off opts out. */
    val keepAppWindowsOn: Boolean = true,
    /** Its helper has run here. Being turned on doesn't say that: the first press on Get Shizuku counts as well. */
    val appWindowsRan: Boolean = false,
    /** The line on Home that leads to the car's certificate was put away. */
    val carLineClosed: Boolean = false,
    /** Start from the app icon in the dashboard. Android Home always opens the dashboard. */
    val startInDashboard: Boolean = false,
)

/**
 * Keeps [AppPrefs] in the file that [open] opens. [preload] reads it once, on a worker that `Application.onCreate` starts first; until
 * then [state] is null and nothing here touches the disk. From then on it is in memory, and a change is written behind it.
 */
class AppPreferences(open: () -> SharedPreferences) {
    private val file by lazy(open)
    private val known = MutableStateFlow<AppPrefs?>(null)
    val state: StateFlow<AppPrefs?> = known.asStateFlow()

    /** Reads what is stored, once. Call off the main thread. */
    @Synchronized
    fun preload(): AppPrefs = known.value ?: AppPrefs(
        // Older builds also wrote false before the first setup. Only a helper that ran could have been turned off.
        keepAppWindowsOn = !file.getBoolean(WINDOWS_RAN, false) || file.getBoolean(KEEP_WINDOWS, true),
        appWindowsRan = file.getBoolean(WINDOWS_RAN, false),
        carLineClosed = file.getBoolean(CAR_LINE_CLOSED, false),
        startInDashboard = file.getBoolean(START_IN_DASHBOARD, false),
    ).also { known.value = it }

    @Synchronized
    fun update(change: (AppPrefs) -> AppPrefs) {
        val old = preload()
        val new = change(old)
        if (new == old) return
        known.value = new
        file.edit {
            putBoolean(KEEP_WINDOWS, new.keepAppWindowsOn)
            putBoolean(WINDOWS_RAN, new.appWindowsRan)
            putBoolean(CAR_LINE_CLOSED, new.carLineClosed)
            putBoolean(START_IN_DASHBOARD, new.startInDashboard)
        }
    }

    companion object {
        const val FILE: String = "autobahn-prefs"
        private const val KEEP_WINDOWS = "keep_app_windows_on"
        private const val WINDOWS_RAN = "app_windows_ran"
        private const val CAR_LINE_CLOSED = "car_line_closed"
        private const val START_IN_DASHBOARD = "start_in_dashboard"
    }
}
