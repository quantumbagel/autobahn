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

    /** The settings list ([page] null) or one page. [from]: where it was opened, if that isn't its parent. */
    data class Settings(
        val page: SettingsPage? = null,
        val from: SettingsPage? = null,
        /** Set up a car opens this page directly, without visiting the settings list. */
        val carShortcut: Boolean = false,
    ) : Route {
        fun open(next: SettingsPage): Settings = Settings(next, page.takeIf { next.parent != null && it != next.parent }, carShortcut)
    }

    /**
     * Back from here; null when the activity should finish. [twoPane] says that settings show the list beside the page (a wide
     * window): there a top-level page is the list level, so Back leaves.
     */
    fun back(twoPane: Boolean = false): Route? = when (this) {
        Home -> null
        is Settings -> when {
            page == null -> Home
            from != null -> Settings(from, carShortcut = carShortcut)
            carShortcut && page == SettingsPage.CAR_SCREEN -> Home
            page.parent != null -> Settings(page.parent)
            twoPane -> Home
            else -> Settings()
        }
    }
}
