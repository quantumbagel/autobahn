// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTalkTest {
    private val ready =
        TalkUiState(availability = TalkAvailability.READY, recognition = RecognitionMode.RECOGNIZER_SERVICE)
    private val live = ready.copy(geminiLive = true)
    private val decision = ConfirmationUi(7, ConsequenceKind.PLACE_CALL, "Call Sam?")

    @Test
    fun `final captions are speech history only and skip blank sides`() {
        val before = live.copy(
            confirmation = decision, clarification = ClarificationUi("Which Sam?", emptyList()),
            failure = TurnFailure(FailureKind.NETWORK), notice = TalkNotice.LIVE_CONNECTION,
        )
        assertSame(before, TalkReducer.liveTranscript(before, "  ", "\n"))
        val input = TalkReducer.liveTranscript(before, " hello ", "")
        val output = TalkReducer.liveTranscript(input, " ", " hi ")
        val pair = listOf(
            ConversationEntry.You(1, "hello", InputMode.SPEECH),
            ConversationEntry.Reply(2, "hi", null, emptyList(), streaming = false),
        )
        assertEquals(before.copy(entries = pair, nextId = 3), output)
        assertEquals(output, TalkReducer.liveTranscript(before, "hello", "hi"))
    }

    @Test
    fun `a task stream stays last and finishes once under its original id`() {
        val task = TalkReducer.youSaid(live, "search", InputMode.TYPED).copy(agentWorking = true)
        val partial = TalkReducer.replyDelta(task, "one")
        val spoken = TalkReducer.liveTranscript(partial, "status?", "Still looking")
        assertTrue(spoken.busy && spoken.agentWorking)
        assertSame(partial.entries.last(), spoken.entries.last())
        assertEquals(listOf(1L, 3L, 4L, 2L), spoken.entries.map { it.id })
        val more = TalkReducer.replyDelta(spoken, " match")
        assertEquals("one match", (more.entries.last() as ConversationEntry.Reply).text)
        val outcome = TurnOutcome(1, 1, InputMode.TYPED, TurnStatus.COMPLETED, "Done", emptyList(), emptyList())
        val finished = TalkReducer.turnFinished(more, outcome, null)
        assertEquals(spoken.entries.dropLast(1), finished.entries.dropLast(1))
        assertEquals(
            ConversationEntry.Reply(2, "Done", TurnStatus.COMPLETED, emptyList(), false),
            finished.entries.last()
        )
        assertEquals(5L, finished.nextId)
    }

    @Test
    fun `live history drops only the oldest entries even with a partial reply`() {
        val task = TalkReducer.replyDelta(live, "partial")
        var state = task
        repeat(TalkReducer.MAX_ENTRIES) { state = TalkReducer.liveTranscript(state, "in", "out") }
        assertEquals(TalkReducer.MAX_ENTRIES, state.entries.size)
        assertEquals(TalkReducer.MAX_ENTRIES + 1, state.hiddenEarlier)
        assertSame(task.entries.single(), state.entries.last())
        assertEquals(state.entries.size, state.entries.distinctBy { it.id }.size)
    }

    @Test
    fun `a working agent has distinct Stop and Talk actions even between voice turns`() {
        val working = TalkReducer.liveTranscript(live, "search", "OK").copy(agentWorking = true)
        assertEquals(R.string.assistant_mic_working, stateWord(working))
        assertFalse(canStartOver(working))
        for (mic in listOf(MicState.OFF, MicState.THINKING, MicState.SPEAKING)) {
            val state = working.copy(mic = mic, busy = mic != MicState.OFF)
            assertEquals(TalkIntent.Stop, talkButton(state).intent())
            assertEquals(TalkIntent.Talk, secondaryButton(state)?.intent())
        }
        for (mic in listOf(MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH)) {
            assertEquals(TalkButton.STOP_LISTENING, talkButton(live.copy(mic = mic)))
            assertEquals(TalkIntent.Stop, secondaryButton(live.copy(mic = mic))?.intent())
            assertEquals(TalkIntent.Stop, talkButton(working.copy(mic = mic)).intent())
            assertEquals(TalkButton.STOP_LISTENING, secondaryButton(working.copy(mic = mic)))
        }
        assertTrue(canStartOver(TalkReducer.stopped(working)))
        assertFalse(TalkReducer.ended(working).agentWorking)
    }

    @Test
    fun `a confirmation takes priority over every voice phase`() {
        for (mic in MicState.entries) {
            val state = live.copy(mic = mic, agentWorking = true, confirmation = decision)
            assertTrue(talkDetailsVisible(state, expanded = false))
            assertEquals(TalkIntent.Stop, talkButton(state).intent())
            val voice = when (mic) {
                MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH -> TalkButton.STOP_LISTENING
                MicState.MUTED_BY_POLICY -> null
                else -> TalkButton.TALK
            }
            assertEquals("a yes or no can be said", voice, secondaryButton(state))
            assertFalse(canInterruptReply(state))
        }
    }

    @Test
    fun `only actual capture claims streaming on car and phone regardless of Android recognizer`() {
        for (car in listOf(false, true)) for (minimized in listOf(false, true)) {
            for (mic in MicState.entries) {
                val note = voiceNote(live.copy(mic = mic), car, minimized)
                val expected = when (mic) {
                    MicState.LISTENING, MicState.HEARING_SPEECH ->
                        if (car) R.string.assistant_live_streaming_car else R.string.assistant_live_streaming

                    MicState.MUTED_BY_POLICY -> R.string.assistant_mic_waits
                    else -> R.string.assistant_live_voice_short
                }
                assertEquals("$mic car=$car minimized=$minimized", expected, note)
            }
        }
        assertEquals(R.string.assistant_live_voice_detail, voiceDetail(live))
        assertNull(voiceDetail(live.copy(agentWorking = true)))
        assertEquals("the words of every mode", R.string.assistant_mic_thinking, stateWord(live.copy(mic = MicState.THINKING)))
        assertEquals(R.string.assistant_mic_speaking, stateWord(live.copy(mic = MicState.SPEAKING)))
        assertNull(secondaryButton(ready.copy(mic = MicState.LISTENING)))
    }

    @Test
    fun `Android speech says whose microphone is open and who hears it, on either route`() {
        fun note(recognition: RecognitionMode, mic: MicState, car: Boolean, minimized: Boolean = false) =
            voiceNote(TalkUiState(TalkAvailability.READY, mic, recognition = recognition), car, minimized)

        val open = MicState.LISTENING
        val service = RecognitionMode.RECOGNIZER_SERVICE
        val device = RecognitionMode.ON_DEVICE
        assertEquals(R.string.assistant_hears_phone_service, note(service, open, car = false, minimized = true))
        assertEquals(R.string.assistant_hears_car_service, note(service, open, car = true, minimized = true))
        assertEquals(R.string.assistant_hears_phone_device, note(device, open, car = false))
        assertEquals(R.string.assistant_hears_car_device, note(device, open, car = true))
        for (mic in MicState.entries - setOf(open, MicState.HEARING_SPEECH, MicState.MUTED_BY_POLICY)) {
            assertEquals("$mic is not open", R.string.assistant_hears_service_later, note(service, mic, car = false))
            assertNull("$mic", note(device, mic, car = false))
        }
        assertEquals("the terms are one press away", R.string.assistant_recognition_service, voiceDetail(ready))
    }
}
