// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.places.Place
import dev.quantumbagel.autobahn.places.PlacePin
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * One exported profile: everything that makes Autobahn look and behave like *yours*, and nothing secret.
 *
 * In it: the live screen (every arrangement, rail with pinned shortcuts and dock, theme), the saved screens (every
 * arrangement), per-car preferences, the automations, the places the person kept, how each app opens, the units, and the
 * assistant's voice and verbosity. So it is personal, though not secret: a kept place can be a home address. **Never in
 * it**: the projection identity, any AI key or credential, provider, search or places endpoints (omitted entirely: a URL
 * may carry credentials in its user-info or query, and an endpoint is a choice of service, not a look), app grants, kept
 * memory, notification access, recent places, when an automation ran or that it was approved, or anything from a vault.
 * A wallpaper is exported **by name only**, never the picture. `ProfileTest` pins every field name that can be serialized.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ProfileFile(
    /** Always [FORMAT]: a JSON file that is something else is refused, not guessed at. Always written. */
    @EncodeDefault val format: String = FORMAT,
    @EncodeDefault val schema: Int = SCHEMA,
    val live: ProfileScreen,
    val screens: List<ProfileNamedScreen> = emptyList(),
    val cars: List<ProfileCar> = emptyList(),
    val assistant: ProfileAssistant? = null,
    val automations: List<ProfileAutomation> = emptyList(),
    val places: List<ProfilePlace> = emptyList(),
    val apps: List<ProfileApp> = emptyList(),
    /** A `UnitChoice` by name; null in a file from before there was one. */
    val units: String? = null,
) {
    companion object {
        const val FORMAT: String = "autobahn-profile"

        /**
         * The format this build writes and the newest it reads. 2 added [automations], [places], [apps] and [units]; a file
         * of 1 has none of them and is read as it always was. A build that knows only 1 refuses a 2 instead of quietly
         * leaving the automations out.
         */
        const val SCHEMA: Int = 2
    }
}

/** An automation as it was made. Its approval stays behind: on import the person approves it again. */
@Serializable
data class ProfileAutomation(
    val id: String,
    val name: String,
    val trigger: Trigger,
    val conditions: List<Condition> = emptyList(),
    val actions: List<ActionSpec>,
    val limits: Limits = Limits(),
)

/**
 * A place the person kept, with its address or position where it has one. Recent ones are a history and are not exported.
 * An older build reads the label and leaves the rest.
 */
@Serializable
data class ProfilePlace(
    val label: String, val address: String? = null, val latitude: Double? = null, val longitude: Double? = null,
    val pin: String? = null,
) {
    fun place() = Place(
        label, saved = true, address, latitude, longitude, PlacePin.entries.firstOrNull { it.name == pin },
    )

    companion object {
        fun of(p: Place) = ProfilePlace(p.label, p.address, p.latitude, p.longitude, p.pin?.name)
    }
}

/** How one app opens (Settings, Apps), by the names `AppProfile` stores. A name this build does not know is the default. */
@Serializable
data class ProfileApp(
    val packageName: String,
    val mode: String? = null,
    val alerts: String? = null,
    val densityDpi: Int? = null,
    val orientation: String? = null,
    val keepAlive: Boolean = false,
    val preferredFps: Int? = null,
)

/** The live screen: its layout (wide, compact and portrait arrangements), rail and dock, theme, and its saved name. */
@Serializable
data class ProfileScreen(
    val layout: ScreenLayout,
    val rail: RailConfig = RailConfig(),
    val theme: ThemeRef = ThemeRef(),
    val activeScreen: String? = null,
)

/** A saved screen, with every arrangement it has. */
@Serializable
data class ProfileNamedScreen(val name: String, val layout: ScreenLayout)

/**
 * What Autobahn remembers for one car: [car] is the car's key (make/model/year as the head unit states it, or the
 * picture size for a car that did not name itself), not an identifier of the person or the phone.
 */
@Serializable
data class ProfileCar(
    val car: String,
    val lastScreen: String? = null,
    val defaultScreen: String? = null,
    val themeMode: ThemeMode? = null,
)

/** The assistant's reply preferences only: the voice's name and how much it says. */
@Serializable
data class ProfileAssistant(val voice: String? = null, val verbosity: String? = null)
