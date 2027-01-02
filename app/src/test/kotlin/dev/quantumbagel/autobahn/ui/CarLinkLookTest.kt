// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.VaultMetadata
import dev.quantumbagel.autobahn.car.service.ConnectionStep
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.wireless.KnownCar
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.timeline.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The line between phone and car must not say "connected" before the car shows our picture, whichever way it goes there. */
class CarLinkLookTest {
    private val live = LinkState.Streaming(videoFocused = true)

    @Test
    fun theLineIsWholeOnlyWhileTheCarShowsOurPicture() {
        val ways = listOf(null) + WirelessStage.entries.map { WirelessStatus(it) }
        for (phase in Phase.entries) for (way in ways) {
            val done = linkLook(ProjectionState(phase, live), way, certificate = true).done
            val shown = phase == Phase.PROJECTING && (way == null || way.stage == WirelessStage.IDLE || way.stage == WirelessStage.SESSION)
            assertEquals("$phase over ${way?.stage}", shown, done >= 1f)
        }
    }

    @Test
    fun itOnlyGoesForwardWhileAConnectionIsMade() {
        val wireless = (WirelessStage.entries - WirelessStage.IDLE).map { linkLook(ProjectionState(Phase.CONNECTING, live), WirelessStatus(it), true).done }
        assertTrue("$wireless", wireless.zipWithNext().all { (a, b) -> a <= b })
        assertEquals(0f, linkLook(ProjectionState(Phase.ENDED), null, true).done)
    }

    private fun ended(code: DiagnosisCode, stage: SessionStage?, vararg marks: Mark) =
        ProjectionState(Phase.ENDED, LinkState.Ended(Diagnosis(code, stage)), timeline = marks.map { it to 1L })

    @Test
    fun itStaysWhereItBrokeUntilTheNextTry() {
        val refused = ended(DiagnosisCode.IDENTITY_REJECTED, SessionStage.HANDSHAKE)
        assertEquals(LinkLook(0.5f, there = true, ConnectionStep.CERTIFICATE), linkLook(refused, null, certificate = true))
        assertEquals(ConnectionStep.PICTURE, linkLook(ended(DiagnosisCode.STOPPED_BY_USER, SessionStage.DISPLAY), null, true).broken)
        assertEquals("a wireless setup never got as far as the car", LinkLook(0f, there = true, ConnectionStep.CABLE),
            linkLook(refused, WirelessStatus(WirelessStage.IDLE, WirelessStage.WIFI), certificate = true))
        assertNull(linkLook(ProjectionState(Phase.CONNECTING, live), null, true).broken)
        for (over in listOf(DiagnosisCode.STOPPED_BY_USER, DiagnosisCode.DETACHED, DiagnosisCode.HEAD_UNIT_ENDED)) {
            val worked = ended(over, SessionStage.STREAMING, Mark.DISPLAY_READY, Mark.FIRST_FRAME_ACKNOWLEDGED)
            assertEquals("$over", LinkLook(0f, there = true), linkLook(worked, null, certificate = true))
        }
    }

    @Test
    fun aBlackScreenIsNotAWholeLine() {
        val black = ProjectionState(Phase.PROJECTING, live, timeline = listOf(Mark.DISPLAY_READY to 1L))
        assertTrue(linkLook(black, null, true).done < 1f)
        assertEquals(1f, linkLook(black.copy(timeline = black.timeline + (Mark.FIRST_FRAME_ACKNOWLEDGED to 2L)), null, true).done)
    }

