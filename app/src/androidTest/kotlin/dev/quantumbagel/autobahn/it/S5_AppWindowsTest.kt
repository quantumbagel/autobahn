// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.OnDisplay

import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import kotlin.math.abs

/**
 * Scenario 5, part one: a normal launch (the first question was answered in S1) with App windows off. Run in its own
 * instrumentation after `adb shell pkill autobahn-appwin`. It ends by starting the companion, which opens Home.
 */
@RunWith(AndroidJUnit4::class)
class S5a_AppWindowsOffTest {
    private val name = "S5a"

    @Test
    fun offTheRequiredPageReplacesHomeAndShowsThisInstallsCommandUntilTheCompanionConnects() {
        Device.requireNoCompanion()
        assertNotNull("a normal launch: run S1 first", Device.container.prefs.startChoice)
        val blocked = Device.launch(appWindows = false)
        val activity = Device.activity(blocked)
        Device.await("the layout is loaded") { Device.home.ready && Device.home.document != null }
        Device.awaitRequiredPage()
        assertEquals(ModeState.Off, Device.container.windows.mode.value)
        val layout = Device.home.document!!.layout
        val guide = Device.container.windows.guide
        val sourceDir = Device.instrumentation.targetContext.applicationInfo.sourceDir
        val pm = Device.shell("pm path dev.quantumbagel.autobahn").trim()
        observe(name, "guide command", guide.command)
        observe(name, "applicationInfo.sourceDir", sourceDir)
        observe(name, "pm path", pm)
        assertEquals(sourceDir, guide.apkPath)
        assertTrue("pm path lists $sourceDir: $pm", pm.lines().any { it.trim() == "package:$sourceDir" })
        assertTrue(guide.command.contains(sourceDir))

        observe(name, "turn-on page texts (top)", Device.texts())
        // The device route (Shizuku) comes first; the computer's steps and command are one tap away.
        Device.scrollToAndTap(
            activity,
            Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_guide_use_computer)
        )
        val command = Device.scrollTo(activity, guide.command)
        observe(name, "command on the page at", command)
        observe(name, "turn-on page texts (command visible)", Device.texts())
        Device.screenshot("s5a-turn-on-page", activity)

        val scenario = Device.backAndRelaunchToRequiredPage(blocked)
        Device.startCompanion()
        Device.awaitDashboard()
        assertTrue("the required page is gone", !Device.requiredPageShown())
        assertEquals("the layout is untouched", layout, Device.home.document!!.layout)
        scenario.close()
    }
}

