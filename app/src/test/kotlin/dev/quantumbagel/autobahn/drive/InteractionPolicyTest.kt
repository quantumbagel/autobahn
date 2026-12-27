// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.core.edit.DrivingQuery
import dev.quantumbagel.autobahn.core.edit.DrivingVerdict
import dev.quantumbagel.autobahn.core.edit.EditKind
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.AppLaunchGuard
import dev.quantumbagel.autobahn.home.AppLauncher
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeEffect
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.talk.SyntheticDrives
import dev.quantumbagel.autobahn.ui.ScreensTyping
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.replay.TimelinePlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decided 2026-12-23: driving state is still reported, and restricts nothing. */
class InteractionPolicyTest {
    @Test
    fun drivingRefusesNothingAndClosesNothing() = runTest {
        val f = HomeFixture(this)
        val drive = TimelinePlayer(SyntheticDrives.DRIVE, f.vehicleClock, f.localMonitor)
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        f.controller.start()
        runCurrent()
        f.send(ShellIntent.EnterEdit, ShellIntent.OpenSheet(Sheet.SaveAs))
        runCurrent()
        assertTrue(f.state.editing)

        drive.runTo("driving")
        drive.advanceBy(2_000)
        runCurrent()
        assertTrue(f.localMonitor.decision.value is DrivingDecision.Driving)
        assertTrue("the status still says so", f.state.drive.restricted)
        assertFalse(f.state.drive.homeRestricted)
        assertTrue("edit mode stays open", f.state.editing)
        assertEquals("the sheet stays open", Sheet.SaveAs, f.state.sheet)

        assertTrue(f.interactions.allowed())
        assertNull(f.interactions.restrictedSentence())
        assertTrue(f.state.appInteraction)
        assertTrue(ScreensTyping.allowed(f.state.drive))
        Capability.entries.forEach { assertEquals(it.name, EditGate.Open, f.interactions.check(it)) }
        val editor = vehicleDrivingCheck(f.localMonitor)
        for (source in EditSource.entries) for (kind in EditKind.entries) {
            val query = DrivingQuery(source, kind, listOf("com.example.video"), listOf("Places"))
            assertTrue("$source $kind", editor.check(query) is DrivingVerdict.Allowed)
        }
        val before = f.state.document!!.layout
        f.send(
            ShellIntent.OpenApp("com.example.music", "Music"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty),
        )
        runCurrent()
        assertTrue(effects.single() is HomeEffect.LaunchApp)
        assertNotEquals(before, f.state.document!!.layout)
    }

    @Test
    fun aCarThatCannotConfirmParkRefusesNothing() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        val guard = AppLaunchGuard(f.interactions, f.vehicleClock::nowMs) { AppLauncher.Result.STARTED }
        f.localMonitor.onLink(LinkEvent.LinkUp("usb"))
        runCurrent()
        assertTrue(f.localMonitor.decision.value is DrivingDecision.Unknown)
        assertTrue(f.interactions.allowed())
        assertEquals(AppLaunchGuard.Outcome.Started, guard.launch(HomeEffect.LaunchApp("com.example.music", "Music")))
    }
}
