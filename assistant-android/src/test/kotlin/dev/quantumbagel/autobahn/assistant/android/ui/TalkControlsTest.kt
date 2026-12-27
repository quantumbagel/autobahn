// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.settings.SETTINGS_ORDER
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.settings.testResultStatus
import dev.quantumbagel.autobahn.assistant.android.settings.testResultText
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Talk panel's one round button and its quiet Start over: Stop is offered only while there is something to stop,
 * Start over (End) only when there is a conversation to forget and nothing is in progress. Plus the pure word
 * mappings the panel and the settings use.
 */
class TalkControlsTest {
    private val ready = TalkUiState(availability = TalkAvailability.READY)
    private val question = ConfirmationUi(1, ConsequenceKind.START_NAVIGATION, "Start route?")
    private val talked = TalkReducer.youSaid(ready, "hello", InputMode.TYPED).copy(busy = false)

    @Test
    fun `voice turns stay small but a pending decision cannot be minimized`() {
        for (mic in MicState.entries) {
            val state = ready.copy(mic = mic)
            assertFalse(talkDetailsVisible(state, expanded = false))
            assertTrue(talkDetailsVisible(state, expanded = true))
        }
        val pending = ready.copy(confirmation = ConfirmationUi(1, ConsequenceKind.START_NAVIGATION, "Start route?"))
        assertTrue(talkDetailsVisible(pending, expanded = false))
        assertFalse(talkDetailsVisible(pending.copy(confirmation = null), expanded = false))
        assertFalse(talkDetailsVisible(TalkUiState(), expanded = true))
    }

    @Test
    fun `the bar previews this turn only and prioritizes problems and active control`() {
        val reply = TalkReducer.replyDelta(talked, "Hello there")
        assertEquals("Hello there", barReply(reply)?.text)
        assertNull(barReply(reply.copy(mic = MicState.LISTENING)))
        assertNull(barReply(reply.copy(controlling = "Tunes")))
        assertNull(barReply(reply.copy(micProblem = AudioProblem.FOCUS_LOST)))
        assertNull(barReply(TalkReducer.youSaid(reply, "Next request", InputMode.TYPED)))
    }

    @Test
    fun `the round button is Talk when idle, Stop listening while the microphone is open, Stop while working`() {
        assertEquals(TalkButton.TALK, talkButton(ready))
        for (m in listOf(MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH)) {
            assertEquals("$m", TalkButton.STOP_LISTENING, talkButton(ready.copy(mic = m)))
        }
        assertEquals(TalkButton.STOP, talkButton(ready.copy(mic = MicState.THINKING)))
        assertEquals(TalkButton.STOP, talkButton(ready.copy(mic = MicState.SPEAKING, busy = true)))
        assertEquals(TalkButton.STOP, talkButton(ready.copy(mic = MicState.SPEAKING, controlling = "Tunes")))
        assertEquals(TalkButton.STOP, talkButton(ready.copy(busy = true)))
        assertEquals(TalkButton.STOP, talkButton(ready.copy(controlling = "Tunes")))
        assertEquals(
            TalkButton.STOP,
            talkButton(ready.copy(confirmation = ConfirmationUi(1, ConsequenceKind.REMEMBER_PREFERENCE, "Remember x"))),
        )
        // A microphone that cannot open is not something to stop.
        assertEquals(TalkButton.TALK, talkButton(ready.copy(mic = MicState.ERROR)))
        assertEquals(TalkButton.TALK, talkButton(ready.copy(mic = MicState.MUTED_BY_POLICY)))
    }

    @Test
    fun `stop listening is the rail's Talk, Stop is Stop`() {
        assertEquals(TalkIntent.Talk, TalkButton.TALK.intent())
        assertEquals(TalkIntent.Talk, TalkButton.STOP_LISTENING.intent())
        assertEquals(TalkIntent.Stop, TalkButton.STOP.intent())
    }

    @Test
    fun `a finished reply is only silenced, except where the voice service cannot do that alone`() {
        val speaking = ready.copy(mic = MicState.SPEAKING)
        assertEquals(TalkButton.STOP_SPEAKING, talkButton(speaking))
        assertEquals(TalkIntent.Silence, talkButton(speaking).intent())
        assertEquals(TalkButton.STOP, talkButton(speaking.copy(geminiLive = true)))
        assertEquals("a question is declined", TalkButton.STOP, talkButton(speaking.copy(confirmation = question)))
    }