/**
 * Scenario 5, part two. Needs the companion started, before the run, with the exact command the app shows
 * (S5a records it). Ends by turning App windows off with the page's own button and starting the companion again.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S5b_AppWindowsOnTest {
    private val name = "S5b"

    @org.junit.After
    fun cleanUp() {
        val key = Device.container.car.state.value.carKey
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        if (key != null) {
            Device.container.gearSettings.set(key, GearDeliverySetting.AUTOMATIC)
            Device.container.gearSettings.forget(key)
        }
    }

    private val clockApp = PaneContent.App(Device.CLOCK_APP, HostingMode.EMBEDDED, "Clock")

    private fun appPane(): PaneId = Device.home.document!!.layout.panes.first { it.content is PaneContent.App }.id

    private fun interactive(pane: PaneId) = Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE

    @Test
    fun t1_clockRunsBesideTheCounterResizesSwapsAndGoesToTheCar() {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        observe(name, "mode", Device.container.windows.mode.value)
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        Device.await("Home knows the mode is on") { Device.home.appWindowsOn }
        // Start from the default screen (clock, counter, vehicle), through the editor.
        Device.container.controller.onIntent(EditIntent.Reset)
        Device.await("default screen") {
            Device.home.document!!.layout.panes.any { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.VEHICLE }
        }

        // Choose stock Clock for the vehicle pane, by touch, from the picker's Apps section.
        val target =
            Device.home.document!!.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.VEHICLE }.id
        // Reset from a named layout animates even if its Vehicle tile was already in the target cell.
        // The motion guard consumes presses anywhere until that transition has finished.
        Device.awaitNode(Device.string(R.string.tile_vehicle), Device.paneRect(activity, target))
        Device.ui.waitForIdle(350, 4_000)
        val r = Device.paneRect(activity, target)
        Device.longPress(r.exactCenterX(), r.exactCenterY())
        Device.await("picker") { Device.home.sheet is Sheet.ContentPicker }
        Device.scrollToAndTap(activity, Device.string(R.string.picker_apps))
        Device.awaitNode(Device.string(R.string.picker_app_runs))
        Device.tapNode(Device.string(R.string.action_back), Device.screenRect(activity, Device.solved().rail.boundsPx))
        Device.await("rail Back returns to the same picker") { Device.home.sheet == Sheet.ContentPicker(target) }
        Device.scrollToAndTap(activity, Device.string(R.string.picker_apps))
        Device.awaitNode(Device.string(R.string.picker_app_runs))
        Device.scrollToAndTap(activity, Device.CLOCK_LABEL)
        Device.await("Clock app pane in the document") { Device.home.document!!.layout.content(target) is PaneContent.App }
        observe(name, "pane content", Device.home.document!!.layout.content(target))
        Device.await("Clock interactive (frame seen and package confirmed on top)", 30_000) { interactive(target) }
        val slot = Device.home.appPanes.getValue(target)
        observe(name, "slot", slot)
        observe(
            name,
            "activity manager records naming the Clock package (diagnostic)",
            Device.diag("dumpsys activity activities") { l -> l.count { it.contains(Device.CLOCK_APP) } })

        // Non-blank frames in the pane's own surface.
        val views = Device.surfaceViews(activity)
        observe(name, "surface views", views.size)
        val variance = views.mapNotNull { Device.copy(it) }.maxOf { Device.variance(it) }
        observe(name, "max luma variance of pane surfaces", variance)
        assertTrue("non-blank frame: $variance", variance > 5.0)

        // The counter beside it still counts, and only it.
        val counter = Device.paneOf(PaneContent.Tile(BuiltInTiles.COUNTER))
        val before = Device.container.counters.count(counter)
        Device.tapPane(activity, counter)
        Device.await("counter +1") { Device.container.counters.count(counter) == before + 1 }
        SystemClock.sleep(500)
        assertEquals(before + 1, Device.container.counters.count(counter))
        assertTrue("Clock still interactive", interactive(target))

        // Keeping the virtual display and the pane generation catches a detach/relaunch that a
        // document-only assertion would miss. No app pixels are recorded during these edits.
        val controls = Device.container.appPaneControls
        val display = checkNotNull(Device.onMain { controls.displayFor(Device.CLOCK_APP) })
        fun sameClock() {
            Device.await("Clock returned interactive") { interactive(target) }
            assertEquals(slot.generation, Device.home.appPanes.getValue(target).generation)
            assertEquals(display, Device.onMain { controls.displayFor(Device.CLOCK_APP) })
        }
        val controller = Device.container.controller
        controller.onIntent(EditIntent.MinimizePane(target))
        Device.await("Clock minimized") { Device.home.document!!.layout.minimized == target }
        Device.awaitDashboard()
        SystemClock.sleep(450)
        controller.onIntent(EditIntent.RestorePane(target))
        Device.await("Clock restored") { Device.home.document!!.layout.minimized == null }
        SystemClock.sleep(450)
        sameClock()
        controller.onIntent(EditIntent.Fullscreen(counter))
        Device.await("counter in front") { Device.home.document!!.fullscreen == counter }
        SystemClock.sleep(450)
        Device.tapNode(Device.string(R.string.rail_home))
        Device.await("dashboard restored") { Device.home.document!!.fullscreen == null }
        SystemClock.sleep(450)
        sameClock()

        // Resize by dragging the divider next to the app pane.
        Device.requestEdit()
        Device.awaitEditTools()
        val solved = Device.solved()
        val surface = solved.pane(target)!!.boundsPx
        val divider = solved.dividers.minBy { d ->
            val b = d.boundsPx
            if (d.axis == Axis.COLUMN) abs(b.top - surface.top) + abs(b.bottom - surface.top).toLong()
            else abs(b.left - surface.left) + abs(b.right - surface.left).toLong()
        }
        val dr = Device.screenRect(activity, divider.boundsPx)
        val spans = checkNotNull(Device.container.environment.dividers)
        val span = checkNotNull(spans.of(Device.home.document!!, solved.profile, divider.ref))
        // Drag toward the side with room. An embedded app can already be at its 200 dp minimum.
        val direction = if (span.firstDp - span.minDp > span.maxDp - span.firstDp) -1 else 1
        val drag = direction * Device.dp(48f)
        val (dx, dy) = if (divider.axis == Axis.ROW) drag to 0f else 0f to drag
        Device.holdDrag(dr.exactCenterX(), dr.exactCenterY()) { moveTo ->
            moveTo(dr.exactCenterX() + dx, dr.exactCenterY() + dy)
            assertEquals("resizing a guest waits for release", surface, Device.solved().pane(target)!!.boundsPx)
            sameClock()
            assertTrue("the original guest surface stays attached during preview", Device.surfaceViews(activity).any {
                it in views && it.holder.surface.isValid
            })
        }
        Device.await("resized: $span at $dr") { Device.solved().pane(target)!!.boundsPx != surface }
        val resized = Device.solved().pane(target)!!.surfacePx
        Device.await("the app's surface follows the new size", 10_000) {
            Device.surfaceViews(activity)
                .any { abs(it.width - resized.width) <= 2 && abs(it.height - resized.height) <= 2 }
        }
        observe(name, "app surface after drag", "$surface -> $resized")

        // Select the app first. The shared action row can extend outside the pane.
        val first = Device.home.document!!.layout.panes.first().id.takeIf { it != target } ?: counter
        val destination = Device.solved().pane(first)!!.boundsPx
        val swap = Device.string(R.string.pane_swap)
        Device.tapPane(activity, target)
        Device.tapNode(swap)
        Device.await("swap source and unobstructed targets") {
            Device.home.swapSource == target && Device.node(swap) == null
        }
        Device.tapPane(activity, first)
        Device.await("app moved into the first pane's position") {
            Device.home.swapSource == null && Device.solved().pane(target)!!.boundsPx == destination
        }
        Device.await("Clock interactive after the swap", 30_000) { interactive(target) }
        observe(name, "after swap", Device.solved().pane(target)!!.boundsPx)

        // Home returns to Home: edit mode closes.
        Device.tapNode(Device.string(R.string.rail_home))
        Device.await("Home") { !Device.home.editing && Device.home.document!!.fullscreen == null }

        // The same app pane in the car bench picture.
        val profile = HeadUnitProfile.WIDE
        Device.forgetCarLayouts()
        assertTrue(Device.developer.bench.connect(profile))
        val bench = Device.developer.bench.active!!
        Device.await("car showing", 30_000) { bench.host.state.value.surface.phase == SurfacePhase.SHOWING }
        val sim = bench.sim!!
        Device.await("bench car identified") { Device.container.car.state.value.carKey != null }
        runBlocking { sim.sendSensors(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK))) }
        Device.await("verified Park on the bench", 10_000) {
            Device.container.deviceMonitor.decision.value is DrivingDecision.VerifiedPark
        }
        // A layout chosen for this car comes first on connect; it may not hold the app pane.
        observe(name, "active screen on the bench car", Device.onCar.document!!.activeScreen)
        val car = Device.container.car.state.value.profile!!
        if (Device.onCar.document!!.layout.content(target) != clockApp) {
            Device.container.controller.onIntent(OnDisplay(car, EditIntent.ChooseContent(target, clockApp)))
            Device.await("Clock back in the pane") { Device.onCar.document!!.layout.content(target) == clockApp }
        }
        Device.await("Home hands the apps to the car") { Device.home.appsOnCar }
        SystemClock.sleep(1_000)
        observe(name, "phone texts while the car runs the app", Device.texts())
        Device.await("phone names the simulator, not a physical car or an unnamed display") {
            Device.texts().any { it == Device.string(dev.quantumbagel.autobahn.R.string.app_pane_simulator) }
        }
        Device.await("Clock interactive on the car picture", 30_000) { interactive(target) }
        SystemClock.sleep(4_000)
        val withClock = sim.record().frames.filter { it.kind == FrameKind.KEYFRAME }.takeLast(2).map { it.bytes }
        Device.container.controller.onIntent(OnDisplay(car, EditIntent.ChooseContent(target, PaneContent.Empty)))
        Device.await("pane emptied") { Device.onCar.document!!.layout.content(target) == PaneContent.Empty }
        SystemClock.sleep(4_000)
        val without = sim.record().frames.filter { it.kind == FrameKind.KEYFRAME }.takeLast(2).map { it.bytes }
        observe(name, "car keyframe sizes with Clock / without", "$withClock / $without")
        assertTrue("the car picture changes with the app pane", withClock.last() != without.last())
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }

        // The phone's window kept Clock all along.
        Device.await("Clock interactive again", 30_000) { interactive(target) }
        scenario.close()
    }

    @Test
    fun t2_turningItOffShowsTheRequiredPageAtOnceAndReconnectingBringsTheAppBack() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        Device.await("App windows on", 15_000) { Device.home.appWindowsOn }
        if (Device.home.document!!.layout.panes.none { it.content is PaneContent.App }) {
            Device.container.controller.onIntent(
                EditIntent.ChooseContent(
                    Device.home.document!!.layout.panes.last().id,
                    clockApp
                )
            )
            Device.await("Clock in a pane") { Device.home.document!!.layout.panes.any { it.content is PaneContent.App } }
        }
        val pane = appPane()
        val content = Device.home.document!!.layout.content(pane)
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        android.os.SystemClock.sleep(3_000)
        observe(
            name, "t2 start: mode / appWindowsOn / slots / car profile",
            "${Device.container.windows.mode.value} / ${Device.home.appWindowsOn} / ${Device.home.appPanes} / ${Device.container.car.state.value.profile}"
        )
        observe(
            name,
            "t2 start: surfaces / texts",
            "${
                Device.surfaceViews(activity)
                    .map { "${it.width}x${it.height} vis=${it.visibility} shown=${it.isShown}" }
            } / ${Device.texts()}"
        )
        observe(name, "t2 start: pane views", Device.onMain {
            val out = mutableListOf<String>()
            fun walk(v: android.view.View) {
                if (v is dev.quantumbagel.autobahn.windows.pane.AppPaneView) {
                    out += "AppPaneView attached=${v.isAttachedToWindow} shown=${v.isShown} ${v.width}x${v.height} state=${v.paneState}"
                }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(activity.window.decorView)
            out
        })
        observe(
            name,
            "t2 start: power (diagnostic)",
            Device.diag("dumpsys power") { l ->
                l.filter { it.contains("mWakefulness=") || it.contains("Display Power") }.map { it.trim() }
            })
        Device.await("Clock interactive", 30_000) { interactive(pane) }
        // Settings, App windows, Turn off: the page's own button.
        Device.openSettings()
        // Apps & windows, then the App windows row, which says the mode is on, opens the page.
        Device.openSettingsPage(activity, R.string.settings_page_apps)
        Device.awaitNode(Device.string(R.string.apps_state_on))
        Device.scrollToAndTap(activity, Device.string(R.string.apps_windows_detail))
        Device.awaitNode(Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_guide_turn_off))
        Device.scrollTo(activity, Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_guide_turn_off))
            .let { Device.tap(it.exactCenterX(), it.exactCenterY()) }
        Device.await("mode off") { Device.container.windows.mode.value == ModeState.Off }
        Device.awaitRequiredPage(timeoutMs = 5_000)
        observe(name, "required page texts after Turn off", Device.texts())
        Device.await("the companion ended", 5_000) { !Device.companionRunning() }
        assertEquals("still off", ModeState.Off, Device.container.windows.mode.value)
        assertTrue("Autobahn still running", Device.shell("pidof dev.quantumbagel.autobahn").isNotBlank())
        assertEquals("the window keeps its app", content, Device.home.document!!.layout.content(pane))

        Device.startCompanion()
        Device.await("the required page is gone") { !Device.requiredPageShown() }
        SystemClock.sleep(600)
        // It may resume in Settings, where Turn off was. Back to Home: App windows, Apps, (the list, in one column), Home.
        // Each step is given time to draw before looking for Home, so a wide window (two columns, one step fewer) never
        // gets a Back too many.
        repeat(3) {
            if (Device.node(Device.string(R.string.rail_home)) == null) {
                Device.instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
                Device.instrumentation.waitForIdleSync()
                SystemClock.sleep(600)
            }
        }
        Device.await("back on Home") { Device.node(Device.string(R.string.rail_home)) != null }
        Device.await("Clock interactive after reconnecting", 30_000) { interactive(pane) }
        scenario.close()
    }
}

/**
 * Scenario 5, part three. Needs the companion and the app pane S5b leaves. Repeated activity launches with an app pane
 * on the screen (each must reach Interactive), then the companion is ended from outside with the stop command the page
 * shows (`pkill autobahn-appwin`, here from the instrumentation's shell user), and started again.
 */
