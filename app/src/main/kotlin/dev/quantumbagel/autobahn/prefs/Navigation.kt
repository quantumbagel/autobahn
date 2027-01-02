// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

/**
 * The settings pages. A top-level destination ([parent] null) is one row of the settings list; a sub-page opens from
 * its [parent]'s page.
 */
enum class SettingsPage {
    SETUP, APP_WINDOWS,
    DISPLAY,
    CAR_SCREEN, ASSISTANT,
    APPS, APP,
    AUTOMATIONS, AUTOMATION_EDITOR,
    ABOUT, PRIVACY, REPORT, LICENSES, LICENSE, DEVELOPER;

    /** The page this one opens from, or null for a row of the settings list. */
    val parent: SettingsPage?
        get() = when (this) {
            APP_WINDOWS -> SETUP
            APP -> APPS
            AUTOMATION_EDITOR -> AUTOMATIONS
            PRIVACY, REPORT, LICENSES, DEVELOPER -> ABOUT
            LICENSE -> LICENSES
            else -> null
        }

    /** The row of the settings list this page belongs to (itself for a top-level page). */
    val destination: SettingsPage get() = parent?.destination ?: this

    companion object {
        /** The top-level destinations, in the order the list shows them. */
        val destinations: List<SettingsPage> = entries.filter { it.parent == null }

        /** The page a saved name stands for; null (the list) for a name this build does not know. */
        fun fromSavedName(name: String): SettingsPage? = entries.firstOrNull { it.name == name }
    }
}

/** Where the activity is. App windows has a page of its own, which stands in front of all of this until it is on. */
sealed interface Route {
    data object Home : Route

    /** Links within a page keep the journey so Back can return to the exact page that opened them. */
    data class Settings(
        val page: SettingsPage? = null,
        val history: List<SettingsPage> = emptyList(),
        /** Set up a car opens this page directly, without visiting the settings list. */
        val carShortcut: Boolean = false,
    ) : Route {
        fun open(next: SettingsPage): Settings = when {
            page == null -> Settings(next)
            next == page -> this
            next in history -> copy(page = next, history = history.takeWhile { it != next })
            next == page.parent -> copy(page = next)
            else -> copy(page = next, history = history + page)
        }
    }

    /** Wide settings already show the list beside a top-level page, so Back from there leaves. */
    fun back(twoPane: Boolean = false): Route? = when (this) {
        Home -> null
        is Settings -> when {
            page == null -> Home
            history.isNotEmpty() -> copy(page = history.last(), history = history.dropLast(1))
            carShortcut && page == SettingsPage.CAR_SCREEN -> Home
            page.parent != null -> Settings(page.parent)
            twoPane -> Home
            else -> Settings()
        }
    }

    /** Save names so a new build can still recognize the journey after pages move. */
    fun saved(): String = when (this) {
        Home -> "home"
        is Settings -> (if (carShortcut) "car:" else "settings:") +
                (history + listOfNotNull(page)).joinToString(":") { it.name }
    }

    companion object {
        fun restore(saved: String): Route {
            // Older versions saved just "car" for the companion shortcut.
            if (saved == "car") return Settings(SettingsPage.CAR_SCREEN, carShortcut = true)
            val shortcut = saved.startsWith("car:")
            if (!shortcut && !saved.startsWith("settings:")) return Home
            val pages = saved.substringAfter(':').split(':').map { SettingsPage.fromSavedName(it) ?: return Settings() }
            return Settings(pages.last(), pages.dropLast(1), shortcut)
        }
    }
}
