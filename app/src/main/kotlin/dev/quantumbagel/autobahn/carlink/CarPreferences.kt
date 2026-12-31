// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode

/** What Autobahn remembers for one car: the saved screen on it last, and the theme mode. */
data class CarPreference(
    val lastScreen: String? = null,
    val themeMode: ThemeMode? = null,
)

interface CarPreferenceStore {
    fun get(key: String): CarPreference?

    fun put(key: String, preference: CarPreference)

    fun remove(key: String)
}

class InMemoryCarPreferenceStore : CarPreferenceStore {
    private val map = LinkedHashMap<String, CarPreference>()

    override fun get(key: String): CarPreference? = map[key]

    override fun put(key: String, preference: CarPreference) {
        map[key] = preference
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}

/** One private preferences file; values are screen names and a theme mode name. */
class SharedPreferencesCarPreferenceStore(private val prefs: SharedPreferences) : CarPreferenceStore {
    override fun get(key: String): CarPreference? {
        val screen = prefs.getString("$key$SCREEN", null)
        val mode = prefs.getString("$key$THEME", null)?.let { v -> ThemeMode.entries.firstOrNull { it.name == v } }
        return if (screen == null && mode == null) null else CarPreference(screen, mode)
    }

    override fun put(key: String, preference: CarPreference) {
        prefs.edit {
            putOrRemove("$key$SCREEN", preference.lastScreen)
            putOrRemove("$key$THEME", preference.themeMode?.name)
        }
    }

    private fun SharedPreferences.Editor.putOrRemove(name: String, value: String?) {
        if (value == null) remove(name) else putString(name, value)
    }

    override fun remove(key: String) {
        prefs.edit {
            remove("$key$SCREEN")
            remove("$key$THEME")
        }
    }

    companion object {
        const val FILE: String = "autobahn-car-preferences"
        private const val SCREEN = ".screen"
        private const val THEME = ".theme"
    }
}

/** What a car showed last. Its current layout itself is `:core`'s to keep. */
class CarPreferences(private val store: CarPreferenceStore) {
    /** Records what [doc] shows as [key]'s car's preference; keeps a remembered screen when none is active. */
    fun remember(key: String, doc: ScreenDocument) {
        val old = store.get(key)
        val next = CarPreference(lastScreen = doc.activeScreen ?: old?.lastScreen, themeMode = doc.theme.mode)
        if (next != old) store.put(key, next)
    }

    fun get(key: String): CarPreference? = store.get(key)

    fun forget(key: String) = store.remove(key)
}
