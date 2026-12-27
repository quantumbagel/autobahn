// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.graphics.Color
import android.os.Build

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.windows.ModeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Opt in with -e spatialProbe true on the disposable landscape AVD. Only Autobahn and :probe, no saved images. */
@RunWith(AndroidJUnit4::class)
class S28_SpatialWindowTest {
    @Test
    fun backThroughPlacementAndOptionsRestoresTheLauncherWithoutEditing() {
        assumeTrue(Args.flag("spatialProbe") && Build.HARDWARE == "ranchu")
        Probe.assumeInstalled()
        Device.launch().use { scenario ->
            val activity = Device.activity(scenario)
            Device.await("App windows ready", 15_000) { Device.home.ready && Device.home.appWindowsOn }
            assumeTrue(!Device.home.appsOnCar && Device.home.appPanes.isEmpty())
            val before = Device.home.document!!
            fun back() = Device.tapNode(Device.string(R.string.action_back), Device.screenRect(activity, Device.solved().rail.boundsPx))
            Device.openApps()
            Device.await("probe listed") { Device.home.pinCandidates.orEmpty().any { it.packageName == Probe.PACKAGE } }
            val label = Device.home.pinCandidates!!.first { it.packageName == Probe.PACKAGE }.label
            val result = Device.scrollTo(activity, label)
            Device.longPress(result.exactCenterX(), result.exactCenterY())
            Device.await("app options") { Device.home.sheet is Sheet.WindowOptions }
            Device.tapNode(Device.string(R.string.workspace_dashboard))
            Device.await("placement") { Device.home.sheet is Sheet.PlaceApp }
            Device.awaitNode(Device.string(R.string.workspace_temporary))
            back()
            Device.await("options again") { Device.home.sheet is Sheet.WindowOptions }
            back()
            Device.await("launcher again") { Device.home.sheet == Sheet.HomeMenu }
            Device.await("same icon location") { Device.node(label) == result }

            // The same options must be reachable without holding an icon or dragging it.
            Device.tapNode(Device.string(R.string.app_options))
            Device.scrollToAndTap(activity, label)
            Device.await("app options by tap") { Device.home.sheet is Sheet.WindowOptions }
            Device.awaitNode(Device.string(R.string.workspace_dashboard))
            back()
            Device.await("back to normal launch") { Device.home.sheet == Sheet.HomeMenu }
            Device.awaitNode(Device.string(R.string.app_options))
            Device.tapNode(Device.string(R.string.action_close))
            Device.awaitDashboard()
            assertEquals(before, Device.home.document)
        }
    }

    @Test
    fun theVisibleAppFollowsTheFingerBeforeCommitAndTheHandleMovesItWithoutEditMode() {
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
            assumeTrue(!Device.home.appsOnCar && Device.home.appPanes.isEmpty() && !app.guests.active.value)
            val base = StarterLayouts.layout(StarterLayout.TWO_APPS)
            val id = base.ids.first()
            val layout = base.withContent(id, PaneContent.App(Probe.PACKAGE, HostingMode.EMBEDDED, "Probe"))
            fun ready() = Device.home.appPanes[id]?.state == PaneState.INTERACTIVE
            fun display() = Device.onMain { app.appPaneControls.displayFor(Probe.PACKAGE) }
            try {
                app.controller.onIntent(EditIntent.UseLayout(layout, announce = false))
                Device.await("only the probe is interactive", 20_000) { ready() && display() != null }
                val before = Device.home.document!!
                val originalDisplay = checkNotNull(display())
                val pane = Device.paneRect(activity, id)
                val split = Device.solved().dividers.single()
                assertEquals(Axis.ROW, split.axis)
                val grip = Device.screenRect(activity, split.boundsPx)
                val direction = if (pane.centerX() < grip.centerX()) 1 else -1
                val target = grip.exactCenterX() + direction * Device.dp(112f)
                val sampleY = pane.top + pane.height() / 5
                // PixelCopy of the guest alone would pass even with an opaque placeholder covering it.
                fun blueAt(x: Int): Boolean {
                    check(Device.home.appPanes.values.single().content.packageName == Probe.PACKAGE)
                    // The hosted probe may own focus on its virtual display. Check Autobahn's own visible
                    // Home control on the primary display rather than the globally focused window.
                    check(!app.guests.active.value && Device.node(Device.string(R.string.rail_home)) != null)
                    val frame = checkNotNull(Device.ui.takeScreenshot())
                    return try {
                        val color = frame.getPixel(x, sampleY)
                        abs(Color.red(color) - 200) <= 4 && abs(Color.green(color) - 225) <= 4 && Color.blue(color) >= 251
                    } finally {
                        frame.recycle()
                    }
                }
                val inside = pane.centerX()
                val across = grip.centerX() + direction * Device.dp(48f).toInt()
                Device.await("probe blue before drag") { blueAt(inside) }
                assertFalse("the destination starts outside the probe", blueAt(across))
                Device.holdDrag(grip.exactCenterX(), grip.exactCenterY()) { move ->
                    move(target, grip.exactCenterY())
                    Device.await("the live frame covers old and newly exposed space") { blueAt(inside) && blueAt(across) }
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
                val handle = Device.awaitNode(Device.string(R.string.window_handle, "Probe"))
                val other = Device.paneRect(activity, base.ids.first { it != id })
                Device.drag(handle.exactCenterX(), handle.exactCenterY(), other.exactCenterX(), other.exactCenterY())
                Device.await("dropped into the other cell on the same display") {
                    Device.paneRect(activity, id) == other && ready() && display() == originalDisplay &&
                        blueAt(other.centerX()) && !blueAt(inside)
                }
                assertFalse(Device.home.editing)
            } finally {
                app.controller.onIntent(ShellIntent.CloseSheet)
                app.controller.onIntent(ShellIntent.ExitEdit)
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
