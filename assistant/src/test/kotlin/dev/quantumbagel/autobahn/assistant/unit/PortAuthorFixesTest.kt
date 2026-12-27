// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.gate.GrantStore
import dev.quantumbagel.autobahn.assistant.gate.InMemoryGrantStore
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PlaybackChange
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.resource
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tools.PlaceHours
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.DayOfWeek

/** The Android port authors' reports, one test group each. */
class PortAuthorFixesTest {
    // --------------------------------------------------------------------------------------- media_search

    private val tunes = "com.example.tunes"

    private suspend fun kotlinx.coroutines.test.TestScope.searchWith(
        before: PlaybackState,
        during: PlaybackState
    ): TurnOutcome {
        val r = rig(
            provider = ScriptedProvider(
                listOf(
                    step(call("media_search", "app" to "Tunes", "query" to "lumen")),
                    say("ok")
                )
            )
        )
        r.park()
        r.grant(tunes, Grant.CONTROL)
        r.media.app(tunes)!!.playback = before
        val turn = async { r.session.submit(UserInput.Typed("search Tunes for lumen")) }
        testScheduler.advanceTimeBy(100) // inside the fake's 200 ms search
        testScheduler.runCurrent()
        r.media.app(tunes)!!.playback = during
        return turn.await()
    }

    private fun TurnOutcome.search() = exec("media_search").result

    /** How a media search says that playback could not be observed before and after it. */
    private val UNVERIFIED_WORDS = "Couldn't check whether playback changed"

    @Test
    fun playbackThatWasNeverObservedIsUnverifiedNotUnchanged() = runTest {
        val unknown = PlaybackState(PlaybackStatus.UNKNOWN)
        val result = searchWith(unknown, unknown).search()
        assertEquals(result.message, ResultStatus.OK, result.status)
        assertEquals(JsonPrimitive("unverified"), result.facts["playback_change"])
        assertEquals("neither true nor false", JsonNull, result.facts["playback_unchanged"])
        assertTrue(result.message, result.message.contains(UNVERIFIED_WORDS))
        assertFalse(result.message, result.message.contains("Playback changed"))
        assertTrue("the catalog's items are still real", result.items.isNotEmpty() && result.verified)
    }

    @Test
    fun unknownThenPausedIsUnverifiedNotChanged() = runTest {
        val result = searchWith(PlaybackState(PlaybackStatus.UNKNOWN), PlaybackState(PlaybackStatus.PAUSED)).search()
        assertEquals(JsonPrimitive("unverified"), result.facts["playback_change"])
        assertEquals(JsonNull, result.facts["playback_unchanged"])
        assertFalse(result.message, result.message.contains("Playback changed"))
        assertTrue(result.message, result.message.contains(UNVERIFIED_WORDS))
        assertEquals(
            PlaybackChange.UNVERIFIED,
            PlaybackChange.of(PlaybackState(PlaybackStatus.PAUSED), PlaybackState(PlaybackStatus.UNKNOWN))
        )
    }

    @Test
    fun observedStatesStillSayUnchangedAndChanged() = runTest {
        val same = searchWith(PlaybackState(PlaybackStatus.PAUSED), PlaybackState(PlaybackStatus.PAUSED)).search()
        assertEquals(JsonPrimitive("unchanged"), same.facts["playback_change"])
        assertEquals(JsonPrimitive(true), same.facts["playback_unchanged"])
        assertFalse(same.message.contains(UNVERIFIED_WORDS) || same.message.contains("Playback changed"))

        val changed =
            searchWith(PlaybackState(PlaybackStatus.PAUSED), PlaybackState(PlaybackStatus.PLAYING, "x")).search()
        assertEquals(JsonPrimitive("changed"), changed.facts["playback_change"])
        assertEquals(JsonPrimitive(false), changed.facts["playback_unchanged"])
        assertTrue(changed.message, changed.message.contains("Playback changed during the search (paused to playing)"))
        assertEquals(
            PlaybackChange.UNCHANGED,
            PlaybackChange.of(PlaybackState(PlaybackStatus.NONE), PlaybackState(PlaybackStatus.NONE)),
        )
    }

