// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.places.PlacesService
import dev.quantumbagel.autobahn.vehicle.automation.RuleValidator
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** A file read as a profile, or the sentence that says why it was not. */
sealed interface ProfileRead {
    data class Ok(val profile: ProfileFile) : ProfileRead

    data class Refused(val reason: String) : ProfileRead
}

/**
 * Profiles to and from JSON. Reading is defensive: at most [MAX_BYTES] and [MAX_DEPTH] levels of nesting, the
 * [ProfileFile.FORMAT] marker required, a newer [ProfileFile.SCHEMA] refused with a sentence rather than half-read,
 * unknown fields of this schema ignored, and every name sanitized ([sanitize]) before anything uses it.
 */
object ProfileCodec {
    const val MAX_BYTES: Int = 256 * 1024

    private const val NOT_A_BACKUP = "This isn't a backup file."
    private const val DAMAGED = "This backup is damaged, so it can't be imported."
    const val MAX_DEPTH: Int = 32
    const val MAX_CARS: Int = 32
    const val MAX_CAR_KEY: Int = 160
    const val MAX_VOICE: Int = 64
    const val MAX_AUTOMATIONS: Int = 100
    const val MAX_APPS: Int = 300

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        prettyPrint = true
        classDiscriminator = "type"
    }

    fun encode(profile: ProfileFile): String = json.encodeToString(ProfileFile.serializer(), profile)

    fun decode(bytes: ByteArray): ProfileRead {
        if (bytes.size > MAX_BYTES) {
            return ProfileRead.Refused(
                "This file is too large to be a backup (${bytes.size / 1024} KB, at most ${MAX_BYTES / 1024} KB).",
            )
        }
        val text = String(bytes, Charsets.UTF_8)
        if (depthOf(text) > MAX_DEPTH) return ProfileRead.Refused("This file is nested too deeply to be a backup.")
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: SerializationException) {
            return ProfileRead.Refused(NOT_A_BACKUP)
        } catch (e: IllegalArgumentException) {
            return ProfileRead.Refused(NOT_A_BACKUP)
        }
        when ((root["format"] as? JsonPrimitive)?.content) {
            ProfileFile.FORMAT -> Unit
            else -> return ProfileRead.Refused(NOT_A_BACKUP)
        }
        val schema = (root["schema"] as? JsonPrimitive)?.intOrNull
            ?: return ProfileRead.Refused("This backup has no version number.")
        if (schema > ProfileFile.SCHEMA) {
            return ProfileRead.Refused(
                "This backup (version $schema) is from a newer version of the app. Update the app to import it.",
            )
        }
        if (schema < 1) return ProfileRead.Refused("This backup has an invalid version number ($schema).")
        val profile = try {
            json.decodeFromJsonElement(ProfileFile.serializer(), JsonObject(root))
        } catch (e: SerializationException) {
            return ProfileRead.Refused(DAMAGED)
        } catch (e: IllegalArgumentException) {
            return ProfileRead.Refused(DAMAGED)
        }
        return ProfileRead.Ok(sanitize(profile))
    }

    /**
     * Names as this build may use them: screen names through `:core`'s rules (an invalid one is dropped, a
     * duplicate keeps the first), only layouts of apps ([ofApps]; Home opens empty without one), car keys and the voice's name bounded and
     * printable, at most [ScreenLimits.MAX_NAMED_SCREENS] screens and [MAX_CARS] cars. Automations are bounded in number
     * here and judged by `:vehicle`'s own rules when they are added; places and apps by the rules of their own lists.
     */
    fun sanitize(p: ProfileFile): ProfileFile {
        val seen = HashSet<String>()
        val screens = p.screens.mapNotNull { s ->
            val name = ScreenNames.normalize(s.name) ?: return@mapNotNull null
            val layout = s.layout.ofApps() ?: return@mapNotNull null
            if (!seen.add(name.lowercase())) null else ProfileNamedScreen(name, layout)
        }.take(ScreenLimits.MAX_NAMED_SCREENS)
        val cars = p.cars.mapNotNull { c ->
            val key = printable(c.car, MAX_CAR_KEY) ?: return@mapNotNull null
            c.copy(
                car = key,
                lastScreen = c.lastScreen?.let(ScreenNames::normalize),
                defaultScreen = c.defaultScreen?.let(ScreenNames::normalize),
            )
        }.distinctBy { it.car }.take(MAX_CARS)
        val automations = p.automations.filter { printable(it.name, RuleValidator.MAX_NAME) != null }
        return p.copy(
            format = ProfileFile.FORMAT,
            automations = automations.distinctBy { it.id }.take(MAX_AUTOMATIONS),
            places = p.places.mapNotNull { place -> PlacesService.clean(place.place())?.let(ProfilePlace::of) }
                .distinctBy { it.label.lowercase() }.take(PlacesService.MAX_SAVED),
            apps = p.apps.filter { ScreenLimits.PACKAGE_NAME.matches(it.packageName) }
                .distinctBy { it.packageName }.take(MAX_APPS),
            live = p.live.copy(
                layout = p.live.layout.ofApps() ?: DefaultScreens.empty().layout,
                activeScreen = p.live.activeScreen?.let(ScreenNames::normalize),
            ),
            screens = screens,
            cars = cars,
            assistant = p.assistant?.let { a ->
                ProfileAssistant(
                    a.voice?.let { printable(it, MAX_VOICE) },
                    a.verbosity
                )
            },
        )
    }

    /** Null for a layout with a window of Autobahn's own, which nobody can make: only a file from elsewhere has one. */
    fun ScreenLayout.ofApps(): ScreenLayout? = takeIf { l -> l.panes.none { it.content is PaneContent.Tile } }

    /** A name safe to show and to use in a file name: letters, digits, `-`, `_`, `.`, at most 40, never empty. */
    fun fileNamePart(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.').take(40).ifEmpty { "profile" }

    private fun printable(s: String, max: Int): String? =
        s.trim().takeIf { it.isNotEmpty() && it.length <= max && it.none { c -> c.isISOControl() } }

    /** The deepest nesting of objects and arrays, outside strings. */
    internal fun depthOf(text: String): Int {
        var depth = 0
        var max = 0
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> max = maxOf(max, ++depth)
                '}', ']' -> depth--
            }
        }
        return max
    }
}
