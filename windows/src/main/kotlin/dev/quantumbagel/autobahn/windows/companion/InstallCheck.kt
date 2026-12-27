// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Whether the companion is out of date: it was started from one installed APK of the app, and runs that code until it
 * exits. An update or a reinstall installs a new APK (a new `sourceDir`, perhaps a new uid or signer), and an
 * uninstall removes it; the monitor checks every second and the companion stops itself, instead of waiting for the app
 * to be opened again and notice. Pure, so each case is unit-tested.
 */
internal object InstallCheck {
    /** Null while [now] is still the installation the companion was started from, else why it must stop. */
    fun staleReason(started: InstalledApp, now: InstalledApp?): String? = when {
        now == null -> "${started.packageName} was uninstalled"
        now.uid != started.uid -> "${started.packageName} was reinstalled (new uid ${now.uid})"
        now.signerDigests != started.signerDigests -> "${started.packageName} is now signed with another certificate"
        now.sourceDir != started.sourceDir -> "${started.packageName} was updated or reinstalled (its APK moved)"
        else -> null
    }
}
