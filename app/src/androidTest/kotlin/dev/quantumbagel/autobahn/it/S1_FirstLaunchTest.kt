// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.developer.TestTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.windows.ModeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Scenario 1, before App windows is on: a fresh install shows the required App windows page instead of Home. Run first, in
 * its own instrumentation, after `adb shell pkill autobahn-appwin` and `adb shell pm clear dev.quantumbagel.autobahn`. It
 * ends by starting the companion, and [S1_FirstLaunchTest] can follow without clearing again.
 */
@RunWith(AndroidJUnit4::class)
class S1a_FirstLaunchBlockedTest {
    private val name = "S1a"

    @Test
    fun thePhoneCompanionWaitsForAppWindows() {
        Device.requireNoCompanion()
        val blocked = Device.launch(appWindows = false)
        Device.awaitRequiredPage()
        observe(name, "required page texts", Device.texts())
        Device.scrollTo(
            Device.activity(blocked),
            Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_guide_use_computer),
        )

        val scenario = Device.backAndRelaunchToRequiredPage(blocked)
        assertEquals(ModeState.Off, Device.container.windows.mode.value)

        // The same activity shows the phone companion as soon as App windows is ready.
        Device.startCompanion()
        Device.await("the phone companion replaces setup") { Device.phoneCompanionShown() && !Device.requiredPageShown() }
        Device.openPhoneDashboard()
        scenario.close()
    }
}

/**
 * Scenario 1 (fresh install, every optional permission denied) and scenario 6 (assistant off), with App windows on. Run
 * after clearing Autobahn's own data, `adb shell pm clear dev.quantumbagel.autobahn` (never another package's; it also
 * resets the app's runtime permissions), and then starting the companion; only
 * [S1a_FirstLaunchBlockedTest] may come in between. Installed without granting anything (`-g` is never used). The test
 * revokes and clears nothing itself: on an install that is not fresh it fails with that instruction.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S1_FirstLaunchTest {
    private val name = "S1"

    @Test
    fun t1_openOnThisPhoneShowsHomeWithItsEdgeAndWindowsAndARealCounterTap() {
        val ctx = Device.instrumentation.targetContext
        for (p in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) {
            val granted = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            observe(name, "permission $p granted", granted)
            assertFalse("$p must not be granted on a fresh install: run `adb shell pm clear dev.quantumbagel.autobahn` first (the test never revokes a permission)", granted)
        }
        val scenario = Device.launch(dashboard = false)
        val activity = Device.activity(scenario)
        assertFalse("App windows is on: no required page", Device.requiredPageShown())
        Device.await("Home ready with a document") { Device.home.ready && Device.home.document != null }
        assertFalse("Start in dashboard is off on a fresh install", Device.container.prefs.preload().startInDashboard)

        Device.openPhoneDashboard()
        val solved = Device.solved()
        observe(name, "profile", solved.profile)
        observe(name, "edge", solved.rail.dock)
        for ((place, drawn) in listOf(
            EdgePlace.NOW to Device.awaitNotificationsPlace(),
            EdgePlace.APPS to Device.awaitNode(Device.string(R.string.edge_apps)),
        )) {
            val expected = Device.edgeRect(activity, place)
            observe(name, "edge $place solved vs drawn", "$expected vs $drawn")
            assertTrue("$place at its own place on the edge", expected.contains(drawn.centerX(), drawn.centerY()))
        }
        // There is only one set yet. Talk is there before the assistant was set up, because that's where somebody finds it.
        val edge = Device.screenRect(activity, solved.rail.boundsPx)
        assertNull(Device.node(Device.string(R.string.edge_last), within = edge))
        assertNotNull(Device.node(Device.string(R.string.edge_talk), within = edge))

        // A person's first launch opens with the apps to open. This suite's starts with windows to press
        // (`testLayout`), so the empty one is put there first.
        Device.container.controller.onIntent(EditIntent.UseLayout(DefaultScreens.empty().layout, announce = false))
        Device.await("nothing is open") { Device.home.document!!.layout.isBare }
        // One line at a time leads to what isn't set up: the car's, and once that is put away the assistant's.
        val (car, assistant) = listOf(R.string.home_car, R.string.home_assistant).map(Device::string)
        Device.awaitNode(car)
        assertNull(Device.node(assistant))
        Device.screenshot("s1-home-first", activity)
        Device.tapNode(Device.string(R.string.home_line_close))
        Device.awaitNode(assistant)
        assertNull(Device.node(car))
        Device.awaitStill(Device.string(R.string.sets_apps))

        // The developer test layout for the rest: each window drawn in its solved pane.
        Device.developer.useTestLayout()
        Device.await("test layout applied") {
            Device.home.document?.layout?.panes?.any { (it.content as? PaneContent.Tile)?.tileId == TestTiles.COUNTER } == true
        }
        val doc = Device.home.document!!
        val tiles = doc.layout.panes.map { (it.content as? PaneContent.Tile)?.tileId }
        observe(name, "panes", doc.layout.panes.map { "${it.id.value}=${it.content}" })
        assertTrue(tiles.containsAll(listOf(TestTiles.FIRST, TestTiles.COUNTER, TestTiles.LAST)))
        val last = Device.paneRect(
            activity,
            Device.paneOf(doc.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == TestTiles.LAST }.content)
        )
        Device.awaitNode(Device.string(R.string.test_tile_last), within = last)
        val counterPane =
            doc.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == TestTiles.COUNTER }.id
        val counterRect = Device.paneRect(activity, counterPane)
        Device.awaitNode("0", within = counterRect)
        Device.screenshot("s1-home", activity)

        // A real tap on the counter increments it, and the window shows it.
        Device.tapPane(activity, counterPane)
        Device.await("counter == 1") { Device.developer.testTiles.count(counterPane) == 1L }
        Device.awaitNode("1", within = counterRect)
        observe(name, "counter after one tap", Device.developer.testTiles.count(counterPane))
        scenario.close()

        // Send Home to this activity explicitly, without changing the device's home app.
        val home = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(home).use { Device.awaitDashboard() }
    }

    @Test
    fun t2_assistantOffTalkExplainsItselfAndNoMicrophonePromptAppears() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready }
        Device.openApps(accessibilityClick = true)
        assertNotNull(Device.node(Device.string(R.string.edge_talk)))
        Device.container.controller.onIntent(SurfaceIntent.RailTapped(RailItem.Talk))
        Device.await("Talk open on the phone without a sheet") {
            Device.container.assistant.openOn.value == TalkSurfaceKind.PHONE && Device.home.sheet == null
        }
        val talk = Device.container.assistant.runtime.talk.value
        observe(name, "talk availability", talk.availability)
        observe(name, "texts with Talk open", Device.texts())
        assertEquals(dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability.OFF, talk.availability)
        Thread.sleep(1_500)
        // The window in front of the default display, from the accessibility window list (not `dumpsys` text).
        Device.await("a window of the default display is readable", 5_000) { Device.frontPackage() != null }
        val resumed = Device.frontPackage()
        observe(name, "front package", resumed)
        assertNotNull(resumed)
        assertTrue("Autobahn stays in front, no permission dialog: $resumed", resumed == "dev.quantumbagel.autobahn")
        assertFalse(resumed!!.contains("permissioncontroller", ignoreCase = true))
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            Device.instrumentation.targetContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO),
        )
        // Talk is a page over Home and stays open across a relaunch in the same process: close it, as its own
        // Close does, so the next test starts on a bare Home.
        Device.container.assistant.closeTalk()
        Device.await("Talk closed") { Device.container.assistant.openOn.value == null }
        scenario.close()
    }
}