    // --------------------------------------------------------------------------------------- opening hours

    private fun json(text: String): JsonObject =
        dev.quantumbagel.autobahn.assistant.json.AssistantJson.parseToJsonElement(text) as JsonObject

    @Test
    fun oneMalformedIntervalMakesItsDayUnknownAndTheRestSurvive() {
        val hours = PlaceHours.fromJson(
            json(
                """{
                "monday":    {"status":"open","intervals":[{"opens":"09:00","closes":"17:00"}]},
                "tuesday":   {"status":"open","intervals":[{"opens":"09:00","closes":"08:00"}]},
                "wednesday": {"status":"open","intervals":[{"opens":"25:00","closes":"26:00"}]},
                "thursday":  {"status":"closed"},
                "friday":    {"status":"open","intervals":[{"opens":"09:00","closes":"12:00"},{"opens":"soon","closes":"later"}]},
                "saturday":  {"status":"open","intervals":[{"opens":"10:00","closes":"02:00+1"}]},
                "sunday":    {"status":"open","intervals":[{"opens":"09:00","closes":"40:00+1"}]}
                }"""
            ),
        )!!
        assertEquals(DayHours.Open(listOf(OpenInterval(540, 1020))), hours.on(DayOfWeek.MONDAY))
        assertNull("closes before it opens: unknown", hours.on(DayOfWeek.TUESDAY))
        assertNull("opens after midnight: unknown", hours.on(DayOfWeek.WEDNESDAY))
        assertEquals(DayHours.Closed, hours.on(DayOfWeek.THURSDAY))
        assertNull("a day with one unreadable interval is not half-known", hours.on(DayOfWeek.FRIDAY))
        assertEquals(DayHours.Open(listOf(OpenInterval(600, 1560))), hours.on(DayOfWeek.SATURDAY))
        assertNull("beyond the day after: unknown", hours.on(DayOfWeek.SUNDAY))
        assertEquals(PlaceHours.OnDay.UNKNOWN, PlaceHours.status(hours, DayOfWeek.TUESDAY))
        assertEquals(PlaceHours.OnDay.OPEN, PlaceHours.status(hours, DayOfWeek.MONDAY))
    }

    @Test
    fun hoursThatAreNotShapedAsHoursAreUnknownAndWellFormedHoursRoundTrip() {
        assertNull(PlaceHours.fromJson(null))
        assertNull(PlaceHours.fromJson(JsonPrimitive("open all day")))
        val none =
            PlaceHours.fromJson(json("""{"monday":"always","tuesday":{"status":7},"wednesday":{"status":"open"}}"""))!!
        assertTrue("nothing readable: every day unknown", none.days.isEmpty())

        val original = PlaceHours.fromJson(
            json("""{"monday":{"status":"open","intervals":[{"opens":"08:00","closes":"12:00"},{"opens":"13:00","closes":"18:30"}]},"sunday":{"status":"closed"}}"""),
        )!!
        assertEquals(original, PlaceHours.fromJson(PlaceHours.toJson(original)))
    }

    // ------------------------------------------------------------------------------------ loopback endpoint

    private fun config(endpoint: String) = ChatCompletionsConfig(endpoint, "m", "k")