    /** Try again is offered only where it can lead somewhere: a cable that carried a session has to be plugged in anew. */
    @Test
    fun whatToPressFollowsFromTheStep() {
        fun ways(step: ConnectionStep?, cable: Cable, refused: Boolean = false) =
            waysOn(step, refused, certificate = true, cable, retry = cable.connects, wireless = false, noCar = false)
        assertEquals(Ways(Way.CONNECT), ways(null, Cable.READY))
        assertEquals(Ways(Way.CERTIFICATE, Way.REPORT), ways(ConnectionStep.CERTIFICATE, Cable.USED, refused = true))
        assertEquals(Ways(Way.REPORT), ways(ConnectionStep.CERTIFICATE, Cable.USED))
        assertEquals(Ways(Way.REPORT, Way.TRY_AGAIN), ways(ConnectionStep.PICTURE, Cable.READY))
        assertEquals(Ways(Way.TRY_AGAIN, Way.REPORT), ways(ConnectionStep.CABLE, Cable.ASKS))
    }

    @Test
    fun theCompanionKeepsUsbHelpAndOnlyAsksToReplaceTheCertificateThatWasRefused() {
        fun saved(at: Long) = IdentityStatus.Ready(
            VaultMetadata(
                "Test", "Test", "01", Instant.EPOCH, Instant.ofEpochSecond(86400), "test", "RSA", 2048, 1,
                selfSigned = true, format = "PEM", importedAt = Instant.ofEpochMilli(at), madeHere = true,
            ), daysUntilExpiry = 1, expiringSoon = false,
        )
        val first = saved(100)
        val replacement = saved(200)
        val idle = ProjectionState()
        val refused = ended(DiagnosisCode.IDENTITY_REJECTED, SessionStage.HANDSHAKE).copy(certificateImportedAtMs = 100)
        val wireless = WirelessStatus(WirelessStage.IDLE, WirelessStage.SESSION)
        assertEquals(R.string.companion_certificate, companionCarAction(certificateUse(idle, null, IdentityStatus.None)))
        assertEquals(R.string.car_usb_help, companionCarAction(certificateUse(idle, null, first)))
        assertEquals(R.string.car_try_certificate, companionCarAction(certificateUse(refused, null, first)))
        assertEquals(R.string.car_try_certificate, companionCarAction(certificateUse(refused, wireless, first)))
        assertEquals(R.string.car_usb_help, companionCarAction(certificateUse(refused, wireless, replacement)))
        assertNull(linkLook(refused, wireless, replacement).broken)

        val encryption = Diagnosis(DiagnosisCode.IDENTITY_REJECTED, cause = Cause(Cause.What.TLS_FAILED_HERE))
        assertEquals(CertificateUse.SAVED, certificateUse(refused.copy(link = LinkState.Ended(encryption)), null, first))
        assertEquals(CertificateUse.SAVED, certificateUse(refused, wireless.copy(failure = WirelessStage.WIFI), first))
        val connected = ProjectionState(Phase.PROJECTING, live, certificateImportedAtMs = 100)
        assertEquals(CertificateUse.ACCEPTED, certificateUse(connected, null, first))
        assertEquals(CertificateUse.SAVED, certificateUse(connected, null, replacement))
    }

    @Test
    fun losingInternetDuringWirelessProjectionDoesNotMeanTheCarDisconnected() {
        fun words(online: Boolean?) = companionWords(
            CompanionLink.CONNECTED, Phase.PROJECTING, CompanionTransport.WIRELESS, WirelessStatus(WirelessStage.SESSION), online = online,
        )
        assertEquals(CompanionWords(R.string.car_companion_wireless, R.string.car_wireless_offline), words(false))
        assertNull(words(true).step)
        assertNull(words(null).step)
    }

    @Test
    fun anUnpairedCarCanBeRetriedOrReplacedFromTheCurrentBonds() {
        val saved = WirelessPicker.Known(KnownCar("old", "Car", 1))
        val missing = WirelessPicker.Problem(R.string.known_car_unpaired, saved, WirelessFix.BLUETOOTH)
        assertSame(saved, missing.next)
        assertNotNull("choosing another car reloads the bonds", missing.another)
        assertNull(WirelessPicker.Problem(R.string.car_wireless_unavailable, checkNotNull(missing.another)).another)
    }
}
