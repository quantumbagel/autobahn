// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.Reached
import dev.quantumbagel.autobahn.car.history.Transport
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionHistoryViewTest {
    private fun record(code: DiagnosisCode?, problem: WirelessProblem? = null, step: WirelessStage = WirelessStage.WIFI) =
        ConnectionRecord(0, Transport.WIRELESS, Reached.WIFI, 1, code = code, wirelessProblem = problem, setup = listOf(step to 0L))

    @Test
    fun aSetupIsToldAsItsStepOrItsProblemAndASessionByItsCode() {
        assertEquals(R.string.car_wireless_wifi_failed, setupOutcome(record(null)))
        assertEquals(R.string.car_wireless_tcp_failed, setupOutcome(record(null, WirelessProblem.TIMEOUT, WirelessStage.TCP)))
        assertEquals(R.string.wireless_wifi_off, setupOutcome(record(null, WirelessProblem.WIFI_OFF)))
        assertEquals("the network went away under a session", R.string.projection_wifi_lost,
            setupOutcome(record(DiagnosisCode.TRANSPORT_FAILURE, WirelessProblem.WIFI_LOST)))
        assertNull(setupOutcome(record(DiagnosisCode.HEAD_UNIT_SILENT)))
    }

    @Test
    fun durationsReadAsOneNumber() {
        assertEquals(R.string.age_seconds to 0, lasted(400))
        assertEquals(R.string.age_seconds to 119, lasted(119_999))
        assertEquals(R.string.age_minutes to 2, lasted(120_000))
        assertEquals(R.string.age_minutes to 119, lasted(7_199_000))
        assertEquals(R.string.age_hours to 3, lasted(3 * 3_600_000L))
    }
}
