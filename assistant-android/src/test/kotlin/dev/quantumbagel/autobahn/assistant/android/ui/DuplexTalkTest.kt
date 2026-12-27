// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** What the Talk surface says and offers in duplex Talk, and that Gemini Live's own words stay as they were. */
class DuplexTalkTest {
    private val live = TalkUiState(
        availability = TalkAvailability.READY, recognition = RecognitionMode.RECOGNIZER_SERVICE, geminiLive = true,
    )
    private val duplex = live.copy(duplex = true)
    private val decision = ConfirmationUi(7, ConsequenceKind.PLACE_CALL, "Call Sam?")
    private val open = setOf(MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH)

    @Test
    fun `duplex is off unless asked for`() {
        assertFalse(TalkUiState().duplex)
        assertFalse(live.duplex)
    }

    @Test
    fun `only an open microphone claims streaming, also while a task runs or a question waits`() {
        for (car in listOf(false, true)) for (minimized in listOf(false, true)) for (mic in MicState.entries) {
            for (state in listOf(duplex, duplex.copy(agentWorking = true), duplex.copy(confirmation = decision))) {
                val expected = when {
                    mic == MicState.LISTENING || mic == MicState.HEARING_SPEECH -> R.string.assistant_duplex_streaming
                    mic == MicState.MUTED_BY_POLICY -> R.string.assistant_mic_waits
                    else -> R.string.assistant_duplex_voice_short
                }
                assertEquals("$mic car=$car minimized=$minimized", expected, voiceNote(state.copy(mic = mic), car, minimized))
            }
        }
    }

    @Test
    fun `a waiting question is answered by touch alone`() {
        for (mic in MicState.entries) {
            val state = duplex.copy(mic = mic, agentWorking = true, confirmation = decision)
            assertEquals("Stop declines", TalkIntent.Stop, talkButton(state).intent())
            val expected = if (mic in open) TalkButton.STOP_LISTENING else null
            assertEquals("$mic: no answer by voice is offered", expected, secondaryButton(state))
            assertFalse(canInterruptReply(state))
        }
        assertEquals(R.string.assistant_duplex_answer_hint, answerHint(duplex))
        assertEquals(R.string.assistant_answer_hint, answerHint(live))
        assertEquals(R.string.assistant_answer_hint, answerHint(live.copy(geminiLive = false)))
    }

    @Test
    fun `without a question the controls are those of Gemini Live`() {
        for (mic in MicState.entries) for (working in listOf(false, true)) {
            val state = duplex.copy(mic = mic, agentWorking = working)
            val other = state.copy(duplex = false)
            assertEquals(talkButton(other), talkButton(state))
            assertEquals(secondaryButton(other), secondaryButton(state))
            assertEquals(stateWord(other), stateWord(state))
        }
        assertNull(secondaryButton(duplex))
        assertEquals(R.string.assistant_duplex_voice_detail, voiceDetail(duplex))
    }

    @Test
    fun `the button that can leave the microphone open does not only promise to stop listening`() {
        assertEquals(R.string.assistant_duplex_stop_listening, stopListeningLabel(duplex))
        assertEquals(R.string.assistant_stop_listening, stopListeningLabel(live))
    }

    @Test
    fun `notices name no service and promise no other way of listening`() {
        val own = mapOf(
            TalkNotice.LIVE_RECONNECTING to R.string.assistant_duplex_reconnecting,
            TalkNotice.LIVE_UNREACHABLE to R.string.assistant_notice_live_connection,
        )
        for (n in TalkNotice.entries) assertEquals("$n", own[n] ?: noticeText(n), duplexNoticeText(n))
        assertEquals(R.string.assistant_notice_live_reconnecting, noticeText(TalkNotice.LIVE_RECONNECTING))
    }

    @Test
    fun `with the car's microphone it says that duplex cannot use it, not that audio broke`() {
        for (car in listOf(false, true)) {
            assertEquals(
                R.string.assistant_duplex_no_car to TalkAction.OPEN_SETTINGS,
                shownNotice(duplex, TalkNotice.LIVE_AUDIO, car, carMicrophone = true),
            )
        }
        assertEquals(
            R.string.assistant_notice_live_audio to TalkAction.TRY_AGAIN,
            shownNotice(duplex, TalkNotice.LIVE_AUDIO, car = false, carMicrophone = false),
        )
        assertEquals(R.string.assistant_notice_live_audio, shownNotice(live, TalkNotice.LIVE_AUDIO, true, true).first)
    }
}
