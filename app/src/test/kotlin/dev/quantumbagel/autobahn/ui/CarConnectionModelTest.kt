// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.ForegroundRefusal
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.usb.AccessoryFacts
import dev.quantumbagel.autobahn.car.usb.AccessoryFilter
import dev.quantumbagel.autobahn.car.usb.PreflightFacts
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.car.usb.UsbObservation
import dev.quantumbagel.autobahn.carlink.CarDefaultScreens
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarPreference
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarConnectionModelTest {
    private val car = AccessoryFacts(AccessoryFilter.MANUFACTURER, AccessoryFilter.MODELS.first(), "1.0")
    private val other = AccessoryFacts("Acme", "Charger", null)

    private fun facts(vararg listed: AccessoryFacts, permitted: Boolean? = null, supported: Boolean? = true) =
        PreflightFacts(supported, listed.toList(), permitted, emptyList())

    private fun ended(code: DiagnosisCode, vararg usb: UsbObservation, attempts: Int = 0): ProjectionState {
        val diagnosis = Diagnosis(code)
        return ProjectionState(
            phase = Phase.ENDED, link = LinkState.Ended(diagnosis, attempts = attempts), usb = usb.toList(),
            explanation = UsbExplainer.explain(diagnosis, usb.toList()),
        )
    }

    @Test
    fun theCableIsToldAsItIsAndConnectIsOfferedOnlyWhereItCanDoSomething() {
        val states = mapOf(
            Cable.of(facts(), used = false) to Cable.NONE,
            Cable.of(facts(other), used = false) to Cable.OTHER,
            Cable.of(facts(car, permitted = false), used = false) to Cable.ASKS,
            Cable.of(facts(other, car, permitted = true), used = false) to Cable.READY,
            Cable.of(facts(car, permitted = true), used = true) to Cable.USED,
            Cable.of(PreflightFacts(true, null, null, null), used = false) to Cable.UNREAD,
            Cable.of(facts(supported = false), used = false) to Cable.UNSUPPORTED,
        )
        states.forEach { (seen, expected) -> assertEquals(expected, seen) }
        assertEquals(listOf(Cable.UNREAD, Cable.ASKS, Cable.READY), Cable.entries.filter { it.connects })
        // A car that is in is never told to be plugged in.
        for (cable in listOf(Cable.ASKS, Cable.READY, Cable.USED)) assertTrue(cableStep(cable) != R.string.car_phase_idle_detail)
        // Access that is missing was never used up.
        assertEquals(Cable.ASKS, Cable.of(facts(car, permitted = null), used = true))
    }

    @Test
    fun aConnectionThatCarriedASessionNeedsAFreshPlugIn() {
        val opened = UsbObservation.OpenResult(opened = true)
        assertTrue(carriedASession(listOf(UsbObservation.AttachIntent(car, true), opened)))
        assertTrue(carriedASession(listOf(UsbObservation.OpenResult(opened = false, reuseRefused = true))))
        assertFalse("unplugged since", carriedASession(listOf(opened, UsbObservation.DetachBroadcast)))
        assertTrue("and opened again", carriedASession(listOf(opened, UsbObservation.DetachBroadcast, opened)))
        assertFalse("busy, so never used", carriedASession(listOf(UsbObservation.OpenResult(opened = false))))
        assertFalse(carriedASession(emptyList()))
    }

    @Test
    fun onlyALookThatFoundNothingIsToldAsNoCar() {
        val nothing = UsbObservation.Scan(emptyList(), null)
        assertTrue(foundNoCar(ended(DiagnosisCode.ACCESSORY_NOT_OFFERED, nothing)))
        assertFalse(foundNoCar(ended(DiagnosisCode.ACCESSORY_NOT_OFFERED, UsbObservation.Scan(listOf(car), true))))
        assertFalse(foundNoCar(ended(DiagnosisCode.ACCESSORY_NOT_OFFERED, nothing, UsbObservation.AttachThrottled)))
        assertFalse(foundNoCar(ended(DiagnosisCode.PERMISSION_DENIED, nothing)))
        // Android refusing to start has the same code and says its own reason.
        for (reason in ForegroundRefusal.entries) {
            val refused = ended(DiagnosisCode.ACCESSORY_NOT_OFFERED, nothing).copy(explanation = UsbExplainer.foregroundRefused(reason))
            assertFalse(reason.name, foundNoCar(refused))
        }
    }

    @Test
    fun aStopAnUnplugAndTheCarsGoodbyeAreNotFailures() {
        for (code in listOf(DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.DETACHED, DiagnosisCode.HEAD_UNIT_ENDED)) {
            assertTrue(code.name, endedAsExpected(ended(code)))
        }
        assertFalse("given up after a drop", endedAsExpected(ended(DiagnosisCode.DETACHED, attempts = 3)))
        assertFalse(endedAsExpected(ended(DiagnosisCode.IDENTITY_REJECTED)))
        val picture = OutputProblem(OutputProblem.Kind.START_FAILED, null, "")
        assertFalse(endedAsExpected(ended(DiagnosisCode.STOPPED_BY_USER).copy(outputProblem = picture)))
        val refused = UsbExplainer.foregroundRefused(ForegroundRefusal.FAILED)
        assertFalse("a refused start after it", endedAsExpected(ended(DiagnosisCode.STOPPED_BY_USER).copy(explanation = refused)))
        assertFalse(endedAsExpected(ProjectionState()))
    }

    @Test
    fun aDriveWithoutATouchIsNoFaultButTouchTheCarNeverTurnedOnIs() {
        fun showing(cause: Cause.What?) = ProjectionState(
            phase = Phase.PROJECTING,
            link = LinkState.Streaming(true, cause?.let { Diagnosis(DiagnosisCode.INPUT_NOT_WORKING, cause = Cause(it)) }),
        )
        assertTrue(touchIsOff(showing(Cause.What.INPUT_NOT_BOUND)))
        assertFalse(touchIsOff(showing(Cause.What.NO_TOUCH_YET)))
        assertFalse(touchIsOff(showing(null)))
    }

    @Test
    fun aRefusedUsbQuestionIsAskedAgainWithoutUnplugging() {
        val denied = DiagnosisCode.PERMISSION_DENIED.code
        assertEquals(R.string.car_usb_allow, ownStep(denied, noCar = false, cable = Cable.ASKS))
        assertNull("the car is gone", ownStep(denied, noCar = false, cable = Cable.NONE))
        assertEquals(R.string.car_usb_no_car_step, ownStep(DiagnosisCode.ACCESSORY_NOT_OFFERED.code, noCar = true, cable = Cable.NONE))
        val unconfirmed = DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED.code
        assertEquals(R.string.car_usb_used, ownStep(unconfirmed, noCar = false, cable = Cable.USED))
        assertNull("over wireless :car's own step stands", ownStep(unconfirmed, noCar = false, cable = null))
        assertNull(ownStep(DiagnosisCode.IDENTITY_REJECTED.code, noCar = false, cable = Cable.USED))
    }

    @Test
    fun aConnectedCarWithoutANameHasOneRow() {
        val display = DisplayProfile("Car display", 1744, 720, 240)
        val status = CarStatus(phase = CarLinkPhase.CONNECTED, profile = display)
        val key = checkNotNull(connectedKey(status))
        val rows = CarDefaultScreens.rows(mapOf(key to CarPreference(lastScreen = "Trip")), key, status.carName, listOf("Trip"))
        assertEquals(listOf(true), rows.map { it.connected })
        assertEquals("acme/roadster/2024", connectedKey(status.copy(carKey = "acme/roadster/2024")))
        assertNull("nothing known of it yet", connectedKey(status.copy(profile = null)))
        assertNull(connectedKey(status.copy(phase = CarLinkPhase.NONE)))
    }

    @Test
    fun wirelessIsOfferedWheneverNothingRunsAndTheCarDisplayIsOn() {
        // There is no certificate among what it asks for: a car is paired and forgotten without one.
        assertTrue(offersWireless(carOn = true, simulated = false, connecting = false))
        assertFalse(offersWireless(carOn = false, simulated = false, connecting = false))
        assertFalse(offersWireless(carOn = true, simulated = true, connecting = false))
        assertFalse(offersWireless(carOn = true, simulated = false, connecting = true))
    }

    @Test
    fun aWirelessCarsSettingsStayThroughItsOwnScreenAndAReconnect() {
        assertFalse("still the car before", describesThisCar(true, Phase.ENDED, CarLinkPhase.NONE))
        assertTrue(describesThisCar(true, Phase.PROJECTING, CarLinkPhase.CONNECTED))
        assertTrue(describesThisCar(true, Phase.WAITING_FOR_CAR_SCREEN, CarLinkPhase.CONNECTED))
        assertTrue(describesThisCar(true, Phase.RECONNECTING, CarLinkPhase.LOST))
        assertTrue("the car that was last connected by USB", describesThisCar(false, Phase.ENDED, CarLinkPhase.NONE))
    }

    @Test
    fun onlyAMistypedPasswordKeepsTheChosenFile() {
        assertTrue(keepsFile(ImportOutcome.Rejected(IdentityProblem.WrongPassphrase)))
        assertFalse(keepsFile(ImportOutcome.Rejected(IdentityProblem.KeyCertificateMismatch)))
        assertFalse(keepsFile(ImportOutcome.StorageFailed("IOException")))
        assertFalse("the file could not be read", keepsFile(null))
    }
}
