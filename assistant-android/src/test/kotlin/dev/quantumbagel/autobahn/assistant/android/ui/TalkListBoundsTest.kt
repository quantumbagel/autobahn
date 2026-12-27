// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-29: the Talk list is bounded with a visible marker, and streamed text does not update the state per token. */
class TalkListBoundsTest {
    @Test
    fun `the conversation list keeps the newest entries and counts the dropped ones`() {
        var s = TalkUiState()
        repeat(100) { i ->
            s = TalkReducer.youSaid(s, "question $i", InputMode.TYPED)
            s = TalkReducer.turnFinished(s, TurnOutcome(i.toLong(), 1, InputMode.TYPED, TurnStatus.COMPLETED, "answer $i", emptyList(), emptyList()), null)
        }
        assertEquals(TalkReducer.MAX_ENTRIES, s.entries.size)
        assertEquals(200 - TalkReducer.MAX_ENTRIES, s.hiddenEarlier)
        assertEquals("answer 99", (s.entries.last() as ConversationEntry.Reply).text)
        assertEquals(0, TalkReducer.ended(s).hiddenEarlier)
    }

    @Test
    fun `streamed tokens reach the screen in batches and the text is exact`() = runTest {
        val tokens = (1..300).map { "t$it " }
        val rig = AssistantRig(
            now = { testScheduler.currentTime }, scope = backgroundScope,
            provider = ScriptedProvider(listOf(ScriptStep.Moves(tokens.map { Move.Say(it) }))),
        )
        val controller = TalkController(rig.session, UiConfirmationPort {}, null, backgroundScope)
        var updates = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.state.collect { updates++ } }
        controller.onIntent(TalkIntent.Send("tell me a long story"))
        settle()
        val reply = controller.state.value.entries.last() as ConversationEntry.Reply
        assertEquals(tokens.joinToString(""), reply.text)
        assertTrue("updates: $updates for ${tokens.size} tokens", updates < 20)
    }
}
