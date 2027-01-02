// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.Leave
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.developer.TestTiles
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.panes.CarNow
import dev.quantumbagel.autobahn.ui.CarLocked
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import kotlin.math.abs

/**
 * Scenario 5, part one: a normal launch (App windows ran in S1) with App windows off. Run in its own
 * instrumentation after `adb shell pkill autobahn-appwin`. It ends by starting the helper and opening Home on the phone.
 */
@RunWith(AndroidJUnit4::class)
class S5a_AppWindowsOffTest {
    private val name = "S5a"

    @Test
    fun offTheRequiredPageReplacesHomeAndShowsThisInstallsCommandUntilTheCompanionConnects() {
        Device.requireNoCompanion()
        assertTrue("a normal launch: run S1 first", Device.container.prefs.preload().appWindowsRan)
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
        // Without Shizuku the computer route opens by itself on a repeat setup.
        Device.expand(
            activity,
            Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_guide_use_computer)
        )
        val command = Device.scrollTo(activity, guide.command)
        observe(name, "command on the page at", command)
        observe(name, "turn-on page texts (command visible)", Device.texts())
        Device.screenshot("s5a-turn-on-page", activity)

        val scenario = Device.backAndRelaunchToRequiredPage(blocked)
        Device.startCompanion()
        Device.openPhoneDashboard()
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

    private val clockApp = PaneContent.App(Device.CLOCK_APP, "Clock")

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
        // The default screen of three windows in one set, and on screen a set with only the counter: Clock then
        // comes beside that, whatever this display has room for.
        Device.reset()
        val tiles = Device.home.document!!.layout
        val counter = Device.paneOf(PaneContent.Tile(TestTiles.COUNTER))
        Device.container.controller.onIntent(EditIntent.NewSet(PaneContent.Tile(TestTiles.COUNTER)))
        Device.await("the counter in a set of its own") { Device.home.document!!.layout.panes.singleOrNull()?.id == counter }

        // Open stock Clock by touch, from Apps.
        Device.openFromApps(clockApp, Device.CLOCK_LABEL)
        Device.await("Clock app pane beside the counter") {
            Device.home.document!!.layout.panes.let { p -> p.size == 2 && p.any { it.content is PaneContent.App } }
        }
        val target = appPane()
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
        val before = Device.developer.testTiles.count(counter)
        Device.tapPane(activity, counter)
        Device.await("counter +1") { Device.developer.testTiles.count(counter) == before + 1 }
        SystemClock.sleep(500)
        assertEquals(before + 1, Device.developer.testTiles.count(counter))
        assertTrue("Clock still interactive", interactive(target))

        // Keeping the virtual display and the pane generation catches a detach/relaunch that a
        // document-only assertion would miss. No app pixels are recorded during these edits.
        val controls = Device.container.appPaneControls
        val display = checkNotNull(Device.onMain { controls.displayFor(Device.CLOCK_APP) })
        fun sameClock() {
            // Home keeps an app interactive while its window takes a new size. It has a display to open things on once it can be used again.
            Device.await("Clock returned interactive, on a display") {
                interactive(target) && Device.onMain { controls.displayFor(Device.CLOCK_APP) } != null
            }
            assertEquals(slot.generation, Device.home.appPanes.getValue(target).generation)
            assertEquals(display, Device.onMain { controls.displayFor(Device.CLOCK_APP) })
        }
        val controller = Device.container.controller
        // Enter navigates the app without a tap. Escape leaves the same window selected on the dashboard.
        val enter = Device.string(R.string.hosted_keys_enter, slot.label)
        val inside = Device.string(R.string.hosted_keys_phone)
        fun key(code: Int) = Device.instrumentation.sendKeyDownUpSync(code)
        for (step in 1..20) {
            key(KeyEvent.KEYCODE_TAB)
            SystemClock.sleep(100)
            if (Device.node(enter) != null) break
        }
        Device.awaitNode(enter)
        key(KeyEvent.KEYCODE_ENTER)
        Device.awaitNode(inside)
        key(KeyEvent.KEYCODE_TAB)
        key(KeyEvent.KEYCODE_ESCAPE)
        Device.awaitNode(enter)
        key(KeyEvent.KEYCODE_ENTER)
        Device.awaitNode(inside)
        // A window that stays bound behind the counter must give up the keyboard, including its Back handler.
        controller.onIntent(EditIntent.Fullscreen(counter))
        Device.await("counter in front") { Device.home.document!!.fullscreen == counter }
        SystemClock.sleep(450)
        Device.onMain { activity.onBackPressedDispatcher.onBackPressed() }
        Device.await("dashboard restored") { Device.home.document!!.fullscreen == null }
        SystemClock.sleep(450)
        sameClock()
        // In a set that is not on screen Clock goes on too. The edge goes to the last set and back.
        val beside = Device.home.document!!.layout
        val last = Device.string(R.string.edge_last)
        Device.tapNode(last)
        Device.await("the set with the three") { Device.home.document!!.layout == tiles }
        SystemClock.sleep(450)
        Device.tapNode(last)
        Device.await("the set with Clock") { Device.home.document!!.layout == beside }
        SystemClock.sleep(450)
        sameClock()

