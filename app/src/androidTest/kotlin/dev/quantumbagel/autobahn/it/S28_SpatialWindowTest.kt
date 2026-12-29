// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.graphics.Color
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.windows.ModeState
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with -e spatialProbe true on the disposable landscape AVD. Only Autobahn and :probe, no saved images. */
@RunWith(AndroidJUnit4::class)
class S28_SpatialWindowTest {
    @Test
    fun theVisibleAppStaysUnderAHeldLineAndTheLinesSwapMovesItOnTheSameDisplay() {
        assumeTrue(Args.flag("spatialProbe") && Build.HARDWARE == "ranchu")
        Probe.assumeInstalled()
        Device.launch().use { scenario ->
            val activity = Device.activity(scenario)
            val app = Device.container
            Device.await("local Home and companion ready", 15_000) {
                Device.home.ready && Device.home.appWindowsOn && app.windows.mode.value is ModeState.On
            }
            val original = Device.home.document!!
            assumeTrue(Device.home.profile.widthDp >= 1000 && Device.home.profile.heightDp >= 600)
            assumeTrue(!Device.home.appsOnCar && Device.home.appPanes.isEmpty())
            val (id, second) = listOf(PaneId("p1"), PaneId("p2"))
            val layout = ScreenLayout(
                listOf(
                    Pane(id, PaneContent.App(Probe.PACKAGE, HostingMode.EMBEDDED, "Probe")),
                    Pane(second, PaneContent.Tile(BuiltInTiles.VEHICLE)),
                ),
                wide = LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(id), LayoutNode.Leaf(second))),
            )
            fun ready() = Device.home.appPanes[id]?.state == PaneState.INTERACTIVE
            fun display() = Device.onMain { app.appPaneControls.displayFor(Probe.PACKAGE) }
            try {
                app.controller.onIntent(EditIntent.UseLayout(layout, announce = false))
                Device.await("only the probe is interactive", 20_000) { ready() && display() != null }
                val before = Device.home.document!!
                val originalDisplay = checkNotNull(display())
                val pane = Device.paneRect(activity, id)
                val line = Device.line(activity)
                assertTrue("beside each other", line.row)
                val grip = line.at
                // Toward the other window, so that the probe's grows.
                val direction = if (pane.centerX() < grip.centerX()) 1 else -1
                val by = line.rests.first { it * direction > 0 }
                val sampleY = pane.top + pane.height() / 5
                // PixelCopy of the guest alone would pass even with an opaque placeholder covering it.
                fun blueAt(x: Int): Boolean {
                    check(Device.home.appPanes.values.single().content.packageName == Probe.PACKAGE)
                    // The hosted probe may own focus on its virtual display. Check Autobahn's own visible
                    // edge on the primary display rather than the globally focused window.
                    check(Device.node(Device.string(R.string.edge_apps)) != null)
                    val frame = checkNotNull(Device.ui.takeScreenshot())
                    return try {
                        val color = frame.getPixel(x, sampleY)
                        abs(Color.red(color) - 200) <= 4 && abs(Color.green(color) - 225) <= 4 && Color.blue(color) >= 251
                    } finally {
                        frame.recycle()
                    }
                }
                val inside = pane.centerX()
                val across = (grip.exactCenterX() + by / 2).toInt()
                Device.await("probe blue before drag") { blueAt(inside) }
                assertFalse("the destination starts outside the probe", blueAt(across))
                Device.holdLine(line, by) {
                    // The app keeps its size and its place until the line is let go: the new room is empty until then.
                    Device.await("the live frame stays where it was") { blueAt(inside) }
                    assertFalse("the app is not stretched into the new room", blueAt(across))
                    assertEquals(before, Device.home.document)
                    assertEquals(originalDisplay, display())
                }
                Device.await("one resize committed") { Device.home.document!!.revision == before.revision + 1 }
                // The model can still say INTERACTIVE while WindowManager installs its resize snapshot.
                val size = Device.solved().pane(id)!!.surfacePx
                Device.await("resized surface ready on the same display") {
                    Device.surfaceViews(activity).any { it.width == size.width && it.height == size.height } &&
                        ready() && display() == originalDisplay && blueAt(across)
                }
                val other = Device.paneRect(activity, second)
                val between = Device.line(activity).at
                Device.tap(between.exactCenterX(), between.exactCenterY())
                val swap = Device.awaitStill(Device.string(R.string.desk_swap_two))
                Device.tap(swap.exactCenterX(), swap.exactCenterY())
                Device.await("swapped into the other place on the same display") {
                    Device.paneRect(activity, id) == other && ready() && display() == originalDisplay &&
                        blueAt(other.centerX()) && !blueAt(inside)
                }
            } finally {
                repeat(3) {
                    val current = Device.home.document!!
                    if (!current.sameContentAs(original)) {
                        app.controller.onIntent(EditIntent.Undo)
                        Device.await("undo a fixture edit") { Device.home.document!!.revision != current.revision }
                    }
                }
                assertEquals(original.layout, Device.home.document!!.layout)
            }
        }
    }
}
