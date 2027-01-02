// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.PcmChunk
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSink
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSynthesizer
import dev.quantumbagel.autobahn.assistant.android.audio.SuppliedAudioSupport
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.ui.ConversationEntry
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkUiState
import dev.quantumbagel.autobahn.assistant.android.ui.stateWord
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.car.audio.InterruptReason
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.car.service.CarAudioFormats
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.assistant.android.ui.showsExamples
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.ui.toRead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Talk lifecycle as the app drives it ([AssistantHost]: open, Close, Back, the car link), over the real runtime
 * and audio ports with recording fakes of the platform. Close is Stop: the running turn is cancelled, a spoken reply
 * stops, capture is released at once, and the conversation stays. Closing by itself is the same for all of this.
 */
class TalkLifecycleTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun TestScope.rig() = TalkRig(this, temp.newFolder().toPath()).ready()

    /** Talk opened on [surface] and listening on whichever microphone the route chose. */
    private fun TalkRig.listening(surface: TalkSurfaceKind) {
        host.openTalk(surface)
        step()
        if (carPorts.isNotEmpty() && car.value.projecting) carRecognizer.ready() else phoneRecognizer.ready()
        step()
        assertEquals(MicState.LISTENING, runtime.talk.value.mic)
        assertTrue("a microphone is open", capturing)
    }

    /** Listening, then an utterance: the turn is at the provider, which has not answered. */
    private fun TalkRig.thinking(surface: TalkSurfaceKind, words: String = "find a charger") {
        endpoint.gate = CompletableDeferred()
        listening(surface)
        if (car.value.projecting) carRecognizer.result(words) else phoneRecognizer.result(words)
        step()
        assertEquals(MicState.THINKING, runtime.talk.value.mic)
        assertEquals(1, endpoint.requests.size)
        assertTrue(runtime.session!!.busy)
    }

    private fun TalkRig.assertClosedAndIdle(how: String) {
        assertNull("$how: Talk is closed", host.openOn.value)
        assertIdle(how)
    }

    private fun TalkRig.assertIdle(how: String, mic: MicState = MicState.OFF) {
        assertFalse("$how: the phone's recognizer is open", phoneCapturing)
        assertFalse("$how: the car's microphone is open", carCapturing)
        assertTrue("$how: the port reports capture closed", runtime.audioClosed)
        assertEquals("$how: indicator", mic, runtime.talk.value.mic)
        assertFalse("$how: the task still runs", runtime.session!!.busy)
    }

    /** Listening, then an utterance answered at once: the reply is being spoken. */
    private fun TalkRig.speaking(surface: TalkSurfaceKind) {
        listening(surface)
        if (car.value.projecting) carRecognizer.result("what time is it") else phoneRecognizer.result("what time is it")
        step()
    }

    private fun TalkRig.said(): List<String> =
        runtime.session!!.messages.filterIsInstance<ModelMessage.User>().map { it.text }

    @Test
    fun closingPhoneTalkWhileListeningReleasesTheMicrophoneAtOnce() = runTest {
        val r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        r.host.closeTalk()
        r.step()
        r.assertClosedAndIdle("close while listening")
    }

    @Test
    fun closingCarTalkWhileListeningReleasesTheCarMicrophoneAtOnce() = runTest {
        val r = rig()
        r.projectRealCar()
        r.listening(TalkSurfaceKind.CAR)
        assertTrue("the car's microphone is the one open", r.carMic.isOpen)
        r.host.closeTalk()
        r.step()
        r.assertClosedAndIdle("close on the car")
        assertEquals("the car microphone channel was closed", r.carMic.opens, r.carMic.closes)
    }

    /** Somebody who knows Talk: one request, and a new conversation. */
    private fun TalkRig.askedBefore() {
        host.onTalkIntent(TalkIntent.Send("what time is it"))
        step()
        host.onTalkIntent(TalkIntent.End)
        step()
        assertTrue(runtime.settings.value.settings.asked)
    }

    @Test
    fun whoNeverAskedSeesWhatCanBeSaidUntilTheyDidAndOneFromThePageWaitsInTheTextField() = runTest {
        val r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        val first = r.runtime.talk.value
        assertTrue("it comes out while it listens", showsExamples(first) && toRead(first))
        assertTrue(first.examples.toString(), "Set a timer for ten minutes" in first.examples)
        r.host.onTalkIntent(TalkIntent.Send("Set a timer for ten minutes", aloud = true))
        r.step()
        assertFalse("the microphone isn't left open", r.capturing)
        assertEquals("answered aloud, as a press in the car asks for", 1, r.voice.spoken.size)
        assertFalse(showsExamples(r.runtime.talk.value))

        r.host.onTalkIntent(TalkIntent.End)
        r.step()
        r.host.closeTalk()
        r.listening(TalkSurfaceKind.PHONE)
        assertTrue("there for who pulls it out", showsExamples(r.runtime.talk.value))
        assertFalse("and in nobody's way", toRead(r.runtime.talk.value))

        r.host.closeTalk()
        r.host.writeTalk("Call Sam")
        r.step()
        assertEquals(TalkSurfaceKind.PHONE to "Call Sam", r.host.openOn.value to r.runtime.talk.value.write)
        assertFalse("nothing was asked for yet", r.capturing || r.runtime.session!!.busy)
        r.host.onTalkIntent(TalkIntent.Written)
        r.step()
        assertNull(r.runtime.talk.value.write)
    }

    @Test
    fun aShortAnswerStaysOnlyWhereSomethingIsMissing() {
        fun answer(status: TurnStatus, text: String = "Music is open.") = TalkUiState(
            TalkAvailability.READY,
            entries = listOf(ConversationEntry.You(1, "open Music and Maps", InputMode.SPEECH), ConversationEntry.Reply(2, text, status, listOf("window_place: ok - Music is open."), false)),
        )
        assertFalse(toRead(answer(TurnStatus.COMPLETED)))
        for (status in listOf(TurnStatus.PARTIAL, TurnStatus.NOT_DONE, TurnStatus.BOUNDED)) assertTrue("$status", toRead(answer(status)))
        assertTrue("without a word of the model's", toRead(answer(TurnStatus.PARTIAL, "")))
    }

    @Test
    fun theWordsSoFarBringTalkOutOnEitherDisplayAndGoWithTheMicrophone() = runTest {
        for (surface in TalkSurfaceKind.entries) {
            val r = rig()
            if (surface == TalkSurfaceKind.CAR) r.projectRealCar()
            r.askedBefore()
            r.listening(surface)
            assertFalse(toRead(r.runtime.talk.value))
            val recognizer = if (surface == TalkSurfaceKind.CAR) r.carRecognizer.listeners.last() else r.phoneRecognizer.listeners.last()
            recognizer.onHearing("close every")
            r.step()
            assertEquals("close every", r.runtime.talk.value.hearing)
            assertTrue(toRead(r.runtime.talk.value))
            // It shows at once that they were heard, long before the recognizer is sure of them.
            assertFalse(r.runtime.talk.value.settled)
            recognizer.onQuiet(true)
            r.step()
            advanceTimeBy(301)
            r.step()
            assertEquals(R.string.assistant_mic_got_it, stateWord(r.runtime.talk.value))
            r.host.closeTalk()
            recognizer.onHearing("close every window")
            r.step()
            assertNull(r.runtime.talk.value.hearing)
            assertFalse(r.runtime.talk.value.settled)
            assertTrue("$surface: kept", r.runtime.talk.value.entries.isEmpty() && r.said().isEmpty())
            r.assertClosedAndIdle("$surface")
        }
    }

    @Test
    fun aRecognizerIsToldTheChosenLanguageAndTheNamesThatAreHere() = runTest {
        val r = rig()
        r.home.appWindowsOn = true
        r.home.send(EditIntent.ChooseContent(PaneId("p1"), PaneContent.App("com.example.music", "Music")))
        r.step()
        r.listening(TalkSurfaceKind.PHONE)
        assertNull("the phone's, unless one is chosen", r.runtime.speechPreferences().language)
        assertTrue(r.runtime.speechPreferences().names.toString(), "Music" in r.runtime.speechPreferences().names)
        r.runtime.onSettingsIntent(SettingsIntent.Open(SettingsPage.VOICE))
        r.step()
        r.runtime.onSettingsIntent(SettingsIntent.SetSpeechLanguage("xx-XX"))
        r.step()
        assertNull("only what the recognizer offers", r.runtime.speechPreferences().language)
        r.runtime.onSettingsIntent(SettingsIntent.SetSpeechLanguage("de-DE"))
        r.step()
        assertEquals("de-DE", r.runtime.speechPreferences().language)
    }

    @Test
    fun closingTalkCancelsTheRunningTurnAndKeepsTheConversation() = runTest {
        for (surface in TalkSurfaceKind.entries) {
            val r = rig()
            if (surface == TalkSurfaceKind.CAR) r.projectRealCar()
            r.thinking(surface)
            r.host.closeTalk()
            r.step()
            r.assertClosedAndIdle("close while thinking on $surface")
            // A provider that answers after Close: dropped, nothing spoken, the microphone stays closed.
            r.endpoint.gate!!.complete(Unit)
            r.step()
            assertTrue("$surface: spoken after Close: ${r.voice.spoken}", r.voice.spoken.isEmpty())
            r.assertClosedAndIdle("late provider answer on $surface")
            val said = r.runtime.session!!.messages.filterIsInstance<ModelMessage.User>().map { it.text }
            assertEquals("$surface: history kept", listOf("find a charger"), said)
            assertTrue(
                "$surface: the conversation is still on the surface",
                r.runtime.talk.value.entries.any { it is ConversationEntry.You },
            )
        }
    }

    @Test
    fun closingTalkWhileAReplyIsSpokenStopsTheSpeech() = runTest {
        val r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        r.phoneRecognizer.result("what time is it")
        r.step()
        assertEquals(MicState.SPEAKING, r.runtime.talk.value.mic)
        assertTrue(r.voice.speaking)
        r.host.closeTalk()
        r.step()
        assertFalse("a spoken reply continues after Close", r.voice.speaking)
        r.assertClosedAndIdle("close while speaking")
        // The engine's late "done" for the stopped reply changes nothing and re-arms nothing.
        r.voice.completions.forEach { it() }
        r.step()
        r.assertClosedAndIdle("late speech completion")
        assertEquals(1, r.phoneRecognizer.starts)
    }

    @Test
    fun aCarMicrophoneProblemIsShownOnTheTalkSurface() = runTest {
        val r = rig()
        r.projectRealCar()
        r.carRecognizer.support = SuppliedAudioSupport.Unavailable("no recognizer")
        r.host.openTalk(TalkSurfaceKind.CAR)
        r.step()
        assertEquals(MicState.ERROR, r.runtime.talk.value.mic)
        assertEquals(AudioProblem.CAR_RECOGNITION_UNAVAILABLE, r.runtime.talk.value.micProblem)
        assertFalse(r.capturing)
    }

    // ------------------------------------------------------------------------------------------- Stop, End

    @Test
    fun stopCancelsTheTaskReleasesCaptureAndKeepsTheConversationWithTalkOpen() = runTest {
        for (surface in TalkSurfaceKind.entries) {
            val r = rig()
            if (surface == TalkSurfaceKind.CAR) r.projectRealCar()
            r.listening(surface)
            r.runtime.onTalkIntent(TalkIntent.Stop)
            r.step()
            r.assertIdle("stop while listening on $surface")

            r.thinking(surface)
            r.runtime.onTalkIntent(TalkIntent.Stop)
            r.step()
            r.assertIdle("stop while thinking on $surface")
            assertEquals("$surface: Talk stays open after Stop", surface, r.host.openOn.value)
            r.endpoint.gate!!.complete(Unit)
            r.step()
            r.assertIdle("late provider answer after Stop on $surface")
            assertEquals("$surface: history kept", listOf("find a charger"), r.said())
        }
    }

    @Test
    fun endAlsoClearsTheConversationsTransientContext() = runTest {
        for (surface in TalkSurfaceKind.entries) {
            val r = rig()
            if (surface == TalkSurfaceKind.CAR) r.projectRealCar()
            r.thinking(surface)
            r.runtime.onTalkIntent(TalkIntent.End)
            r.step()
            r.assertIdle("end on $surface")
            r.endpoint.gate!!.complete(Unit)
            r.step()
            assertTrue("$surface: history cleared", r.runtime.session!!.messages.isEmpty())
            assertTrue("$surface: conversation cleared on the surface", r.runtime.talk.value.entries.isEmpty())
            assertNull(r.runtime.session!!.pendingClarification)
            r.assertIdle("late answer after End on $surface")
        }
    }

    // ------------------------------------------------------------------------------------------- the car link

    @Test
    fun aDisconnectCancelsOutstandingWorkAndReleasesTheMicrophones() = runTest {
        for (surface in TalkSurfaceKind.entries) {
            val r = rig()
            r.projectRealCar()
            r.listening(surface)
            r.host.onCarDisconnected()
            r.step()
            r.assertIdle("disconnect while listening (Talk on $surface)")
            assertEquals("the car microphone channel is closed", r.carMic.opens, r.carMic.closes)

            r.thinking(surface)
            r.host.onCarDisconnected()
            r.step()
            r.assertIdle("disconnect while thinking (Talk on $surface)")
            r.endpoint.gate!!.complete(Unit)
            r.step()
            r.assertIdle("late answer after disconnect (Talk on $surface)")
        }
        // Talk on the phone's own microphone: a car link that drops releases it too.
        val r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        r.host.onCarDisconnected()
        r.step()
        r.assertIdle("disconnect while the phone listens")
    }

    @Test
    fun reconnectingNeverRestartsCaptureOnTheSameOrANewCarSession() = runTest {
        for (newSession in listOf(false, true)) {
            val r = rig()
            r.projectRealCar()
            r.listening(TalkSurfaceKind.CAR)
            val stale = r.carRecognizer.listeners.last()
            r.host.onCarDisconnected()
            r.step()
            if (newSession) {
                // The old session's picture went away; a new session (a new id) projects again.
                r.host.onSurfaceShown(TalkSurfaceKind.CAR, false)
                r.car.value = dev.quantumbagel.autobahn.carlink.CarStatus()
                r.step()
                r.projectRealCar()
            }
            r.host.onCarReconnected()
            r.step()
            stale.onReady()
            r.step()
            r.testScheduler.advanceTimeBy(60_000)
            r.step()
            val how = if (newSession) "new session" else "same session"
            r.assertIdle("reconnect, $how")
            assertEquals("$how: the car recognizer restarted", 1, r.carRecognizer.starts)
            assertEquals("$how: the phone recognizer started", 0, r.phoneRecognizer.starts)
            assertEquals("$how: the car microphone reopened", 1, r.carMic.opens)
            assertEquals("$how: Talk is still open on the car", TalkSurfaceKind.CAR, r.host.openOn.value)
        }
    }

    @Test
    fun theCarSurfaceGoingAwayClosesItsTalk() = runTest {
        val r = rig()
        r.projectRealCar()
        r.thinking(TalkSurfaceKind.CAR)
        // What AppContainer's car listener does: disconnect, then the released surface closes the car's Talk.
        r.host.onCarDisconnected()
        r.host.onSurfaceShown(TalkSurfaceKind.CAR, false)
        r.host.closeTalk()
        r.car.value = dev.quantumbagel.autobahn.carlink.CarStatus()
        r.step()
        r.assertClosedAndIdle("car released")
    }

    // ------------------------------------------------------------------------------------------- permission

    @Test
    fun losingTheMicrophonePermissionDuringCaptureEndsItCleanlyWithAPlainMessageAndNoRetry() = runTest {
        val ways = mapOf<String, TalkRig.() -> Unit>(
            "the recognizer reports it" to { phoneRecognizer.error(dev.quantumbagel.autobahn.assistant.android.audio.SpeechError.PERMISSION) },
            "the app sees it on resume" to {
                permission.isGranted = false
                runtime.onMicPermissionRevoked()
            },
        )
        for ((how, lose) in ways) {
            val r = rig()
            r.listening(TalkSurfaceKind.PHONE)
            r.lose()
            r.step()
            r.testScheduler.advanceTimeBy(60_000)
            r.step()
            r.assertIdle(how, MicState.ERROR)
            assertEquals(how, AudioProblem.PERMISSION_REVOKED, r.runtime.talk.value.micProblem)
            assertEquals("$how: retried", 1, r.phoneRecognizer.starts)
        }

        // The recognizer refuses to record when it starts (SecurityException on the main thread).
        val r = rig()
        var attempts = 0
        r.phoneRecognizer.failStart = { attempts++; SecurityException("not allowed to record") }
        r.host.openTalk(TalkSurfaceKind.PHONE)
        r.step()
        r.testScheduler.advanceTimeBy(60_000)
        r.step()
        r.assertIdle("SecurityException on start", MicState.ERROR)
        assertEquals(AudioProblem.PERMISSION_REVOKED, r.runtime.talk.value.micProblem)
        assertEquals("no retry loop", 1, attempts)

        // The car's recognizer reports the permission gone.
        val c = rig()
        c.projectRealCar()
        c.listening(TalkSurfaceKind.CAR)
        c.carRecognizer.listeners.last()
            .onError(dev.quantumbagel.autobahn.assistant.android.audio.SpeechError.PERMISSION)
        c.step()
        c.assertIdle("car recognizer permission error", MicState.ERROR)
        assertEquals(AudioProblem.PERMISSION_REVOKED, c.runtime.talk.value.micProblem)

        // It's over as soon as the phone hears them.
        c.listening(TalkSurfaceKind.PHONE)
        assertEquals(null, c.runtime.talk.value.micProblem)
    }

    @Test
    fun withoutTheMicrophonePermissionTalkInTheCarSaysSoOnceAndNeverAsksOnThePhone() = runTest {
        val r = rig()
        r.projectRealCar()
        r.permission.isGranted = false
        fun press() {
            r.host.openTalk(TalkSurfaceKind.CAR)
            r.step()
            r.assertIdle("not allowed", MicState.ERROR)
            assertEquals(AudioProblem.PERMISSION_NEEDS_PHONE, r.runtime.talk.value.micProblem)
            r.host.closeTalk()
            r.step()
        }
        repeat(2) { press() }
        assertEquals("nobody looks at the phone now", 0, r.permission.prompts.size)
        assertEquals("aloud once, and shown each time", 1, r.microphoneNotAllowedSaid)
        r.host.onCarGone()
        press()
        assertEquals("another drive", 2, r.microphoneNotAllowedSaid)

        r.permission.isGranted = true
        r.host.openTalk(TalkSurfaceKind.CAR)
        r.step()
        assertTrue(r.carCapturing)
    }

    // ------------------------------------------------------------------------------------------- late callbacks

    private val releases: Map<String, TalkRig.() -> Unit> = mapOf(
        "close" to { host.closeTalk() },
        "closing by itself" to { host.restTalk() },
        "stop" to { runtime.onTalkIntent(TalkIntent.Stop) },
        "end" to { runtime.onTalkIntent(TalkIntent.End) },
        "disconnect" to { host.onCarDisconnected() },
    )

    /** A late path: brings the rig to the point where something is pending, then [late] delivers it after a release. */
    private class Late(val surface: TalkSurfaceKind, val prepare: TalkRig.() -> Unit, val late: TalkRig.() -> Unit)

    private val lates: Map<String, Late> = mapOf(
        "permission answer" to Late(TalkSurfaceKind.PHONE, {
            permission.isGranted = false
            host.openTalk(TalkSurfaceKind.PHONE)
            step()
            assertEquals(MicState.REQUESTING, runtime.talk.value.mic)
        }, { permission.prompts.forEach { it(true) } }),
        "recognizer start queued for the main thread" to Late(TalkSurfaceKind.PHONE, {
            host.openTalk(TalkSurfaceKind.PHONE)
            scope.testScheduler.runCurrent()
            assertEquals(1, main.pending)
        }, { main.run() }),
        "recognizer callbacks" to Late(TalkSurfaceKind.PHONE, { listening(TalkSurfaceKind.PHONE) }, {
            val l = phoneRecognizer.listeners.last()
            l.onReady(); l.onSpeechBegin(); l.onResult("late words"); l.onNoSpeech()
        }),
        "utterance whose turn is queued" to Late(TalkSurfaceKind.PHONE, {
            listening(TalkSurfaceKind.PHONE)
            phoneRecognizer.result("late words")
        }, { }),
        "provider stream completion" to Late(TalkSurfaceKind.PHONE, { thinking(TalkSurfaceKind.PHONE) }, {
            endpoint.gate!!.complete(Unit)
        }),
        "speech completion that would re-arm" to Late(TalkSurfaceKind.PHONE, { speaking(TalkSurfaceKind.PHONE) }, {
            voice.completions.forEach { it() }
        }),
        "car recognizer start (car microphone open) queued" to Late(TalkSurfaceKind.CAR, {
            projectRealCar()
            host.openTalk(TalkSurfaceKind.CAR)
            scope.testScheduler.runCurrent()
            assertEquals(1, main.pending)
        }, { main.run() }),
        "car recognizer callbacks" to Late(TalkSurfaceKind.CAR, {
            projectRealCar()
            listening(TalkSurfaceKind.CAR)
        }, {
            val l = carRecognizer.listeners.last()
            l.onReady(); l.onSpeechBegin(); l.onResult("late words")
        }),
    )

    @Test
    fun everyLateCallbackAfterCloseStopEndOrDisconnectIsIgnored() = runTest {
        for ((what, path) in lates) for ((how, release) in releases) {
            val r = rig()
            r.endpoint.gate = null
            path.prepare(r)
            val requests = r.endpoint.requests.size
            val phoneStarts = r.phoneRecognizer.starts
            val carStarts = r.carRecognizer.starts
            val carOpens = r.carMic.opens
            val spoken = r.voice.spoken.size
            r.release()
            r.step()
            path.late(r)
            r.step()
            r.testScheduler.advanceTimeBy(60_000)
            r.step()
            val case = "$what after $how"
            r.assertIdle(case)
            assertTrue("$case: queued work sent to the provider", r.endpoint.requests.size <= requests)
            assertTrue("$case: the phone recognizer started again", r.phoneRecognizer.starts <= phoneStarts)
            assertTrue("$case: the car recognizer started again", r.carRecognizer.starts <= carStarts)
            assertTrue("$case: the car microphone opened again", r.carMic.opens <= carOpens)
            assertEquals("$case: spoken", spoken, r.voice.spoken.size)
        }
    }

    // ------------------------------------------------------------------------------------------- off screen

    @Test
    fun rotationOrRecreationWhileListeningReleasesCaptureKeepsTalkOpenAndReopensNothing() = runTest {
        for (surface in TalkSurfaceKind.entries) {
            val r = rig()
            if (surface == TalkSurfaceKind.CAR) r.projectRealCar()
            r.listening(surface)
            // The old activity (or the car's picture) goes, then comes back.
            r.host.onSurfaceShown(surface, false)
            r.step()
            r.assertIdle("$surface off screen while listening")
            assertEquals("$surface: Talk stays open", surface, r.host.openOn.value)
            r.host.onSurfaceShown(surface, true)
            r.step()
            r.testScheduler.advanceTimeBy(60_000)
            r.step()
            r.assertIdle("$surface back on screen")
            assertEquals(
                "$surface: recreation restarted capture",
                1,
                if (surface == TalkSurfaceKind.CAR) r.carRecognizer.starts else r.phoneRecognizer.starts
            )
        }
    }

    @Test
    fun talkWhileTheSurfaceIsOffScreenIsRefusedAndAPromptAnsweredAfterRecreationOpensNothing() = runTest {
        val r = rig()
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
        r.host.openTalk(TalkSurfaceKind.PHONE)
        r.step()
        r.assertIdle("talk while off screen")
        assertEquals(0, r.permission.prompts.size)

        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
        r.permission.isGranted = false
        r.host.openTalk(TalkSurfaceKind.PHONE)
        r.step()
        assertEquals(MicState.REQUESTING, r.runtime.talk.value.mic)
        // Recreated while the prompt is up: the old activity's answer arrives once the new one is there.
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
        r.permission.prompts.single().invoke(true)
        r.step()
        r.assertIdle("prompt answered across recreation")
        assertEquals(0, r.phoneRecognizer.starts)
    }

    @Test
    fun aNewHostAttachingBeforeTheOldOneLeavesKeepsOneCaptureWithItsIndicator() = runTest {
        val r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
        r.step()
        assertEquals(MicState.LISTENING, r.runtime.talk.value.mic)
        assertEquals("one capture", 1, r.phoneRecognizer.starts)
        assertTrue(r.phoneCapturing)
    }

    @Test
    fun aTurnInProgressContinuesWhileTheSurfaceIsOffScreen() = runTest {
        val r = rig()
        r.thinking(TalkSurfaceKind.PHONE)
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
        r.step()
        assertTrue("the turn is kept", r.runtime.session!!.busy)
        r.endpoint.gate!!.complete(Unit)
        r.step()
        assertFalse(r.runtime.session!!.busy)
        assertFalse("no capture off screen", r.capturing)
        assertEquals(1, r.phoneRecognizer.starts)
    }

    /** A car that takes a sentence at once and has played it when [played] completes. */
    private class SlowCar : PcmSink {
        val played = CompletableDeferred<Unit>()
        override fun begin(format: PcmFormat) = Unit
        override suspend fun write(chunk: ByteArray) = Unit
        override fun end() = Unit
        override suspend fun drain() = played.await()
        override fun abort() = Unit
    }

    internal object CarVoice : PcmSynthesizer {
        override val available = true
        override fun synthesize(text: String, voice: String?) =
            flowOf(PcmChunk.Format(PcmFormat(24_000, 1)), PcmChunk.Data(ByteArray(2)), PcmChunk.Said(text.length))
    }

    @Test
    fun whatTheCarDidNotPlayIsNotTakenAsHeard() = runTest {
        for ((end, heard) in listOf(ReplyOutcome.Completed(2) to true, ReplyOutcome.Interrupted(InterruptReason.FOCUS_LOST, 2) to false)) {
            val link = object : CarAudioLink {
                override val formats = CarAudioFormats(microphone = AudioConfig(16_000, 16, 1))
                override fun microphone() = emptyFlow<ByteArray>()
                override fun canPlay(source: AudioConfig) = true
                override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome {
                    // It takes all of it faster than it plays.
                    pcm.collect { }
                    return end
                }
            }
            val events = ArrayList<AudioEvent>()
            val seam = CarAudioBridge(link, backgroundScope).seam()!!
            val second = object : PcmSynthesizer by CarVoice {
                override fun synthesize(text: String, voice: String?) =
                    flowOf(PcmChunk.Format(PcmFormat(24_000, 1)), PcmChunk.Data(ByteArray(48_000)), PcmChunk.Said(text.length))
            }
            val port = CarAudioPort(
                seam, null, second, HeldPermission(), backgroundScope, { block -> backgroundScope.launch { block() } }, now = { testScheduler.currentTime },
            )
            port.events = { events += it }
            port.speak("Do you want to answer?", null)
            advanceTimeBy(2_000)
            // The microphone opens by itself only for a question that was heard.
            assertEquals("$end", heard, events.any { it is AudioEvent.Heard })
            assertEquals(AudioEvent.PlaybackFinished, events.last())
        }
    }

    /** A question for the person came up after they said something, and was read to them. */
    private fun TestScope.asked(on: TalkSurfaceKind = TalkSurfaceKind.PHONE, car: SlowCar? = null): TalkRig {
        val phone = if (car == null) RigPhone() else RigPhone(carSpeaker = car, carSynthesizer = CarVoice)
        val r = TalkRig(this, temp.newFolder().toPath(), phone = phone).ready().askingEverything()
        if (on == TalkSurfaceKind.CAR) r.projectRealCar()
        r.endpoint.calls("remember_preference", "key" to "music", "value" to "jazz")
        r.listening(on)
        if (on == TalkSurfaceKind.CAR) r.carRecognizer.result("Remember that I like jazz") else r.phoneRecognizer.result("Remember that I like jazz")
        r.step()
        assertNotNull(r.runtime.talk.value.confirmation)
        return r
    }

    @Test
    fun aQuestionOutlastsRotationAndClosingUntilItsTimeIsOver() = runTest {
        val leaving = mapOf<String, TalkRig.() -> Unit>(
            "closed" to { host.closeTalk() },
            "off screen" to { host.onSurfaceShown(TalkSurfaceKind.PHONE, false) },
        )
        for ((how, leave) in leaving) {
            val r = asked()
            assertEquals("it was read to them", 1, r.voice.spoken.size)
            val question = r.runtime.talk.value.confirmation
            r.leave()
            r.step()
            assertFalse("$how: a hidden question stops speaking", r.voice.speaking)
            r.testScheduler.advanceTimeBy(50_000)
            r.step()
            assertEquals(how, question, r.runtime.talk.value.confirmation)
            assertFalse(how, r.capturing)

            r.host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
            r.host.openTalk(TalkSurfaceKind.PHONE)
            r.step()
            assertEquals("$how: Talk listens for the answer", MicState.REQUESTING, r.runtime.talk.value.mic)
            assertEquals(how, question, r.runtime.talk.value.confirmation)
            r.host.closeTalk()
            r.testScheduler.advanceTimeBy(61_000)
            r.step()
            assertNull("$how: its time is over", r.runtime.talk.value.confirmation)
            r.assertClosedAndIdle(how)
            assertEquals("$how: nothing more is said into a closed Talk", 1, r.voice.spoken.size)
            assertTrue(how, r.runtime.session!!.memory.view().isEmpty())
        }
    }

    @Test
    fun lockingThePhoneEndsItsQuestionButNotOneOfTheCar() = runTest {
        val phone = asked()
        phone.host.closeTalk()
        phone.home.phoneLocked = true
        phone.testScheduler.advanceTimeBy(1_100)
        phone.step()
        assertNull(phone.runtime.talk.value.confirmation)
        phone.assertClosedAndIdle("locked")

        val car = asked()
        car.projectRealCar()
        car.host.openTalk(TalkSurfaceKind.CAR)
        car.home.phoneLocked = true
        car.testScheduler.advanceTimeBy(5_000)
        car.step()
        assertNull("a phone question doesn't follow you into the car", car.runtime.talk.value.confirmation)

        // Asked in the car, it is no business of the phone's lock, whether apps go on there or not, and also once Talk is closed.
        for (goesOn in listOf(true, false)) {
            val r = asked(TalkSurfaceKind.CAR)
            r.home.carGoesOn = goesOn
            r.home.phoneLocked = true
            r.host.closeTalk()
            r.testScheduler.advanceTimeBy(5_000)
            r.step()
            assertNotNull("apps go on: $goesOn", r.runtime.talk.value.confirmation)
        }
    }

    // ------------------------------------------------------------------------------------------- after a question

    /** The question on [on] is over, as the platform reports it. */
    private fun TalkRig.questionSaid() {
        voice.completions[voice.completions.lastIndex].invoke()
        step()
    }

    @Test
    fun afterAQuestionThePhoneListensOnceForTheAnswerAndNotIfTalkIsGone() = runTest {
        val r = asked()
        assertFalse("it doesn't hear itself", r.capturing)
        r.questionSaid()
        assertTrue(r.phoneCapturing)
        r.phoneRecognizer.ready()
        r.step()
        assertEquals("the visible sign", MicState.LISTENING, r.runtime.talk.value.mic)
        r.phoneRecognizer.result("yes")
        r.step()
        assertEquals(listOf("jazz"), r.runtime.session!!.memory.view().map { it.value })

        val silent = asked()
        silent.questionSaid()
        silent.phoneRecognizer.ready()
        silent.phoneRecognizer.listeners.last().onNoSpeech()
        silent.step()
        assertFalse(silent.capturing)
        assertNull("nothing is said about it", silent.runtime.talk.value.notice)
        assertNotNull(silent.runtime.talk.value.confirmation)

        val kept = mapOf<String, TalkRig.() -> Unit>(
            "Talk was closed" to { host.closeTalk() },
            "the phone was locked, which hides Talk" to { home.phoneLocked = true; host.onSurfaceShown(TalkSurfaceKind.PHONE, false) },
            "Stop" to { runtime.onTalkIntent(TalkIntent.Stop) },
        )
        for ((how, change) in kept) {
            val c = asked()
            c.change()
            c.step()
            c.questionSaid()
            assertFalse(how, c.capturing)
            assertEquals(how, 1, c.phoneRecognizer.starts)
        }

        // Stop between the end of the question and the open microphone.
        val opening = asked()
        opening.voice.completions[opening.voice.completions.lastIndex].invoke()
        opening.scope.testScheduler.runCurrent()
        opening.runtime.onTalkIntent(TalkIntent.Stop)
        opening.step()
        assertFalse(opening.capturing)
        opening.assertIdle("Stop while it opened")
    }

    @Test
    fun theCarListensAfterItsQuestionAlsoWithThePhoneLockedAndNotOnceItLeft() = runTest {
        val car = SlowCar()
        val r = asked(TalkSurfaceKind.CAR, car)
        r.home.phoneLocked = true
        r.host.onSurfaceShown(TalkSurfaceKind.PHONE, false)
        r.testScheduler.advanceTimeBy(5_000)
        r.step()
        assertFalse("the car still plays the question", r.capturing)
        car.played.complete(Unit)
        r.step()
        assertTrue(r.carCapturing)
        assertFalse("never the phone's", r.phoneCapturing)
        r.carRecognizer.ready()
        r.carRecognizer.result("no")
        r.step()
        assertNull(r.runtime.talk.value.confirmation)
        assertTrue(r.runtime.session!!.memory.view().isEmpty())

        val gone = SlowCar()
        val left = asked(TalkSurfaceKind.CAR, gone)
        left.host.onCarDisconnected()
        left.step()
        gone.played.complete(Unit)
        left.host.onCarReconnected()
        left.step()
        assertFalse(left.capturing)
        left.assertIdle("the car left")
    }

    // ------------------------------------------------------------------------------------------- failures

    @Test
    fun providerRecognizerSpeechAndCarMicrophoneFailuresEndInACleanIdleState() = runTest {
        // The provider stream fails mid-turn.
        var r = rig()
        r.endpoint.fail = true
        r.listening(TalkSurfaceKind.PHONE)
        r.phoneRecognizer.result("find a charger")
        r.step()
        // A failed voice turn says briefly what failed, then ends idle like any reply.
        assertEquals("the failure line only", 1, r.voice.spoken.size)
        r.voice.completions.removeAt(r.voice.completions.size - 1).invoke()
        r.step()
        r.assertIdle("provider error")

        // The provider does not answer within its timeout.
        r = rig()
        r.thinking(TalkSurfaceKind.PHONE)
        r.testScheduler.advanceTimeBy(61_000) // past the 60 s round bound
        r.step()
        assertEquals("the timeout is said", 1, r.voice.spoken.size)
        r.voice.completions.removeAt(r.voice.completions.size - 1).invoke()
        r.step()
        r.assertIdle("provider timeout")

        // The recognizer fails.
        r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        r.phoneRecognizer.error(dev.quantumbagel.autobahn.assistant.android.audio.SpeechError.NETWORK)
        r.step()
        r.assertIdle("recognizer error", MicState.ERROR)
        assertEquals(AudioProblem.RECOGNIZER_ERROR, r.runtime.talk.value.micProblem)

        // The recognizer never answers, and the platform's wrapper gave up on it.
        r = rig()
        r.listening(TalkSurfaceKind.PHONE)
        r.phoneRecognizer.error(dev.quantumbagel.autobahn.assistant.android.audio.SpeechError.TIMED_OUT)
        r.step()
        r.assertIdle("recognizer that never answers", MicState.ERROR)
        assertEquals(AudioProblem.TIMED_OUT, r.runtime.talk.value.micProblem)

        // No speech engine: the reply is shown, the indicator does not stay on speaking.
        r = rig()
        r.voice.available = false
        r.speaking(TalkSurfaceKind.PHONE)
        r.assertIdle("speech engine unavailable")

        // The speech engine throws when asked to speak (on the main thread).
        r = rig()
        r.voice.failSpeak = true
        r.speaking(TalkSurfaceKind.PHONE)
        r.assertIdle("speech engine failure")
        assertEquals(
            "the reply is still shown",
            "Done.",
            (r.runtime.talk.value.entries.last { it is ConversationEntry.Reply } as ConversationEntry.Reply).text)

        // The car refuses its microphone.
        r = rig()
        r.projectRealCar()
        r.carMic.refuse = true
        r.host.openTalk(TalkSurfaceKind.CAR)
        r.step()
        r.testScheduler.advanceTimeBy(60_000)
        r.step()
        r.assertIdle("car microphone refused", MicState.ERROR)
        assertEquals(AudioProblem.CAR_MICROPHONE_REFUSED, r.runtime.talk.value.micProblem)
        assertEquals("no retry loop", 1, r.carRecognizer.starts)
    }
}