        // Resize by dragging the line between the two.
        val surface = Device.solved().pane(target)!!.boundsPx
        val attached = Device.surfaceViews(activity)
        val line = Device.line(activity, beside = target)
        Device.holdLine(line, line.rests.first()) {
            assertEquals("resizing a guest waits for release", surface, Device.solved().pane(target)!!.boundsPx)
            sameClock()
            assertTrue("the original guest surface stays attached while the line is held", Device.surfaceViews(activity).any {
                it in attached && it.holder.surface.isValid
            })
        }
        Device.await("resized: ${line.rests} at ${line.at}") { Device.solved().pane(target)!!.boundsPx != surface }
        val resized = Device.solved().pane(target)!!.surfacePx
        Device.await("the app's surface follows the new size", 10_000) {
            Device.surfaceViews(activity)
                .any { abs(it.width - resized.width) <= 2 && abs(it.height - resized.height) <= 2 }
        }
        observe(name, "app surface after drag", "$surface -> $resized")

        // A tap on the line shows a handle on each window, and two of those trade places.
        val destination = Device.solved().pane(counter)!!.boundsPx
        val between = Device.line(activity, beside = target).at
        Device.swapByHandles(between, target, counter)
        Device.await("app moved into the counter's place") { Device.solved().pane(target)!!.boundsPx == destination }
        Device.await("Clock interactive after the swap", 30_000) { interactive(target) }
        observe(name, "after swap", Device.solved().pane(target)!!.boundsPx)
        sameClock()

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
        // Settings, Setup, App windows, Turn off: the page's own button.
        Device.openSettings()
        // The App windows row, which says the mode is on, opens the page.
        Device.openSettingsPage(activity, R.string.settings_setup)
        Device.scrollTo(activity, Device.string(R.string.apps_state_on))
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
        // Back from App windows through Setup to the phone companion. A wide window skips the separate list.
        repeat(3) {
            if (!Device.phoneCompanionShown()) {
                Device.instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
                Device.instrumentation.waitForIdleSync()
                SystemClock.sleep(600)
            }
        }
        Device.openPhoneDashboard()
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

    /** Render the locked states over the test activity. The device stays unlocked and Exit stops the actual bench. */
    @Test
    fun anUnknownCarAndLockdownBothKeepExit() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        val bench = Device.developer.bench
        val cases = listOf(
            CarNow(leave = Leave.ASK, open = false) to R.string.car_locked_then_asks,
            CarNow(leave = Leave.YES, open = false, barred = true) to R.string.car_locked_android,
        )
        try {
            for ((now, explanation) in cases) {
                assertTrue(bench.connect(HeadUnitProfile.WIDE))
                Device.await("bench showing", 30_000) { bench.active!!.host.state.value.surface.phase == SurfacePhase.SHOWING }
                val gate = Device.onMain {
                    ComposeView(activity).also { view ->
                        view.setContent { CarLocked(Device.container, now) }
                        activity.addContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                }
                Device.awaitNode(Device.string(explanation))
                Device.tapNode(Device.string(R.string.page_exit))
                Device.await("Exit released the bench", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
                Device.onMain { (gate.parent as ViewGroup).removeView(gate) }
            }
        } finally {
            bench.stop()
            scenario.close()
        }
    }

    /** The dashboard's edge goes with the dashboard, and Exit with it: the car must not be left without a way out. */
    @Test
    fun aStoppedCompanionLeavesTheCarAnExplanationAndAWorkingExit() {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val profile = HeadUnitProfile.WIDE
        val words = Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_pane_needs_restart)
        val exit = Device.string(R.string.page_exit)
        fun node(text: String) = Device.carNodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
        fun lit() = Device.onMain { node(exit)?.config?.getOrNull(SemanticsProperties.Focused) == true }
        try {
            assertTrue(Device.developer.bench.connect(profile))
            val bench = Device.developer.bench.active!!
            Device.await("car showing", 30_000) {
                Device.container.car.state.value.profile != null && bench.host.state.value.surface.phase == SurfacePhase.SHOWING
            }
            Device.shell(Device.container.windows.guide.stopCommand.removePrefix("adb shell "))
            Device.await("the car says what happened, and has Exit", 10_000) { Device.onMain { node(words) != null && node(exit) != null } }

            // A press that was meant for the dashboard only shows where the focus is.
            runBlocking { bench.sim!!.key(KeyCode.DPAD_CENTER) }
            Device.await("the knob reaches Exit") { lit() }
            assertEquals("still connected", SurfacePhase.SHOWING, bench.host.state.value.surface.phase)

            val at = Device.onMain { node(exit)!!.boundsInRoot.center }
            runBlocking { bench.sim!!.tapFrame(profile.visible.x + at.x.toInt(), profile.visible.y + at.y.toInt()) }
            Device.await("Exit ends the connection", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        } finally {
            Device.developer.bench.stop()
            if (!Device.companionRunning()) Device.startCompanion()
        }
        Device.awaitDashboard()
        scenario.close()
    }
}
