// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkMachineTest {
    private val m = LinkMachine(ReconnectPolicy.NONE)

    private fun run(
        vararg events: LinkEvent,
        machine: LinkMachine = m,
        from: LinkState = LinkState.Idle
    ): Pair<LinkState, List<LinkEffect>> {
        var s = from
        val effects = ArrayList<LinkEffect>()
        for (e in events) {
            val step = machine.next(s, e)
            s = step.state
            effects += step.effects
        }
        return s to effects
    }

    private fun ended(s: LinkState): DiagnosisCode = (s as LinkState.Ended).diagnosis.code

    private val liveStates: List<LinkState> = listOf(
        LinkState.WaitingForAccessory, LinkState.WaitingForPermission, LinkState.Opening(),
        LinkState.Connecting(SessionStage.HANDSHAKE), LinkState.Streaming(true),
        LinkState.Reconnecting(1, 1000, Diagnosis(DiagnosisCode.TRANSPORT_FAILURE)), LinkState.Stopping(),
    )

    @Test
    fun happyPathStepByStep() {
        val (s, fx) = run(
            LinkEvent.CarExpected,
            LinkEvent.AccessoryAttached(permitted = false),
            LinkEvent.PermissionResult(true),
            LinkEvent.AccessoryOpened(true),
            LinkEvent.StageReached(SessionStage.HANDSHAKE),
            LinkEvent.StageReached(SessionStage.STREAMING),
            LinkEvent.VideoFocus(true),
        )
        assertEquals(LinkState.Streaming(true), s)
        assertEquals(
            listOf(
                LinkEffect.StartAccessoryTimer,
                LinkEffect.RequestPermission,
                LinkEffect.OpenAccessory,
                LinkEffect.StartSession
            ),
            fx,
        )
    }

    @Test
    fun accessoryAndPermissionOutcomesAreDistinct() {
        assertEquals(
            DiagnosisCode.ACCESSORY_NOT_OFFERED,
            ended(run(LinkEvent.CarExpected, LinkEvent.AccessoryWaitTimedOut).first)
        )
        assertEquals(
            DiagnosisCode.PERMISSION_DENIED,
            ended(run(LinkEvent.AccessoryAttached(false), LinkEvent.PermissionResult(false)).first)
        )
        assertEquals(
            DiagnosisCode.ACCESSORY_NOT_OFFERED,
            ended(run(LinkEvent.AccessoryAttached(true), LinkEvent.AccessoryOpened(false)).first)
        )
    }

    @Test
    fun detachWinsFromEveryLiveStateAndIsPairedWithCloseAll() {
        for (s in liveStates) {
            val step = m.next(s, LinkEvent.Detached)
            assertEquals(s.toString(), DiagnosisCode.DETACHED, ended(step.state))
            assertEquals(listOf(LinkEffect.CloseAll), step.effects)
        }
        assertEquals(LinkState.Idle, m.next(LinkState.Idle, LinkEvent.Detached).state)
        val done = LinkState.Ended(Diagnosis(DiagnosisCode.STOPPED_BY_USER))
        assertEquals(done, m.next(done, LinkEvent.Detached).state)
    }

    @Test
    fun everyEndClosesEverything() {
        val ends = listOf(
            run(LinkEvent.CarExpected, LinkEvent.AccessoryWaitTimedOut),
            run(LinkEvent.AccessoryAttached(false), LinkEvent.PermissionResult(false)),
            run(
                LinkEvent.AccessoryAttached(true),
                LinkEvent.AccessoryOpened(true),
                LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.IDENTITY_REJECTED))
            ),
            run(LinkEvent.AccessoryAttached(true), LinkEvent.StopPressed),
        )
        for ((s, fx) in ends) {
            assertTrue(s is LinkState.Ended)
            assertEquals(LinkEffect.CloseAll, fx.last())
        }
    }

    @Test
    fun eventsAfterAnEndAreIgnoredButANewAttachStartsAgain() {
        val (s, _) = run(
            LinkEvent.AccessoryAttached(true),
            LinkEvent.AccessoryOpened(true),
            LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.HEAD_UNIT_ENDED))
        )
        for (late in listOf(
            LinkEvent.StageReached(SessionStage.STREAMING),
            LinkEvent.VideoFocus(true),
            LinkEvent.PermissionResult(true),
            LinkEvent.AccessoryOpened(true),
            LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.TRANSPORT_FAILURE)),
            LinkEvent.StopPressed,
            LinkEvent.StopTimedOut,
            LinkEvent.ReconnectDue,
            LinkEvent.AccessoryWaitTimedOut,
        )) {
            val step = m.next(s, late)
            assertEquals(late.toString(), s, step.state)
            assertTrue(step.effects.isEmpty())
        }
        assertEquals(LinkState.Opening(), m.next(s, LinkEvent.AccessoryAttached(true)).state)
        // A second attach while live is the same car again.
        val live = LinkState.Connecting(SessionStage.AUTH)
        assertEquals(live, m.next(live, LinkEvent.AccessoryAttached(true)).state)
    }

    @Test
    fun stopSaysGoodbyeWhenConnectedAndEndsAsStoppedWhateverTheSessionReports() {
        val streaming = LinkState.Streaming(true)
        val stop = m.next(streaming, LinkEvent.StopPressed)
        assertEquals(LinkState.Stopping(), stop.state)
        assertEquals(listOf(LinkEffect.StopSession), stop.effects)
        assertEquals(
            DiagnosisCode.STOPPED_BY_USER,
            ended(m.next(LinkState.Stopping(), LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.HEAD_UNIT_ENDED))).state)
        )
        assertEquals(DiagnosisCode.STOPPED_BY_USER, ended(m.next(LinkState.Stopping(), LinkEvent.StopTimedOut).state))
        assertEquals(DiagnosisCode.DETACHED, ended(m.next(LinkState.Stopping(), LinkEvent.Detached).state))
        // Before the session, stop ends at once.
        assertEquals(
            DiagnosisCode.STOPPED_BY_USER,
            ended(m.next(LinkState.WaitingForPermission, LinkEvent.StopPressed).state)
        )
        // A second stop while stopping does nothing.
        assertTrue(m.next(LinkState.Stopping(), LinkEvent.StopPressed).effects.isEmpty())
    }

    @Test
    fun streamingCarriesTheLostTouchHintIntoTheEnd() {
        val hint = Diagnosis(DiagnosisCode.INPUT_NOT_WORKING, SessionStage.STREAMING, "input never bound")
        val s = m.next(LinkState.Streaming(true), LinkEvent.Hint(hint)).state
        assertEquals(hint, (s as LinkState.Streaming).hint)
        val end = m.next(s, LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.STOPPED_BY_USER))).state as LinkState.Ended
        assertEquals(DiagnosisCode.STOPPED_BY_USER, end.diagnosis.code)
        assertEquals(hint, end.hint)
        // Also when the user stops: the hint survives the goodbye.
        val stopping = m.next(s, LinkEvent.StopPressed).state
        assertEquals(LinkState.Stopping(hint), stopping)
        assertEquals(hint, (m.next(stopping, LinkEvent.StopTimedOut).state as LinkState.Ended).hint)
    }

    @Test
    fun reconnectIsBoundedAndOnlyForListedOutcomes() {
        val policy = ReconnectPolicy(
            maxAttempts = 2,
            backoffMillis = listOf(1_000, 4_000),
            retryOn = setOf(DiagnosisCode.TRANSPORT_FAILURE)
        )
        val machine = LinkMachine(policy)
        val failure = LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.TRANSPORT_FAILURE, SessionStage.STREAMING))
        var s: LinkState = LinkState.Streaming(true)
        val delays = ArrayList<Long>()
        repeat(5) {
            val step = machine.next(s, failure)
            s = step.state
            step.effects.filterIsInstance<LinkEffect.ScheduleReconnect>().forEach { delays += it.delayMillis }
            if (s is LinkState.Reconnecting) {
                s = machine.next(s, LinkEvent.ReconnectDue).state
                assertTrue(s is LinkState.Opening)
                s = machine.next(s, LinkEvent.AccessoryOpened(true)).state
            }
        }
        assertEquals(listOf(1_000L, 4_000L), delays)
        assertEquals(DiagnosisCode.TRANSPORT_FAILURE, ended(s))
        // Not retried: refusal, detach, stop.
        for (code in listOf(
            DiagnosisCode.IDENTITY_REJECTED,
            DiagnosisCode.STOPPED_BY_USER,
            DiagnosisCode.NO_IDENTITY
        )) {
            assertTrue(
                machine.next(
                    LinkState.Streaming(true),
                    LinkEvent.SessionEnded(Diagnosis(code))
                ).state is LinkState.Ended
            )
        }
        // Stop or detach while waiting to reconnect ends it.
        val waiting = LinkState.Reconnecting(1, 1_000, Diagnosis(DiagnosisCode.TRANSPORT_FAILURE))
        assertEquals(DiagnosisCode.STOPPED_BY_USER, ended(machine.next(waiting, LinkEvent.StopPressed).state))
        try {
            ReconnectPolicy(retryOn = setOf(DiagnosisCode.DETACHED))
            throw AssertionError("detach must not be retryable")
        } catch (_: IllegalArgumentException) {
        }
    }

    private val drop = Diagnosis(DiagnosisCode.HEAD_UNIT_SILENT, SessionStage.STREAMING)

    @Test
    fun aStreamThatEndsWithoutAGoodbyeIsADropButAReportedDetachIsNot() {
        val machine = LinkMachine()
        val gone = LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.DETACHED, SessionStage.STREAMING, "the stream ended"))
        val s = machine.next(LinkState.Streaming(true), gone).state
        assertTrue("$s", s is LinkState.Reconnecting && s.isReconnecting)
        // Android's detach, before or after the stream's end was noticed, ends it for good.
        assertEquals(DiagnosisCode.DETACHED, ended(machine.next(LinkState.Streaming(true), LinkEvent.Detached).state))
        assertEquals(DiagnosisCode.DETACHED, ended(machine.next(s, LinkEvent.Detached).state))
        for (code in listOf(DiagnosisCode.HEAD_UNIT_ENDED, DiagnosisCode.STOPPED_BY_USER)) {
            assertEquals(code, ended(machine.next(LinkState.Streaming(true), LinkEvent.SessionEnded(Diagnosis(code))).state))
        }
    }

    @Test
    fun aFirstConnectionThatNeverCameUpIsReportedNotRetried() {
        val machine = LinkMachine()
        for (stage in SessionStage.entries.filter { it < SessionStage.DISPLAY }) {
            val failure = Diagnosis(DiagnosisCode.TRANSPORT_FAILURE, stage)
            val s = machine.next(LinkState.Connecting(stage), LinkEvent.SessionEnded(failure)).state
            assertEquals(LinkState.Ended(failure), s)
        }
        assertEquals(DiagnosisCode.ACCESSORY_NOT_OFFERED, ended(machine.next(LinkState.Opening(), LinkEvent.AccessoryOpened(false)).state))
        // Up, but the car was still showing its own screen.
        val waiting = LinkState.Connecting(SessionStage.DISPLAY)
        assertTrue(machine.next(waiting, LinkEvent.SessionEnded(drop)).state is LinkState.Reconnecting)
    }

    @Test
    fun aFailedAttemptCountsWhateverStoppedItAndTheEndNamesTheOriginalDrop() {
        val machine = LinkMachine()
        var s = machine.next(LinkState.Streaming(true), LinkEvent.SessionEnded(drop)).state
        s = machine.next(s, LinkEvent.ReconnectDue).state
        assertEquals(LinkState.Opening(1, drop), s)
        s = machine.next(s, LinkEvent.AccessoryOpened(false)).state
        s as LinkState.Reconnecting
        assertEquals(Triple(2, 3_000L, drop), Triple(s.attempt, s.delayMillis, s.after))
        assertEquals("what ended last is told apart", DiagnosisCode.ACCESSORY_NOT_OFFERED, s.latest.code)
        s = machine.next(machine.next(s, LinkEvent.ReconnectDue).state, LinkEvent.AccessoryOpened(true)).state
        assertEquals(LinkState.Connecting(SessionStage.AWAITING_VERSION, 2, drop), s)
        s = machine.next(s, LinkEvent.SessionEnded(Diagnosis(DiagnosisCode.NO_VERSION_REQUEST))).state
        assertEquals(3, (s as LinkState.Reconnecting).attempt)
        val end = machine.next(machine.next(s, LinkEvent.ReconnectDue).state, LinkEvent.AccessoryOpened(false)).state
        end as LinkState.Ended
        assertEquals(drop.code to 3, end.diagnosis.code to end.attempts)
        assertTrue(end.diagnosis.detail!!, "last attempt: L01" in end.diagnosis.detail!!)
        assertEquals(DiagnosisCode.ACCESSORY_NOT_OFFERED, end.latest.code)
    }

    @Test
    fun anAnswerNoAttemptCanChangeEndsItAtOnce() {
        val machine = LinkMachine()
        val again = LinkState.Connecting(SessionStage.AUTH, 1, drop)
        for (code in ReconnectPolicy.FINAL) {
            val s = machine.next(again, LinkEvent.SessionEnded(Diagnosis(code))).state
            assertEquals(LinkState.Ended(Diagnosis(code)), s)
        }
    }

    @Test
    fun aSettledConnectionGetsItsAttemptsBackAndAReturningCarIsNotKeptWaiting() {
        val machine = LinkMachine()
        assertEquals(LinkState.Streaming(true), machine.next(LinkState.Streaming(true, attempt = 3), LinkEvent.Settled).state)
        val last = machine.next(LinkState.Streaming(true, attempt = 3), LinkEvent.SessionEnded(drop)).state as LinkState.Ended
        assertEquals("dropped again too soon", 3, last.attempts)
        val waiting = LinkState.Reconnecting(2, 3_000, drop)
        val step = machine.next(waiting, LinkEvent.AccessoryAttached(permitted = true))
        assertEquals(LinkState.Opening(2, drop) to listOf(LinkEffect.OpenAccessory), step.state to step.effects)
        assertEquals(waiting, machine.next(waiting, LinkEvent.AccessoryAttached(permitted = false)).state)
    }

    @Test
    fun everyCodeIsStableDistinctAndExplainable() {
        val codes = DiagnosisCode.entries
        assertEquals(codes.size, codes.map { it.code }.toSet().size)
        assertEquals(codes.size, codes.map { it.sentence(SessionStage.HANDSHAKE) }.toSet().size)
        for (c in codes) {
            val s = c.sentence(null)
            assertTrue(c.name, s.length in 10..140 && !s.contains("%s"))
        }
        assertEquals(
            "The connection failed while setting up encryption.",
            DiagnosisCode.TRANSPORT_FAILURE.sentence(SessionStage.HANDSHAKE)
        )
        assertEquals("L01", DiagnosisCode.ACCESSORY_NOT_OFFERED.code)
        assertEquals("L16", DiagnosisCode.STOPPED_BY_USER.code)
    }
}
