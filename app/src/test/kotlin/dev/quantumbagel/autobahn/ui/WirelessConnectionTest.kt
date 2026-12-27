// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.KnownCar
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.link.timeline.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WirelessConnectionTest {
    @Test
    fun choosingBetweenSameNamesDoesNotDependOnTheLastTwoOctetsBeingUnique() {
        val addresses = listOf("02:00:00:01:AB:CD", "02:00:00:02:AB:CD", "02:00:00:03:12:34")
        assertEquals(listOf("01:AB:CD", "02:AB:CD", "12:34"), addressSuffixes(addresses))
    }

    @Test
    fun aKnownCarShowsPartOfItsAddressOnlyWhenItsNameIsNotEnough() {
        val cars = listOf("02:00:00:01:AB:CD" to "Van", "02:00:00:02:AB:CD" to "Van", "02:00:00:03:12:34" to "Coupe")
            .map { (address, name) -> KnownCar(address, name, 0) }
        assertEquals(listOf("01:AB:CD", "02:AB:CD", null), cars.map { knownCarSuffix(it, cars) })
    }

    @Test
    fun aPairedDeviceShowsPartOfItsAddressOnlyBesideOneOfTheSameName() {
        val devices = listOf("Van" to "02:00:00:01:AB:CD", "Headset" to "02:00:00:03:12:34", "Van" to "02:00:00:02:AB:CD")
        assertEquals(listOf("01:AB:CD", null, "02:AB:CD"), nameSuffixes(devices))
        assertEquals(emptyList<String?>(), nameSuffixes(emptyList()))
    }

    @Test
    fun whatIsSaidAboutPermissionsIsWhatThatAndroidVersionAsksFor() {
        fun denied(sdk: Int) = wirelessDetail(WirelessStatus(WirelessStage.IDLE, problem = WirelessProblem.PERMISSION), Phase.IDLE, sdk)
        for (sdk in listOf(29, 32)) {
            assertEquals(R.string.car_wireless_asks_location, wirelessAsks(sdk))
            assertEquals(R.string.car_wireless_denied, denied(sdk))
        }
        for (sdk in listOf(33, 37)) {
            assertEquals(R.string.car_wireless_asks_nearby, wirelessAsks(sdk))
            assertEquals(R.string.car_wireless_denied_nearby, denied(sdk))
        }
    }

    @Test
    fun theCauseOverridesTheCurrentStepExceptForTimeoutWhichKeepsTheStepAdvice() {
        fun detail(problem: WirelessProblem) = wirelessDetail(
            WirelessStatus(WirelessStage.IDLE, WirelessStage.WIFI, problem), Phase.ENDED,
        )
        assertEquals(R.string.projection_refused, detail(WirelessProblem.START_REFUSED))
        assertEquals(R.string.car_wireless_denied, detail(WirelessProblem.PERMISSION))
        assertEquals(R.string.projection_radio_lost, detail(WirelessProblem.RADIO_LOST))
        assertEquals(R.string.projection_wifi_lost, detail(WirelessProblem.WIFI_LOST))
        assertEquals(R.string.car_wireless_wifi_failed, detail(WirelessProblem.TIMEOUT))
        assertEquals(R.string.wireless_bluetooth_off, detail(WirelessProblem.BLUETOOTH_OFF))
        assertEquals(R.string.wireless_wifi_off, detail(WirelessProblem.WIFI_OFF))
    }

    @Test
    fun whatAPersonCanSwitchOnHasAButtonAndNothingElseDoes() {
        val fixable = listOf(WirelessProblem.PERMISSION, WirelessProblem.BLUETOOTH_OFF, WirelessProblem.WIFI_OFF)
        assertEquals(fixable, WirelessProblem.entries.filter { WirelessFix.of(it) != null })
        assertEquals(3, fixable.map { WirelessFix.of(it)!!.label }.toSet().size)
        assertNull(WirelessFix.of(null))
    }

    @Test
    fun readinessDoesNotCountSetupTimeOrConfigurationAsAPicture() {
        val start = listOf(Mark.ATTACH to 100L, Mark.VERSION_REQUEST to 2000L, Mark.CODEC_CONFIG_ACKNOWLEDGED to 2050L)
        val picture = Mark.FIRST_FRAME_ACKNOWLEDGED to 2200L
        val input = Mark.INPUT_BOUND to 2300L
        assertNull(readyMillis(start + input))
        assertNull(readyMillis(start + picture))
        assertEquals(300L, readyMillis(start + picture + input))
        assertEquals(200L, readyMillis(start + (Mark.INPUT_BOUND to 2010L) + picture))
    }

    @Test
    fun aWirelessSessionIsNotYetAPicture() {
        val session = WirelessStatus(WirelessStage.SESSION)
        assertEquals(R.string.car_phase_connecting_detail, wirelessDetail(session, Phase.IDLE))
        assertEquals(R.string.car_phase_connecting_detail, wirelessDetail(session, Phase.ENDED))
        assertEquals(R.string.car_phase_car_screen_detail, wirelessDetail(session, Phase.WAITING_FOR_CAR_SCREEN))
        // Only now can the regular projection status say Connected and show its live hint.
        assertNull(wirelessDetail(session, Phase.PROJECTING))
        assertNull(wirelessDetail(session, Phase.STOPPING))
    }

    @Test
    fun aFailedStepIsNotShownAsProgressOrAsAnIdleUsbPrompt() {
        assertNull(wirelessDetail(WirelessStatus(WirelessStage.IDLE), Phase.IDLE))
        for ((step, failure) in listOf(
            WirelessStage.BLUETOOTH to R.string.car_wireless_bluetooth_failed,
            WirelessStage.NEGOTIATING to R.string.car_wireless_negotiating_failed,
            WirelessStage.WIFI to R.string.car_wireless_wifi_failed,
            WirelessStage.TCP to R.string.car_wireless_tcp_failed,
        )) {
            assertEquals(failure, wirelessDetail(WirelessStatus(WirelessStage.IDLE, step), Phase.ENDED))
        }
    }
}
