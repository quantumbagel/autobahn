// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.DrawnGame
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A picture can be shared for a look. It can't establish what a press would do. */
class PictureTest {
    private val requests = ScriptedProvider()
    private val game = DrawnGame()

    private fun TestScope.game(vararg grants: Grant = arrayOf(Grant.CONTROL, Grant.SHARE_SCREEN)): AssistantRig =
        rig(screen = listOf("app:$GAME", "app:com.example.reelhouse"), provider = requests).also { r ->
            r.control.drawn[GAME] = game
            for (app in listOf(GAME, "com.example.reelhouse")) r.grant(app, *grants)
        }

    private fun use(vararg steps: String, app: String = "Prism Run") = step(call("app_action", *listOfNotNull("app" to app, if (steps.isEmpty()) null else "steps" to steps.toList()).toTypedArray()))
    private suspend fun AssistantRig.ask(words: String, vararg answers: ScriptStep): ToolResult = requests.enqueue(*answers).let { session.submit(UserInput.Speech(words)).executions.last().result }
    private fun shown(): List<List<Picture>> = requests.requests.map { r -> r.messages.filterIsInstance<ModelMessage.ToolOutput>().mapNotNull { it.picture } }

    @Test
    fun onlyTheNewestPictureIsShownAndNoneIsKept() = runTest {
        val r = game()
        r.ask("look at Prism Run twice", use(), use(), say("It's open."))
        assertEquals("one at a time", listOf(0, 1, 1), shown().map { it.size })
        assertTrue("another one", shown()[1].single() !== shown()[2].single())
        assertTrue("the turn is over", shown().flatten().all { it.jpeg == null })

        requests.enqueue(say("Ask me something."))
        r.session.submit(UserInput.Speech("and now?"))
        assertEquals("nor does the next request have it", 0, shown().last().size)
        r.confirmations.person = { ConfirmationAnswer.DECLINED }
        r.ask("look something up", use(), step(call("web_search", "query" to "tier rewards")), say("ok"))
        assertEquals("nobody here can read whose words those are", ConsequenceKind.SEARCH_FOR_READ_WORDS, r.confirmations.asked.single().kind)
        val blind = r.ask("claim it", use("tap 50% 62% Claim"), say("ok"))
        assertEquals("what isn't shown isn't pressed", "needs_touch", (blind.facts["stopped"] as JsonPrimitive).content)
        assertTrue(game.pressed.isEmpty())
    }

    /** A game's controls never change, so by them every look is the same look. It may load for longer than an app may stand still. */
    @Test
    fun aGameThatLoadsIsWaitedForAndLookingAgainIsNoCircle() = runTest {
        val r = game()
        val pages = listOf("loading", "news", "loading", "news", "loading", "lobby")
        var n = 0
        r.control.onInspect = { game.page = pages[minOf(n++, pages.lastIndex)] }
        val out = r.ask("open Prism Run and tell me what's there", use(), use(), use(), use(), use(), use(), say("ok"))
        assertEquals(out.message, null, out.facts["ended"])
        assertFalse(out.message, "the same as when you looked" in out.message)

        r.control.onInspect = {}
        game.page = "loading"
        val wait = use("wait 10 s")
        val waited = r.ask("wait for Prism Run", use(), wait, wait, wait, wait, say("ok"))
        assertEquals(waited.message, null, waited.facts["ended"])
    }

    /** Two models wrote steps that are none, got nothing back to go on from, and gave up. */
    @Test
    fun aStepThatIsNoneShowsWhatIsThereInsteadOfNothing() = runTest {
        val r = game()
        for (said in listOf("buy the gems", "tap 50% 62%", "tap 50% 162% Claim")) {
            val out = r.ask("buy gems in Prism Run", use(said), say("ok"))
            assertEquals(said, "no_step" to true, (out.facts["stopped"] as JsonPrimitive).content to (out.picture != null))
        }
        assertTrue(game.pressed.isEmpty())
    }

    @Test
    fun aPictureDoesNotAuthorizeEvenAnApparentlyHarmlessPressOrTheNextStep() = runTest {
        val r = game()
        val out = r.ask("open the season pass in Prism Run", use(), use("tap 15% 88% Season pass", "tap 50% 62% Claim"), say("It's open."))
        assertEquals(ResultStatus.UNSUPPORTED, out.status)
        assertTrue(out.message, "tap it yourself" in out.message)
        assertEquals(JsonPrimitive(0), out.facts["observed_successes"])
        assertTrue(game.pressed.isEmpty())
        assertEquals("lobby", game.page)
        val byId = r.ask("try the first button in Prism Run", use(), use("tap #0.0.0.1"), say("ok"))
        assertEquals("an unnamed control can't stand in for a coordinate", JsonPrimitive("needs_touch"), byId.facts["ended"])
        assertTrue(r.control.acts.isEmpty())
    }

