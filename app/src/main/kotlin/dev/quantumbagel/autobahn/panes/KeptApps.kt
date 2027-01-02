// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.display.AppProfile
import dev.quantumbagel.autobahn.home.AppCategory
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Use the same policy for keeping a display alive and telling the app's own player to pause. */
internal fun pauseWhenHidden(
    apps: List<LaunchableApp>,
    profiles: Map<String, AppProfile>,
    pausedCategories: Set<AppCategory> = AppCategory.pausedByDefault,
): Set<String> = buildSet {
    for (app in apps) if (app.category in pausedCategories) add(app.packageName)
    for ((pkg, profile) in profiles) if (profile.pauses(pkg in this)) add(pkg) else remove(pkg)
}

/** An app can move between displays. A hide rule only applies when neither display shows it. */
internal data class PlaybackWindows(val open: Set<String>, val visible: Set<String>, val car: String?) {
    fun pausedSince(
        before: PlaybackWindows, pauseWhenHidden: Set<String>, previousPolicy: Set<String> = pauseWhenHidden,
    ): Set<String> {
        // A car going away isn't a request to stop the music.
        val closed = if (car == before.car) before.open - open else emptySet()
        // Changing the setting can affect a player that was already in the background.
        val newlyPaused = (pauseWhenHidden - previousPolicy).intersect(open).intersect(before.open) - visible
        return closed + (before.visible - visible).intersect(pauseWhenHidden) + newlyPaused
    }

    companion object {
        fun of(phone: HomeUiState, car: HomeUiState, phoneShown: Boolean, carShown: Boolean): PlaybackWindows {
            val open = mutableSetOf<String>()
            val visible = mutableSetOf<String>()
            fun add(ui: HomeUiState, shown: Boolean) {
                val doc = ui.document ?: return
                for (pane in doc.openPanes) {
                    val pkg = (pane.content as? PaneContent.App)?.packageName ?: continue
                    open += pkg
                    if (shown && pane.id !in ui.appsElsewhere && pane.id in doc.layout.ids &&
                        (doc.fullscreen == null || doc.fullscreen == pane.id)) visible += pkg
                }
            }
            add(phone, phoneShown)
            add(car, carShown)
            return PlaybackWindows(open, visible, car.carKey)
        }
    }
}

/**
 * Says when only the apps in sight may run ([limited]), because the phone is short of memory: when Android says so
 * ([onTrim]) and, because since Android 14 it says little to an app in front, by looking every [everyMs] while any app
 * is open. On a [smallPhone] it's always so: the apps would come back as soon as closing them had helped. Main thread.
 */
class KeptApps(
    private val anyApps: Flow<Boolean>,
    private val isLow: () -> Boolean,
    private val io: CoroutineDispatcher,
    private val lowRam: Boolean,
    private val everyMs: Long = 15_000,
) {
    private val pressure = MutableStateFlow(lowRam)
    val limited = pressure.asStateFlow()
    private var healthy = 0

    suspend fun watch() {
        if (lowRam) return
        anyApps.distinctUntilChanged().collectLatest { any ->
            healthy = 0
            while (any) {
                val low = withContext(io) { isLow() }
                // Wait for two good samples so releasing a group of apps does not immediately load it again.
                if (low) trim() else if (pressure.value && ++healthy >= 2) pressure.value = false
                delay(everyMs)
            }
        }
    }

    private fun trim() {
        healthy = 0
        pressure.value = true
    }

    fun onTrim(level: Int) {
        if (level >= RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) trim()
    }

    fun callbacks(): ComponentCallbacks2 = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = onTrim(level)

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = trim()

        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }

    companion object {
        /** `ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW`, which is deprecated but still sent before Android 14. */
        const val RUNNING_LOW = 10

        /** Phones with 3 GB say a little less than that, those with 4 GB at least this. */
        private const val SMALL_BYTES = 3_500_000_000L

        fun smallPhone(context: Context): Boolean {
            val activities = context.getSystemService(ActivityManager::class.java) ?: return false
            return isSmall(activities.isLowRamDevice, ActivityManager.MemoryInfo().also(activities::getMemoryInfo).totalMem)
        }

        fun isSmall(lowRam: Boolean, totalBytes: Long): Boolean = lowRam || totalBytes < SMALL_BYTES

        fun lowMemory(context: Context): () -> Boolean = {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            info.lowMemory
        }
    }
}
