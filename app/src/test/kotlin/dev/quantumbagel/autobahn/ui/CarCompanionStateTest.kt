// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.saveable.SaverScope
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.home.ArrangeTarget
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarCompanionStateTest {
    private val none = CarStatus()
    private val connecting = CarStatus(CarLinkPhase.CONNECTED)
    private val projecting = CarStatus(
        CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR, carName = "Acme Roadster 2026",
        identity = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026"),
    )
    private val lost = projecting.copy(phase = CarLinkPhase.LOST, profile = null)

    private fun CarCompanionState.after(vararg cars: CarStatus) = apply { cars.forEach(::follow) }

    @Test
    fun itOpensWhenTheCarsPictureAppearsNotWhileConnecting() {
        val s = CarCompanionState().after(none, connecting)
        assertFalse(s.open)
        assertTrue(s.after(projecting).open)
        // An activity opened in the middle of a session starts there too.
        assertTrue(CarCompanionState().after(projecting).open)
    }

    @Test
    fun thePhoneDashboardStaysThroughTheRestOfTheSession() {
        val s = CarCompanionState().after(none, projecting)
        s.showDashboard()
        s.after(projecting.copy(profile = DisplayProfiles.COMPACT), lost, connecting, projecting)
        assertFalse(s.open)
        assertTrue(s.canReturn(projecting))
        assertTrue(s.canReturn(lost))
        s.show()
        assertTrue(s.open)
        assertFalse(s.canReturn(projecting))

        s.showDashboard()
        s.after(lost, none)
        assertFalse("nothing to return to", s.canReturn(none))
        assertTrue("a new session opens it again", s.after(connecting, projecting).open)
    }

    @Test
    fun thePageGoesWithTheCarUnlessTheEndLeavesSomethingToExplain() {
        val s = CarCompanionState().after(projecting, lost)
        assertTrue("a dropped link may come back", s.open)
        assertFalse(s.after(none).open)
        assertTrue("the next car opens it again", s.after(connecting, projecting).open)

        s.after(lost).follow(none, explains = true)
        assertTrue("why it failed is said where the person is looking", s.open)
        s.showDashboard()
        assertFalse(s.after(none).open)
    }

    @Test
    fun aPageOpenedWithoutACarStaysThroughAnAttemptThatShowsNoPicture() {
        val s = CarCompanionState().after(none)
        s.show()
        assertTrue(s.after(connecting, none).open)
        assertFalse(s.after(connecting, projecting, none).open)
    }

    @Test
    fun aSimulatedCarNeverTakesOverThePhoneByItself() {
        val simulated = projecting.copy(simulated = true)
        val s = CarCompanionState().after(none, simulated)
        assertFalse(s.open)
        assertFalse(s.canReturn(simulated))
        s.show()
        assertTrue(s.open)
        assertFalse("nor does it stay behind", s.after(none).open)
    }

    @Test
    fun recreationKeepsTheChoiceAndTheSession() {
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any) = value is Boolean || value is Int || value is String || value is List<*>
        }
        fun CarCompanionState.recreated() =
            CarCompanionState.Saver.restore(with(CarCompanionState.Saver) { scope.save(this@recreated) }!!)!!

        val dashboard = CarCompanionState().after(projecting).apply { showDashboard() }.recreated()
        assertFalse("a rotation must not undo the escape", dashboard.after(projecting).open)
        val page = CarCompanionState().after(projecting).recreated()
        assertTrue(page.open)
        assertFalse("still the same session", page.after(none).open)
        assertTrue(CarCompanionState().recreated().after(projecting).open)
    }

    @Test
    fun editingFromThePageArrangesForTheCarAndDoneReturnsToIt() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar()
        runCurrent()
        val s = CarCompanionState().after(projecting)
        assertTrue(s.visible(f.state, phoneTalkOpen = false))

        editFor(DisplayProfiles.WIDE_CAR).forEach { f.send(it) }
        runCurrent()
        assertTrue(f.state.editingOn(onCar = false))
        assertEquals(ArrangeTarget.CONNECTED_CAR, f.state.arranging.target)
        assertFalse("edit mode is drawn by the dashboard", s.visible(f.state, phoneTalkOpen = false))

        f.send(ShellIntent.ExitEdit)
        runCurrent()
        assertTrue(s.visible(f.state, phoneTalkOpen = false))
    }

    @Test
    fun editingShowsTheConnectedCarItselfWhateverItsShape() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        val cars = mapOf(
            DisplayProfile("Car", 1920, 720, 160) to DisplayShape.WIDE,
            DisplayProfile("Car", 1280, 720, 240) to DisplayShape.COMPACT_LANDSCAPE,
            DisplayProfile("Car", 768, 1024, 160) to DisplayShape.PORTRAIT,
        )
        for ((car, shape) in cars) {
            f.connectCar(car)
            editFor(car).forEach { f.send(it) }
            runCurrent()
            assertEquals(car, f.state.arranging.profile)
            assertEquals(shape, f.state.arranging.shape)
            assertEquals(emptyList<String>(), f.state.arranging.problems)
            f.send(ShellIntent.ExitEdit)
            runCurrent()
        }
    }

    @Test
    fun anEditTapForACarThatHasGoneOrChangedLeavesThePageOpen() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val s = CarCompanionState().after(projecting)
        for (now in listOf(null, DisplayProfiles.COMPACT)) {
            if (now == null) f.disconnectCar() else f.connectCar(now)
            editFor(DisplayProfiles.WIDE_CAR).forEach { f.send(it) }
            runCurrent()
            assertFalse(f.state.editing)
            assertTrue(s.visible(f.state, phoneTalkOpen = false))
        }

        // The car display started editing between the page being drawn and the tap.
        f.connectCar(DisplayProfiles.WIDE_CAR)
        f.send(OnDisplay(DisplayProfiles.WIDE_CAR, ShellIntent.EnterEdit))
        editFor(DisplayProfiles.WIDE_CAR).forEach { f.send(it) }
        runCurrent()
        assertTrue(f.onCar.editingOn(onCar = true))
        assertTrue(s.visible(f.state, phoneTalkOpen = false))
    }

    @Test
    fun onlyWhatThePhoneOpenedStepsInFront() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        f.connectCar()
        val s = CarCompanionState().after(projecting)
        assertFalse(s.visible(f.state, phoneTalkOpen = true))

        f.send(OnDisplay(DisplayProfiles.WIDE_CAR, ShellIntent.OpenSheet(Sheet.Screens)))
        runCurrent()
        assertTrue("a sheet on the car display", s.visible(f.state, phoneTalkOpen = false))
        f.send(ShellIntent.OpenSheet(Sheet.Screens))
        runCurrent()
        assertFalse("a sheet on the phone", s.visible(f.state, phoneTalkOpen = false))
    }

    @Test
    fun switchingGoesThroughTheEditorAndDrivingLeavesAnEditOpen() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar()
        runCurrent()
        f.send(EditIntent.SaveAs("Daily"), EditIntent.AddWindow, ShellIntent.CloseSheet, EditIntent.SaveAs("Weekend"))
        runCurrent()
        val weekend = f.state.document!!.layout
        f.send(EditIntent.SwitchTo("Daily"))
        runCurrent()
        assertEquals("Daily", f.state.document!!.activeScreen)
        assertNotEquals(weekend, f.state.document!!.layout)

        val s = CarCompanionState().after(projecting)
        editFor(DisplayProfiles.WIDE_CAR).forEach { f.send(it) }
        runCurrent()
        assertFalse(s.visible(f.state, phoneTalkOpen = false))

        f.localMonitor.onLink(LinkEvent.LinkUp("s"))
        val source = SignalSource("car", trusted = true)
        f.localMonitor.onSample(
            SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE), source, f.vehicleClock.nowMs()),
        )
        runCurrent()
        assertTrue("Home still reports the drive", f.state.drive.restricted)
        assertTrue(f.state.editing)
        assertFalse(s.visible(f.state, phoneTalkOpen = false))
    }
}
