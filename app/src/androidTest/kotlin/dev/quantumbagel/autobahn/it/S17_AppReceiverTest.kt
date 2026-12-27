// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt in with -e receiverApps true on the developer tile layout. Opens real apps but sends them no
 * input. Check the window identity and process, not the contents of a frame or the app's user data.
 */
@RunWith(AndroidJUnit4::class)
class S17_AppReceiverTest {
    @Test
    fun music() = checkHandover("com.amazon.mp3", "Amazon Music")
    @Test
    fun moonfin() = checkHandover("org.moonfin.androidtv", "Moonfin")
    @Test
    fun maps() = checkHandover("com.google.android.apps.maps", "Maps")

    private fun activeWindow(pkg: String, hostDisplay: Int, onCar: Boolean): Int? = Device.onMain {
        fun find(view: View): Int? {
            if (view is AppPaneView && view.isShown && !view.isShownElsewhere) {
                val state = view.paneState as? PaneState.Interactive ?: return null
                if (state.component.substringBefore('/') == pkg) return state.displayId
            }
            if (view is ViewGroup) repeat(view.childCount) { find(view.getChildAt(it))?.let { id -> return id } }
            return null
        }
        WindowInspector.getGlobalWindowViews().filter { (it.display?.displayId != hostDisplay) == onCar }
            .firstNotNullOfOrNull(::find)
    }

    private fun checkHandover(pkg: String, label: String) {
        assumeTrue(Args.flag("receiverApps"))
        DeviceLock.requireUnlocked()
        Device.launch().use { scenario ->
            val app = Device.container
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            Device.await("App windows on", 15_000) { app.windows.mode.value is ModeState.On }
            val original = checkNotNull(Device.home.document)
            assumeTrue(original.fullscreen == null && original.layout.panes.all { it.content is PaneContent.Tile })
            assumeTrue(app.car.state.value.phase == CarLinkPhase.NONE)
            val id =
                original.layout.panes.firstOrNull { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.CLOCK }?.id
            assumeTrue("requires a clock tile", id != null)
            val pane = checkNotNull(id)
            val content = PaneContent.App(pkg, HostingMode.EMBEDDED, label)
            val bench = Device.developer.bench
            val activity = Device.activity(scenario)
            val host = Device.onMain { activity.window.decorView.display.displayId }
            fun process() = Device.shell("pidof $pkg").trim()
            fun window(car: Boolean): Int {
                var found: Int? = null
                Device.await("$label confirmed on ${if (car) "receiver" else "tablet"}", 30_000) {
                    found = activeWindow(pkg, host, car)
                    found != null
                }
                return checkNotNull(found)
            }

            fun stop() {
                bench.stop()
                Device.await("receiver released", 15_000) {
                    app.car.state.value.phase == CarLinkPhase.NONE && !Device.home.appsOnCar
                }
            }
            try {
                app.controller.onIntent(EditIntent.ChooseContent(pane, content))
                val display = window(false)
                val generation = Device.home.appPanes.getValue(pane).generation
                val pid = process()
                assertTrue("$label process absent", pid.isNotEmpty())
                for ((name, profile) in listOf(
                    "real-shaped" to HeadUnitProfile.REAL_SHAPED,
                    "compact" to HeadUnitProfile.COMPACT
                )) {
                    Device.forgetCarLayouts()
                    assertTrue(bench.connect(profile))
                    val session = checkNotNull(bench.active)
                    Device.await("$name dashboard", 30_000) {
                        session.host.state.value.surface.phase == SurfacePhase.SHOWING && Device.home.appsOnCar
                    }
                    val sim = checkNotNull(session.sim)
                    assertEquals("pane display during handover", display, window(true))
                    val first = sim.record().acksSent
                    Device.await("$name frames after handover", 10_000) { sim.record().acksSent >= first + 3 }
                    assertEquals("$name process changed", pid, process())
                    assertEquals(generation, Device.home.appPanes.getValue(pane).generation)
                    Device.observe(
                        "S17",
                        "$label $name",
                        "confirmed, same display/process/generation, frames acknowledged"
                    )
                    stop()
                    assertEquals("tablet display after return", display, window(false))
                    assertEquals("process changed on return", pid, process())
                    assertEquals(generation, Device.home.appPanes.getValue(pane).generation)
                    Device.observe("S17", "$label $name return", "confirmed, same display/process/generation")
                }
            } finally {
                if (app.car.state.value.phase != CarLinkPhase.NONE || Device.home.appsOnCar) stop()
                if (Device.home.document?.layout?.content(pane) == content) {
                    app.controller.onIntent(EditIntent.Undo)
                    Device.await("original tile layout restored") { Device.home.document?.layout == original.layout }
                }
            }
        }
    }
}
