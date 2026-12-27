// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * The settings pages. A top-level destination ([parent] null) is one row of the settings list; a sub-page opens from
 * its [parent]'s page. The app profile editor sits one level deeper so Back returns to the filtered app list.
 */
enum class SettingsPage {
    SETUP,
    APPEARANCE, DASHBOARD, RAIL_POSITION, LAYOUTS, APPS, APP_WINDOWS, APP_PROFILES, APP_PROFILE_EDITOR,
    CAR_SCREEN, ASSISTANT, NOTIFICATIONS, AUTOMATIONS, AUTOMATION_EDITOR,
    PRIVACY, BACKUP, HEALTH, PREVIEW, DEVELOPER, ABOUT;

    /** The page this one opens from, or null for a row of the settings list. */
    val parent: SettingsPage?
        get() = when (this) {
            RAIL_POSITION, LAYOUTS -> DASHBOARD
            APP_WINDOWS, APP_PROFILES -> APPS
            APP_PROFILE_EDITOR -> APP_PROFILES
            AUTOMATION_EDITOR -> AUTOMATIONS
            PREVIEW, DEVELOPER -> HEALTH
            else -> null
        }

    /** The part of the settings list this page's destination is in. */
    val section: SettingsSection
        get() = when (destination) {
            SETUP -> SettingsSection.SETUP
            APPEARANCE, DASHBOARD, APPS -> SettingsSection.DASHBOARD
            CAR_SCREEN, ASSISTANT, NOTIFICATIONS, AUTOMATIONS -> SettingsSection.CAR
            else -> SettingsSection.SYSTEM
        }

    /** The row of the settings list this page belongs to (itself for a top-level page). */
    val destination: SettingsPage get() = parent?.destination ?: this

    internal val isAppProfilePage: Boolean get() = this == APP_PROFILES || this == APP_PROFILE_EDITOR

    companion object {
        /** The top-level destinations, in the order the list shows them. */
        val destinations: List<SettingsPage> = entries.filter { it.parent == null }

        /** The page a saved name stands for; null (the list) for a name this build does not know. */
        fun fromSavedName(name: String): SettingsPage? = entries.firstOrNull { it.name == name }
    }
}

/** The parts of the settings list, in order. */
enum class SettingsSection {
    SETUP, DASHBOARD, CAR, SYSTEM;

    val pages: List<SettingsPage> get() = SettingsPage.destinations.filter { it.section == this }
}

/** Where the activity is. */
sealed interface Route {
    /**
     * The first frame, before the first-launch answer is read (off the main thread, see [PreloadedAppPrefs]): the
     * background only, then the real first screen. Never a guess.
     */
    data object Starting : Route

    /**
     * A step of first-launch setup: Where, then (for a car display) the car, and a starting layout with links to
     * what is optional. Each step is a route of its own, so Back, rotation and a restored activity keep it. The App windows prerequisite
     * is checked independently of these routes, including after activity restoration.
     */
    sealed interface Setup : Route

    /** Step 1: where Autobahn will be used. */
    data object Choose : Setup

    /** Step 2, after choosing Car display: the certificate a car connection needs, then on. */
    data object CarSetup : Setup

    /**
     * Pick a starting layout, then Home. [car]: the person chose Car display (it decides the starters and the way back).
     * [picked]: the key of the choice tapped so far, so a settings page opened from here does not lose it.
     */
    data class PickLayout(val car: Boolean, val picked: String? = null) : Setup

    /** A settings page opened from the setup step [from]; Back returns to that step. */
    data class SetupPage(val page: SettingsPage, val from: Setup) : Route

    data object Home : Route

    /** The settings list ([page] null) or one page. */
    data class Settings(val page: SettingsPage? = null) : Route
}

/**
 * The activity's screen flow as a plain state machine; it remembers the first-launch choice in [prefs]. With
 * [PreloadedAppPrefs] the first screen is decided without reading the disk on the calling thread: [start] says
 * [Route.Starting] until the answer was read, and [awaitStart] waits for it.
 */
class Navigator(private val prefs: AppPrefs) {
    fun start(): Route {
        val choice = if (prefs is PreloadedAppPrefs) {
            (prefs.answer.value ?: return Route.Starting).choice
        } else {
            prefs.startChoice
        }
        return if (choice == null) Route.Choose else Route.Home
    }

    /** The first screen once the first-launch answer is known; suspends (without blocking) until then. */
    suspend fun awaitStart(): Route {
        if (prefs is PreloadedAppPrefs) prefs.answer.filterNotNull().first()
        return start()
    }

    /** The stored choice if it is already in memory; never reads the disk (null while unknown). */
    fun knownChoice(): StartChoice? =
        if (prefs is PreloadedAppPrefs) prefs.answer.value?.choice else prefs.startChoice

    /** Stores [choice] at once (the car connection follows it from now on) and goes to the next setup step. */
    fun choose(choice: StartChoice): Route {
        prefs.startChoice = choice
        return when (choice) {
            StartChoice.THIS_DEVICE -> Route.PickLayout(car = false)
            StartChoice.CAR_SCREEN -> Route.CarSetup
        }
    }

    /** The step after [step]; Home after the layout. Step 1 needs an answer, so it stays until [choose]. */
    fun next(step: Route.Setup): Route = when (step) {
        Route.Choose -> Route.Choose
        Route.CarSetup -> Route.PickLayout(car = true)
        is Route.PickLayout -> Route.Home
    }

    /** A settings page opened from setup step [from]. */
    fun open(page: SettingsPage, from: Route.Setup): Route = Route.SetupPage(page, from)

    /**
     * Back from [route]; null when the activity should finish (Home and the first-launch question). [again]: the first
     * steps were opened from Settings, so the question goes back to its Setup page. [twoPane] says that
     * settings show the list beside the page (a wide window): there a top-level page is the list level, so Back leaves.
     */
    fun back(route: Route, twoPane: Boolean = false, again: Boolean = false): Route? = when (route) {
        Route.Starting, Route.Home -> null
        Route.Choose -> if (again) Route.Settings(SettingsPage.SETUP) else null
        Route.CarSetup -> Route.Choose
        is Route.PickLayout -> if (route.car) Route.CarSetup else Route.Choose
        // App profiles are opened from Apps even when the surrounding settings came from setup.
        is Route.SetupPage -> if (route.page.isAppProfilePage) {
            route.copy(page = checkNotNull(route.page.parent))
        } else route.from
        // Back to the first-launch question if settings opened before anything was chosen.
        is Route.Settings -> when {
            route.page?.isAppProfilePage == true -> Route.Settings(route.page.parent)
            prefs.startChoice == null -> Route.Choose
            route.page == null -> Route.Home
            route.page.parent != null -> Route.Settings(route.page.parent)
            twoPane -> Route.Home
            else -> Route.Settings()
        }
    }
}