    @Test
    fun `a paused microphone offers no press that does nothing`() {
        val muted = ready.copy(mic = MicState.MUTED_BY_POLICY)
        assertFalse(canPress(muted))
        assertTrue("work can still be stopped", canPress(muted.copy(busy = true)))
        for (mic in MicState.entries - MicState.MUTED_BY_POLICY) assertTrue("$mic", canPress(ready.copy(mic = mic)))
        for (live in listOf(false, true)) {
            assertEquals(R.string.assistant_mic_muted, stateWord(muted.copy(geminiLive = live)))
            assertEquals(R.string.assistant_mic_waits, voiceNote(muted.copy(geminiLive = live), false, minimized = true))
        }
        assertEquals(R.string.assistant_answer_touch, answerHint(muted.copy(confirmation = question)))
    }

    @Test
    fun `the open microphone says whether a press drops or finishes what is said`() {
        assertEquals(R.string.assistant_stop_listening, stopListeningLabel(ready.copy(mic = MicState.LISTENING)))
        assertEquals(R.string.assistant_done_speaking, stopListeningLabel(ready.copy(mic = MicState.HEARING_SPEECH)))
        assertEquals(R.string.assistant_stop_declines, stopLabel(ready.copy(confirmation = question)))
        assertEquals(R.string.assistant_stop, stopLabel(ready.copy(busy = true)))
    }

    @Test
    fun `start over is offered only with a conversation and nothing in progress`() {
        assertFalse("nothing to forget", canStartOver(ready))
        assertTrue(canStartOver(talked))
        assertFalse("listening", canStartOver(talked.copy(mic = MicState.LISTENING)))
        assertFalse("working", canStartOver(talked.copy(busy = true)))
        assertFalse("speaking", canStartOver(talked.copy(mic = MicState.SPEAKING)))
        assertFalse("a recording has its own way out", canStartOver(talked.copy(recordedSteps = 0)))
        assertFalse("off", canStartOver(talked.copy(availability = TalkAvailability.OFF)))
        assertFalse("after End", canStartOver(TalkReducer.ended(talked)))
    }

    @Test
    fun `the header says nothing when idle and one word otherwise`() {
        assertNull(stateWord(ready))
        assertNull(stateWord(talked))
        assertNull("off", stateWord(TalkUiState(mic = MicState.LISTENING)))
        assertEquals(R.string.assistant_mic_listening, stateWord(ready.copy(mic = MicState.LISTENING)))
        assertEquals(R.string.assistant_mic_listening, stateWord(ready.copy(mic = MicState.HEARING_SPEECH)))
        assertEquals(R.string.assistant_mic_thinking, stateWord(ready.copy(busy = true)))
        assertEquals(R.string.assistant_mic_speaking, stateWord(ready.copy(mic = MicState.SPEAKING)))
        assertEquals(R.string.assistant_mic_working, stateWord(ready.copy(busy = true, controlling = "Tunes")))
        assertEquals(R.string.assistant_talk_answer, stateWord(ready.copy(mic = MicState.THINKING, confirmation = question)))
        for (live in listOf(false, true)) {
            assertNull("the problem line says why", stateWord(ready.copy(mic = MicState.ERROR, geminiLive = live)))
        }
        assertEquals(R.string.assistant_talk_idle, idleTitle(ready))
        assertEquals(R.string.assistant_mic_off, idleTitle(ready.copy(mic = MicState.ERROR)))
        assertEquals(R.string.assistant_mic_off, idleTitle(ready.copy(notice = TalkNotice.LIVE_NO_SPEECH)))
    }

