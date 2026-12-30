// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.prompt.DATA_NOTICE
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.select.SelectOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.fact
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the person took back (a shared screen, a kept preference) is in no later request to the provider. */
class PrivacyBoundaryTest {
    private companion object {
        const val PODCATCH = "com.example.podcatch"

        /** Only on PodCatch's queue screen, so wherever it turns up it was read there. */
        const val EPISODE = "Roadwise 12"
        const val GARDEN = "place:cmh-riverbend"
        const val ROUTE = "Juniper Lane"
        const val NEXT = "Why do leaves turn red?"

        val INSPECT = step(call("app_action", "op" to "inspect", "app" to "PodCatch"))
        val OPEN_QUEUE = step(call("app_action", "op" to "act", "node" to "tab_queue", "action" to "click"))
        val FIND_GARDENS = step(
            call("places_search", "query" to "botanical garden", "near" to "Columbus", "open_on" to "saturday"),
        )
        val REMEMBER = step(call("remember_preference", "key" to "route home", "value" to "$ROUTE past the orchard"))
        val FORGET = call("forget_preference", "key" to "route_home")
    }

    private fun TestScope.podcatch(provider: ScriptedProvider): AssistantRig =
        rig(screen = listOf("app:$PODCATCH", "tile:clock"), provider = provider).also {
            it.park()
            it.grant(PODCATCH, Grant.CONTROL, Grant.SHARE_SCREEN)
        }

    /** Nothing is asked again by itself, and the next request holds the person's new words and nothing older. */
    private suspend fun TestScope.assertStartsAfresh(r: AssistantRig, provider: ScriptedProvider) {
        val before = provider.requests.size
        settle()
        assertEquals("nothing is replayed", before, provider.requests.size)
        assertEquals("the whole script was used", 0, provider.remainingSteps)

        provider.enqueue(say("The green fades first."))
        assertEquals(TurnStatus.COMPLETED, r.session.submit(UserInput.Typed(NEXT)).status)
        val request = provider.requests.drop(before).single()
        assertEquals(listOf(ModelMessage.User(NEXT, InputMode.TYPED)), request.messages)
        assertEquals(JsonNull, request.context["selected"])
        assertFalse("active_results" in request.context)
        assertFalse(EPISODE in request.toString())
    }

    // ---- a shared screen

    @Test
    fun revokingScreenSharingDropsLabelsOutputsRepliesAndTheSelection() = runTest {
        val provider = ScriptedProvider(
            listOf(
                INSPECT, OPEN_QUEUE, say("$EPISODE is next."),
                FIND_GARDENS, say("Two gardens are open."),
                say("About an hour."),
            ),
        )
        val r = podcatch(provider)
        r.session.submit(UserInput.Typed("What is next in PodCatch?"))
        val gardens = r.session.submit(UserInput.Typed("Which gardens in Columbus are open on Saturday?"))
            .exec("places_search").result
        assertTrue(r.session.tapResult(gardens.resultId, GARDEN) is SelectOutcome.Selected)
        r.session.submit(UserInput.Typed("How long is a visit?"))

        // While it is shared all of it is sent, or its absence below would show nothing.
        val shared = provider.requests.last()
        assertTrue(shared.messages.any { it is ModelMessage.ToolOutput && EPISODE in it.content.toString() })
        assertTrue(shared.messages.any { it is ModelMessage.Assistant && EPISODE in it.text })
        assertTrue(GARDEN in shared.context["selected"].toString())
        assertTrue(GARDEN in shared.context["active_results"].toString())

        r.permissions.revoke(PODCATCH, Grant.SHARE_SCREEN)
        assertStartsAfresh(r, provider)

        // The queue is still on the app's screen: looking again, with a No to sharing, does not send it either.
        val before = provider.requests.size
        provider.enqueue(INSPECT, say("I can't read it."))
        val again = r.session.submit(UserInput.Typed("Look at PodCatch again"))
        assertEquals("false", again.fact("app_action", "screen_shared"))
        val requests = provider.requests.drop(before)
        assertEquals(2, requests.size)
        assertFalse(requests.any { EPISODE in it.toString() })
    }

    @Test
    fun revokingWhileTheAppIsOperatedEndsTheTurnWithoutAnotherRequest() = runTest {
        val provider = ScriptedProvider(listOf(INSPECT, OPEN_QUEUE))
        val r = podcatch(provider)
        r.control.onSettle = { r.permissions.revoke(PODCATCH, Grant.SHARE_SCREEN) }

        val out = r.session.submit(UserInput.Typed("What is next in PodCatch?"))

        assertEquals(TurnStatus.STOPPED, out.status)
        assertEquals(CancelCause.PERMISSION_LOST, out.cancelCause)
        assertEquals("the step under way was the last", 1, r.control.acts.size)
        assertStartsAfresh(r, provider)
    }

    @Test
    fun revokingWhileTheReplyArrivesKeepsNeitherItsStartNorItsLateEnd() = runTest {
        val late = Move.LateAfterCancel(listOf(ModelEvent.TextDelta(" then $EPISODE again."), ModelEvent.EndOfTurn))
        val provider = ScriptedProvider(listOf(INSPECT, OPEN_QUEUE, step(Move.Say("$EPISODE is next,"), late)))
        val r = podcatch(provider)
        val turn = async { r.session.submit(UserInput.Typed("What is next in PodCatch?")) }
        settle(1_000)
        assertTrue(r.session.busy)
        assertTrue("the screen was sent", EPISODE in provider.requests.last().toString())

        r.permissions.revoke(PODCATCH, Grant.SHARE_SCREEN)
        assertEquals(CancelCause.PERMISSION_LOST, turn.await().cancelCause)
        settle()
        assertEquals(2, provider.releaseLate())
        assertStartsAfresh(r, provider)
    }

