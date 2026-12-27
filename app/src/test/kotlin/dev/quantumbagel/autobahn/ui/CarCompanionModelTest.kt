// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.usb.Explanation
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarCompanionModelTest {
    private val solver = LayoutSolver()
    private val doc = StarterLayouts.document(StarterLayout.MEDIA_VEHICLE)
    private val idle = WirelessStatus(WirelessStage.IDLE)

    private fun actions(
        link: CompanionLink,
        hasLayout: Boolean = true,
        carMode: Boolean = true,
        stoppable: Boolean = true,
    ) = companionActions(link, hasLayout, carMode, stoppable)

    @Test
    fun stopIsThereFromTheFirstStepOfAConnectionToTheLast() {
        for (phase in Phase.entries) {
            val live = phase != Phase.IDLE && phase != Phase.ENDED
            assertEquals("$phase", live, CompanionAction.STOP in actions(companionLink(phase, wirelessActive = false)))
            // Wireless setup owns the connection before the projection has a live link.
            assertTrue("$phase", CompanionAction.STOP in actions(companionLink(phase, wirelessActive = true)))
        }
    }

    @Test
    fun actionsFollowWhatTheSessionCanDo() {
        val layout = setOf(CompanionAction.SWITCH_LAYOUT, CompanionAction.EDIT_LAYOUT)
        val stop = CompanionAction.STOP
        assertEquals(layout + stop, actions(CompanionLink.CONNECTED))
        assertEquals(setOf(stop), actions(CompanionLink.CONNECTED, hasLayout = false))
        assertEquals(layout + stop, actions(CompanionLink.WAITING))
        assertEquals(setOf(stop), actions(CompanionLink.RECONNECTING))
        assertEquals(setOf(CompanionAction.FIND_CAR), actions(CompanionLink.NONE))
        assertEquals(emptySet<CompanionAction>(), actions(CompanionLink.NONE, carMode = false))
        // A simulated session without a way to end it gets no dead Stop.
        assertFalse(stop in actions(CompanionLink.CONNECTED, stoppable = false))
    }

    @Test
    fun statusNamesTheRealTransportAndStep() {
        fun status(phase: Phase, transport: CompanionTransport = CompanionTransport.USB) =
            companionStatus(companionLink(phase, transport == CompanionTransport.WIRELESS), phase, transport)
        assertEquals(R.string.car_companion_usb, status(Phase.PROJECTING))
        assertEquals(R.string.car_companion_wireless, status(Phase.PROJECTING, CompanionTransport.WIRELESS))
        assertEquals(R.string.car_companion_simulated, status(Phase.PROJECTING, CompanionTransport.SIMULATED))
        assertEquals(R.string.car_phase_permission, status(Phase.ASKING_PERMISSION))
        assertEquals(R.string.car_phase_connecting, status(Phase.IDLE, CompanionTransport.WIRELESS))
        assertEquals(R.string.car_phase_reconnecting, status(Phase.RECONNECTING))

        val bluetooth = WirelessStatus(WirelessStage.BLUETOOTH)
        assertEquals(R.string.car_wireless_bluetooth, companionDetail(CompanionLink.CONNECTING, Phase.IDLE, bluetooth))
        assertEquals(
            R.string.projection_usb_wait,
            companionDetail(CompanionLink.CONNECTING, Phase.ASKING_PERMISSION, idle),
        )
        assertNull(companionDetail(CompanionLink.CONNECTED, Phase.PROJECTING, idle))
    }

    @Test
    fun aFailureKeepsItsReasonAndFixesButAPlainStopDoesNotReadAsOne() {
        fun ended(code: DiagnosisCode, attempts: Int = 0) = companionSession(
            ProjectionState(
                phase = Phase.ENDED,
                link = LinkState.Ended(Diagnosis(code), attempts = attempts),
                explanation = Explanation(code.code, "Title", "What happened.", listOf("What to do.")),
            ),
        )
        for (code in listOf(DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.DETACHED)) {
            assertNull("$code", ended(code).reason)
            assertEquals("$code", emptyList<String>(), ended(code).fixes)
        }
        assertEquals("What happened.", ended(DiagnosisCode.DETACHED, attempts = 3).reason)
        val failed = ended(DiagnosisCode.IDENTITY_REJECTED)
        assertEquals("What happened.", failed.reason)
        assertEquals(listOf("What to do."), failed.fixes)
    }

    @Test
    fun thePageSaysEachStateOnceAndAStepOnlyWhereThereIsOneToTake() {
        fun words(phase: Phase, wireless: WirelessStatus = idle): CompanionWords {
            val transport = if (wireless.active) CompanionTransport.WIRELESS else CompanionTransport.USB
            return companionWords(companionLink(phase, wireless.active), phase, transport, wireless)
        }
        assertEquals(CompanionWords(R.string.car_companion_usb), words(Phase.PROJECTING))
        assertEquals(CompanionWords(R.string.car_phase_waiting), words(Phase.WAITING_FOR_CAR))
        assertEquals(CompanionWords(R.string.car_phase_car_screen_detail), words(Phase.WAITING_FOR_CAR_SCREEN))
        assertEquals(CompanionWords(R.string.car_phase_stopping), words(Phase.STOPPING))
        assertEquals(CompanionWords(R.string.car_companion_none), words(Phase.ENDED))
        assertEquals(
            CompanionWords(R.string.car_companion_allow, R.string.car_companion_allow_wait), words(Phase.ASKING_PERMISSION),
        )
        assertEquals(CompanionWords(R.string.car_wireless_bluetooth), words(Phase.IDLE, WirelessStatus(WirelessStage.BLUETOOTH)))
        assertEquals(
            "Android may ask for the car's Wi-Fi",
            CompanionWords(R.string.car_phase_connecting, R.string.car_wireless_wifi), words(Phase.IDLE, WirelessStatus(WirelessStage.WIFI)),
        )
        assertEquals(CompanionWords(R.string.car_phase_connecting), words(Phase.CONNECTING, WirelessStatus(WirelessStage.SESSION)))
        assertEquals(CompanionWords(R.string.car_companion_wireless), words(Phase.PROJECTING, WirelessStatus(WirelessStage.SESSION)))
    }

    @Test
    fun aDriveWithoutATouchIsNoNewsButTouchThatIsOffIs() {
        fun showing(cause: Cause.What) = companionSession(
            ProjectionState(
                phase = Phase.PROJECTING,
                link = LinkState.Streaming(true, Diagnosis(DiagnosisCode.INPUT_NOT_WORKING, cause = Cause(cause))),
            ),
        )
        assertNull(showing(Cause.What.NO_TOUCH_YET).reason)
        assertFalse(showing(Cause.What.NO_TOUCH_YET).touchOff)
        assertNotNull(showing(Cause.What.INPUT_NOT_BOUND).reason)
        assertTrue(showing(Cause.What.INPUT_NOT_BOUND).touchOff)
    }

    @Test
    fun onlyAnEndWithAReasonKeepsThePage() {
        fun ended(code: DiagnosisCode, attempts: Int = 0) = ProjectionState(
            phase = Phase.ENDED,
            link = LinkState.Ended(Diagnosis(code), attempts = attempts),
            explanation = Explanation(code.code, "Title", "What happened.", listOf("What to do.")),
        )
        for (code in listOf(DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.DETACHED, DiagnosisCode.HEAD_UNIT_ENDED)) {
            assertFalse(code.name, companionStays(ended(code), idle))
        }
        assertFalse("another source took over", companionStays(ProjectionState(), idle))
        assertTrue(companionStays(ended(DiagnosisCode.IDENTITY_REJECTED), idle))
        assertTrue("given up after a drop", companionStays(ended(DiagnosisCode.DETACHED, attempts = 3), idle))
        assertTrue(companionStays(ended(DiagnosisCode.DETACHED), WirelessStatus(WirelessStage.IDLE, WirelessStage.SESSION)))
    }

    @Test
    fun previewsHaveTheWindowAreaOfTheRealCarDisplay() {
        val odd = DisplayProfile("Car", 1280, 720, 200)
        for (profile in DisplayProfiles.ALL + odd) {
            val solved = solver.solve(doc, profile)
            val g = solved.geometry()!!
            assertEquals(solved.contentDp.width / solved.contentDp.height, g.ratio.toDouble(), 1e-4)
            assertEquals(solved.panes.size, g.windows.size)
            g.windows.forEachIndexed { i, w ->
                val b = solved.panes[i].boundsDp
                assertEquals(b.width / b.height, (w.width * g.ratio / w.height).toDouble(), 1e-3)
                assertTrue("$w", w.x >= 0f && w.y >= 0f && w.x + w.width <= 1.0001f && w.y + w.height <= 1.0001f)
            }
        }
        val ratios = listOf(DisplayProfiles.WIDE_CAR, odd).map { solver.solve(doc, it).geometry()!!.ratio }
        assertEquals(2, ratios.distinct().size)
    }

    @Test
    fun aPreviewCannotSayWhichAppIsInAWindow() {
        val pane = doc.layout.panes.first().id
        val app = PaneContent.App("com.example.secret", HostingMode.EMBEDDED, "Secret")
        val layout = doc.layout.withContent(pane, app)
        val g = solver.solve(doc.copy(layout = layout), DisplayProfiles.WIDE_CAR).geometry()!!
        assertFalse(g.toString().contains("secret", ignoreCase = true))
        assertEquals(1, g.windows.count { it.tile == null && !it.empty })

        val full = solver.solve(doc.copy(layout = layout, fullscreen = pane), DisplayProfiles.WIDE_CAR).geometry()!!
        assertEquals(WindowShape(0f, 0f, 1f, 1f, tile = null, empty = false), full.windows.single())
    }

    @Test
    fun choicesKeepTheirSavedOrderAndShowTheLiveLayoutOnce() {
        val pair = StarterLayouts.layout(StarterLayout.TWO_APPS)
        val one = StarterLayouts.layout(StarterLayout.ONE_APP)
        val saved = listOf(NamedScreen("Daily", pair), NamedScreen("Weekend", one))
        val weekend = companionLayouts(doc.copy(activeScreen = "weekend"), saved)
        assertEquals(listOf("Daily", "Weekend"), weekend.map { it.name })
        assertEquals(listOf(false, true), weekend.map { it.current })
        assertEquals(doc.layout, weekend[1].layout)

        val unsaved = companionLayouts(doc.copy(activeScreen = null), saved)
        assertEquals(listOf(null, "Daily", "Weekend"), unsaved.map { it.name })
        assertEquals(listOf(true, false, false), unsaved.map { it.current })
    }
}
