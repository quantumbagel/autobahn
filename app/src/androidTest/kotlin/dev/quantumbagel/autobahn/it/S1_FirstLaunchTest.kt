// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.onboarding.SetupTags
import dev.quantumbagel.autobahn.prefs.StartChoice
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
 * Scenario 1, before App windows is on: a fresh install shows the required App windows page instead of the first
 * question. Run first, in its own instrumentation, after `adb shell pkill autobahn-appwin` and `adb shell pm clear
 * dev.quantumbagel.autobahn`. It ends by starting the companion, and answers nothing, so [S1_FirstLaunchTest] can follow
 * without clearing again.
 */
@RunWith(AndroidJUnit4::class)
class S1a_FirstLaunchBlockedTest {
    private val name = "S1a"

    private fun assertUnanswered(at: String) = assertNull(
        "$at: no first-launch answer; run `adb shell pm clear dev.quantumbagel.autobahn` before this test",
        Device.container.prefs.startChoice,
    )

    @Test
    fun theFirstQuestionWaitsForAppWindowsAndComesWhenTheCompanionConnects() {
        Device.requireNoCompanion()
        assertUnanswered("fresh install")
        val blocked = Device.launch(appWindows = false)
        Device.awaitRequiredPage()
        observe(name, "required page texts", Device.texts())
        Device.scrollTo(
            Device.activity(blocked),
            Device.string(dev.quantumbagel.autobahn.windows.R.string.windows_guide_use_computer),
        )

        val scenario = Device.backAndRelaunchToRequiredPage(blocked)
        assertEquals(ModeState.Off, Device.container.windows.mode.value)
        assertUnanswered("after Back and a second launch")

        // The same activity goes on to the first question, with no tap.
        Device.startCompanion()
        Device.awaitNode(Device.string(R.string.first_title))
        Device.await("the required page is gone") { !Device.requiredPageShown() }
        assertUnanswered("once connected")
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

    /** Autobahn's own window, with view ids reported (setup exposes its test tags as resource ids). */
    private fun ownRoot(): AccessibilityNodeInfo? {
        val ui = Device.ui
        val info = ui.serviceInfo
        val flags =
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        if (info.flags and flags != flags) {
            info.flags = info.flags or flags
            ui.serviceInfo = info
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ui.clearCache()
        val own = Device.instrumentation.targetContext.packageName
        return ui.windows.mapNotNull { it.root }.firstOrNull { it.packageName?.toString() == own }
            ?: ui.rootInActiveWindow?.takeIf { it.packageName?.toString() == own }
    }

    /** Autobahn's own node with the test tag [tag], or null. */
    private fun tagged(tag: String): Rect? = ownRoot()?.let { root -> find(root) { it.viewIdResourceName == tag } }

    private fun find(n: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): Rect? {
        val r = Rect()
        n.getBoundsInScreen(r)
        if (match(n) && !r.isEmpty) return r
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            find(c, match)?.let { return it }
        }
        return null
    }

    private fun awaitTag(tag: String): Rect {
        var found: Rect? = null
        Device.await("node tagged '$tag'") { tagged(tag)?.also { found = it } != null }
        return found!!
    }

    private fun tapTag(tag: String) {
        val r = awaitTag(tag)
        Device.tap(r.exactCenterX(), r.exactCenterY())
    }

    @Test
    fun t1_firstLaunchChoiceThenHomeWithItsEdgeAndTilesAndARealCounterTap() {
        val ctx = Device.instrumentation.targetContext
        for (p in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) {
            val granted = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            observe(name, "permission $p granted", granted)
            assertFalse("$p must not be granted on a fresh install: run `adb shell pm clear dev.quantumbagel.autobahn` first (the test never revokes a permission)", granted)
        }
        assertNull("fresh install: no first-launch answer yet; run `adb shell pm clear dev.quantumbagel.autobahn` first", Device.container.prefs.startChoice)
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        // Setup on this device is one question: Where, then Home.
        awaitTag(SetupTags.WHERE_DEVICE)
        awaitTag(SetupTags.WHERE_CAR)
        assertFalse("App windows is on: no required page", Device.requiredPageShown())
        observe(name, "first-launch texts", Device.texts())
        tapTag(SetupTags.WHERE_DEVICE)
        Device.await("the start choice is stored when it is made") {
            Device.container.prefs.startChoice == StartChoice.THIS_DEVICE
        }
        Device.await("Home ready with a document") { Device.home.ready && Device.home.document != null }
        assertEquals(StartChoice.THIS_DEVICE, Device.container.prefs.startChoice)

        Device.awaitDashboard()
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
        // There is only one set yet, and the assistant is off.
        val edge = Device.screenRect(activity, solved.rail.boundsPx)
        assertNull(Device.node(Device.string(R.string.edge_last), within = edge))
        assertNull(Device.node(Device.string(R.string.edge_talk), within = edge))

        // A person's first launch opens with nothing but the way to the apps. This suite's starts with tiles to press
        // (`testLayoutDefault`), so the empty one is put there first.
        Device.container.controller.onIntent(EditIntent.UseLayout(DefaultScreens.builtIn(emptySet()).layout, announce = false))
        Device.await("nothing is open") { Device.home.document!!.layout.isBare }
        Device.screenshot("s1-home-first", activity)
        Device.tapNode(Device.string(R.string.desk_empty))
        Device.awaitStill(Device.string(R.string.sets_new))
        Device.closeApps()

        // The developer test layout (clock, counter, vehicle) for the rest: each tile drawn in its solved pane.
        Device.developer.useTestLayout()
        Device.await("test layout applied") {
            Device.home.document?.layout?.panes?.any { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.COUNTER } == true
        }
        val doc = Device.home.document!!
        val tiles = doc.layout.panes.map { (it.content as? PaneContent.Tile)?.tileId }
        observe(name, "panes", doc.layout.panes.map { "${it.id.value}=${it.content}" })
        assertTrue(tiles.containsAll(listOf(BuiltInTiles.CLOCK, BuiltInTiles.COUNTER, BuiltInTiles.VEHICLE)))
        val vehicle = Device.paneRect(
            activity,
            Device.paneOf(doc.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.VEHICLE }.content)
        )
        Device.awaitNode(Device.string(R.string.vehicle_no_car), within = vehicle)
        val counterPane =
            doc.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.COUNTER }.id
        val counterRect = Device.paneRect(activity, counterPane)
        Device.awaitNode("0", within = counterRect)
        Device.screenshot("s1-home", activity)

        // A real tap on the counter increments it, and the tile shows it.
        Device.tapPane(activity, counterPane)
        Device.await("counter == 1") { Device.container.counters.count(counterPane) == 1L }
        Device.awaitNode("1", within = counterRect)
        observe(name, "counter after one tap", Device.container.counters.count(counterPane))
        scenario.close()
    }

    @Test
    fun t2_assistantOffTalkExplainsItselfAndNoMicrophonePromptAppears() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready }
        Device.openApps(accessibilityClick = true)
        assertNull(Device.node(Device.string(R.string.edge_talk)))
        // A direct request can still arrive even when there is no on-screen shortcut.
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
