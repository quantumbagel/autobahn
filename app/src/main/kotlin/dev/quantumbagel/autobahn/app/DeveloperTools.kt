// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import kotlinx.coroutines.flow.StateFlow

/**
 * Developer-only tools. The implementation lives in the `debug` source set and is installed by the debug build's
 * Application subclass; a release build has no implementation and no developer classes at all.
 */
interface DeveloperTools {
    /** A `:core` display preset Home renders at instead of this device (letterboxed); null for the device itself. */
    val forcedProfile: StateFlow<DisplayProfile?>

    /** A car session started: any simulated drive must stop feeding the shared driving monitor. */
    fun onCarConnected() {}

    /** Only the debug bench owns the simulated projection session. */
    val stopSimulated: (() -> Unit)? get() = null

    /**
     * The developer allows approved automations to be carried out for real while a simulated drive or the bench feeds
     * the monitor. Off by default: simulated drives then dry-run automations and execute nothing.
     */
    val realAutomationsWhileSimulated: Boolean get() = false

    /**
     * True while the automated acceptance tests drive this (debug) build: a fresh install and Reset then give the test
     * layout (clock, counter, vehicle) the tests tap, instead of the starter layout a person gets. Never true in a
     * release build, which has no implementation of this interface.
     */
    val testLayoutDefault: Boolean get() = false

    /** The Developer settings page. */
    @Composable
    fun SettingsPage()
}