@RunWith(AndroidJUnit4::class)
class S5c_RelaunchAndLostTest {
    private val name = "S5c"

    private fun paneViews(activity: android.app.Activity): List<String> = Device.onMain {
        val out = mutableListOf<String>()
        fun walk(v: android.view.View) {
            if (v is dev.quantumbagel.autobahn.windows.pane.AppPaneView) {
                out += "attached=${v.isAttachedToWindow} shown=${v.isShown} ${v.width}x${v.height} state=${v.paneState}"
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        out
    }

    @Test
    fun everyLaunchReachesInteractiveAndAStoppedCompanionShowsTheRequiredPageUntilItIsBack() {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        var reached = 0
        val cycles = 5
        repeat(cycles) { i ->
            val scenario = Device.launch()
            val activity = Device.activity(scenario)
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            val pane = Device.home.document!!.layout.panes.first { it.content is PaneContent.App }.id
            val ok = runCatching {
                Device.await("interactive", 20_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
            }.isSuccess
            if (ok) reached++
            observe(
                name,
                "launch ${i + 1}",
                "interactive=$ok slot=${Device.home.appPanes[pane]} views=${paneViews(activity)}"
            )
            scenario.close()
            SystemClock.sleep(500)
        }
        observe(name, "launches reaching Interactive", "$reached of $cycles")

        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val pane = Device.home.document!!.layout.panes.first { it.content is PaneContent.App }.id
        Device.await(
            "interactive before the stop",
            20_000
        ) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        val stop = Device.container.windows.guide.stopCommand
        observe(name, "stop command shown", stop)
        Device.shell(stop.removePrefix("adb shell "))
        Device.await("mode lost", 10_000) { Device.container.windows.mode.value is ModeState.Lost }
        observe(name, "mode after the stop", Device.container.windows.mode.value)
        Device.awaitRequiredPage(timeoutMs = 5_000)
        Device.scrollTo(activity, Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_lost_stopped))
        observe(name, "required page texts", Device.texts())
        assertTrue("Autobahn still running", Device.shell("pidof dev.quantumbagel.autobahn").isNotBlank())
        Device.startCompanion()
        Device.awaitDashboard()
        assertTrue("the required page is gone", !Device.requiredPageShown())
        Device.await("interactive after reconnecting", 30_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        assertEquals("every launch reached Interactive", cycles, reached)
        scenario.close()
    }
}
