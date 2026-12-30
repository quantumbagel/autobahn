// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.assistant.android.ports.MapApp

/** The map app the person wants routes in. Null: Android's own choice. */
internal interface MapChoice {
    fun read(): String?

    /** False when it couldn't be kept. */
    fun write(packageName: String?): Boolean
}

/**
 * One private entry. Not the one the former "Where to?" page wrote: a choice nobody could see or change since would come back with it.
 * Reads its file on first use, so on a worker.
 */
internal class SharedPreferencesMapChoice(open: () -> SharedPreferences) : MapChoice {
    private val prefs by lazy(open)

    override fun read(): String? = prefs.getString(KEY, null)

    override fun write(packageName: String?): Boolean {
        prefs.edit { if (packageName == null) remove(KEY) else putString(KEY, packageName) }
        return prefs.getString(KEY, null) == packageName
    }

    companion object {
        const val FILE: String = "map-app"
        private const val KEY = "routes"
    }
}

/** The app of [this] choice while it is on the phone. The choice itself stays, for an update takes an app away for a moment too. */
internal fun MapChoice.among(apps: List<MapApp>): MapApp? = read()?.let { chosen -> apps.firstOrNull { it.packageName == chosen } }
