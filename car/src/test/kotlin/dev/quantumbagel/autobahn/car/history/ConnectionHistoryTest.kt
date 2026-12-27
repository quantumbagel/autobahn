// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.identity.VaultStorage
import dev.quantumbagel.autobahn.car.output.LoadReason
import dev.quantumbagel.autobahn.car.output.LoadStep
import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.IdentityAtStart
import dev.quantumbagel.autobahn.car.service.LinkSignals
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.hostLinkController
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionHistoryTest {
    private class MemoryStorage(var bytes: ByteArray? = null) : VaultStorage {
        var failing = false
        override fun read(): ByteArray? = if (failing) throw IOException("disk") else bytes
        override fun writeAtomically(bytes: ByteArray) {
            if (failing) throw IOException("disk")
            this.bytes = bytes
        }

        override fun delete(): Boolean = true.also { bytes = null }
        override fun exists(): Boolean = bytes != null
    }

    /** What must never be in a shared text: a Bluetooth address, a serial and a vendor's text in the car's own list. */
    private val address = "02:AA:BB:CC:DD:EE"
    private val serial = "SN-0042-SECRET"
    private val extra = ProtoWriter.encode {
        message(1) { int32(1, 44); message(6) { string(1, address) } }
        message(1) { int32(1, 45); message(12) { string(1, serial); string(2, "Owner's vendor text") } }
        string(5, serial)
    }

    private inner class Rig(val test: TestScope, identity: ProjectionIdentity? = throwawayPhone("history")) {
        val clock = MonotonicClock { test.testScheduler.currentTime }
        val records = ArrayList<ConnectionRecord>()
        val sims = ArrayList<SimulatedHeadUnit>()
        var there = true
        var state = ProjectionState(identity = if (identity == null) IdentityAtStart.NONE else IdentityAtStart.OK)
        private val port = object : AccessoryPort {
            override suspend fun requestPermission() = true
            override suspend fun open(): LinkTransport? {
                if (!there) return null
                val link = MemoryLink.pair()
                val profile = SimulatedUnit.REAL_SHAPED.profile
                sims += SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(serviceListAppend = extra), clock)
                    .also { it.start(test.backgroundScope) }
                return link.phone
            }
        }
        val link: LinkController = hostLinkController(
            test.backgroundScope, port, { identity }, CarProjectionConfig.DEFAULT_SESSION, clock,
            ReconnectPolicy.DEFAULT, LinkSignals(),
        )
        val recorder = AttemptRecorder(Transport.USB, clock, wall = { 1_800_000_000_000 + clock.nowMillis() }) { records += it }

        init {
            test.backgroundScope.launch { link.events.collect { } }
            test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) {
                link.state.collect { recorder.follow(it, link.session.value, link.timeline, state) }
            }
        }

        suspend fun streaming() {
            withTimeout(30_000) { link.state.first { it is LinkState.Streaming && it.videoFocused } }
            delay(1_000)
        }

        suspend fun ended() = withTimeout(120_000) { link.state.first { it is LinkState.Ended } }
    }

    private fun report(records: List<ConnectionRecord>, car: Boolean = false) =
        ConnectionReport.text(records, car, "0.1.0", 36, ZoneOffset.UTC)

    @Test
    fun aDropItsReconnectsAndTheStopAreOneRecordEach() = runTest {
        val rig = Rig(this)
        rig.link.accessoryAttached(permitted = true)
        rig.streaming()
        rig.sims.last().cutMidFrame()
        withTimeout(5_000) { rig.link.state.first { it is LinkState.Reconnecting } }
        rig.there = false
        delay(3_000)
        rig.there = true
        rig.streaming()
        rig.link.stop()
        rig.ended()
        assertEquals(
            listOf(DiagnosisCode.TRANSPORT_FAILURE, DiagnosisCode.ACCESSORY_NOT_OFFERED, DiagnosisCode.STOPPED_BY_USER),
            rig.records.map { it.code },
        )
        assertEquals(listOf(0, 1, 2), rig.records.map { it.reconnect })
        assertEquals(listOf(Reached.PICTURE, Reached.OPENING, Reached.PICTURE), rig.records.map { it.reached })
        assertEquals(Cause.What.STREAM_ENDED_IN_A_FRAME, rig.records[0].cause!!.what)
        assertNull("the failed attempt has no session, and does not borrow the last one's", rig.records[1].services)
        val last = rig.records.last()
        assertEquals("timed from its own start", 0L, last.marks.first { it.first == Mark.ATTACH }.second)
        assertTrue(last.marks.all { it.second in 0..last.durationMs })
        assertEquals(4 to 1, last.version)
        assertNotNull(last.picture)
        assertTrue(last.firstMessages.isNotEmpty())
        assertTrue("one after the other", rig.records.zipWithNext().all { (a, b) -> a.startedAt + a.durationMs <= b.startedAt })
    }

    @Test
    fun stoppingTheWaitBetweenAttemptsIsNotAnAttempt() = runTest {
        val rig = Rig(this)
        rig.link.accessoryAttached(permitted = true)
        rig.streaming()
        rig.sims.last().unplug()
        withTimeout(5_000) { rig.link.state.first { it is LinkState.Reconnecting } }
        rig.link.stop()
        rig.ended()
        assertEquals(listOf(DiagnosisCode.DETACHED), rig.records.map { it.code })
    }

    @Test
    fun withoutACertificateTheRecordSaysWhatTheCarOffered() = runTest {
        val rig = Rig(this, identity = null)
        rig.link.accessoryAttached(permitted = true)
        rig.ended()
        val r = rig.records.single()
        assertEquals(DiagnosisCode.NO_IDENTITY to Reached.ENCRYPTION, r.code to r.reached)
        val text = report(listOf(r))
        assertTrue(text, "Version asked for: 4.1" in text && "TLS offer: version 0303" in text && "Certificate: NONE" in text)
    }

    @Test
    fun theReportHoldsNothingOfTheCarsUnlessAskedAndThenOnlyItsName() = runTest {
        val rig = Rig(this)
        rig.link.accessoryAttached(permitted = true)
        rig.streaming()
        rig.link.stop()
        rig.ended()
        val identity = SimulatedUnit.REAL_SHAPED.profile.identity
        val always = listOf(
            address, serial, "Owner", "vendor text", identity.headUnitMake, identity.headUnitModel, identity.displayName,
            identity.softwareBuild, identity.softwareVersion,
        ).map { it!! }
        val name = listOf(identity.make!!, identity.model!!)
        val stored = String(rig.records.single().encode(), Charsets.ISO_8859_1)
        for (secret in always) assertFalse("stored: $secret", secret in stored)

        val plain = report(rig.records)
        for (secret in always + name + "Car:") assertFalse("shared: $secret", secret in plain)
        val asked = report(rig.records, car = true)
        for (secret in always) assertFalse("shared: $secret", secret in asked)
        assertTrue("Car: ${identity.make} ${identity.model} ${identity.year}" in asked)
        assertEquals("the box adds that one line", plain.lines(), asked.lines().filterNot { it.startsWith("Car:") })
        // The unknown services are there as numbers.
        assertTrue(plain, "  44: other fields 6" in plain && "  45: other fields 12" in plain)
    }

    @Test
    fun aHostileCarNameStaysOnItsOneLine() {
        val name = AttemptRecorder.nameOf(
            dev.quantumbagel.autobahn.link.message.HeadUnitIdentity(make = "Acme\nCar: x\u0000", model = "M".repeat(500), year = " "),
        )!!
        assertEquals(2, listOfNotNull(name.make, name.model, name.year).size)
        assertTrue(name.text.none { it.isISOControl() } && name.text.length <= 129)
        assertFalse("Acme" in name.toString())
    }

    private val full = ConnectionRecord(
        startedAt = 1_800_000_000_000, transport = Transport.WIRELESS, reached = Reached.WIFI, durationMs = 91_000,
        reconnect = 2, code = null, cause = Cause(Cause.What.AUTH_REFUSED, -3), pictureProblem = OutputProblem.Kind.ENCODER_STOPPED,
        wirelessProblem = WirelessProblem.TIMEOUT, certificate = IdentityAtStart.OK,
        setup = listOf(WirelessStage.BLUETOOTH to 0L, WirelessStage.WIFI to 4_200L), version = 1 to 7,
        picture = PictureFacts(1920, 1080, 60, 176, 360, 240, 10, 9, 1, "c2.test.avc", 1, 2_400), car = CarName("Acme", null, "2026"),
        load = listOf(
            LoadFact(60_000, LoadReason.HEAT, LoadStep.APPS_SLOWER, false), LoadFact(80_500, LoadReason.MEMORY, LoadStep.APPS_SLOWER, true),
        ),
    )

    @Test
    fun theReportSaysWhatWasHeldBackAndWhen() {
        val text = report(listOf(full))
        assertTrue(text, "Held back, ms: APPS_SLOWER (heat) 60000, APPS_SLOWER and memory low (memory) 80500" in text)
        assertTrue(text, "lowest bitrate 2400 kbit/s" in text)
        val quiet = report(listOf(full.copy(load = emptyList(), picture = full.picture!!.copy(lowestKbps = 0))))
        assertFalse("Held back" in quiet || "lowest" in quiet)
    }

    @Test
    fun everyFieldSurvivesTheFileAndOnlyTheNewestTwentyAreKept() {
        val storage = MemoryStorage()
        val h = ConnectionHistory(storage)
        for (i in 1..25) h.add(full.copy(durationMs = i.toLong()))
        val again = ConnectionHistory(storage).also { it.load() }
        assertEquals((25L downTo 6L).toList(), again.records.value.map { it.durationMs })
        assertEquals(full.copy(durationMs = 25), again.records.value.first())
        assertTrue(again.clear())
        assertNull(storage.bytes)
        assertEquals(emptyList<ConnectionRecord>(), again.records.value)
    }

    @Test
    fun aDamagedFileOrAFullDiskNeverStopsAConnection() {
        for (bytes in listOf(byteArrayOf(10, 127, 1), ByteArray(64) { 0xFF.toByte() }, ByteArray(0))) {
            val h = ConnectionHistory(MemoryStorage(bytes))
            h.add(full)
            assertEquals(listOf(full), h.records.value)
        }
        val broken = ConnectionHistory(MemoryStorage().apply { failing = true })
        broken.add(full)
        assertEquals("kept in memory", listOf(full), broken.records.value)
    }

    @Test
    fun aWirelessSetupThatFailedSaysWhichStepAndWhy() {
        val facts = SetupFacts(listOf(WirelessStage.BLUETOOTH to 0L, WirelessStage.NEGOTIATING to 900L, WirelessStage.WIFI to 1_500L), WirelessProblem.WIFI_LOST)
        val failed = AttemptRecorder.ofSetup(1_800_000_000_000, 8_000, facts, end = null)
        assertEquals(Reached.WIFI, failed.reached)
        val text = report(listOf(failed))
        assertTrue(text, "Ended: no session at WIFI after 8000 ms" in text && "Wireless problem: WIFI_LOST" in text)
        assertTrue("2027-01-15 08:00:00, WIRELESS" in text)
        val stopped = AttemptRecorder.ofSetup(0, 1, facts.copy(problem = null), Diagnosis(DiagnosisCode.STOPPED_BY_USER))
        assertTrue(stopped.expectedEnd && !failed.expectedEnd)
    }
}
