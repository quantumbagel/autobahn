// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import android.app.Application
import android.os.Process
import android.os.SystemClock
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.DeveloperTools
import dev.quantumbagel.autobahn.app.Recovery
import dev.quantumbagel.autobahn.app.StartupTimings
import dev.quantumbagel.autobahn.render.OwnTile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Holds the application-scoped [AppContainer]. The debug build subclasses it to add developer tools. */
open class AutobahnApplication : Application() {
    /** What the last starts came to, and what catches a crash. Before everything else, which it decides about. */
    private val recovery: Recovery by lazy { Recovery.open(this) }

    val container: AppContainer by lazy { AppContainer(this, recovery, testTiles(), ::createDeveloperTools) }

    /** The cold start's phases, logged once when the first Home frame is drawn (MainActivity). */
    val startup: StartupTimings = StartupTimings(Process.getStartUptimeMillis(), SystemClock::uptimeMillis)

    override fun onCreate() {
        super.onCreate()
        startup.applicationCreateStarted()
        recovery
        val building = SystemClock.uptimeMillis()
        val c = container
        startup.containerBuilt(building)
        // First: the one preference the first screen needs, on a worker (building the container opened no file).
        c.preloadPrefs()
        // In place before any car attach, also after process death. None of these blocks: the saved screens are read
        // on the editor's worker first; the automation stores, the assistant runtime and the identity vault after or
        // when asked, on workers.
        c.installCar()
        c.controller.start()
        c.watchStart()
        c.installAssistant()
        c.installAppWindows()
        c.installAppList()
        c.installClockRefresh()
        c.day.start()
        c.installAutomaticBackup()
        c.openOnPower.install()
        // Not on the main thread: there the mark would wait behind the first frame's own work and be missed by the
        // startup line (seen on a tablet: "saved Home published unknown" on every start that opened Home).
        c.scope.launch(Dispatchers.Default) {
            c.controller.state.first { it.ready }
            startup.homePublished()
        }
        startup.applicationCreateFinished()
    }

    /** Windows for the acceptance tests, which only a debug build has. */
    protected open fun testTiles(): List<OwnTile> = emptyList()

    protected open fun createDeveloperTools(container: AppContainer): DeveloperTools? = null
}