    @Test
    fun `every failure and problem has its sentence and at most one action`() {
        assertEquals(TalkAction.TRY_AGAIN, failureAction(FailureKind.NETWORK))
        assertEquals(TalkAction.OPEN_SETTINGS, failureAction(FailureKind.AUTH))
        assertEquals(TalkAction.NONE, failureAction(FailureKind.TRUNCATED))
        FailureKind.entries.forEach { failureAction(it) }
        assertEquals(AudioProblem.entries.size, AudioProblem.entries.map(::problemText).toSet().size)
        assertEquals(TalkAction.TRY_AGAIN, problemAction(AudioProblem.RECOGNIZER_ERROR))
        assertEquals(TalkNotice.entries.size, TalkNotice.entries.map(::noticeText).toSet().size)
    }

    @Test
    fun `a problem offers only what works on that display`() {
        for (p in listOf(AudioProblem.PERMISSION_DENIED, AudioProblem.PERMISSION_REVOKED)) {
            assertEquals(problemText(p) to TalkAction.ALLOW_MICROPHONE, shownProblem(p, car = false))
            assertEquals(R.string.assistant_problem_needs_phone to TalkAction.TRY_AGAIN, shownProblem(p, car = true))
        }
        assertEquals(
            "the phone can be typed on",
            R.string.assistant_recognition_unavailable, shownProblem(AudioProblem.RECOGNIZER_UNAVAILABLE, car = false).first,
        )
        val setup = shownNotice(ready, TalkNotice.LIVE_SETUP, car = true, carMicrophone = true)
        assertEquals(R.string.assistant_notice_live_setup_car, setup.first)
        assertEquals(TalkAction.TRY_AGAIN, noticeAction(TalkNotice.LIVE_NO_SPEECH))
        assertEquals("it goes on by itself", TalkAction.NONE, noticeAction(TalkNotice.LIVE_RECONNECTING))
    }

    @Test
    fun `try again repeats a typed request, listens for a spoken one and never repeats an action`() {
        val typed = TalkReducer.youSaid(ready, "find a charger", InputMode.TYPED)
        assertEquals(TalkIntent.Send("find a charger"), retryIntent(typed))
        assertEquals(TalkIntent.Talk, retryIntent(TalkReducer.youSaid(ready, "find a charger", InputMode.SPEECH)))
        assertEquals(TalkIntent.Talk, retryIntent(ready))
        val failed = ConversationEntry.Reply(9, "", TurnStatus.PROVIDER_FAILED, emptyList(), false)
        assertEquals(TalkIntent.Send("find a charger"), retryIntent(typed.copy(entries = typed.entries + failed)))
        val acted = failed.copy(report = listOf("layout_place: ok - Placed Tunes."))
        assertNull(retryIntent(typed.copy(entries = typed.entries + acted)))
    }

    @Test
    fun `a failure is said once, by the line with its action`() {
        val reply = ConversationEntry.Reply(9, "", TurnStatus.PROVIDER_FAILED, emptyList(), false)
        val s = talked.copy(entries = talked.entries + reply, failure = TurnFailure(FailureKind.NETWORK))
        assertTrue(failureShown(s, reply))
        assertFalse("an older one", failureShown(s.copy(entries = s.entries + reply.copy(id = 10)), reply))
        assertFalse("Live cleared it", failureShown(s.copy(failure = null), reply))
        assertFalse("a notice is shown instead", failureShown(s.copy(notice = TalkNotice.LIVE_CONNECTION), reply))
        assertFalse(failureShown(s, reply.copy(status = TurnStatus.PARTIAL)))
    }

    @Test
    fun `a notice about one attempt goes with the next request, one about what goes on stays`() {
        for (n in TalkNotice.entries) {
            val after = TalkReducer.youSaid(ready.copy(notice = n), "hello", InputMode.TYPED).notice
            assertEquals("$n", n.takeUnless { it.passing }, after)
        }
        assertFalse(TalkNotice.LIVE_UNREACHABLE.passing)
        assertFalse(TalkNotice.WORKFLOW_NOT_SENT.passing)
    }

    @Test
    fun `the affirmative answer is a verb only where the kind says exactly what happens`() {
        assertEquals(R.string.assistant_confirm_remember, confirmVerb(ConsequenceKind.REMEMBER_PREFERENCE))
        assertEquals(R.string.assistant_confirm_delete, confirmVerb(ConsequenceKind.DELETE_AUTOMATION))
        // A navigation request may only show a place; an in-app step or a payment is said in the sentence.
        assertEquals(R.string.assistant_confirm_yes, confirmVerb(ConsequenceKind.START_NAVIGATION))
        assertEquals(R.string.assistant_confirm_yes, confirmVerb(ConsequenceKind.SPEND_MONEY))
        assertEquals(R.string.assistant_confirm_allow, confirmVerb(ConsequenceKind.ALLOW_APP))
        assertEquals(R.string.assistant_confirm_yes, confirmVerb(ConsequenceKind.UNCLASSIFIED_APP_ACTION))
    }

