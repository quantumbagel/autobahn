// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.ui.TalkReducer
import dev.quantumbagel.autobahn.assistant.android.ui.TalkUiState
import dev.quantumbagel.autobahn.assistant.android.ui.ConversationEntry
import dev.quantumbagel.autobahn.assistant.android.ui.failureText
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** F-10 and F-08 on the Android side: the endpoint is normalised before it reaches the provider; failures are shown typed. */
class ProviderFailureMappingTest {
    private val request = ModelRequest("system", emptyList(), emptyList(), ReplySettings(), JsonObject(emptyMap()))

    @Test
    fun `an upper-case scheme is normalised and sent, not thrown`() = runTest {
        assertEquals(
            EndpointCheck.Ok("https://llm.example.test/v1/chat/completions", loopback = false),
            EndpointPolicy.check(" HTTPS://LLM.Example.TEST/v1/chat/completions "),
        )
        val http = RecordingHttp { HttpResponse(200, """{"choices":[{"message":{"content":"hi"}}]}""") }
        val events = ArrayList<ModelEvent>()
        val target = ProviderTarget("HTTPS://llm.example.test/v1/chat/completions", "model-x", streaming = false)
        VaultChatProvider(http, { target }, vault(TEST_KEY)).respond(request) { events += it }
        assertEquals(listOf(ModelEvent.TextDelta("hi"), ModelEvent.EndOfTurn), events)
        assertEquals("https://llm.example.test/v1/chat/completions", http.requests.single().url)
    }

    @Test
    fun `no usable provider is a typed not-configured failure and nothing is sent`() = runTest {
        val http = RecordingHttp()
        for (t in listOf(
            null,
            ProviderTarget("http://remote.example.test/v1", "m", false),
            ProviderTarget("https://x.test/v1", " ", false)
        )) {
            val events = ArrayList<ModelEvent>()
            VaultChatProvider(http, { t }, vault(TEST_KEY)).respond(request) { events += it }
            assertEquals(FailureKind.NOT_CONFIGURED, (events.single() as ModelEvent.Failure).kind)
        }
        assertEquals(0, http.requests.size)
    }

    @Test
    fun `the failure kind reaches the reply entry and the surface, and has its own sentence`() {
        val failure = TurnFailure(FailureKind.RATE_LIMITED, 429)
        val outcome = TurnOutcome(
            1,
            1,
            InputMode.SPEECH,
            TurnStatus.PROVIDER_FAILED,
            "",
            emptyList(),
            emptyList(),
            failure = failure
        )
        val s = TalkReducer.turnFinished(TalkReducer.youSaid(TalkUiState(), "hello", InputMode.SPEECH), outcome, null)
        assertEquals(failure, (s.entries.last() as ConversationEntry.Reply).failure)
        assertEquals(failure, s.failure)
        assertNull("a new turn clears it", TalkReducer.youSaid(s, "again", InputMode.TYPED).failure)
        val sentences = FailureKind.entries.map { failureText(it) }
        assertEquals(FailureKind.entries.size - 1, sentences.toSet().size) // INTERNAL and SCRIPT_EXHAUSTED share one
    }
}
