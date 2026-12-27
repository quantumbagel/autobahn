// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkController
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Each diagnosis comes from the fault that should cause it, through the real session (or, for the two that happen
 * before a session, through `LinkController`), and no two faults share a code.
 */
@RunWith(Parameterized::class)
class DiagnosisFaultsTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private class FakePort(private val grant: Boolean, private val transport: () -> LinkTransport?) : AccessoryPort {
        var permissionAsked = 0
        var opened = 0
        override suspend fun requestPermission(): Boolean {
            permissionAsked++
            return grant
        }

        override suspend fun open(): LinkTransport? {
            opened++
            return transport()
        }
    }

    private suspend fun TestScope.sessionOutcome(
        faults: HeadUnitFaults = HeadUnitFaults(),
        profile: HeadUnitProfile = flavor.of(HeadUnitProfile.WIDE),
        identity: ProjectionIdentity? = TestIds.phone,
        withPhone: Boolean = true,
        act: suspend (Rig) -> Unit = {},
    ): Diagnosis {
        val rig = Rig(this, profile, faults, identity = identity)
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = if (withPhone) phone::onEvent else { _ -> })
        act(rig)
        val d = withTimeout(120_000) { rig.session.result.await() }
        assertFalse("microphone never left open", rig.session.microphoneOpen.value)
        return d
    }

    private suspend fun TestScope.controllerOutcome(port: FakePort, act: (LinkController) -> Unit): Diagnosis {
        val controller = LinkController(
            backgroundScope,
            port,
            { TestIds.phone },
            clock = { testScheduler.currentTime },
            policy = ReconnectPolicy.NONE
        )
        act(controller)
        val end = withTimeout(60_000) { controller.state.first { it is LinkState.Ended } } as LinkState.Ended
        return end.diagnosis
    }

    private val scenarios: Map<String, suspend TestScope.() -> Diagnosis> = linkedMapOf(
        "Android never offers the accessory" to {
            controllerOutcome(FakePort(true) { null }) { it.carExpected() }
        },
        "user denies USB permission" to {
            val port = FakePort(false) { null }
            controllerOutcome(port) { it.accessoryAttached(permitted = false) }.also { assertEquals(0, port.opened) }
        },
        "head unit never sends a version request" to {
            sessionOutcome(HeadUnitFaults(silentFrom = SimStage.VERSION))
        },
        // 2.0 and 4.1 are accepted (VersionNegotiationTest); a value no head unit sends is refused.
        "head unit sends a garbage protocol version" to {
            sessionOutcome(profile = flavor.of(HeadUnitProfile.WIDE).copy(protocolMajor = 0x4141, protocolMinor = 0x4141)) { rig ->
                withTimeout(10_000) { rig.sim.awaitRecord { it.phoneVersionStatus != null } }.also {
                    assertEquals(
                        0xFFFF,
                        it.phoneVersionStatus
                    )
                }
            }
        },
        "head unit rejects the identity with a TLS alert" to {
            sessionOutcome(HeadUnitFaults(rejectIdentity = IdentityRejection.TLS_ALERT))
        },
        "no identity configured" to {
            sessionOutcome(identity = null)
        },
        "cable cut in the middle of a frame while streaming" to {
            sessionOutcome { rig ->
                rig.awaitStreaming()
                rig.sim.awaitRecord { it.videoFrames.isNotEmpty() }
                rig.sim.cutMidFrame()
            }
        },
        "head unit goes silent before answering discovery" to {
            sessionOutcome(HeadUnitFaults(silentFrom = SimStage.DISCOVERY))
        },
        // A car that has not granted video focus yet is waited for (VideoFocusWaitTest); no display config is L09.
        "head unit never answers the display setup" to {
            sessionOutcome(HeadUnitFaults(answerDisplaySetup = false))
        },
        "head unit never acknowledges a frame" to {
            sessionOutcome(HeadUnitFaults(acknowledge = false))
        },
        "head unit goes silent during projection" to {
            sessionOutcome { rig ->
                rig.awaitStreaming()
                testScheduler.advanceTimeBy(12_000) // the phone pings once and the head unit answers
                assertTrue(rig.sim.record().messages.any { it.name == "PingResponse" && it.outgoing })
                rig.sim.goSilent()
            }
        },
        "head unit ends projection politely" to {
            sessionOutcome { rig ->
                rig.awaitStreaming()
                rig.sim.shutdownPolitely()
                withTimeout(5_000) { rig.log.await { it is CarEvent.PeerShutdown } }
            }
        },
        "head unit sends a malformed frame" to {
            sessionOutcome { rig ->
                rig.awaitStreaming()
                rig.sim.sendMalformedFrame()
            }
        },
        "cable unplugged between frames" to {
            sessionOutcome { rig ->
                rig.awaitStreaming()
                rig.sim.unplug()
            }
        },
        "user presses Stop" to {
            sessionOutcome { rig ->
                rig.awaitStreaming()
                rig.session.stop()
                assertTrue(rig.sim.record().phoneSaidGoodbye)
            }
        },
    )

    private val expected = mapOf(
        "Android never offers the accessory" to DiagnosisCode.ACCESSORY_NOT_OFFERED,
        "user denies USB permission" to DiagnosisCode.PERMISSION_DENIED,
        "head unit never sends a version request" to DiagnosisCode.NO_VERSION_REQUEST,
        "head unit sends a garbage protocol version" to DiagnosisCode.VERSION_MISMATCH,
        "head unit rejects the identity with a TLS alert" to DiagnosisCode.IDENTITY_REJECTED,
        "no identity configured" to DiagnosisCode.NO_IDENTITY,
        "cable cut in the middle of a frame while streaming" to DiagnosisCode.TRANSPORT_FAILURE,
        "head unit goes silent before answering discovery" to DiagnosisCode.NEGOTIATION_STALLED,
        "head unit never answers the display setup" to DiagnosisCode.DISPLAY_NEVER_READY,
        "head unit never acknowledges a frame" to DiagnosisCode.FRAMES_NOT_ACKNOWLEDGED,
        "head unit goes silent during projection" to DiagnosisCode.HEAD_UNIT_SILENT,
        "head unit ends projection politely" to DiagnosisCode.HEAD_UNIT_ENDED,
        "head unit sends a malformed frame" to DiagnosisCode.PROTOCOL_ERROR,
        "cable unplugged between frames" to DiagnosisCode.DETACHED,
        "user presses Stop" to DiagnosisCode.STOPPED_BY_USER,
    )

    private fun scenario(name: String): Diagnosis {
        var d: Diagnosis? = null
        runTest { d = scenarios.getValue(name).invoke(this) }
        assertEquals(name + ": " + d, expected.getValue(name), d!!.code)
        return d!!
    }

    @Test
    fun accessoryNeverOffered() {
        scenario("Android never offers the accessory")
    }

    @Test
    fun permissionDenied() {
        scenario("user denies USB permission")
    }

    @Test
    fun noVersionRequest() {
        assertEquals(SessionStage.AWAITING_VERSION, scenario("head unit never sends a version request").stage)
    }

    @Test
    fun versionMismatch() {
        scenario("head unit sends a garbage protocol version")
    }

    @Test
    fun identityRejectedByAlert() {
        assertEquals(SessionStage.HANDSHAKE, scenario("head unit rejects the identity with a TLS alert").stage)
    }

    @Test
    fun identityRejectedByAuthStatusIsTheSameOutcome() = runTest {
        val d = sessionOutcome(HeadUnitFaults(rejectIdentity = IdentityRejection.AUTH_STATUS))
        assertEquals(DiagnosisCode.IDENTITY_REJECTED, d.code)
        assertEquals(SessionStage.AUTH, d.stage)
    }

    @Test
    fun noIdentity() {
        scenario("no identity configured")
    }

    @Test
    fun aDestroyedIdentityIsNoIdentity() = runTest {
        val id = TestIds.fresh("Autobahn throwaway destroyed")
        id.destroy()
        assertEquals(DiagnosisCode.NO_IDENTITY, sessionOutcome(identity = id).code)
    }

    @Test
    fun transportFailureNamesTheStage() {
        assertEquals(SessionStage.STREAMING, scenario("cable cut in the middle of a frame while streaming").stage)
    }

    @Test
    fun negotiationStalledNamesTheStage() {
        assertEquals(SessionStage.DISCOVERY, scenario("head unit goes silent before answering discovery").stage)
    }

    @Test
    fun displayNeverReady() {
        scenario("head unit never answers the display setup")
    }

    @Test
    fun blankFrameSuspicion() {
        assertTrue(scenario("head unit never acknowledges a frame").detail!!.startsWith("none of"))
    }

    @Test
    fun headUnitSilent() {
        scenario("head unit goes silent during projection")
    }

    @Test
    fun headUnitEnded() {
        scenario("head unit ends projection politely")
    }

    @Test
    fun protocolError() {
        scenario("head unit sends a malformed frame")
    }

    @Test
    fun detached() {
        scenario("cable unplugged between frames")
    }

    @Test
    fun stoppedByUser() {
        scenario("user presses Stop")
    }

    @Test
    fun lostTouchIsAHintNotAFailure() = runTest {
        val rig = Rig(this, flavor.profile, faults = HeadUnitFaults(answerKeyBinding = false))
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)
        rig.awaitStreaming()
        val hint = (withTimeout(30_000) { rig.log.await { it is CarEvent.Hint } } as CarEvent.Hint).hint
        assertEquals(DiagnosisCode.INPUT_NOT_WORKING, hint.code)
        assertEquals("input never bound", hint.detail)
        val streaming = rig.session.state.value as LinkState.Streaming
        assertEquals(hint, streaming.hint)
        assertFalse(rig.session.result.isCompleted)
        rig.session.stop()
        val end = rig.session.state.value as LinkState.Ended
        assertEquals(DiagnosisCode.STOPPED_BY_USER, end.diagnosis.code)
        assertEquals(hint, end.hint)

        // Bound, but no touch ever arrives: the same hint with its own detail.
        val quiet = Rig(this, flavor.profile)
        quiet.start(react = DashboardPhone(quiet.session, quiet.timeline)::onEvent)
        val h2 = (withTimeout(30_000) { quiet.log.await { it is CarEvent.Hint } } as CarEvent.Hint).hint
        assertEquals("no touch received", h2.detail)
        quiet.session.stop()
    }

    @Test
    fun noTwoFaultsShareACodeAndEveryCodeHasAFault() {
        val seen = scenarios.keys.associateWith { scenario(it).code }
        assertEquals("distinct codes: $seen", seen.size, seen.values.toSet().size)
        val covered = seen.values.toSet() + DiagnosisCode.INPUT_NOT_WORKING // the hint, proven above
        assertEquals(DiagnosisCode.entries.toSet(), covered)
    }
}
