// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.AppActionBounds
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppActionTest {
    private fun inspect(app: String) = call("app_action", "op" to "inspect", "app" to app)
    private fun act(node: String?, action: String, text: String? = null) =
        call("app_action", "op" to "act", "node" to node, "action" to action, "text" to text)

    private val finish = call("app_action", "op" to "finish")

    private fun TestScope.appRig(
        app: String,
        pkg: String,
        vararg steps: Move,
        confirmations: ScriptedConfirmations = ScriptedConfirmations(),
        bounds: AppActionBounds = AppActionBounds(),
        user: String = "operate the app",
        /** How the app's pane shows it; null is its best mode. */
        mode: dev.quantumbagel.autobahn.core.screen.HostingMode? = null,
    ): AssistantRig {
        lastUser = user
        val script: List<ScriptStep> = listOf(step(inspect(app))) + steps.map { step(it) } + say("done")
        return rig(
            screen = listOf("app:$pkg", "tile:clock"),
            provider = ScriptedProvider(script),
            confirmations = confirmations,
            bounds = bounds,
            initial = mode?.let { m ->
                { apps: dev.quantumbagel.autobahn.assistant.fake.FakeAppCatalog ->
                    val d = dev.quantumbagel.autobahn.assistant.fake.Screens.row(listOf("app:$pkg", "tile:clock"), apps)
                    d.copy(layout = d.layout.copy(panes = d.layout.panes.map { p ->
                        (p.content as? dev.quantumbagel.autobahn.core.screen.PaneContent.App)?.let { p.copy(content = it.copy(mode = m)) } ?: p
                    }))
                }
            },
        ).also {
            it.park()
            it.grant(pkg, Grant.CONTROL, Grant.SHARE_SCREEN)
        }
    }

    private var lastUser = "operate the app"

    private suspend fun AssistantRig.run(): List<ToolResult> =
        session.submit(UserInput.Typed(lastUser)).executions.map { it.result }

    @Test
    fun observedStepsAreReportedAndFinishSaysAllSucceeded() = runTest {
        val r =
            appRig("Tunes", "com.example.tunes", act("tab_library", "click"), act("row_favourites", "click"), finish)
        val results = r.run()
        assertEquals(ResultStatus.OK, results[1].status)
        val done = results.last()
        assertEquals(ResultStatus.OK, done.status)
        assertEquals(JsonPrimitive(2), done.facts["observed_successes"])
        assertEquals(JsonPrimitive(PaneId("p1").value), done.facts["pane"])
        assertEquals("favourites", r.control.ui("com.example.tunes")!!.screen)
    }

    @Test
    fun anActionWithNoObservedChangeMakesTheRunPartial() = runTest {
        val r = appRig("PodCatch", "com.example.podcatch", act("tab_queue", "click"), act("row_ep12", "click"), finish)
        val done = r.run().last()
        assertEquals(ResultStatus.PARTIAL, done.status)
        assertEquals(JsonPrimitive(1), done.facts["observed_successes"])
        assertTrue(done.message.contains("1 of 2"))
    }

    @Test
    fun aPasswordFieldStopsTheRunAndHandsOverWithoutTouchingIt() = runTest {
        val r = appRig(
            "Tunes",
            "com.example.tunes",
            act("btn_settings", "click"),
            act("btn_account", "click"),
            act("field_password", "type", "hunter2")
        )
        val results = r.run()
        val handed = results[2]
        assertEquals(JsonPrimitive("handed_over_sensitive"), handed.facts["ended"])
        assertEquals(JsonPrimitive("password"), handed.facts["detail"])
        assertEquals(ResultStatus.PARTIAL, handed.status)
        assertTrue(r.control.acts.none { it.second.nodeId == "field_password" })
        assertEquals(ResultStatus.PARTIAL, results[3].status) // the run stays ended
    }

    @Test
    fun aSystemPermissionDialogAndAPaymentFieldAreNeverOperated() = runTest {
        // "Allow location?" and "Checkout" are consequential words: asked first (approved here), then the handover.
        val yes = { ScriptedConfirmations(default = ConfirmationAnswer.APPROVED) }
        val maps =
            appRig("Waymark Maps", "com.example.waymark", act("btn_location", "click"), act("btn_allow", "click"), confirmations = yes())
        val m = maps.run()
        assertEquals(JsonPrimitive("system_permission_dialog"), m[1].facts["detail"])
        assertTrue(maps.control.acts.none { it.second.nodeId == "btn_allow" })
        assertEquals(listOf(ConsequenceKind.SUBMIT_IN_APP), maps.confirmations.asked.map { it.kind })

        val shop = appRig("ShopFast", "com.example.shopfast", act("btn_checkout", "click"), act("btn_pay", "click"), confirmations = yes())
        val s = shop.run()
        assertEquals(JsonPrimitive("payment"), s[1].facts["detail"])
        assertTrue(shop.control.acts.none { it.second.nodeId == "btn_pay" })
        assertEquals(listOf(ConsequenceKind.SPEND_MONEY), shop.confirmations.asked.map { it.kind })
    }

    @Test
    fun sendingAMessageAsksFirstAndADeclineSendsNothing() = runTest {
        val declined = appRig(
            "ChatterBox",
            "com.example.chatterbox",
            act("field_message", "type", "on my way"),
            act("btn_send", "click"),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED),
            user = "tell the thread I'm on my way",
        )
        val d = declined.run()
        assertEquals(ResultStatus.DECLINED, d[2].status)
        assertEquals(ConsequenceKind.SEND_MESSAGE, declined.confirmations.asked.single().kind)
        assertTrue(declined.control.acts.none { it.second.nodeId == "btn_send" })

        val approved = appRig(
            "ChatterBox",
            "com.example.chatterbox",
            act("field_message", "type", "on my way"),
            act("btn_send", "click"),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED),
            user = "tell the thread I'm on my way",
        )
        approved.run()
        assertEquals("sent", approved.control.ui("com.example.chatterbox")!!.screen)
    }

    @Test
    fun boundsAreEnforcedAsData() = runTest {
        val repeat = appRig(
            "Autobahn Probe",
            "com.example.probe",
            act("btn_count", "click"),
            act("btn_count", "click"),
            act("btn_count", "click"),
            act("btn_count", "click"),
            confirmations = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED),
            // Opened on the phone itself (a shortcut pane): an app running inside a pane cannot be operated (F-03).
            mode = dev.quantumbagel.autobahn.core.screen.HostingMode.SHORTCUT,
        )
        val rr = repeat.run()
        assertEquals(JsonPrimitive("repeat_limit"), rr.last().facts["ended"])
        assertEquals("an unclassified button is asked each time it runs, never for a repeat that will not run", 2, repeat.confirmations.asked.size)

        val steps = appRig(
            "Tunes",
            "com.example.tunes",
            act("tab_library", "click"),
            act(null, "back"),
            act("tab_search", "click"),
            bounds = AppActionBounds(maxSteps = 3)
        )
        assertEquals(JsonPrimitive("step_limit"), steps.run().last().facts["ended"])

        val cost = appRig(
            "Tunes",
            "com.example.tunes",
            act("tab_library", "click"),
            act(null, "back"),
            bounds = AppActionBounds(costBudget = 4)
        )
        assertEquals(JsonPrimitive("cost_limit"), cost.run().last().facts["ended"])


        val retries = appRig(
            "PodCatch",
            "com.example.podcatch",
            act("btn_stuck", "click"),
            act("btn_stuck", "click"),
            bounds = AppActionBounds(maxRetries = 1, maxIdenticalRepeats = 5)
        )
        val rt = retries.run()
        assertEquals(ResultStatus.REJECTED, rt[1].status)
        assertEquals(JsonPrimitive("retry_limit"), rt[2].facts["ended"])
    }

    @Test
    fun aSearchIsTypedAndSubmittedWithoutAnyQuestion() = runTest {
        val r = appRig(
            "Tunes", "com.example.tunes",
            act("tab_search", "click"), act("field_query", "type", "Lumen Drift"), act("field_query", "submit"), finish,
            user = "find Lumen Drift in Tunes, but don't play it",
        )
        val results = r.run()
        assertEquals(ResultStatus.OK, results.last().status)
        assertEquals("results", r.control.ui("com.example.tunes")!!.screen)
        assertTrue(r.confirmations.asked.isEmpty())
        assertEquals("the run lets go of the app", 1, r.control.released.size)
    }

    private val chatter = "com.example.chatterbox"
    private val message = UiNode("field_message", "text_field", "Message", setOf(UiActionKind.TYPE))
    private val other = UiNode("field_other", "text_field", "Subject", setOf(UiActionKind.TYPE))
    private val news = UiNode("lbl_news", "text", "3 new", emptySet())

    /** Types "on my way" in an app that shows [before], and [after] once it was typed. */
    private suspend fun TestScope.typed(before: List<UiNode>, after: List<UiNode>, share: Boolean): List<ToolResult> {
        val r = appRig(
            "ChatterBox", chatter, act("field_message", "type", "on my way"), finish, user = "tell the thread I'm on my way",
        )
        if (!share) r.permissions.revoke(chatter, Grant.SHARE_SCREEN)
        val screens = r.control.ui(chatter)!!.screens as MutableMap<String, List<UiNode>>
        screens["thread"] = before
        r.control.onSettle = { screens["thread"] = after }
        return r.run().also {
            assertEquals(1, r.control.acts.size)
            assertTrue("typing the person's words is not asked about", r.confirmations.asked.isEmpty())
        }
    }

    @Test
    fun aChangeThatIsNotTheTextInItsFieldIsNoSuccess() = runTest {
        val way = "on my way"
        val both = listOf(message, other)
        val cases = mapOf(
            "something else changed" to (both to both + news),
            "cut off" to (both to listOf(message.copy(label = "on my"), other)),
            "completed by the app" to (both to listOf(message.copy(label = "on my way home"), other)),
            "written differently" to (both to listOf(message.copy(label = "On my way"), other)),
            "emptied" to (both to listOf(message.copy(label = ""), other)),
            "without a label" to (both to listOf(message.copy(label = null), other)),
            "in another field" to (both to listOf(message, other.copy(label = way))),
            "beside the field" to (both to both + news.copy(label = way)),
            "there before" to (listOf(message.copy(label = way)) to listOf(message.copy(label = way), news)),
            "the field went" to (both to listOf(other, news)),
            "another field had it" to (listOf(message, other.copy(label = way)) to listOf(other.copy(label = way))),
            "another kind of field has it" to (listOf(message) to listOf(message.copy(id = "n2", role = "search_field", label = way))),
        )
        for ((what, screens) in cases) for (share in listOf(true, false)) {
            val (before, after) = screens
            val (_, result, done) = typed(before, after, share)
            assertEquals(what, ResultStatus.PARTIAL, result.status)
            assertEquals(what, JsonPrimitive(0), result.facts["observed_successes"])
            assertFalse(what, way in result.message)
            assertEquals(what, ResultStatus.PARTIAL, done.status)
            if (!share) assertTrue(what, result.items.none { "label" in it.fields } && way !in "$result")
        }
    }

    @Test
    fun theTextInItsFieldIsSeenWithoutSharingTheScreen() = runTest {
        val filled = message.copy(label = "on my way")
        val cases = mapOf(
            "in its place" to listOf(filled, other),
            "under a list that opened over it" to
                listOf(UiNode("field_message", "row", "on my way home", setOf(UiActionKind.CLICK)), filled.copy(id = "1:field", behind = true)),
        )
        for ((what, after) in cases) for (share in listOf(true, false)) {
            val (_, result, done) = typed(listOf(message, other), after, share)
            assertEquals(what, ResultStatus.OK, result.status)
            assertEquals(what, JsonPrimitive(1), result.facts["observed_successes"])
            assertEquals(what, ResultStatus.OK, done.status)
            if (!share) assertTrue(what, result.items.none { "label" in it.fields } && "on my way" !in "$result")
        }
    }

    @Test
    fun enterOutsideASearchFieldIsAsked() = runTest {
        assertEquals(
            ConsequenceKind.SUBMIT_IN_APP,
            InAppActions.classify(UiActionKind.SUBMIT, UiNode("f", "text_field", "Message", setOf(UiActionKind.SUBMIT)), null, ""),
        )
    }

    @Test
    fun aScreenThatChangedFirstIsShownAgainAndCostsNoRetry() = runTest {
        val r = appRig("Tunes", "com.example.tunes", act("tab_library", "click"), act("tab_library", "click"), finish)
        r.control.staleActs = 1
        val results = r.run()
        assertEquals(ResultStatus.REJECTED, results[1].status)
        assertTrue(results[1].message, results[1].message.contains("nothing was done"))
        assertTrue("with the screen as it is now", results[1].items.isNotEmpty())
        assertEquals(ResultStatus.OK, results[2].status)
        assertEquals(ResultStatus.OK, results.last().status)
    }

    @Test
    fun aTouchWhileTheScreenSettlesEndsTheRunThere() = runTest {
        val r = appRig("Tunes", "com.example.tunes", act("tab_library", "click"), act("row_favourites", "click"))
        r.control.onSettle = { r.session.manualTakeover(PaneId("p1")) }
        val results = r.run()
        assertEquals(JsonPrimitive("manual_takeover"), results[1].facts["ended"])
        assertEquals(1, r.control.acts.size)
    }

    @Test
    fun manualTouchInThePaneEndsTheRun() = runTest {
        lateinit var r: AssistantRig
        val provider = ScriptedProvider(
            listOf(
                step(inspect("Tunes")),
                ScriptedProvider.react { _ ->
                    r.session.tapPane(PaneId("p1"))
                    listOf(act("tab_library", "click"))
                },
                say("You took over."),
            ),
        )
        r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)
        val results = r.run()
        assertEquals(JsonPrimitive("manual_takeover"), results[1].facts["ended"])
        assertTrue(r.control.acts.isEmpty())
    }

    @Test
    fun anAppAutobahnCannotOperateIsTypedUnsupported() = runTest {
        val r = rig(
            screen = listOf("app:com.example.moonfin", "tile:clock"),
            provider = ScriptedProvider(listOf(step(inspect("Moonfin")), say("I can't.")))
        )
        r.park()
        r.grant("com.example.moonfin", Grant.CONTROL)
        val result = r.run().single()
        assertEquals(ResultStatus.UNSUPPORTED, result.status)
        assertTrue((result.facts["unsupported_reason"] as JsonPrimitive).content.contains("accessibility"))
        assertTrue(r.control.acts.isEmpty())
        assertTrue(result.facts["steps"] == null || (result.facts["steps"] as JsonArray).isEmpty())
    }
}
