// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.AssistantRuntimeTest.CountingPlatform
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Changing what is remembered on the Memory page also ends the conversation that may quote it. */
class MemoryBoundaryTest {
    private companion object {
        const val KEY = "route_home"
        const val OLD = "Juniper Lane"
        const val NEW = "Harbour Road"
        const val SWAP =
            """{"choices":[{"message":{"content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"layout_swap","arguments":"{\"first\":\"p1\",\"second\":\"p2\"}"}}]}}]}"""

        val CHANGES = listOf(
            SettingsIntent.EditMemory(KEY, NEW), SettingsIntent.ForgetMemory(KEY), SettingsIntent.ForgetAllMemory,
        )

        fun reply(text: String) =
            """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"$text"}}]}"""
    }

    private class Fixture(private val scope: TestScope) {
        val platform = CountingPlatform(scope.backgroundScope)
        val requests get() = platform.http.requests
        private val kept = InMemoryPreferenceStore(listOf(Preference(KEY, OLD, 0, 0)))

        /** The next answers of the task model; "Done." after them. */
        val answers = ArrayDeque<String>()

        /** While set, an answer waits for it, and then comes even if its request was cancelled. */
        var held: CompletableDeferred<Unit>? = null

        val runtime = AssistantRuntime(
            object : AssistantPlatform by platform {
                override fun preferences(): PreferenceStore = kept
                override fun http(): HttpPort = object : HttpPort by platform.http {
                    override suspend fun post(request: HttpRequest): HttpResponse {
                        val response = platform.http.post(request)
                        withContext(NonCancellable) { held?.await() }
                        return response
                    }
                }
            },
            scope.backgroundScope,
            scope.runtimeDeps(),
        )
        val talk get() = runtime.talk.value
        val session get() = runtime.session!!

        init {
            platform.http.respond = { HttpResponse(200, answers.removeFirstOrNull() ?: reply("Done.")) }
            save(
                SettingsIntent.SetTaskProvider("https://task.example.test/v1/chat/completions", "task-model"),
                SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY),
                SettingsIntent.SetStreaming(false),
                SettingsIntent.SetEnabled(true),
            )
        }

        fun save(vararg intents: SettingsIntent) {
            intents.forEach(runtime::onSettingsIntent)
            scope.settle()
        }

        fun send(text: String) {
            runtime.onTalkIntent(TalkIntent.Send(text))
            scope.settle()
        }

        fun assertConversationGone(why: String) {
            assertTrue(why, talk.entries.isEmpty())
            assertFalse(why, talk.busy)
            assertTrue(why, session.messages.isEmpty())
            assertNull(why, session.selection.selected)
        }

        /** The next request knows the edited value, or none, and never the old one. */
        fun assertNextRequestIsClean(change: SettingsIntent) {
            val before = requests.size
            send("Explain what a heat pump does")
            val body = requests.drop(before).single().body
            assertFalse("$change", OLD in body)
            assertEquals("$change", change is SettingsIntent.EditMemory, NEW in body)
        }
    }

    @Test
    fun `changing memory clears Talk, the history and a recording under way`() = runTest {
        for (change in CHANGES) {
            val f = Fixture(this)
            f.answers += reply("You take $OLD.")
            f.send("Which way do I drive home?")
            assertTrue(OLD in f.requests.single().body)
            f.send("Start recording workflow Workbench")
            f.answers += SWAP
            f.send("Set up my desk")
            assertEquals(1, f.talk.recordedSteps)
            assertTrue(OLD in f.talk.entries.toString())
            assertTrue(OLD in f.session.messages.toString())

            f.save(change)
            f.assertConversationGone("$change")
            assertNull("$change", f.talk.recordedSteps)

            f.send("Finish recording")
            assertNull("$change: nothing is left to save", f.talk.confirmation)
            assertTrue("$change", f.session.workflows.view().isEmpty())
            f.assertNextRequestIsClean(change)
        }
    }

    @Test
    fun `an answer still on its way when memory changes does not come back`() = runTest {
        for (change in CHANGES) {
            val f = Fixture(this)
            val gate = CompletableDeferred<Unit>()
            f.held = gate
            f.answers += reply("You take $OLD.")
            f.send("Which way do I drive home?")
            assertTrue(f.session.busy)
            assertTrue(OLD in f.requests.single().body)

            f.save(change)
            f.held = null
            gate.complete(Unit)
            settle()
            f.assertConversationGone("$change")
            assertEquals("$change: not asked again", 1, f.requests.size)
            f.assertNextRequestIsClean(change)
        }
    }
}
