// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.core.screen.StarterLayout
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
    private const val LAYOUT = "layout"

    /** A last step that older versions had. What it saved opens the layout step, where its links are now. */
    private const val EXTRAS = "extras"
    private const val PAGE = "setup-page"
    private const val ON_CAR = "car"
    private const val ON_DEVICE = "device"
    private const val EDIT = "edit"

    fun save(route: Route.Setup): String = when (route) {
        Route.Choose -> CHOOSE
        Route.CarSetup -> CAR
        is Route.PickLayout -> "$LAYOUT:${where(route.car)}" + route.picked?.let { ":$it" }.orEmpty()
    }

    fun save(route: Route.SetupPage): String = "$PAGE:${route.page.name}:${save(route.from)}"

    /** The setup route [key] names, or null when it names none. */
    fun restore(key: String): Route? {
        if (key.startsWith("$PAGE:")) {
            val parts = key.split(":", limit = 3)
            if (parts.size != 3) return null
            val page = SettingsPage.entries.firstOrNull { it.name == parts[1] } ?: return null
            val from = step(parts[2]) ?: return null
            return Route.SetupPage(page, from)
        }
        return step(key)
    }

    private fun step(key: String): Route.Setup? {
        val parts = key.split(":")
        val car = when (parts.getOrNull(1)) {
            ON_CAR -> true
            ON_DEVICE -> false
            else -> null
        }
        return when (parts[0]) {
            CHOOSE -> Route.Choose.takeIf { parts.size == 1 }
            CAR -> Route.CarSetup.takeIf { parts.size == 1 }
            LAYOUT -> car?.let {
                when {
                    parts.size == 2 -> Route.PickLayout(it)
                    parts.size == 3 && isChoice(parts[2]) -> Route.PickLayout(it, parts[2])
                    else -> null
                }
            }

            EXTRAS -> car?.let {
                when {
                    parts.size == 2 -> Route.PickLayout(it)
                    // The empty start that opens editing had been chosen.
                    parts.size == 3 && parts[2] == EDIT -> Route.PickLayout(it, StarterLayout.CUSTOM.id)
                    else -> null
                }
            }

            else -> null
        }
    }

    private fun isChoice(key: String) = key == LayoutChoice.Keep.key || StarterLayout.of(key) != null

    private fun where(car: Boolean) = if (car) ON_CAR else ON_DEVICE
}

/** "2 of 3": where a setup step is in the flow. */
data class StepPosition(val index: Int, val total: Int)

object SetupProgress {
    /**
     * Where [step] is: two steps on this device (Where, Layout), three for a car display (with the car step).
     * Null for step 1, which shows no indicator (how many steps follow depends on its answer).
     */
    fun of(step: Route.Setup): StepPosition? = when (step) {
        Route.Choose -> null
        Route.CarSetup -> StepPosition(2, 3)
        is Route.PickLayout -> if (step.car) StepPosition(3, 3) else StepPosition(2, 2)
    }
}
