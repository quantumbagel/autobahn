// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the chosen map app is kept. */
interface MapChoiceStore {
    fun read(): String?
    fun write(packageName: String?)
}

class SharedPreferencesMapChoice(open: () -> SharedPreferences) : MapChoiceStore {
    private val prefs by lazy(open)
    override fun read(): String? = prefs.getString("app", null)
    override fun write(packageName: String?) = prefs.edit { putString("app", packageName) }

    companion object {
        const val FILE: String = "map-app"
    }
}

/** [chosen] null: Android's default app takes a route, or Android asks. */
data class MapAppsState(val installed: List<MapApp> = emptyList(), val chosen: String? = null)

/** The map apps on this phone, and the one routes open in. Read on a worker, each time routes or their settings are. */
class MapApps(private val find: () -> List<MapApp>, private val store: MapChoiceStore) {
    private val mutable = MutableStateFlow<MapAppsState?>(null)
    val state: StateFlow<MapAppsState?> = mutable.asStateFlow()

    /** Reads files and asks the package manager: call it on a worker. */
    @Synchronized
    fun look(): MapAppsState {
        val apps = try {
            find()
        } catch (_: RuntimeException) {
            emptyList()
        }
        // The choice is kept while its app is away, for an update takes it away for a moment too.
        return MapAppsState(apps, store.read()?.takeIf { c -> apps.any { it.packageName == c } }).also { mutable.value = it }
    }

    @Synchronized
    fun choose(packageName: String?) {
        store.write(packageName)
        mutable.value = (mutable.value ?: MapAppsState()).copy(chosen = packageName)
    }
}
