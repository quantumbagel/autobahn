// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Lets the apps go that run in windows nobody sees (`WindowHost.keptOutOfSight`) when the phone runs short of memory:
 * when Android says so ([onTrim]) and, because since Android 14 it says little to an app in front, by looking every
 * [everyMs] while there are any. Main thread.
 */
class KeptApps(
    private val kept: Flow<Int>,
    private val isLow: () -> Boolean,
    private val io: CoroutineDispatcher,
    private val release: () -> Unit,
    private val everyMs: Long = 15_000,
) {
    suspend fun watch() {
        kept.map { it > 0 }.distinctUntilChanged().collectLatest { any ->
            while (any) {
                if (withContext(io) { isLow() }) release()
                delay(everyMs)
            }
        }
    }

    /** `ComponentCallbacks2.onTrimMemory`: only the window going out of sight is no reason. */
    fun onTrim(level: Int) {
        if (level >= RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) release()
    }

    fun callbacks(): ComponentCallbacks2 = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = onTrim(level)

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = release()

        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }

    companion object {
        /** `ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW`, which is deprecated but still sent before Android 14. */
        const val RUNNING_LOW = 10

        fun lowMemory(context: Context): () -> Boolean = {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            info.lowMemory
        }
    }
}
