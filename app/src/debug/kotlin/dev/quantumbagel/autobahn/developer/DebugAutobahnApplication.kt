// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.os.StrictMode
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.DeveloperTools

/**
 * The debug build's Application (set by the debug manifest): the same app plus developer tools, and StrictMode, which
 * logs (never kills) disk reads, disk writes and network use on the main thread, leaked closables and leaked
 * activities, from before the container is built. Release builds use the plain [AutobahnApplication] and have none.
 */
class DebugAutobahnApplication : AutobahnApplication() {
    override fun onCreate() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks().penaltyLog().build(),
        )
        super.onCreate()
    }

    override fun createDeveloperTools(container: AppContainer): DeveloperTools = DeveloperToolsImpl(container, this)
}
