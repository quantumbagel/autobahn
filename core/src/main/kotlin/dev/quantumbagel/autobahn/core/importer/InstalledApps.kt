// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.importer

/**
 * Which apps are installed on this device. `:core` has no Android classes, so the app answers from the package
 * manager and tests answer from a set. A backup import uses it to name the apps a layout needs that are missing.
 */
fun interface InstalledApps {
    fun isInstalled(packageName: String): Boolean
}
