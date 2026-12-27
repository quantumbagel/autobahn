// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.VersionResponse
import dev.quantumbagel.autobahn.link.message.otherFieldNumbers
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.SelfMadeIdentity
import dev.quantumbagel.autobahn.link.session.MessageTrace
import dev.quantumbagel.autobahn.link.session.TlsOffer
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.state.TlsAlert
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.toBlob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** What a session leaves for the connection history: typed facts, never texts of the car's or of an exception. */
@RunWith(Parameterized::class)
class SessionFactsTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    @Test
    fun withoutACertificateTheCarStillGetsItsVersionAnswerAndItsOfferIsRecorded() = runTest {
        val rig = Rig(this, flavor.profile, identity = null).start()
        val d = withTimeout(30_000) { rig.session.result.await() }
        assertEquals(DiagnosisCode.NO_IDENTITY to SessionStage.HANDSHAKE, d.code to d.stage)
        assertEquals(VersionResponse.STATUS_MATCH, rig.sim.record().phoneVersionStatus)
        val facts = rig.session.facts
        assertEquals(flavor.profile.protocolMajor to flavor.profile.protocolMinor, facts.versionMajor to facts.versionMinor)
        val offer = facts.tlsOffer!!
        assertEquals("TLS 1.2", 0x0303, offer.version)
        assertTrue(offer.toString(), offer.cipherSuites.isNotEmpty() && offer.signatureAlgorithms.isNotEmpty())
        assertNull("nothing more can be had without TLS", facts.services)
    }

    @Test
    fun aReceiverThatAcceptsAnythingTakesACertificateMadeOnThePhone() = runTest {
        val made = SelfMadeIdentity.make(java.time.Instant.now())
        val own = (IdentityImporter().fromPem(made.certificatePem, made.privateKeyPem) as IdentityResult.Ok).identity
        val rig = Rig(this, flavor.profile, identity = own).start()
        rig.awaitStreaming()
        assertTrue(rig.sim.record().handshakeDone)
        rig.session.stop()
    }

    @Test
    fun aCarThatSaysNothingAfterItsVersionOrHangsUpIsStillAMissingCertificate() = runTest {
        for (hangUp in listOf(false, true)) {
            val rig = Rig(this, flavor.profile, HeadUnitFaults(silentFrom = SimStage.HANDSHAKE), identity = null).start()
            rig.sim.awaitRecord { it.phoneVersionStatus != null }
            if (hangUp) rig.sim.unplug()
            assertEquals(DiagnosisCode.NO_IDENTITY, withTimeout(5_000) { rig.session.result.await() }.code)
            assertNull(rig.session.facts.tlsOffer)
        }
        // It never even started: that is the car's side, and said as such.
        val silent = Rig(this, flavor.profile, HeadUnitFaults(silentFrom = SimStage.VERSION), identity = null).start()
        assertEquals(DiagnosisCode.NO_VERSION_REQUEST, withTimeout(30_000) { silent.session.result.await() }.code)
    }

    @Test
    fun theTraceHoldsTheNegotiationAndTheEndOfALongSession() = runTest {
        val rig = Rig(this, flavor.profile)
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        rig.awaitStreaming()
        repeat(200) { rig.sim.sendSensors(dev.quantumbagel.autobahn.link.message.SensorBatch(speedE3 = listOf(it))) }
        delay(500)
        rig.session.stop()
        val t = rig.session.trace
        assertEquals("the version exchange", listOf(false to 1, true to 2), t.first().take(2).map { it.sent to it.id })
        assertEquals(MessageTrace.FIRST to MessageTrace.LAST, t.first().size to t.last().size)
        assertTrue(t.skipped > 100)
        assertTrue("in time order", (t.first() + t.last()).zipWithNext().all { (a, b) -> a.atMs <= b.atMs })
        assertTrue("the goodbye", t.last().any { it.sent && it.channel == 0 && it.id == 0x0F })
    }

    @Test
    fun everyFailureOfASessionHasATypedCause() = runTest {
        val refused = Rig(this, flavor.profile, HeadUnitFaults(rejectIdentity = IdentityRejection.TLS_ALERT)).start()
        val d = withTimeout(30_000) { refused.session.result.await() }
        assertEquals(Cause.What.TLS_ALERT_FROM_CAR, d.cause!!.what)
        assertNotNull("the alert is named: $d", TlsAlert.entries.getOrNull(d.cause!!.first!!))

        val status = Rig(this, flavor.profile, HeadUnitFaults(rejectIdentity = IdentityRejection.AUTH_STATUS)).start()
        assertEquals(Cause(Cause.What.AUTH_REFUSED, -3), withTimeout(30_000) { status.session.result.await() }.cause)

        val cut = Rig(this, flavor.profile).start()
        cut.awaitStreaming()
        cut.sim.cutMidFrame()
        assertEquals(Cause.What.STREAM_ENDED_IN_A_FRAME, withTimeout(5_000) { cut.session.result.await() }.cause!!.what)
    }

    @Test
    fun theShapeOfAServiceListHasNoTextOfTheCars() {
        val secret = "02:11:22:33:44:55"
        val other = ProtoWriter.encode { message(6) { string(1, secret) }; string(9, "vendor name") }
        val list = profileList().let { it.copy(services = it.services + ServiceDescriptor(77, otherFields = other.toBlob())) }
        val shape = list.shape()
        val stored = String(shape.encode(), Charsets.ISO_8859_1)
        for (text in listOfNotNull(secret, "vendor name", list.make, list.model, list.year, list.displayName, list.softwareBuild)) {
            assertFalse(text, text in stored)
        }
        assertTrue(shape.identity.isEmpty)
        val back = ServiceDiscoveryResponse.decode(shape.encode())
        assertEquals(listOf(6, 9), back.services.last().otherFieldNumbers)
        assertEquals("what the display and keys look like is kept", list.display!!.mediaSink, back.display!!.mediaSink)
        assertEquals(list.input!!.inputSource, back.input!!.inputSource)
    }

    private fun profileList() = ServiceDiscoveryResponse.decode(flavor.profile.serviceListBytes())

    @Test
    fun anUnreadableOfferIsNoOfferAndALongOneIsCut() {
        assertNull(TlsOffer.parse(ByteArray(0)))
        assertNull(TlsOffer.parse(byteArrayOf(22, 3, 3, 0, 40, 1)))
        val random = java.util.Random(7)
        repeat(500) { TlsOffer.parse(ByteArray(random.nextInt(200)).also(random::nextBytes).also { b -> if (b.isNotEmpty()) b[0] = 22 }) }
        val suites = ByteArray(400)
        val body = byteArrayOf(3, 3) + ByteArray(32) + 0 + byteArrayOf(1, 0x90.toByte()) + suites + byteArrayOf(1, 0)
        val hello = byteArrayOf(1, 0, (body.size shr 8).toByte(), body.size.toByte()) + body
        val offer = TlsOffer.parse(byteArrayOf(22, 3, 1, (hello.size shr 8).toByte(), hello.size.toByte()) + hello)!!
        assertEquals(TlsOffer.MAX_LISTED, offer.cipherSuites.size)
    }
}
