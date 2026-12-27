// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import dev.quantumbagel.autobahn.theme.Appearance
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ControlCenterModelTest {
    private val idle = WirelessStatus(WirelessStage.IDLE)

    @Test
    fun thePanelOpensInTheCornerNearestTheStatusTarget() {
        val document = StarterLayouts.document(StarterLayout.MEDIA_VEHICLE)
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            val railed = document.copy(rail = document.rail.copy(dock = dock, autoDock = false))
            val solved = LayoutSolver().solve(railed, profile)
            val status = solved.rail.clockDp
            val area = solved.contentDp
            fun distance(x: Int, y: Int) = hypot(
                area.x + x * area.width - (status.x + status.width / 2),
                area.y + y * area.height - (status.y + status.height / 2),
            )
            val corners = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)
            val nearest = corners.minBy { (x, y) -> distance(x, y) }
            for (direction in LayoutDirection.entries) {
                val at = controlCenterAnchor(dock).align(IntSize.Zero, IntSize(1, 1), direction)
                assertEquals("$dock on ${profile.name} in $direction", nearest, at.x to at.y)
            }
        }
    }

    @Test
    fun aBarsStatusStaysOnTheLeftInRightToLeftLanguages() {
        for (dock in listOf(DockPosition.TOP, DockPosition.BOTTOM)) {
            assertEquals(0, controlCenterAnchor(dock).align(IntSize.Zero, IntSize(1, 1), LayoutDirection.Rtl).x)
        }
    }

    @Test
    fun bannersNeverReadAsOnWithoutTheSwitchAndAndroidsGrant() {
        for (paused in listOf(true, false)) {
            assertEquals(
                R.string.control_center_banners_off,
                bannersState(bannerAvailability(enabled = false, granted = true), paused),
            )
            assertEquals(
                R.string.control_center_banners_access,
                bannersState(bannerAvailability(enabled = true, granted = false), paused),
            )
        }
        val ready = bannerAvailability(enabled = true, granted = true)
        assertEquals(R.string.control_center_on, bannersState(ready, paused = false))
        assertEquals(R.string.control_center_paused, bannersState(ready, paused = true))
    }

    @Test
    fun nightSaysWhatIsDrawn() {
        assertEquals(R.string.control_center_on, nightState(Appearance.NIGHT))
        assertEquals(R.string.control_center_off, nightState(Appearance.DAY))
        assertEquals(R.string.control_center_high_contrast, nightState(Appearance.HIGH_CONTRAST))
        assertEquals(R.string.control_center_on_for_now, nightState(Appearance.NIGHT, forNow = true))
        assertEquals(R.string.control_center_off_for_now, nightState(Appearance.DAY, forNow = true))
        assertEquals(R.string.control_center_high_contrast, nightState(Appearance.HIGH_CONTRAST, forNow = true))
    }

    @Test
    fun theMicrophoneIsTheOneThatIsReallyOpen() {
        assertNull(openMicrophone(carOpen = false, talkListening = false, TalkMicrophone.CAR))
        assertEquals(TalkMicrophone.PHONE, openMicrophone(carOpen = false, talkListening = true, TalkMicrophone.PHONE))
        assertEquals(TalkMicrophone.CAR, openMicrophone(carOpen = false, talkListening = true, TalkMicrophone.CAR))
        // The session's own report wins: an open car microphone is never called the phone's, or off.
        assertEquals(TalkMicrophone.CAR, openMicrophone(carOpen = true, talkListening = false, TalkMicrophone.PHONE))
        assertEquals(R.string.control_center_microphone_off, microphoneState(null))
        assertEquals(R.string.control_center_microphone_car, microphoneState(TalkMicrophone.CAR))
        assertEquals(R.string.control_center_microphone_phone, microphoneState(TalkMicrophone.PHONE))
    }

    @Test
    fun theConnectionExplainsItsStepAndAfterwardsWhyItFailed() {
        fun detail(link: CompanionLink, phase: Phase, wireless: WirelessStatus = idle, reason: String? = null) =
            connectionDetail(link, phase, wireless, reason)

        assertEquals(R.string.projection_usb_wait, detail(CompanionLink.CONNECTING, Phase.ASKING_PERMISSION))
        assertEquals(R.string.car_phase_stopping_detail, detail(CompanionLink.STOPPING, Phase.STOPPING))
        assertNull("the status line says Connecting", detail(CompanionLink.CONNECTING, Phase.CONNECTING))
        // Null leaves the session's own reason, or nothing after a plain Stop.
        assertNull(detail(CompanionLink.CONNECTED, Phase.PROJECTING))
        assertNull(detail(CompanionLink.NONE, Phase.ENDED))

        val lost = WirelessStatus(WirelessStage.IDLE, WirelessStage.BLUETOOTH, WirelessProblem.RADIO_LOST)
        assertEquals(R.string.projection_radio_lost, detail(CompanionLink.NONE, Phase.IDLE, lost, "Ended."))
        val session = WirelessStatus(WirelessStage.IDLE, WirelessStage.SESSION)
        assertNull("the session knows better", detail(CompanionLink.NONE, Phase.ENDED, session, "Ended."))
        assertEquals(R.string.car_wireless_session_failed, detail(CompanionLink.NONE, Phase.ENDED, session))
    }
}