    @Test
    fun `a workflow is saved and forgotten, and what a yes lasts for is said`() {
        fun asked(kind: ConsequenceKind, tool: String) = ConfirmationUi(1, kind, "x", tool)
        val save = asked(ConsequenceKind.REMEMBER_PREFERENCE, "workflow")
        assertEquals(R.string.assistant_confirm_save, confirmVerb(save))
        assertNull("it stays on the phone", confirmNote(save))
        assertEquals(R.string.assistant_confirm_forget, confirmVerb(asked(ConsequenceKind.DELETE_CONTENT, "workflow")))
        val remember = asked(ConsequenceKind.REMEMBER_PREFERENCE, "remember_preference")
        assertEquals(R.string.assistant_confirm_remember, confirmVerb(remember))
        assertEquals(R.string.assistant_confirm_shared, confirmNote(remember))
        assertEquals(R.string.assistant_confirm_delete, confirmVerb(asked(ConsequenceKind.DELETE_CONTENT, "app_action")))
        assertEquals(R.string.assistant_confirm_lasts, confirmNote(asked(ConsequenceKind.ALLOW_APP, "app_action")))
    }

    /** No Compose test harness on the JVM: the source shows that the question says it. */
    @Test
    fun `a step that can cost money says so before it is approved`() {
        val source = File("src/main/kotlin/dev/quantumbagel/autobahn/assistant/android/ui/TalkSurface.kt").readText()
        val question = source.substring(source.indexOf("private fun Confirmation("), source.indexOf("private fun QuestionLine("))
        assertTrue(question.contains("c.kind == ConsequenceKind.SPEND_MONEY"))
        assertTrue(question.indexOf("assistant_confirm_cost") in 0 until question.indexOf("c.whatWillHappen"))
    }

    @Test
    fun `a report line shows its message without the tool and status`() {
        assertEquals("Placed Tunes.", reportLine("layout_place: ok - Placed Tunes."))
        assertEquals("a - b", reportLine("x: committed - a - b"))
        assertNull(reportLine("web_search: ok"))
        assertNull(reportLine("web_search: ok - "))
    }

    @Test
    fun `the report adds only what the reply does not say`() {
        val report = listOf("layout_place: ok - Placed Tunes.", "layout_swap: rejected - No room.", "web_search: ok")
        val reply = ConversationEntry.Reply(1, "Placed Tunes.", TurnStatus.PARTIAL, report, false)
        assertEquals(listOf("No room."), extraLines(reply))
        assertEquals(listOf("Placed Tunes.", "No room."), extraLines(reply.copy(text = "")))
    }

    @Test
    fun `the settings list follows what a person looks for, and every page is reachable`() {
        assertEquals(
            listOf(
                SettingsPage.VOICE, SettingsPage.PROVIDER, SettingsPage.SEARCH, SettingsPage.MEMORY, SettingsPage.APPS,
                SettingsPage.MEDIA, SettingsPage.ASSISTED_CONTROL, SettingsPage.PRIVACY,
            ),
            SETTINGS_ORDER,
        )
        assertEquals(SettingsPage.entries.toSet() - SettingsPage.MAIN, SETTINGS_ORDER.toSet())
    }

    @Test
    fun `a connection test says what happened, with the status only as a detail`() {
        val reasons = Unreachable.entries.map { testResultText(ConnectionTestResult.Unreachable(it)) }
        assertEquals(Unreachable.entries.size, reasons.toSet().size)
        assertEquals(401, testResultStatus(ConnectionTestResult.Unauthorized(401)))
        assertNull(testResultStatus(ConnectionTestResult.Ok))
        assertNull(testResultStatus(ConnectionTestResult.Unreachable(Unreachable.TLS)))
    }
}
