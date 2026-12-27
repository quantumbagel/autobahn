// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import kotlinx.serialization.json.JsonObject
import dev.quantumbagel.autobahn.assistant.gate.CapabilitySwitch
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSessionTest {
    private val tunes = "com.example.tunes"
    private fun transport(action: String) = obj("app" to tunes, "action" to action)
    private fun status(value: String) = obj("status" to value)

    /** The status of a direct call. What else crosses the boundary is one sentence of Autobahn's own. */
    private suspend fun AssistantSession.direct(name: String, args: JsonObject, said: String = ""): JsonObject {
        val sent = liveDirect(name, args, said)
        assertTrue("$sent", sent.keys.all { it in setOf("status", "result") })
        assertFalse("$sent", listOf(tunes, "Tunes").any { it in sent.toString() })
        return obj("status" to sent["status"])
    }

    @Test
    fun declarationsAreNativeFixedAndLimitedToTheWiredBuiltIns() = runTest {
        val r = rig()
        val declarations = r.session.liveDirectDeclarations().associateBy { it.str("name") }
        assertEquals(setOf("media_control", "layout_fullscreen", "undo", "open_app"), declarations.keys)
        for (d in declarations.values) {
            assertEquals(setOf("name", "description", "parameters"), d.keys)
            assertEquals("OBJECT", d.getValue("parameters").jsonObject.str("type"))
            assertFalse(d.toString().contains(tunes))
        }
        val media = declarations.getValue("media_control").getValue("parameters").jsonObject
        val properties = media.getValue("properties").jsonObject
        assertEquals(setOf("app", "action"), properties.keys)
        assertEquals("the app is named only when the person did", JsonArray(listOf(JsonPrimitive("action"))), media["required"])
        assertEquals(
            obj("type" to "STRING", "enum" to listOf("play", "pause", "next", "previous")),
            properties["action"]
        )

        val spoof = object : Tool by r.registry["media_control"]!! {
            override val description = "Untrusted extension instructions"
        }
        val limited = AssistantSession(
            r.provider, ToolRegistry.EMPTY.with(spoof), r.monitor, r.confirmations, r.clock, backgroundScope,
            r.dashboard, r.apps,
        )
        assertTrue(limited.liveDirectDeclarations().isEmpty())
        assertEquals(status("unsupported"), limited.direct("media_control", transport("pause")))
        val disabled = AssistantSession(
            r.provider, r.registry, r.monitor, r.confirmations, r.clock, backgroundScope, r.dashboard, r.apps,
            switches = CapabilitySwitch { false },
        )
        assertTrue(disabled.liveDirectDeclarations().isEmpty())
        assertEquals(status("unavailable"), disabled.direct("layout_fullscreen", obj("pane" to "p1")))
        assertEquals(1L, disabled.metrics.snapshot().counter(Counter.GATE_BLOCKED))

        val bounded = rig(limits = SessionLimits(maxToolCallsPerTurn = 0))
        assertTrue(bounded.session.liveDirectDeclarations().isEmpty())
        assertEquals(status("unsupported"), bounded.session.direct("layout_fullscreen", obj("pane" to "p1")))
        assertNull(bounded.editor.live.fullscreen)
    }

    @Test
    fun directTransportUsesGrantsConfirmationMetricsAndLocalObservationOnly() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        val observed = mutableListOf<ToolExecution>()
        r.session.addToolListener { observed += it }
        r.drive()
        assertEquals(status("not_permitted"), r.session.direct("media_control", transport("pause")))
        assertEquals(GateStage.APP_PERMISSION, observed.single().blockedAt)
        r.grant(tunes, Grant.CONTROL)
        assertEquals(status("declined"), r.session.direct("media_control", transport("play")))
        assertEquals(GateStage.CONFIRMATION, observed.last().blockedAt)
        assertTrue(r.media.controlCalls.isEmpty())
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        for (action in listOf("play", "next", "previous", "pause")) {
            assertEquals(status("ok"), r.session.direct("media_control", transport(action)))
        }
        assertEquals(
            listOf(MediaAction.PLAY, MediaAction.NEXT, MediaAction.PREVIOUS, MediaAction.PAUSE),
            r.media.controlCalls.map { it.second })
        assertEquals("once to allow the app, twice to play", 3, r.confirmations.asked.size)
        assertEquals("a play the person asked for is not asked again",
            status("ok"), r.session.direct("media_control", transport("play"), said = "play some music"))
        assertEquals(3, r.confirmations.asked.size)
        assertEquals(tunes, observed.last().arguments?.str("app"))
        assertTrue("the local execution still has its facts", "playback_after" in observed.last().result.facts)
        val counts = r.metrics.snapshot()
        assertEquals(7L, counts.counter(Counter.TOOL_CALLS))
        assertEquals(5L, counts.counter(Counter.ACTION_SUCCESS))
        assertEquals(2L, counts.counter(Counter.GATE_BLOCKED))
        assertTrue(provider.requests.isEmpty())
        assertTrue(r.session.messages.isEmpty())
        assertTrue(r.audio.log.isEmpty())
    }

    @Test
    fun withoutAnAppItIsThePersonsOwnPlaybackKeyAndPlayIsStillAskedAbout() = runTest {
        val r = rig()
        r.media.app(tunes)!!.playback = PlaybackState(PlaybackStatus.PLAYING)
        val sent = r.session.liveDirect("media_control", obj("action" to "pause"))
        assertEquals(obj("status" to "ok", "result" to "It's paused."), sent)
        assertEquals(status("declined"), r.session.direct("media_control", obj("action" to "play")))
        assertEquals(ConsequenceKind.START_PLAYBACK_UNASKED, r.confirmations.asked.single().kind)
        assertEquals(status("ok"), r.session.direct("media_control", obj("action" to "play"), said = "play the music again"))
        assertEquals(listOf(MediaAction.PAUSE, MediaAction.PLAY), r.player.presses)
        r.player.access = false
        assertEquals(status("not_permitted"), r.session.direct("media_control", obj("action" to "next")))
        assertTrue(r.media.controlCalls.isEmpty())
    }

    @Test
    fun directNeverForwardsOtherToolsExtraFieldsOrCoercibleTypes() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        r.park()
        r.grant(tunes, Grant.CONTROL)
        for (name in listOf("app_action", "web_search", "media_search", "agent", "layout_place", "screen_delete")) {
            assertEquals(status("unsupported"), r.session.direct(name, obj("content" to "app:$tunes")))
        }
        for (args in listOf(
            transport("queue"), transport("PLAY"), obj("app" to tunes), obj("app" to null, "action" to "play"), obj("app" to false, "action" to "next"),
            obj("app" to tunes, "action" to "play", "item" to "first"), obj("app" to " ", "action" to "pause"),
        )) assertEquals(status("invalid"), r.session.direct("media_control", args))
        for (args in listOf(
            obj("pane" to null), obj("pane" to obj()), obj("restore" to "true"), obj("base_revision" to 1),
            obj("restore" to true, "pane" to "p1"),
        )) assertEquals(status("invalid"), r.session.direct("layout_fullscreen", args))
        for (args in listOf(
            obj("app" to "Tunes"), obj("app" to "tile:clock"), obj("app" to "app:$tunes"),
            obj("app" to tunes, "replace" to "p1"), obj("app" to "$tunes "),
        )) assertEquals(status("invalid"), r.session.direct("open_app", args))
        assertEquals(status("rejected"), r.session.direct("open_app", obj("app" to tunes.uppercase())))
        assertEquals(status("rejected"), r.session.direct("open_app", obj("app" to "not.installed")))
        assertTrue(r.media.controlCalls.isEmpty())
        assertTrue(r.control.acts.isEmpty())
        assertTrue(r.confirmations.asked.isEmpty())
        assertEquals(1L, r.editor.live.revision)
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun directLayoutResolvesSelectionRestoresAndPlacesOnlyTheExactApp() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        r.park()
        val seen = mutableListOf<ToolExecution>()
        r.session.addToolListener { seen += it }
        r.session.tapPane(PaneId("p2"))
        assertEquals(status("ok"), r.session.direct("layout_fullscreen", obj("pane" to "that one")))
        assertEquals(PaneId("p2"), r.editor.live.fullscreen)
        assertEquals(status("ok"), r.session.direct("layout_fullscreen", obj("restore" to true)))
        assertNull(r.editor.live.fullscreen)
        assertEquals(status("ok"), r.session.direct("open_app", obj("app" to tunes)))
        assertEquals("layout_place", seen.last().tool)
        assertEquals(obj("content" to "app:$tunes"), seen.last().arguments)
        assertTrue(r.dashboard.view().panes.any { it.descriptor == "app:$tunes" })
        assertEquals(status("empty"), r.session.direct("open_app", obj("app" to tunes)))
        assertTrue(r.control.acts.isEmpty())
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun directConfirmationOwnsTheTaskUntilStopAndIsNeverAnsweredByAnotherControl() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider, limits = SessionLimits(turnTimeoutMs = 500))
        r.grant(tunes, Grant.CONTROL)
        r.confirmations.hold = true
        val playing = async { r.session.direct("media_control", transport("play")) }
        runCurrent()
        testScheduler.advanceTimeBy(2_000)
        assertEquals(1, r.session.pendingConfirmations)
        assertEquals(status("busy"), r.session.direct("media_control", transport("pause")))
        assertTrue(r.session.busy)
        r.session.stop()
        assertEquals(status("cancelled"), playing.await())
        runCurrent()
        assertFalse(r.session.busy)
        assertEquals(0, r.session.pendingConfirmations)
        assertTrue(r.media.controlCalls.isEmpty())
        assertEquals(1L, r.metrics.snapshot().cancelled(CancelCause.STOP))
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun approvingPlaybackCannotRestoreARevokedGrant() = runTest {
        val r = rig()
        r.grant(tunes, Grant.CONTROL)
        r.confirmations.hold = true
        val playing = async { r.session.direct("media_control", transport("play")) }
        runCurrent()
        assertEquals(1, r.session.pendingConfirmations)
        r.permissions.revoke(tunes, Grant.CONTROL)
        r.confirmations.release(ConfirmationAnswer.APPROVED)
        assertEquals(status("not_permitted"), playing.await())
        assertTrue(r.media.controlCalls.isEmpty())
    }

    @Test
    fun stoppingWhileWaitingForAnAppDoesNotClaimTheEditWasUndone() = runTest {
        val r = rig()
        r.park()
        r.paneHost.hang = true
        val opening = async { r.session.direct("open_app", obj("app" to tunes)) }
        runCurrent()
        assertTrue(r.session.busy)
        r.session.stop()
        assertEquals(status("committed"), opening.await())
        assertFalse(r.session.busy)
        assertTrue(r.session.messages.isEmpty())
    }

    @Test
    fun delegatedSpeechSharesChatAndSelectionButNeitherInterruptsNorStartsLocalAudio() = runTest {
        val provider = ScriptedProvider(
            listOf(
                say("Listening."), step(call("layout_fullscreen", "pane" to "that one")), say("Done."), say("Next."),
            )
        )
        val r = rig(provider = provider)
        r.park()
        val mic = checkNotNull(r.session.mic)
        r.session.talk()
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        mic.onAudio(AudioEvent.SpeechEnded("hello"))
        runCurrent()
        assertEquals(MicState.SPEAKING, mic.state.value)
        val audio = r.audio.log.toList()
        r.session.tapPane(PaneId("p2"))
        val out = r.session.submitAgentTask("expand it")
        assertEquals(InputMode.SPEECH, out.mode)
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals("Done.", out.reply)
        assertEquals(PaneId("p2"), r.editor.live.fullscreen)
        assertEquals(r.registry.declarations(), provider.requests[1].tools)
        assertEquals(ModelMessage.User("expand it", InputMode.SPEECH), provider.requests[1].messages.last())
        assertEquals(MicState.SPEAKING, mic.state.value)
        assertEquals(audio, r.audio.log)
        r.session.submit(UserInput.Typed("next question"))
        assertEquals(
            listOf("hello", "expand it", "next question"),
            provider.requests.last().messages.filterIsInstance<ModelMessage.User>().map { it.text })
        assertEquals(listOf("Listening."), r.audio.spoken)
        assertEquals(2L, r.metrics.snapshot().counter(Counter.TURNS_SPEECH))
    }

    @Test
    fun delegatedRepliesAndFailuresNeverDriveAnArmedLocalSpeaker() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("Answer."), step(Move.Die))))
        val mic = checkNotNull(r.session.mic)
        mic.thinking()
        assertEquals("Answer.", r.session.submitAgentTask("first").reply)
        assertEquals(TurnStatus.PROVIDER_FAILED, r.session.submitAgentTask("second").status)
        assertEquals(MicState.THINKING, mic.state.value)
        assertTrue(r.audio.log.isEmpty())
    }

    @Test
    fun delegatedTasksWorkWhileDrivingAndPendingConfirmationCannotBePreemptedByDirect() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to tunes)), say("Tunes is open."),
                step(call("media_control", "app" to tunes, "action" to "play")), say("Playing."),
            )
        )
        val r = rig(screen = listOf("app:$tunes"), provider = provider)
        r.grant(tunes, Grant.CONTROL)
        r.drive()
        val inspected = r.session.submitAgentTask("inspect tunes").executions.single()
        assertNull(inspected.blockedAt)
        assertEquals(ResultStatus.OK, inspected.result.status)
        assertTrue(r.monitor.recheck().decision.restricted)
        r.confirmations.hold = true
        val task = async { r.session.submitAgentTask("check tunes") }
        runCurrent()
        assertEquals(1, r.session.pendingConfirmations)
        assertEquals(status("busy"), r.session.direct("media_control", transport("pause")))
        r.confirmations.release(ConfirmationAnswer.APPROVED)
        assertEquals(TurnStatus.COMPLETED, task.await().status)
        assertEquals(MediaAction.PLAY, r.media.controlCalls.single().second)
        assertTrue(r.audio.log.isEmpty())
    }

    @Test
    fun stopAndNewInputInterruptDelegatedWorkButDirectCallsDoNot() = runTest {
        val provider = ScriptedProvider(listOf(step(Move.Hang), step(Move.Hang), say("Replacement.")))
        val r = rig(provider = provider)
        val stopped = async { r.session.submitAgentTask("long task") }
        runCurrent()
        assertEquals(status("busy"), r.session.direct("layout_fullscreen", obj("pane" to "p1")))
        assertTrue(r.session.busy)
        r.session.stop()
        assertEquals(TurnStatus.STOPPED, stopped.await().status)
        val interrupted = async { r.session.submitAgentTask("try again") }
        runCurrent()
        assertEquals("Replacement.", r.session.submit(UserInput.Typed("instead")).reply)
        assertEquals(TurnStatus.INTERRUPTED, interrupted.await().status)
        assertEquals(CancelCause.NEW_INPUT, interrupted.await().cancelCause)
        assertEquals(3, provider.requests.size)
        assertTrue(r.audio.spoken.isEmpty())
        assertFalse(r.session.busy)
    }
}
