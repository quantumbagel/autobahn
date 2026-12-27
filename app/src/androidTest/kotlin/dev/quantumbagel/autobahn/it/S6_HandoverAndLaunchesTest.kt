// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * Needs the App windows companion started with the app's command. (a) A Clock pane on the phone is handed over to the
 * car bench picture and back with the same generation, and the Clock process is never restarted. (b) 20 launches of
 * an app pane reach Interactive with no retry from the app (the library's own automatic retries are counted).
 */
@RunWith(AndroidJUnit4::class)
class S6_HandoverAndLaunchesTest {
    private val name = "S6"
    private val clockApp = PaneContent.App(Device.CLOCK_APP, HostingMode.EMBEDDED, "Clock")

    @After
    fun cleanUp() {
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
    }

    private fun phoneViews(activity: Activity): List<AppPaneView> = Device.onMain {
        val out = mutableListOf<AppPaneView>()
        fun walk(v: View) {
            if (v is AppPaneView) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        out
    }

    private fun clockPid(): String = Device.shell("pidof ${Device.CLOCK_APP}").trim()

    private fun interactive(pane: PaneId) = Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE

    /** The default screen, no saved screens (so the bench car restores none), Clock in the last pane. */
    private fun clockOnAPlainScreen(): PaneId {
        val c = Device.container.controller
        c.onIntent(EditIntent.Reset)
        Device.await("reset") { Device.home.document!!.layout.panes.none { it.content is PaneContent.App } }
        for (screen in Device.home.namedScreens.toList()) c.onIntent(EditIntent.DeleteScreen(screen, confirmed = true))
        Device.await("no saved screens") { Device.home.namedScreens.isEmpty() }
        val pane = Device.home.document!!.layout.panes.last().id
        c.onIntent(EditIntent.ChooseContent(pane, clockApp))
        Device.await("Clock in the pane") { Device.home.document!!.layout.content(pane) == clockApp }
        return pane
    }

    @Test
    fun a_theClockPaneMovesToTheCarAndBackWithoutItsProcessRestarting() {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val pane = clockOnAPlainScreen()
        Device.await("Clock interactive on the phone", 30_000) { interactive(pane) }
        val generation = Device.home.appPanes.getValue(pane).generation
        val pid = clockPid()
        observe(name, "on the phone: generation / Clock pid", "$generation / $pid")
        assertTrue("Clock is running", pid.isNotEmpty())

        val notices = Collections.synchronizedList(mutableListOf<String>())
        val watch = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        watch.launch { Device.container.windows.notices.collect { notices += it.javaClass.simpleName } }

        Device.forgetCarLayouts()
        assertTrue(Device.developer.bench.connect(HeadUnitProfile.WIDE))
        val bench = Device.developer.bench.active!!
        Device.await("car showing", 30_000) { bench.host.state.value.surface.phase == SurfacePhase.SHOWING }
        Device.await(
            "handed over to the car",
            15_000
        ) { notices.contains(PaneNotice.HandedOver::class.java.simpleName) }
        Device.await("the phone's view says it is shown elsewhere") { phoneViews(activity).any { it.isShownElsewhere } }
        SystemClock.sleep(3_000)
        val onCar = Device.home.appPanes.getValue(pane)
        val pidOnCar = clockPid()
        observe(
            name,
            "on the car: slot / Clock pid / phone views",
            "$onCar / $pidOnCar / ${phoneViews(activity).map { "elsewhere=${it.isShownElsewhere} ${it.paneState}" }}"
        )
        assertEquals("same generation on the car", generation, onCar.generation)
        assertEquals("still interactive on the car", PaneState.INTERACTIVE, onCar.state)
        assertEquals("Clock not restarted by the handover", pid, pidOnCar)
        observe(name, "texts on the phone while on the car", Device.texts())

        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        Device.await("handed back", 15_000) { notices.contains(PaneNotice.HandedBack::class.java.simpleName) }
        Device.await("the phone shows it again") { phoneViews(activity).none { it.isShownElsewhere } }
        Device.await("interactive on the phone again", 15_000) { interactive(pane) }
        val back = Device.home.appPanes.getValue(pane)
        val pidBack = clockPid()
        watch.cancel()
        observe(name, "back on the phone: slot / Clock pid / notices", "$back / $pidBack / ${notices.toList()}")
        assertEquals("same generation back on the phone", generation, back.generation)
        assertEquals("Clock not restarted by the hand-back", pid, pidBack)
        scenario.close()
    }

    @Test
    fun b_twentyLaunchesReachInteractiveWithNoRetryFromTheApp() {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val first = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val pane = Device.home.document!!.layout.panes.firstOrNull { it.content is PaneContent.App }?.id
            ?: clockOnAPlainScreen()
        first.close()
        val retriesBefore = Device.container.windows.automaticRetries
        var reached = 0
        val cycles = 20
        repeat(cycles) { i ->
            // The previous activity's attempt ended with it (closed, and a fresh one requested for the next view).
            Device.await("the previous attempt ended", 10_000) { Device.home.appPanes[pane]?.state != PaneState.INTERACTIVE }
            val started = SystemClock.elapsedRealtime()
            val scenario = Device.launch()
            val ok = runCatching {
                Device.await("interactive", 30_000) { interactive(pane) }
            }.isSuccess
            if (ok) reached++
            val slot = Device.home.appPanes[pane]
            observe(
                name,
                "launch ${i + 1}",
                "interactive=$ok in ${SystemClock.elapsedRealtime() - started} ms; generation=${slot?.generation} state=${slot?.state} failure=${slot?.failure}"
            )
            scenario.close()
            SystemClock.sleep(300)
        }
        val retries = Device.container.windows.automaticRetries - retriesBefore
        observe(name, "launches reaching Interactive / library automatic retries", "$reached of $cycles / $retries")
        assertEquals("every launch reached Interactive", cycles, reached)
    }
}
