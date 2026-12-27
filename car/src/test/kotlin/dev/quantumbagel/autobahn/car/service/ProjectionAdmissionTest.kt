// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionAdmissionTest {
    @Test fun destructionClearsAStaleLiveSnapshotButDoesNotRewriteAnEarlierFailure() {
        val live = ProjectionState(
            link = LinkState.Streaming(true), phase = Phase.PROJECTING,
            microphoneOpen = true, replyPlaying = true, waitingForCarScreen = true,
        )
        val closed = live.afterHostClose(SurfaceStatus())
        assertFalse(closed.link.isLive || closed.microphoneOpen || closed.replyPlaying || closed.waitingForCarScreen)
        assertEquals(Phase.ENDED, closed.phase)
        val failed = closed.copy(link = LinkState.Ended(Diagnosis(DiagnosisCode.IDENTITY_REJECTED)))
        assertEquals(failed, failed.afterHostClose(SurfaceStatus()))
    }

    private fun attach(state: LinkState?, reserved: Boolean = false, claimed: Boolean = false, stopping: Boolean = false) =
        usbStart(true, reserved, state, claimed, stopping)

    private fun scan(state: LinkState?, reserved: Boolean = false) = usbStart(false, reserved, state, true, false)

    private val drop = Diagnosis(DiagnosisCode.TRANSPORT_FAILURE)

    @Test fun aCableDuringWirelessIsKeptForTheOfferAndNeverTakesOver() {
        for (state in listOf(null, LinkState.Opening(), LinkState.Streaming(true), LinkState.Reconnecting(1, 1_000, drop))) {
            assertEquals(UsbStart.KEEP, attach(state, reserved = true))
            assertEquals(UsbStart.IGNORE, scan(state, reserved = true))
        }
        assertEquals("previous owner released", UsbStart.BEGIN, attach(null, claimed = true, stopping = true))
        assertEquals(UsbStart.BEGIN, scan(null))
    }

    @Test fun scanCanReceiveOneAttachButCannotReplaceThePermissionOrSessionOwner() {
        for (state in listOf(LinkState.Idle, LinkState.WaitingForAccessory)) {
            assertEquals(UsbStart.BEGIN, attach(state))
            assertEquals(UsbStart.IGNORE, scan(state))
            assertEquals(UsbStart.KEEP, attach(state, claimed = true))
        }
        for (state in listOf(LinkState.WaitingForPermission, LinkState.Opening(), LinkState.Streaming(true))) {
            assertEquals(UsbStart.KEEP, attach(state, claimed = true))
            assertEquals(UsbStart.IGNORE, scan(state))
        }
    }

    @Test fun anAttachDuringTeardownIsKeptAndOneDuringAReconnectIsTakenAtOnce() {
        assertEquals(UsbStart.KEEP, attach(LinkState.Stopping(), claimed = true, stopping = true))
        assertEquals(UsbStart.KEEP, attach(LinkState.Ended(drop), claimed = true))
        assertEquals(UsbStart.REJOIN, attach(LinkState.Reconnecting(1, 1_000, drop), claimed = true))
        assertEquals("Stop was pressed", UsbStart.KEEP, attach(LinkState.Reconnecting(1, 1_000, drop), claimed = true, stopping = true))
    }

    @Test fun aGoodbyeOrAPictureThisPhoneCannotMakeIsNotFollowedByTheSameConnectionAgain() {
        for (code in DiagnosisCode.entries) {
            val end = LinkState.Ended(Diagnosis(code))
            assertEquals(code.name, code != DiagnosisCode.HEAD_UNIT_ENDED, attachIsNewerThan(end, pictureFailed = false))
            assertFalse(attachIsNewerThan(end, pictureFailed = true))
        }
    }

    @Test fun reconnectingIsOnePhaseFromTheDropToThePicture() {
        val states = listOf(
            LinkState.Reconnecting(1, 1_000, drop), LinkState.Opening(1, drop),
            LinkState.Connecting(dev.quantumbagel.autobahn.link.state.SessionStage.AUTH, 1, drop),
        )
        for (s in states) assertEquals(Phase.RECONNECTING, phaseOf(s, awaitingCarScreen = false))
        assertEquals(Phase.PROJECTING, phaseOf(LinkState.Streaming(true, attempt = 1), false))
        assertEquals(Phase.OPENING, phaseOf(LinkState.Opening(), false))
    }

    @Test fun givingUpSaysWhatDroppedAndWhatToDoOnTheRightTransport() {
        val usb = { d: Diagnosis -> dev.quantumbagel.autobahn.car.usb.UsbExplainer.explain(d, emptyList()) }
        for (code in listOf(DiagnosisCode.DETACHED, DiagnosisCode.HEAD_UNIT_SILENT)) {
            for (wireless in listOf(false, true)) {
                val e = explainEnd(LinkState.Ended(Diagnosis(code), attempts = 3), null, wireless, selfMade = false, usb)
                assertEquals(code.code to "Connection lost", e.code to e.title)
                assertTrue(e.sentence, e.sentence.startsWith(code.sentence(null)) && "Reconnecting didn't work." in e.sentence)
                assertEquals(!wireless, e.actions.any { "nplug" in it })
            }
        }
        assertEquals("Disconnected", explainEnd(LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED)), null, true, selfMade = false, usb).title)
    }

    @Test fun aRefusalIsWordedForTheCertificateThatWasRefused() {
        val usb = { d: Diagnosis -> dev.quantumbagel.autobahn.car.usb.UsbExplainer.explain(d, emptyList()) }
        val refused = LinkState.Ended(Diagnosis(DiagnosisCode.IDENTITY_REJECTED))
        for (wireless in listOf(false, true)) {
            val own = explainEnd(refused, null, wireless, selfMade = true, usb)
            val imported = explainEnd(refused, null, wireless, selfMade = false, usb)
            assertEquals(imported.code, own.code)
            assertTrue("made on this phone" in own.sentence && "made on this phone" !in imported.sentence)
            assertEquals("another failure is not blamed on it", "Your car didn't start",
                explainEnd(LinkState.Ended(Diagnosis(DiagnosisCode.NO_VERSION_REQUEST)), null, wireless, selfMade = true, usb).title)
        }
    }
}
