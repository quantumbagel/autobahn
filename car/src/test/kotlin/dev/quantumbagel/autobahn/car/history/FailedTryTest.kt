// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.identity.VaultStorage
import dev.quantumbagel.autobahn.car.service.ConnectionStep
import dev.quantumbagel.autobahn.car.service.IdentityAtStart
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.brokenAt
import dev.quantumbagel.autobahn.car.service.stillBlack
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.car.usb.UsbExplainer
import dev.quantumbagel.autobahn.car.usb.UsbObservation
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.IdentityRejection
import dev.quantumbagel.autobahn.headunit.SimStage
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An hour with a car is hard to repeat: every try that showed no picture leaves its whole story, and says at which step it broke. */
class FailedTryTest {
    private val file = object : VaultStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes
        override fun writeAtomically(bytes: ByteArray) { this.bytes = bytes }
        override fun delete() = true.also { bytes = null }
        override fun exists() = bytes != null
    }
    private val history = ConnectionHistory(file)
    private val phone: ProjectionIdentity by lazy { throwawayPhone("Autobahn failed try test") }

    private class Try(val record: ConnectionRecord, val end: ProjectionState, val title: String)

    /** One plug-in of a car with [faults], until it ends by itself or after [whileUp]. The state is put together as the host does. */
    private suspend fun TestScope.plugIn(
        faults: HeadUnitFaults = HeadUnitFaults(), profile: HeadUnitProfile = HeadUnitProfile.WIDE, identity: ProjectionIdentity? = phone,
        whileUp: (suspend (LinkController, SimulatedHeadUnit, () -> ProjectionState) -> Unit)? = null,
    ): Try {
        val clock = MonotonicClock { testScheduler.currentTime }
        lateinit var sim: SimulatedHeadUnit
        val port = object : AccessoryPort {
            override suspend fun requestPermission() = true
            override suspend fun open(): LinkTransport = MemoryLink.pair().let {
                sim = SimulatedHeadUnit(it.headUnit, profile, faults, clock).also { s -> s.start(backgroundScope) }
                it.phone
            }
        }
        val link = LinkController(backgroundScope, port, { identity }, CarProjectionConfig.DEFAULT_SESSION, clock, ReconnectPolicy.NONE)
        val usb = listOf(UsbObservation.AttachIntent(null, true), UsbObservation.OpenResult(true))
        fun state(phase: Phase = Phase.CONNECTING) = ProjectionState(
            phase = phase, link = link.state.value, timeline = link.timeline.recorded(), usb = usb, identity = IdentityAtStart.OK,
            certificateDays = CertificateDays(LocalDate.of(2026, 1, 1).toEpochDay(), LocalDate.of(2027, 6, 1).toEpochDay()),
        )
        val before = history.records.value.size
        val recorder = AttemptRecorder(Transport.USB, clock, wall = { 1_000_000L + testScheduler.currentTime }, save = history::add)
        backgroundScope.launch { link.state.collect { recorder.follow(it, link.session.value, link.timeline, state()) } }
        backgroundScope.launch { link.events.collect { if (it is CarEvent.KeyframeRequested) link.session.value?.picture() } }
        link.accessoryAttached(permitted = true)
        whileUp?.invoke(link, sim(link) { sim }) { state(Phase.WAITING_FOR_CAR_SCREEN) }
        link.state.first { it is LinkState.Ended }
        delay(1)
        assertEquals("one record for one try", before + 1, history.records.value.size)
        val end = state(Phase.ENDED)
        return Try(history.records.value.first(), end, UsbExplainer.explain((end.link as LinkState.Ended).diagnosis, usb, step = end.brokenAt).title)
    }

    private suspend fun sim(link: LinkController, get: () -> SimulatedHeadUnit): SimulatedHeadUnit = link.session.first { it != null }.let { get() }

    private suspend fun CarSession.picture() {
        offerVideo(ByteArray(8), isConfig = true, isKeyframe = false, timestampMicros = 0)
        offerVideo(ByteArray(8), isConfig = false, isKeyframe = true, timestampMicros = 1)
    }

    private fun report() = ConnectionReport.details(history.records.value, ZoneOffset.UTC)

    @Test
    fun everyTryWithoutAPictureIsAFailureWithAStepAndAReport() = runTest {
        val silent = plugIn(HeadUnitFaults(silentFrom = SimStage.VERSION))
        val hungUp = plugIn(HeadUnitFaults(hangUpAt = SimStage.HANDSHAKE))
        val expired = plugIn(HeadUnitFaults(rejectIdentity = IdentityRejection.EXPIRED))
        val refused = plugIn(HeadUnitFaults(rejectIdentity = IdentityRejection.TLS_ALERT))
        val unconfirmed = plugIn(HeadUnitFaults(acknowledge = false))
        // A car that keeps its own screen in front, until somebody has had enough.
        val black = plugIn(HeadUnitFaults(grantFocus = false)) { link, _, state ->
            link.state.first { (it as? LinkState.Connecting)?.stage?.name == "DISPLAY" }
            delay(30_000)
            assertTrue("the phone says so meanwhile", state().stillBlack)
            link.stop()
        }
        val told = listOf(
            Triple(silent, ConnectionStep.HELLO, "Your car never started"),
            Triple(hungUp, ConnectionStep.CERTIFICATE, "Your car hung up"),
            Triple(expired, ConnectionStep.CERTIFICATE, "Your certificate has expired"),
            Triple(refused, ConnectionStep.CERTIFICATE, "Your car refused the certificate"),
            Triple(unconfirmed, ConnectionStep.PICTURE, "No picture came"),
            Triple(black, ConnectionStep.PICTURE, "No picture came"),
        )
        for ((tried, step, title) in told) {
            assertEquals(title, step, tried.end.brokenAt)
            assertEquals(title, tried.title)
            assertFalse(title, tried.record.expectedEnd)
        }
        assertEquals(DiagnosisCode.STOPPED_BY_USER, black.record.code)

        val report = report()
        assertEquals("all of them in full", told.size, report.count { it.startsWith("Details of") && it.endsWith("which failed:") })
        for (line in listOf(
            "Cause: STREAM_ENDED", "Cause: TLS_ALERT_FROM_CAR CERTIFICATE_EXPIRED", "The car never switched its screen to us",
            "Certificate: OK, valid 2026-01-01 to 2027-06-01", "Cable: HANDED_OVER_WITHOUT_CAR, OPENED", "Touches: 0, keys and knob: 0",
        )) assertTrue("$line in\n${report.joinToString("\n")}", line in report)
        // The list of services is the same each time, and written out once.
        assertEquals(1, report.count { it.startsWith("Services: 5") || it.startsWith("Services: 6") })
        assertTrue(report.any { it.startsWith("Services: as at ") })
        assertEquals("as it was after a restart", history.records.value, ConnectionHistory(file).also { it.load() }.records.value)
    }

    @Test
    fun aConnectionThatWorkedIsNoneAndTellsOfTouchAndMicrophone() = runTest {
        val newer = HeadUnitProfile.WIDE.copy(protocolMajor = 6, protocolMinor = 1)
        val worked = plugIn(profile = newer) { link, sim, state ->
            link.state.first { it is LinkState.Streaming }
            delay(1_000)
            assertFalse(state().stillBlack)
            sim.tapTouch(100, 100)
            val session = link.session.value!!
            session.openMicrophone()
            sim.injectMicrophone(ByteArray(1_280))
            session.closeMicrophone()
            link.stop()
        }
        assertNull(worked.end.brokenAt)
        assertEquals("Disconnected", worked.title)
        assertTrue(worked.record.expectedEnd)
        val report = report()
        for (line in listOf(
            "Version asked for: 6.1, answered with 4.1", "Touches: 1, keys and knob: 0", "Microphone: asked 1, opened 1, pieces of sound 2",
        )) assertTrue("$line in\n${report.joinToString("\n")}", line in report)
    }

    /** A day of trying must still fit into one report on GitHub, newest first. */
    @Test
    fun theReportStaysSmallEnoughToPost() = runTest {
        repeat(3) { plugIn(HeadUnitFaults(acknowledge = false)) }
        val few = history.records.value
        repeat(60) { history.add(few[it % few.size].copy(startedAt = 2_000_000_000L + it * 60_000)) }
        assertEquals(ConnectionHistory.LIMIT, history.records.value.size)
        val report = report()
        assertTrue("${report.sumOf { it.length + 1 }}", report.sumOf { it.length + 1 } in 30_000..45_000)
        assertTrue(report.first(), report.first().contains("1970-01-24 04:32:20"))
        assertTrue(report.last(), report.last().endsWith("older ones are left out here."))
    }
}
