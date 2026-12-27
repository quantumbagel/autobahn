// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import android.content.Context
import android.content.SharedPreferences
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
internal data class ChromeSettings(
    val hideStatus: Boolean = true,
    val hideNavigation: Boolean = true,
    val autoHideRail: Boolean = true,
    val hideHeaders: Boolean = true,
    /** Null until it is chosen: [KeepScreenOn.of] then follows where the dashboard is used. */
    val keepScreenOn: KeepScreenOn? = null,
)

internal enum class AppOpenMode { DASHBOARD, EXPANDED, IMMERSIVE, TEMPORARY }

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

/** SILENT is notification centre only; MUTED excludes both the centre and banners. */
internal enum class AppAlerts { BANNER, SILENT, MUTED }

internal enum class AppOrientation { AUTO, PORTRAIT, LANDSCAPE }

@Serializable
internal data class AppProfile(
    val mode: AppOpenMode = AppOpenMode.DASHBOARD,
    val alerts: AppAlerts = AppAlerts.BANNER,
    val densityDpi: Int? = null,
    val orientation: AppOrientation = AppOrientation.AUTO,
    val keepAlive: Boolean = false,
    val preferredFps: Int? = null,
) {
    // Match PaneDisplayParams without throwing away other preferences for an invalid density.
    fun validated(): AppProfile = copy(
        densityDpi = densityDpi?.takeIf { it in 72..960 },
        preferredFps = preferredFps?.takeIf { it == 30 || it == 60 },
    )
}

/** One record per package, so an unreadable record or a reset never affects another app. */
internal class DisplayPreferences(
    initial: Map<String, *>,
    private val write: (String, String?) -> Unit,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(
            "display",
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
            val profile = decode<AppProfile>(value)?.validated() ?: continue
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
        val next = change(current).validated()
        if (current == next) return
        if (next == AppProfile()) {
            write(PROFILE + packageName, null)
            mutableProfiles.value = profiles.value - packageName
        } else {
            write(PROFILE + packageName, json.encodeToString(AppProfile.serializer(), next))
            mutableProfiles.value = profiles.value + (packageName to next)
        }
    }

    fun mute(packageName: String) = updateProfile(packageName) { it.copy(alerts = AppAlerts.MUTED) }

    fun resetProfile(packageName: String) = updateProfile(packageName) { AppProfile() }

    internal companion object {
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
