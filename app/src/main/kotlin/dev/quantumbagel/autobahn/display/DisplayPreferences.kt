// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import android.content.Context
import android.content.SharedPreferences
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
internal data class ChromeSettings(
    val hideStatus: Boolean = true,
    val hideNavigation: Boolean = true,
    /** Null until it is chosen: [KeepScreenOn.of] has what holds until then. */
    val keepScreenOn: KeepScreenOn? = null,
)

/** The person's choice of units. */
enum class UnitChoice(private val system: UnitSystem?) {
    /** As the phone's region has them. */
    AUTOMATIC(null),
    METRIC(UnitSystem.METRIC),
    US(UnitSystem.US),
    UK(UnitSystem.UK),
    ;

    fun units(locale: Locale): Units = Units(system ?: UnitSystem.of(locale.country), locale)

    companion object {
        fun of(name: String?): UnitChoice = entries.firstOrNull { it.name == name } ?: AUTOMATIC
    }
}

/** How large text and controls of an app are in its window, against what suits the display. */
internal enum class AppSize(val factor: Float) { SMALLER(0.8f), AUTOMATIC(1f), LARGER(1.25f) }

/** What the person chose for one app. What the assistant may do with it is with the assistant's settings. */
@Serializable
internal data class AppProfile(
    /** Nothing of it shows: no alert, call or next turn. The assistant doesn't read its messages either. */
    val muted: Boolean = false,
    /** Also its alerts that don't say what kind they are. */
    val everyAlert: Boolean = false,
    val size: AppSize = AppSize.AUTOMATIC,
)

/** One record per package, so an unreadable record or a reset never affects another app. */
internal class DisplayPreferences(
    initial: Map<String, *>,
    private val write: (String, String?) -> Unit,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(
            FILE,
            Context.MODE_PRIVATE
        )
    )

    private constructor(prefs: SharedPreferences) : this(prefs.all, { key, value ->
        // SharedPreferences treats a null string as removal.
        prefs.edit().putString(key, value).apply()
    })

    private val mutableChrome = MutableStateFlow(decode<ChromeSettings>(initial[CHROME]) ?: ChromeSettings())
    val chrome: StateFlow<ChromeSettings> = mutableChrome.asStateFlow()

    private val mutableProfiles = MutableStateFlow(buildMap<String, AppProfile> {
        for ((key, value) in initial) {
            if (!key.startsWith(PROFILE)) continue
            val name = key.removePrefix(PROFILE)
            val profile = decode<AppProfile>(value) ?: continue
            if (name.isNotBlank() && profile != AppProfile()) put(name, profile)
        }
    })
    val profiles: StateFlow<Map<String, AppProfile>> = mutableProfiles.asStateFlow()

    private val mutableUnits = MutableStateFlow(UnitChoice.of(initial[UNITS] as? String))
    val units: StateFlow<UnitChoice> = mutableUnits.asStateFlow()

    @Synchronized
    fun setUnits(choice: UnitChoice) {
        if (choice == units.value) return
        write(UNITS, choice.name.takeIf { choice != UnitChoice.AUTOMATIC })
        mutableUnits.value = choice
    }

    fun profile(packageName: String): AppProfile = profiles.value[packageName] ?: AppProfile()

    @Synchronized
    fun updateChrome(change: (ChromeSettings) -> ChromeSettings) {
        val next = change(chrome.value)
        if (next == chrome.value) return
        write(CHROME, json.encodeToString(ChromeSettings.serializer(), next))
        mutableChrome.value = next
    }

    // Apply a field edit to the latest record, including any mute from outside Settings.
    @Synchronized
    fun updateProfile(packageName: String, change: (AppProfile) -> AppProfile) {
        if (packageName.isBlank()) return
        val current = profile(packageName)
        val next = change(current)
        if (current == next) return
        if (next == AppProfile()) {
            write(PROFILE + packageName, null)
            mutableProfiles.value = profiles.value - packageName
        } else {
            write(PROFILE + packageName, json.encodeToString(AppProfile.serializer(), next))
            mutableProfiles.value = profiles.value + (packageName to next)
        }
    }

    fun mute(packageName: String, muted: Boolean = true) = updateProfile(packageName) { it.copy(muted = muted) }

    internal companion object {
        const val FILE = "display"
        private const val CHROME = "chrome"
        private const val UNITS = "units"
        private const val PROFILE = "profile:"
        private val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        private inline fun <reified T> decode(value: Any?): T? {
            if (value !is String) return null
            return try {
                json.decodeFromString<T>(value)
            } catch (_: SerializationException) {
                null
            }
        }

        private var instance: DisplayPreferences? = null

        @Synchronized
        fun get(context: Context): DisplayPreferences = instance ?: DisplayPreferences(context).also { instance = it }
    }
}
