// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.home.EditIntent

/**
 * What Autobahn remembers for one car: the saved screen on it last, the theme mode, and optionally a
 * [defaultScreen] the person chose for this car on the Car screen page (it wins over the last used one).
 */
data class CarPreference(
    val lastScreen: String? = null,
    val themeMode: ThemeMode? = null,
    val defaultScreen: String? = null,
)

interface CarPreferenceStore {
    fun get(key: String): CarPreference?

    fun put(key: String, preference: CarPreference)

    fun remove(key: String)

    /** Every car something is remembered for (for export). */
    fun keys(): Set<String>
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

    override fun keys(): Set<String> = map.keys.toSet()
}

/** One private preferences file; values are screen names and a theme mode name. */
class SharedPreferencesCarPreferenceStore(private val prefs: SharedPreferences) : CarPreferenceStore {
    override fun get(key: String): CarPreference? {
        val screen = prefs.getString("$key$SCREEN", null)
        val mode = prefs.getString("$key$THEME", null)?.let { v -> ThemeMode.entries.firstOrNull { it.name == v } }
        val default = prefs.getString("$key$DEFAULT", null)
        return if (screen == null && mode == null && default == null) null else CarPreference(screen, mode, default)
    }

    override fun put(key: String, preference: CarPreference) {
        prefs.edit {
            putOrRemove("$key$SCREEN", preference.lastScreen)
            putOrRemove("$key$THEME", preference.themeMode?.name)
            putOrRemove("$key$DEFAULT", preference.defaultScreen)
        }
    }

    private fun SharedPreferences.Editor.putOrRemove(name: String, value: String?) {
        if (value == null) remove(name) else putString(name, value)
    }

    override fun remove(key: String) {
        prefs.edit {
            remove("$key$SCREEN")
            remove("$key$THEME")
            remove("$key$DEFAULT")
        }
    }

    override fun keys(): Set<String> = prefs.all.keys.mapNotNull { k ->
        listOf(SCREEN, THEME, DEFAULT).firstOrNull { k.endsWith(it) }?.let { k.removeSuffix(it) }
    }.toSet()

    companion object {
        const val FILE: String = "autobahn-car-preferences"
        private const val SCREEN = ".screen"
        private const val THEME = ".theme"
        private const val DEFAULT = ".default"
    }
}

/**
 * What a car opens with, and what it showed last. The car's current layout itself is `:core`'s to keep; this is the choice
 * a person made for it, and the names an earlier build and a backup go by.
 */
class CarPreferences(private val store: CarPreferenceStore) {
    /**
     * The switch to the layout chosen for [key]'s car, when [doc] is not it. Null when none was chosen, or the chosen one
     * was deleted or renamed since: it is skipped, not guessed.
     */
    fun opensWith(key: String, doc: ScreenDocument, namedScreens: List<String>): EditIntent.SwitchTo? {
        val wanted = store.get(key)?.defaultScreen ?: return null
        val name = namedScreens.firstOrNull { ScreenNames.same(it, wanted) } ?: return null
        return EditIntent.SwitchTo(name).takeIf { doc.activeScreen?.let { ScreenNames.same(it, name) } != true }
    }

    /**
     * Moves what an earlier build stored under [from] (the old key form) to [to], once: only when nothing is stored
     * under [to] yet; the old entry is removed either way, so it can never come back. True when something moved.
     */
    fun migrate(from: String, to: String): Boolean {
        val old = store.get(from) ?: return false
        store.remove(from)
        if (store.get(to) != null) return false
        store.put(to, old)
        return true
    }

    /** Records what [doc] shows as [key]'s car's preference; keeps a remembered screen when none is active. */
    fun remember(key: String, doc: ScreenDocument) {
        val old = store.get(key)
        val next = CarPreference(
            lastScreen = doc.activeScreen ?: old?.lastScreen,
            themeMode = doc.theme.mode,
            defaultScreen = old?.defaultScreen,
        )
        if (next != old) store.put(key, next)
    }

    fun get(key: String): CarPreference? = store.get(key)

    /** The screen [key]'s car opens with; null goes back to "the one used last there". */
    fun setDefaultScreen(key: String, name: String?) {
        val old = store.get(key) ?: CarPreference()
        store.put(key, old.copy(defaultScreen = name))
    }

    /** Every remembered car with its preference, for export. */
    fun all(): Map<String, CarPreference> = store.keys().mapNotNull { k -> store.get(k)?.let { k to it } }.toMap()

    /** Puts [preference] for [key] (an imported profile's car). */
    fun put(key: String, preference: CarPreference) = store.put(key, preference)
}
