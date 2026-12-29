// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.display.AppAlerts
import dev.quantumbagel.autobahn.display.AppOrientation
import dev.quantumbagel.autobahn.display.AppProfile
import dev.quantumbagel.autobahn.display.DisplayPreferences

/** How each app is shown, for a backup: only apps the person changed something for. */
internal fun DisplayPreferences.exported(): List<ProfileApp> = profiles.value.toSortedMap().map { (pkg, p) ->
    val plain = AppProfile()
    ProfileApp(
        pkg,
        alerts = p.alerts.takeIf { it != plain.alerts }?.name,
        densityDpi = p.densityDpi,
        orientation = p.orientation.takeIf { it != plain.orientation }?.name,
        preferredFps = p.preferredFps,
    )
}

/** [app] as the backup has it, whether it is installed yet or not. Values out of range are left at their default. */
internal fun DisplayPreferences.import(app: ProfileApp) = updateProfile(app.packageName) {
    val plain = AppProfile()
    AppProfile(
        alerts = AppAlerts.entries.firstOrNull { it.name == app.alerts } ?: plain.alerts,
        densityDpi = app.densityDpi,
        orientation = AppOrientation.entries.firstOrNull { it.name == app.orientation } ?: plain.orientation,
        preferredFps = app.preferredFps,
    )
}