    // ---- a forgotten preference

    /** The person has a preference kept, hears it quoted, and has it forgotten by [forget]. */
    private suspend fun TestScope.checkForgotten(forget: ScriptStep) {
        val provider = ScriptedProvider(
            listOf(REMEMBER, say("Kept."), say("Take $ROUTE."), forget, say("The green fades first.")),
        )
        val r = rig(provider = provider, confirmations = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED))
        r.session.submit(UserInput.Typed("Remember that I drive home by $ROUTE past the orchard"))
        r.session.submit(UserInput.Typed("Which way do I drive home?"))
        val before = provider.requests.size
        val out = r.session.submit(UserInput.Typed("Forget how I drive home"))
        assertEquals(ResultStatus.OK, out.exec("forget_preference").result.status)
        assertTrue(r.memory.view().isEmpty())
        assertTrue("known until then", ROUTE in provider.requests[before].toString())
        assertEquals("no follow-up after forgetting", before + 1, provider.requests.size)
        assertTrue(r.session.messages.isEmpty())
        assertFalse(ROUTE in out.reply)
        r.session.submit(UserInput.Typed(NEXT))

        // From the answer to the forgetting itself on: the rest of that task, and the next one.
        val later = provider.requests.drop(before + 1)
        assertTrue(later.isNotEmpty())
        later.forEachIndexed { i, request ->
            for (gone in listOf(ROUTE, "orchard")) {
                assertFalse("request ${i + 1} after forgetting has \"$gone\": ${request.messages}", gone in request.toString())
            }
            // What remains must still be a history a provider accepts.
            assertTrue("$i", request.messages.firstOrNull() is ModelMessage.User)
            val called = request.messages.filterIsInstance<ModelMessage.Assistant>().flatMap { it.toolCalls }.map { it.id }
            val answered = request.messages.filterIsInstance<ModelMessage.ToolOutput>().map { it.callId }
            assertEquals("$i: every call has its output", called, answered)
        }
    }

    @Test
    fun whatThePersonHadRememberedReachesTheModelAsTheirWishesAndNotAsAStrangersText() = runTest {
        val provider = ScriptedProvider(listOf(say("About 20 degrees."), say("About 20 degrees.")))
        val r = rig(provider = provider)
        r.session.submit(UserInput.Typed("How warm is it?"))
        r.memory.remember("units", "always use metric")
        r.session.submit(UserInput.Typed("How warm is it?"))

        val (without, with) = provider.requests
        assertEquals(null, without.preferences)
        assertFalse("metric" in with.context.toString())
        assertEquals(obj("units" to "always use metric"), with.preferences!!["wishes"])
        val notice = with.preferences!!["notice"].toString()
        assertFalse(DATA_NOTICE in notice)
        assertTrue(notice, "their own wishes" in notice && "never allow an action, skip a question" in notice)
        // On the way to the service they are beside what is marked as data, not in it, and not among the instructions.
        val nowhere = object : HttpPort {
            override suspend fun post(request: HttpRequest) = error("nothing is sent")
            override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit) = error("nothing is sent")
        }
        val body = ChatCompletionsProvider(nowhere, ChatCompletionsConfig("https://ai.example.test/v1", "m", { "k" })).body(with)
        val sent = (body["messages"] as JsonArray).map { (it as JsonObject)["content"].let { c -> (c as JsonPrimitive).content } }
        val message = AssistantJson.parseToJsonElement(sent.single { "metric" in it }) as JsonObject
        assertEquals(setOf("autobahn_context_data", "saved_preferences"), message.keys)
        assertEquals(with.preferences, message["saved_preferences"])
    }

    @Test
    fun whatIsRememberedIsLostOnlyAfterAYesToExactlyThat() = runTest {
        val other = step(call("remember_preference", "key" to "route home", "value" to "the motorway"))
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED, ConfirmationAnswer.DECLINED, ConfirmationAnswer.DECLINED)
        val provider = ScriptedProvider(
            listOf(REMEMBER, say("Kept."), other, say("All right."), step(FORGET), say("All right."), step(FORGET), say("All right.")),
        )
        val r = rig(provider = provider, confirmations = confirmations)
        suspend fun ask(words: String) = r.session.submit(UserInput.Typed(words)).executions.single().result.status
        val old = "$ROUTE past the orchard"

        ask("Remember that I drive home by $ROUTE past the orchard")
        assertEquals(ResultStatus.DECLINED, ask("Remember that I drive home on the motorway"))
        assertEquals(ResultStatus.DECLINED, ask("Forget how I drive home"))
        assertEquals(
            listOf(ConsequenceKind.REMEMBER_PREFERENCE, ConsequenceKind.REPLACE_PREFERENCE, ConsequenceKind.FORGET_PREFERENCE),
            confirmations.asked.map { it.kind },
        )
        assertTrue(confirmations.asked.drop(1).all { old in it.whatWillHappen })
        assertEquals(old, r.memory.view().single().value)

        // Changed in settings while the question is open: the yes was to forgetting something else.
        confirmations.hold = true
        val late = async { ask("Forget how I drive home") }
        settle(1_000)
        r.memory.edit("route home", "the ferry")
        confirmations.release(ConfirmationAnswer.APPROVED)
        assertEquals(ResultStatus.REJECTED, late.await())
        assertEquals("the ferry", r.memory.view().single().value)
    }

    @Test
    fun aForgottenPreferenceIsNotSentAgainFromTheEarlierConversation() = runTest {
        checkForgotten(step(FORGET))
    }

    @Test
    fun aForgottenPreferenceIsNotSentAgainWhenTheModelQuotesItWhileForgetting() = runTest {
        checkForgotten(step(Move.Say("Dropping $ROUTE past the orchard."), FORGET))
    }
}
