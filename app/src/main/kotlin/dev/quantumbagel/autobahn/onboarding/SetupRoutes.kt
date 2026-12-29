// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage

/**
 * The setup routes as the short strings the activity keeps in its saved state, so a rotation or a restored activity
 * lands on the same step. Anything unreadable gives null (the caller goes to Home: a stored choice never strands
 * anyone in setup).
 */
object SetupRouteKeys {
    private const val CHOOSE = "choose"
    private const val CAR = "car"
    private const val PAGE = "setup-page"

    fun save(route: Route.Setup): String = when (route) {
        Route.Choose -> CHOOSE
        Route.CarSetup -> CAR
    }

    fun save(route: Route.SetupPage): String = "$PAGE:${route.page.name}:${save(route.from)}"

    /** The setup route [key] names, or null when it names none. */
    fun restore(key: String): Route? {
        if (key.startsWith("$PAGE:")) {
            val parts = key.split(":", limit = 3)
            if (parts.size != 3) return null
            val page = SettingsPage.entries.firstOrNull { it.name == parts[1] } ?: return null
            return step(parts[2])?.let { Route.SetupPage(page, it) }
        }
        return step(key)
    }

    private fun step(key: String): Route.Setup? = when (key) {
        CHOOSE -> Route.Choose
        CAR -> Route.CarSetup
        else -> null
    }
}

/** "2 of 2": where a setup step is in the flow. */
data class StepPosition(val index: Int, val total: Int)

object SetupProgress {
    /** Null for step 1, which shows no indicator: whether another follows depends on its answer. */
    fun of(step: Route.Setup): StepPosition? = if (step == Route.CarSetup) StepPosition(2, 2) else null
}
