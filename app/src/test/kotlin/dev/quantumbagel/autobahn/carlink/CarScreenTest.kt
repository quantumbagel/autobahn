// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.car.identity.UnreadableReason
import dev.quantumbagel.autobahn.car.identity.VaultMetadata
import dev.quantumbagel.autobahn.car.input.TalkEvent
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.usb.Explanation
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Rect
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.link.session.VideoFormat
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class CarScreenTest {
    private val car = DisplayProfiles.WIDE_CAR

    @Test
    fun keysFromTheCarMapToTheRailsIntentsOnTheCarsDisplay() {
        assertEquals(OnDisplay(car, SurfaceIntent.RailTapped(RailItem.Home)), CarKeyIntents.home(car))
        assertEquals(OnDisplay(car, ShellIntent.Back), CarKeyIntents.back(car))
        // Talk acts on the press (a car may never send the release), and a release that does come acts no second time.
        assertEquals(
            OnDisplay(car, SurfaceIntent.RailTapped(RailItem.Talk)),
            CarKeyIntents.talk(car, TalkEvent.Pressed)
        )
        assertNull(CarKeyIntents.talk(car, TalkEvent.Released(120, longPress = false)))
        assertNull(CarKeyIntents.talk(car, TalkEvent.Released(1_600, longPress = true)))
    }

    @Test
    fun theCarProfileIsThePictureAtTheHeadUnitsDensity() {
        val placement = placementOf(1744, 720, 88, 180)
        val format = VideoFormat(0, Size(1920, 1080), 30, 176, 360, 240, placement, Size(1920, 1080))
        val p = CarProfiles.from(format)
        assertEquals(1744, p.widthPx)
        assertEquals(720, p.heightPx)
        assertEquals(240, p.densityDpi)
        assertEquals(car.widthDp, p.widthDp, 0.001)
        assertEquals("picture:1744x720@240", CarProfiles.preferenceKey(p))
        assertEquals(160, CarProfiles.from(format.copy(densityDpi = 0)).densityDpi)
    }

    @Test
    fun theDiagnosisIsCarsExplanationOrTheLiveHint() {
        val ended = ProjectionState(
            link = LinkState.Ended(Diagnosis(DiagnosisCode.IDENTITY_REJECTED)),
            explanation = Explanation(
                "L05",
                "Identity refused",
                "The car refused Autobahn's projection identity.",
                listOf("Check it.")
            ),
        )
        assertEquals(
            DiagnosisLine(
                "L05",
                "Identity refused",
                "The car refused Autobahn's projection identity.",
                listOf("Check it.")
            ),
            CarScreenPresenter.diagnosis(ended),
        )
        val hint = ProjectionState(link = LinkState.Streaming(true, Diagnosis(DiagnosisCode.INPUT_NOT_WORKING)))
        assertEquals("L11", CarScreenPresenter.diagnosis(hint)!!.code)
        assertNull(CarScreenPresenter.diagnosis(ProjectionState(link = LinkState.Streaming(true))))
        assertNull(CarScreenPresenter.diagnosis(ProjectionState()))
    }

    @Test
    fun theStatusIsOneHeadlineWithOneActionAndAReasonOnlyWhenSomethingExplainsIt() {
        val idle = CarScreenPresenter.status(ProjectionState())
        assertEquals(CarStatusView(CarHeadline.NOT_CONNECTED, null, emptyList(), CarAction.FIND), idle)

        val projecting = ProjectionState(phase = Phase.PROJECTING, link = LinkState.Streaming(true))
        assertEquals(CarHeadline.CONNECTED, CarScreenPresenter.status(projecting).headline)
        assertEquals(CarAction.DISCONNECT, CarScreenPresenter.status(projecting).action)
        assertNull(CarScreenPresenter.status(projecting).reason)

        val hinted = projecting.copy(link = LinkState.Streaming(true, Diagnosis(DiagnosisCode.INPUT_NOT_WORKING)))
        assertEquals(DiagnosisCode.INPUT_NOT_WORKING.sentence(null), CarScreenPresenter.status(hinted).reason)

        // The reason a reconnect happened is for the details; the status says only that it reconnects.
        val reconnecting = ProjectionState(
            phase = Phase.RECONNECTING,
            link = LinkState.Reconnecting(1, 1_000, Diagnosis(DiagnosisCode.HEAD_UNIT_SILENT)),
        )
        assertEquals(CarStatusView(CarHeadline.RECONNECTING, null, emptyList(), CarAction.DISCONNECT),
            CarScreenPresenter.status(reconnecting))

        val back = projecting.copy(link = LinkState.Streaming(true, attempt = 1))
        assertEquals(CarStatusView(CarHeadline.CONNECTED, null, emptyList(), CarAction.DISCONNECT, reconnected = true),
            CarScreenPresenter.status(back))

        val rejected = ProjectionState(
            phase = Phase.ENDED,
            link = LinkState.Ended(Diagnosis(DiagnosisCode.IDENTITY_REJECTED)),
            explanation = Explanation("L05", "Certificate rejected", "Your car rejected the certificate.", listOf("Check it.")),
        )
        assertEquals(
            CarStatusView(CarHeadline.DISCONNECTED, "Your car rejected the certificate.", listOf("Check it."), CarAction.FIND),
            CarScreenPresenter.status(rejected),
        )
        // Android refused to start the connection: no session, so the state stays "not connected", with the reason.
        val refused = ProjectionState(explanation = Explanation("L01", "Refused", "Android refused.", listOf("Plug in.")))
        assertEquals(
            CarStatusView(CarHeadline.NOT_CONNECTED, "Android refused.", listOf("Plug in."), CarAction.FIND),
            CarScreenPresenter.status(refused),
        )
        val waiting = ProjectionState(phase = Phase.WAITING_FOR_CAR, link = LinkState.WaitingForAccessory)
        assertEquals(CarStatusView(CarHeadline.LOOKING, null, emptyList(), CarAction.DISCONNECT),
            CarScreenPresenter.status(waiting))
    }

    @Test
    fun identityStatusShowsOnlyPublicFactsInPlainWords() {
        val meta = VaultMetadata(
            "CN=Example Head Unit Client", "CN=Example CA", "01", Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2027-01-01T00:00:00Z"), "AB:CD", "RSA", 2048, 2, false, "PKCS#12", Instant.EPOCH,
        )
        val ready =
            CarScreenPresenter.identity(IdentityStatus.Ready(meta, 14, expiringSoon = true), ZoneOffset.UTC, Locale.US)
        assertEquals(IdentityKind.EXPIRING_SOON, ready.kind)
        assertEquals("CN=Example Head Unit Client", ready.facts?.subject)
        assertEquals("Jan 1, 2027", ready.facts?.validUntil)
        assertEquals(14L, ready.facts?.daysLeft)
        assertEquals("AB:CD", ready.facts?.fingerprint)
        assertTrue(ready.explanation.contains("14 days"))

        assertEquals(IdentityKind.NONE, CarScreenPresenter.identity(IdentityStatus.None).kind)
        assertNull(CarScreenPresenter.identity(IdentityStatus.None).facts)
        assertEquals(IdentityKind.EXPIRED, CarScreenPresenter.identity(IdentityStatus.Expired(meta)).kind)
        val unreadable = CarScreenPresenter.identity(IdentityStatus.Unreadable(UnreadableReason.KEY_MISSING))
        assertEquals(IdentityKind.UNREADABLE, unreadable.kind)
        assertEquals(UnreadableReason.KEY_MISSING.explanation, unreadable.explanation)

        val rejected = CarScreenPresenter.importMessage(ImportOutcome.Rejected(IdentityProblem.WrongPassphrase))
        assertFalse(rejected.ok)
        assertEquals("The passphrase does not open this file.", rejected.text)
        assertFalse(CarScreenPresenter.importMessage(ImportOutcome.StorageFailed("IOException")).ok)
    }

    private fun placementOf(w: Int, h: Int, x: Int, y: Int): PicturePlacement =
        PicturePlacement(Size(1920, 1080), Rect(x, y, w, h))
}
