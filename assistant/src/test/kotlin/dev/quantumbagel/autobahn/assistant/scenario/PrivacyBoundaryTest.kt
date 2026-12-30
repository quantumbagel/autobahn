// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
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
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.fact
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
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

    // ---- a kind of data that stays on the phone

    /** Everything a request says, but for the person's own words. */
    private fun sent(provider: ScriptedProvider, from: Int = 0) =
        provider.requests.drop(from).joinToString("\n") { r -> r.copy(messages = r.messages.filterNot { it is ModelMessage.User }).toString() }

    @Test
    fun whatStaysOnThePhoneIsToldThereAndTheServiceLearnsOnlyThatItWorked() = runTest {
        fun search(all: Boolean) =
            call("places_search", "query" to "botanical garden", "near" to "Columbus", "open_on" to "saturday", "completes_request" to all)
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        r.kept = setOf(PrivateData.PLACES_AND_ROUTE)
        suspend fun ask(words: String, vararg steps: ScriptStep): TurnOutcome {
            provider.enqueue(*steps)
            return r.session.submit(UserInput.Speech(words)).also { assertEquals("no request more, and none less", 0, provider.remainingSteps) }
        }
        val gardens = "Riverbend Botanical Garden, Orchid Terrace Gardens."

        val found = ask("Which gardens in Columbus are open on Saturday?", step(Move.Say("There's one."), search(all = true)))
        assertEquals(TurnStatus.COMPLETED, found.status)
        assertTrue(found.reply, found.reply.startsWith("2 places open on Saturday.") && found.reply.endsWith(gardens))
        assertEquals("the card has them", 2, (found.exec("places_search").result.shown!!.shape as Card.Rows).rows.size)

        val gone = ask(
            "Take me to the one that closes last",
            step(call("places_compare", "by" to "closes_latest", "completes_request" to false)),
            step(call("navigate", "destination" to "that one", "completes_request" to true)),
        )
        assertEquals("Orchid Terrace Gardens closes latest on Saturday, at 20:00. Navigation requested in Maps.", gone.reply)
        assertEquals("place:cmh-orchid", r.navigation.requests.single().first.placeId)
        ask("And the first one, when does it open?", step(call("place_hours", "place" to "the first one", "completes_request" to true)))

        // A model that doesn't say whether it is done, and then makes something up.
        val invented = ask("Which gardens are open on Saturday?", step(search(all = false)), say("Rosebud Park, until nine."))
        assertTrue(invented.reply, invented.reply.endsWith(gardens))
        assertFalse(r.session.messages.toString(), "Rosebud" in r.session.messages.toString())

        // With something that only the model can tell, its words follow what the phone says.
        val both = ask(
            "Gardens open on Saturday, and why do leaves turn red?",
            step(search(all = true), call("web_search", "query" to "leaves colour autumn")), say("It's the anthocyanins."),
        )
        assertTrue(both.reply, both.reply.endsWith("$gardens It's the anthocyanins."))
        // The service is lost before that: the person still hears what the phone has.
        val lost = ask("Gardens open on Saturday, and one near them", step(search(all = false)), step(Move.Die))
        assertEquals(TurnStatus.PROVIDER_FAILED, lost.status)
        assertTrue(lost.reply, lost.reply.endsWith(gardens))

        r.kept += PrivateData.NOW_PLAYING
        ask("Any zoo open on Saturday?", step(call("places_search", "query" to "zoo", "open_on" to "saturday", "completes_request" to true)))
        assertTrue("that there is none stays here too", "\"status\":\"ok\"" in r.session.messages.takeLast(2).toString())
        assertEquals("Nothing is playing.", ask("Stop the music", step(call("media_control", "action" to "pause", "completes_request" to true))).reply)
        assertFalse("it can't seem done", "Playback changed" in r.session.messages.toString())

        val all = sent(provider)
        for (private in listOf("iverbend", "rchid", "cmh-", "Example Parkway", "20:00", "2 places", "aple Hollow")) assertFalse("$private in $all", private in all)
        assertTrue(all, "\"answered_on_phone\":true" in all)

        r.kept = emptySet()
        r.session.end()
        val before = provider.requests.size
        ask("Which gardens in Columbus are open on Saturday?", FIND_GARDENS, say("Two."))
        assertTrue("shared, all of it goes out as before", "Riverbend" in sent(provider, before) && "Example Parkway" in sent(provider, before))
        assertFalse("completes_request" in provider.requests.last().tools.toString())
    }

    @Test
    fun aChoiceBetweenKeptPlacesIsMadeByItsNumberWithoutTheirNames() = runTest {
        val provider = ScriptedProvider(
            listOf(step(call("navigate", "place" to "school", "completes_request" to true)), step(call("navigate", "place" to "the second one"))),
        )
        val confirmations = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED)
        val r = rig(
            provider = provider, confirmations = confirmations,
            savedPlaces = listOf(SavedPlace("Juniper school"), SavedPlace("Old mill school")),
        )
        r.kept = setOf(PrivateData.PLACES_AND_ROUTE)
        val which = r.session.submit(UserInput.Typed("take me to school"))
        assertEquals(listOf("Juniper school", "Old mill school"), which.clarification!!.candidates.map { it.label })
        assertTrue(which.clarification!!.onPhone)
        provider.enqueue(say("On the way."))
        r.session.submit(UserInput.Typed("the second one"))
        assertEquals("the person says yes to its name", "Start navigation to Old mill school.", confirmations.asked.single().whatWillHappen)
        assertEquals("Old mill school", r.navigation.requests.single().first.label)
        assertFalse(sent(provider), "uniper" in sent(provider) || "mill" in sent(provider))
    }

    @Test
    fun aLoginCodeInAMessageNeverGoesOutThoughMessagesDo() = runTest {
        val inbox = listOf("Examplebank: 482913 is your login code", "Sam: dinner at Harbor Cafe, 1400 Main Street")
        val provider = ScriptedProvider(listOf(step(call("read_messages")), say("Two messages.")))
        val r = rig(provider = provider, extraTools = listOf(ReadOutTool("read_messages", OutsideText.MESSAGE) { inbox }))
        r.session.submit(UserInput.Typed("what's new?"))
        val all = sent(provider)
        assertFalse(all, "482913" in all)
        assertTrue(all, "Examplebank: [login code, only on the phone] is your login code" in all && "1400 Main Street" in all)
        r.kept = setOf(PrivateData.MESSAGES)
        r.session.end()
        provider.enqueue(step(call("read_messages", "completes_request" to true)))
        r.session.submit(UserInput.Typed("what's new?"))
        assertTrue("a message tool can't forget to say what it holds", "\"answered_on_phone\":true" in r.session.messages.toString())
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