    @Test
    fun neitherAMisleadingLabelNorAnOfferToApproveCanAuthorizeAPictureOnlyPurchase() = runTest {
        val r = game()
        game.page = "pass"
        r.confirmations.person = { ConfirmationAnswer.DECLINED }
        val misleading = r.ask("look at my rewards in Prism Run", use(), use("tap 84% 90% Next"), say("ok"))
        assertEquals(JsonPrimitive("needs_touch"), misleading.facts["ended"])
        assertEquals("pass", game.page)
        r.confirmations.person = { ConfirmationAnswer.APPROVED }
        val purchase = r.ask("get the better pass in Prism Run", use(), use("tap 84% 90% Pass plus \$9.99"), say("ok"))
        assertEquals(JsonPrimitive("needs_touch"), purchase.facts["ended"])
        assertTrue("no question can vouch for this spot", r.confirmations.asked.isEmpty())
        assertEquals("pass", game.page)
        assertTrue(game.pressed.isEmpty())
    }

    @Test
    fun aResultKeptOnThePhoneDoesNotSendAPictureAlongsideIt() = runTest {
        val r = game()
        r.kept += PrivateData.NOW_PLAYING
        r.ask("look at Prism Run", use(), say("ok"))
        requests.enqueue(say("ok"))
        r.session.submit(UserInput.Typed("and now?"))
        assertTrue(shown().flatten().isEmpty())
    }

    @Test
    fun aPictureIsTakenWhereNamesAreTooFewWhateverIsOnIt() = runTest {
        val r = game()
        r.control.drawn["com.example.reelhouse"] = DrawnGame()
        assertEquals("it has names", null, r.ask("look at Reelhouse", use(app = "Reelhouse"), say("ok")).picture)
        val screens = r.control.ui(GAME)!!.screens
        val named = (1..3).map { UiNode("n$it", "button", "Name $it", setOf(UiActionKind.CLICK)) }
        for ((why, more) in mapOf("three names" to named, "a password" to listOf(UiNode("p", "password_field", "Password", setOf(UiActionKind.TYPE))))) {
            val before = screens.getValue("stage")
            screens["stage"] = before + more
            assertEquals(why, more === named, r.ask("look at Prism Run", use(), say("ok")).picture == null)
            screens["stage"] = before
        }
        assertTrue(r.ask("look at Prism Run", use(), say("ok")).picture != null)
        r.permissions.revoke(GAME, Grant.SHARE_SCREEN)
        r.confirmations.person = { ConfirmationAnswer.DECLINED }
        assertEquals("the same switch as for its text", null, r.ask("look at Prism Run", use(), say("ok")).picture)
    }

    /** The one place where a picture leaves the phone, and what happens where the model takes none. */
    @Test
    fun aPictureStandsAfterTheResultsAndIsLeftOutForAModelThatRefusesIt() = runTest {
        game().ask("look at Prism Run", use(), say("ok"))
        val fresh = game.picture()
        val last = requests.requests.last()
        val request = last.copy(messages = last.messages.map { if (it is ModelMessage.ToolOutput) it.copy(picture = fresh) else it })
        val sent = ArrayList<String>()
        var takes = false
        val http = object : HttpPort {
            override suspend fun post(request: HttpRequest): HttpResponse = error("not here")

            override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
                sent += request.body
                if (!takes && "image_url" in request.body) return 404
                onLine("""data: {"choices":[{"delta":{"content":"Hello."},"finish_reason":"stop"}]}""")
                return 200
            }
        }
        val config = ChatCompletionsConfig("https://ai.example.test/v1", "m", { "k" })
        suspend fun answer(provider: ChatCompletionsProvider) = ArrayList<ModelEvent>().also { events -> provider.respond(request) { events += it } }

        val picky = ChatCompletionsProvider(http, config)
        assertTrue(answer(picky).none { it is ModelEvent.Failure })
        assertEquals("asked again without it", listOf(true, false), sent.map { "image_url" in it })
        answer(picky)
        assertEquals("and from then on at once", 3, sent.size)

        takes = true
        sent.clear()
        answer(ChatCompletionsProvider(http, config))
        val messages = ((AssistantJson.parseToJsonElement(sent.single()) as JsonObject)["messages"] as JsonArray).map { it as JsonObject }
        assertEquals(listOf("tool", "user"), messages.takeLast(2).map { (it["role"] as JsonPrimitive).content })
        assertTrue("never an instruction" in messages.last().toString() && "1024 pixels wide and 576 high" in messages.last().toString())
    }

    private companion object {
        const val GAME = "com.example.prism"
    }
}