    @Test
    fun theIpv6LoopbackIsALocalDevelopmentEndpointLikeTheIpv4OneAndNothingLookalikeIs() {
        for (ok in listOf(
            "http://[::1]/v1/chat", "http://[::1]:11434/v1/chat", "http://127.0.0.1:8080/v1/chat",
            "http://localhost:8080/v1/chat", "https://api.example.test/v1/chat",
        )) config(ok)
        for (bad in listOf(
            "http://[::2]/v1/chat",
            "http://[::1].evil.example/v1/chat",
            "http://[::1]evil/v1/chat",
            "http://[::]/v1/chat",
            "http://[0:0:0:0:0:0:0:1]/v1/chat",
            "http://localhost.evil.example/v1/chat",
            "http://example.test/v1/chat",
            "http://[::1]:99999999x/v1/chat",
            "ftp://[::1]/v1/chat",
        )) {
            try {
                config(bad)
                fail("$bad must be refused")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("https"))
            }
        }
    }

    // ------------------------------------------------------------------------------------ API key supplier

    private class RecordingHttp : HttpPort {
        val sent = ArrayList<HttpRequest>()
        override suspend fun post(request: HttpRequest): HttpResponse {
            sent += request
            return HttpResponse(200, resource("/provider/text.json"))
        }

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            sent += request
            return 200
        }
    }

    private val modelRequest = ModelRequest(
        system = "s", messages = listOf(ModelMessage.User("hi", InputMode.TYPED)), tools = emptyList(),
        settings = ReplySettings(), context = obj("notice" to "data"),
    )

    private suspend fun ChatCompletionsProvider.ask(): List<ModelEvent> =
        ArrayList<ModelEvent>().also { out -> respond(modelRequest) { out += it } }

    @Test
    fun theKeySupplierIsAskedForEveryRequestAndItsAnswerIsNotRemembered() = runTest {
        var calls = 0
        val keys = listOf("secret-key-one", "secret-key-two", "secret-key-three")
        val config = ChatCompletionsConfig("https://llm.example.test/v1", "m", { keys[calls++] })
        assertEquals("nothing asked at construction", 0, calls)
        val http = RecordingHttp()
        val provider = ChatCompletionsProvider(http, config)

        provider.ask()
        provider.ask()
        provider.ask()

        assertEquals(3, calls)
        assertEquals(keys.map { "Bearer $it" }, http.sent.map { it.headers["Authorization"] })
        assertTrue(http.sent.none { it.toString().contains("secret-key") })
    }

    @Test
    fun noConfigNorItsRequestEverPrintsTheKey() = runTest {
        val key = "sk-this-must-never-be-printed"
        val old = ChatCompletionsConfig("https://llm.example.test/v1", "m", key, streaming = true)
        val supplied = ChatCompletionsConfig("https://llm.example.test/v1", "m", { key }, streaming = true)
        for (c in listOf(old, supplied)) {
            assertFalse(c.toString(), c.toString().contains(key))
            assertTrue(c.toString().contains("<redacted>"))
            assertFalse("$c".contains("Function") || "$c".contains("Lambda"))
        }
        assertEquals("the older property still answers", key, old.apiKey)
        assertEquals(key, supplied.apiKey)
        assertEquals(key, supplied.key())
    }

    @Test
    fun theOlderConstructorKeepsWorkingAndStillRefusesABlankKey() {
        val c = ChatCompletionsConfig("https://llm.example.test/v1", "m", "k")
        assertEquals("k", c.apiKey)
        assertFalse(c.streaming)
        try {
            ChatCompletionsConfig("https://llm.example.test/v1", "m", "  ")
            fail("a blank key is refused at once")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("API key"))
        }
        try {
            ChatCompletionsConfig("https://llm.example.test/v1", " ", "k")
            fail("a model id is required")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("model"))
        }
    }

    @Test
    fun aSupplierWithNoKeyFailsTheRequestAsAuthAndSendsNothing() = runTest {
        for (supplier in listOf<() -> String>({ "" }, { "   " }, { error("keystore locked") })) {
            val http = RecordingHttp()
            val events =
                ChatCompletionsProvider(http, ChatCompletionsConfig("https://llm.example.test/v1", "m", supplier)).ask()
            assertTrue(http.sent.isEmpty())
            val failure = events.single() as ModelEvent.Failure
            assertEquals(FailureKind.AUTH, failure.kind)
            assertFalse(failure.detail.contains("keystore"))
        }
    }

    // ------------------------------------------------------------------- listeners, transcript, takeover

    @Test
    fun severalListenersHearEveryTurnAndReplyAndOneCanLeave() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("Hello there."), say("Again."))))
        val turnsA = ArrayList<String>()
        val turnsB = ArrayList<String>()
        val replies = ArrayList<String>()
        val order = ArrayList<String>()
        var legacy = 0
        r.session.onTurn = { legacy++; order += "legacy" }
        r.session.onReplyText = { order += "legacy-reply" }
        val a = r.session.addTurnListener { turnsA += it.reply; order += "a" }
        r.session.addTurnListener { turnsB += it.reply; order += "b" }
        r.session.addReplyTextListener { replies += it }

        r.session.submit(UserInput.Typed("hi"))
        assertEquals(listOf("Hello there."), turnsA)
        assertEquals(listOf("Hello there."), turnsB)
        assertEquals(1, legacy)
        assertTrue(replies.joinToString("").contains("Hello"))
        assertEquals(
            "the single slot, then the added ones in order",
            listOf("legacy-reply", "legacy", "a", "b"),
            order.filter { it != "x" })

        a.close()
        a.close()
        r.session.submit(UserInput.Typed("again"))
        assertEquals(listOf("Hello there."), turnsA)
        assertEquals(listOf("Hello there.", "Again."), turnsB)
        assertEquals(2, legacy)
    }

    @Test
    fun aListenerThatThrowsDoesNotStopTheOthersAndIsNotHidden() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("ok"))))
        val heard = ArrayList<String>()
        r.session.addTurnListener { error("broken listener") }
        r.session.addTurnListener { heard += it.reply }
        try {
            r.session.submit(UserInput.Typed("hi"))
            fail("the failure is rethrown")
        } catch (e: IllegalStateException) {
            assertEquals("broken listener", e.message)
        }
        assertEquals(listOf("ok"), heard)
    }

    @Test
    fun theRecognizedTranscriptIsHeardForSpokenTurnsOnly() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("one"), say("two"), say("three"))))
        val transcripts = ArrayList<String>()
        val second = ArrayList<String>()
        r.session.addTranscriptListener { transcripts += it }
        r.session.addTranscriptListener { second += it }

        r.session.submit(UserInput.Speech("Put the clock on the left"))
        r.session.submit(UserInput.Typed("type this"))
        r.session.submit(UserInput.Speech("And the map"))

        assertEquals(listOf("Put the clock on the left", "And the map"), transcripts)
        assertEquals(transcripts, second)
    }

    @Test
    fun manualTakeoverStopsAutomationWithoutTouchingTheSelection() = runTest {
        lateinit var r: dev.quantumbagel.autobahn.assistant.fake.AssistantRig
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Tunes")),
                ScriptedProvider.react { _ ->
                    r.session.manualTakeover(PaneId("p1"))
                    listOf(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click"))
                },
                say("You took over."),
            ),
        )
        r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        val before: Selection? = r.session.selection.selected

        val results = r.session.submit(UserInput.Typed("operate the app")).executions.map { it.result }

        assertEquals(JsonPrimitive("manual_takeover"), results[1].facts["ended"])
        assertTrue(r.control.acts.isEmpty())
        assertEquals("the selection is exactly as it was", before, r.session.selection.selected)

        // tapPane is the same takeover plus a selection.
        val outcome = r.session.tapPane(PaneId("p2"))
        assertNotEquals(before, r.session.selection.selected)
        assertEquals(Selection.Pane(PaneId("p2")), r.session.selection.selected)
        assertNotEquals(null, outcome)
    }

    // ------------------------------------------------------------------------------------ navigation shown

    @Test
    fun navigationSaysWhereItEndedUp() = runTest {
        val expected = mapOf(
            NavigationShown.OPENED_ON_PHONE to "opened on your phone",
            NavigationShown.SHOWN_IN_PANE to "shown in a window",
            NavigationShown.PLACE_ONLY to "No route was started",
            NavigationShown.UNSPECIFIED to "Route preview requested in Maps.",
        )
        for ((shown, words) in expected) {
            val r = rig(
                provider = ScriptedProvider(
                    listOf(
                        step(
                            call(
                                "navigate",
                                "address" to "1 Main St",
                                "mode" to "preview"
                            )
                        ), say("ok")
                    )
                ),
                confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED),
            )
            r.park()
            r.navigation.shown = shown
            val result = r.session.submit(UserInput.Typed("take me to 1 Main St")).exec("navigate").result
            assertEquals(shown.name, ResultStatus.OK, result.status)
            assertEquals(JsonPrimitive(shown.name.lowercase()), result.facts["shown"])
            assertTrue("$shown: ${result.message}", result.message.contains(words))
            assertFalse("never claims guidance it did not see", result.verified)
            if (shown == NavigationShown.PLACE_ONLY) assertFalse(result.message.contains("requested"))
        }
        assertEquals(
            NavigationShown.UNSPECIFIED,
            dev.quantumbagel.autobahn.assistant.port.NavigationResponse.Requested("Maps", false).shown
        )
    }

    // ------------------------------------------------------------------------------------ permission store

    private class RecordingStore(initial: Map<String, Set<Grant>> = emptyMap()) : GrantStore {
        val data = HashMap(initial)
        var failSave = false
        var failLoad = false
        val saves = ArrayList<Pair<String, Set<Grant>>>()

        override fun load(): Map<String, Set<Grant>> {
            if (failLoad) error("disk gone")
            return data.toMap()
        }

        override fun save(packageName: String, grants: Set<Grant>) {
            if (failSave) error("disk full")
            saves += packageName to grants
            if (grants.isEmpty()) data.remove(packageName) else data[packageName] = grants
        }
    }

    @Test
    fun grantsAreWrittenThroughAndReadBackByTheNextInstance() {
        val store = RecordingStore()
        val first = AppPermissions(store)
        first.grant("com.example.tunes", Grant.CONTROL)
        first.grant("com.example.tunes", Grant.SHARE_SCREEN)
        first.grant("com.example.tunes", Grant.SHARE_SCREEN) // nothing new: nothing written
        first.grant("com.example.moonfin", Grant.CONTROL)
        first.revoke("com.example.tunes", Grant.SHARE_SCREEN)
        first.revoke("com.example.tunes", Grant.SHARE_SCREEN) // nothing to revoke: nothing written
        assertEquals(4, store.saves.size)

        val second = AppPermissions(store)
        assertTrue(second.controlGranted("com.example.tunes"))
        assertFalse(second.shareGranted("com.example.tunes"))
        assertTrue(second.controlGranted("com.example.moonfin"))
        assertFalse(second.controlGranted("com.example.unknown"))

        second.revoke("com.example.moonfin", Grant.CONTROL)
        assertEquals("a revoked app is gone from the store too", setOf("com.example.tunes"), store.data.keys)
    }

    @Test
    fun theDefaultStoreIsInMemoryAndPerInstance() {
        val a = AppPermissions()
        a.grant("p", Grant.CONTROL)
        assertTrue(a.controlGranted("p"))
        assertFalse(AppPermissions().controlGranted("p"))
        val shared = InMemoryGrantStore()
        AppPermissions(shared).grant("q", Grant.SHARE_SCREEN)
        assertTrue(AppPermissions(shared).shareGranted("q"))
        assertEquals(mapOf("q" to setOf(Grant.SHARE_SCREEN)), shared.load())
        assertTrue(AppPermissions(InMemoryGrantStore(mapOf("seed" to setOf(Grant.CONTROL)))).controlGranted("seed"))
    }

    @Test
    fun storageFailuresFailSafe() {
        val broken = RecordingStore(mapOf("p" to setOf(Grant.CONTROL))).also { it.failLoad = true }
        assertFalse("an unreadable store grants nothing", AppPermissions(broken).controlGranted("p"))

        val store = RecordingStore()
        val permissions = AppPermissions(store)
        permissions.grant("p", Grant.CONTROL)
        val revoked = ArrayList<Pair<String, Grant>>()
        permissions.onRevoked { pkg, g -> revoked += pkg to g }

        store.failSave = true
        try {
            permissions.grant("q", Grant.CONTROL)
            fail("the failure reaches the caller")
        } catch (expected: IllegalStateException) {
            assertEquals("disk full", expected.message)
        }
        assertFalse("a grant that could not be recorded is not made", permissions.controlGranted("q"))

        try {
            permissions.revoke("p", Grant.CONTROL)
            fail("the failure reaches the caller")
        } catch (expected: IllegalStateException) {
            assertEquals("disk full", expected.message)
        }
        assertFalse("a revoke is never lost to a storage error", permissions.controlGranted("p"))
        assertEquals("and its listeners were told", listOf("p" to Grant.CONTROL), revoked)
        assertSame(permissions, permissions)
    }
}
