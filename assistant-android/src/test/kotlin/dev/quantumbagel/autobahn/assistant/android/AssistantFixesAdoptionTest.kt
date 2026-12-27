// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.ports.AndroidMediaCatalog
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.BrowsedItem
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserSearch
import dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode
import dev.quantumbagel.autobahn.assistant.android.ports.Hours
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.IntentNavigation
import dev.quantumbagel.autobahn.assistant.android.ports.JsonPlaces
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserHandle
import dev.quantumbagel.autobahn.assistant.android.ports.PlaybackStates
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointCheck
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointProblem
import dev.quantumbagel.autobahn.assistant.android.provider.ProviderTarget
import dev.quantumbagel.autobahn.assistant.android.provider.VaultChatProvider
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.ui.ConversationEntry
import dev.quantumbagel.autobahn.assistant.android.ui.TalkController
import dev.quantumbagel.autobahn.assistant.android.ui.TalkReducer
import dev.quantumbagel.autobahn.assistant.android.ui.UiConfirmationPort
import dev.quantumbagel.autobahn.assistant.android.ui.navigationText
import dev.quantumbagel.autobahn.assistant.android.ui.playbackText
import dev.quantumbagel.autobahn.assistant.fake.FakeAppCatalog
import dev.quantumbagel.autobahn.assistant.fake.FixedToday
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PlaybackChange
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.PlaceHours
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.time.DayOfWeek

/** One test per gap `:assistant` closed, adopted here. */
class AssistantFixesAdoptionTest {
    // ------------------------------------------------------------------ 1. IPv6 loopback

    @Test
    fun `only localhost and 127_0_0_1 are development endpoints and everything else still needs https`() {
        // F-13: the debug network security config permits cleartext to exactly localhost and 127.0.0.1, so the policy
        // allows exactly those; the IPv6 loopback would be refused by Android anyway and is refused here first.
        assertEquals(
            EndpointCheck.Ok("http://127.0.0.1:11434/v1/chat", loopback = true),
            EndpointPolicy.check("http://127.0.0.1:11434/v1/chat")
        )
        assertEquals(EndpointCheck.Ok("http://localhost/v1", loopback = true), EndpointPolicy.check("http://LOCALHOST/v1"))
        assertEquals(EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS), EndpointPolicy.check("http://[::1]/v1"))
        assertEquals(EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS), EndpointPolicy.check("http://[fe80::1]/v1"))
        assertTrue(
            "a host that only starts like loopback is refused",
            EndpointPolicy.check("http://localhost.example.test/v1") is EndpointCheck.Invalid
        )
        assertEquals(
            "loopback still needs a path",
            EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS),
            EndpointPolicy.check("http://127.0.0.1:8080")
        )
        assertTrue(EndpointPolicy.check("https://[2001:db8::1]/v1") is EndpointCheck.Ok)
        // What passes here must be accepted by :assistant's config too.
        ChatCompletionsConfig("http://127.0.0.1:11434/v1/chat", "m", { TEST_KEY })
    }

    // ------------------------------------------------------------------ 2. key supplier

    /** Every String reachable from [root] through fields of Autobahn classes (depth-bounded). */
    private fun reachableStrings(root: Any, depth: Int = 6, seen: MutableSet<Any> = HashSet()): List<String> {
        if (depth == 0 || !seen.add(root)) return emptyList()
        if (root is String) return listOf(root)
        if (root is Pair<*, *>) return listOfNotNull(root.first, root.second).flatMap {
            reachableStrings(
                it,
                depth - 1,
                seen
            )
        }
        if (!root.javaClass.name.startsWith("dev.quantumbagel")) return emptyList()
        val out = ArrayList<String>()
        var c: Class<*>? = root.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                f.isAccessible = true
                f.get(root)?.let { out += reachableStrings(it, depth - 1, seen) }
            }
            c = c.superclass
        }
        return out
    }

    @Test
    fun `the provider reads the key per request through the supplier and keeps none`() = runTest {
        val request = ModelRequest("system", emptyList(), emptyList(), ReplySettings(), JsonObject(emptyMap()))
        val http = RecordingHttp { HttpResponse(200, """{"choices":[{"message":{"content":"hi"}}]}""") }
        val vault = vault(TEST_KEY)
        val target = ProviderTarget("https://llm.example.test/v1/chat/completions", "model-x", streaming = false)
        val provider = VaultChatProvider(http, { target }, vault)

        provider.respond(request) {}
        assertEquals("Bearer $TEST_KEY", http.requests.last().headers["Authorization"])
        assertFalse("no config or provider holds the key", reachableStrings(provider).contains(TEST_KEY))
        assertFalse(reachableStrings(provider).any { it.contains(TEST_KEY) })
        assertFalse(http.requests.last().toString().contains(TEST_KEY))

        vault.set("test-credential-replaced-5678")
        provider.respond(request) {}
        assertEquals(
            "a replaced key is used on the next request",
            "Bearer test-credential-replaced-5678",
            http.requests.last().headers["Authorization"]
        )

        vault.remove()
        val events = ArrayList<ModelEvent>()
        provider.respond(request) { events += it }
        assertEquals(FailureKind.AUTH, (events.single() as ModelEvent.Failure).kind)
        assertEquals("nothing is sent without a key", 2, http.requests.size)
    }

    // ------------------------------------------------------------------ 3. per-weekday hours

    @Test
    fun `places hours come straight from PlaceHours fromJson, one bad day leaving the rest`() = runTest {
        val body = resource("/fixtures/places-ok.json")
        val places =
            JsonPlaces(RecordingHttp { HttpResponse(200, body) }, { "https://places.example.test/" }, null, Clock { 0 })
                .search("gardens", null, 10) as dev.quantumbagel.autobahn.assistant.port.PlacesResponse.Results
        val rawB =
            ((AssistantJson.parseToJsonElement(body) as JsonObject)["places"] as kotlinx.serialization.json.JsonArray)[1] as JsonObject
        val expected = PlaceHours.fromJson(rawB["hours"])
        assertEquals(expected, places.places[1].hours)
        assertTrue(expected!!.on(DayOfWeek.SATURDAY) != null)
        assertNull(expected.on(DayOfWeek.FRIDAY))
        @Suppress("DEPRECATION")
        assertEquals("the old name delegates", expected, Hours.parse(rawB["hours"]))
    }

    // ------------------------------------------------------------------ 4. listeners

    private class Rig(
        scope: TestScope,
        provider: ScriptedProvider,
        ports: (Clock) -> StandardPorts = { StandardPorts(today = FixedToday(DayOfWeek.SATURDAY)) }
    ) {
        val clock = Clock { scope.testScheduler.currentTime }
        private val vclock = VehicleClock { scope.testScheduler.currentTime }
        private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val permissions = AppPermissions()
        val apps = FakeAppCatalog(
            listOf(
                InstalledApp(
                    "org.example.music",
                    "Example Music",
                    setOf(HostingMode.SHORTCUT),
                    true,
                    null
                )
            )
        )
        lateinit var controller: TalkController
        private val confirmations = UiConfirmationPort { controller.confirmationChanged(it) }
        val session = AssistantSession(
            provider,
            StandardTools.registry(ports(clock), clock, monitor, null, null, null),
            monitor,
            confirmations,
            clock,
            scope.backgroundScope,
            apps = apps,
            permissions = permissions,
        )

        init {
            controller = TalkController(session, confirmations, null, scope.backgroundScope)
        }

        val entries get() = controller.state.value.entries
    }

    @Test
    fun `talk state uses added listeners, leaving the session's own slots to the app`() = runTest {
        val rig = Rig(
            this,
            ScriptedProvider().enqueue(ScriptedProvider.say("Spoken answer."), ScriptedProvider.say("Typed answer."))
        )
        val appTurns = ArrayList<TurnOutcome>()
        val appText = StringBuilder()
        rig.session.onTurn = { appTurns += it }
        rig.session.onReplyText = { appText.append(it) }

        rig.session.submit(UserInput.Speech("why do leaves turn red"))
        settle()
        val you = rig.entries.filterIsInstance<ConversationEntry.You>()
        assertEquals(listOf("why do leaves turn red" to InputMode.SPEECH), you.map { it.text to it.mode })
        assertEquals("Spoken answer.", (rig.entries.last() as ConversationEntry.Reply).text)
        assertEquals(1, appTurns.size)
        assertEquals("Spoken answer.", appText.toString())

        rig.controller.onIntent(dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent.Send("and typed"))
        settle()
        val all = rig.entries.filterIsInstance<ConversationEntry.You>()
        assertEquals(
            "a typed turn is not a transcript, and is shown once",
            listOf(InputMode.SPEECH, InputMode.TYPED),
            all.map { it.mode })

        rig.controller.close()
        val before = rig.entries.size
        rig.session.submit(UserInput.Speech("after close"))
        settle()
        assertEquals("closed listeners hear nothing more", before, rig.entries.size)
        assertEquals("the app's slot still works", 3, appTurns.size)
    }

    // ------------------------------------------------------------------ 5, 6. takeover and grants through the runtime

    @Test
    fun `manual takeover leaves the selection and grants live in the settings store`() = runTest {
        val kv = InMemoryKeyValueStore()
        AssistantSettingsStore(kv).setGrant("org.example.music", Grant.CONTROL, true)
        val (runtime, platform) = runtimeOn(kv)
        val session = runtime.session!!
        assertTrue(
            "read from the store when built, not copied in",
            session.permissions.controlGranted("org.example.music")
        )

        runtime.onPaneTapped(PaneId("p1"))
        settle()
        assertEquals(Selection.Pane(PaneId("p1")), session.selection.selected)
        runtime.onManualTakeover(PaneId("p2"))
        settle()
        assertEquals("a takeover does not move the selection", Selection.Pane(PaneId("p1")), session.selection.selected)

        val revoked = ArrayList<Pair<String, Grant>>()
        session.permissions.onRevoked { p, g -> revoked += p to g }
        runtime.onSettingsIntent(
            dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent.SetGrant(
                "org.example.music",
                Grant.CONTROL,
                false
            )
        )
        settle()
        assertEquals(listOf("org.example.music" to Grant.CONTROL), revoked)
        runtime.onSettingsIntent(
            dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent.SetGrant(
                "org.example.music",
                Grant.SHARE_SCREEN,
                true
            )
        )
        settle()
        val reloaded = AssistantSettingsStore(kv).state.value
        assertFalse(reloaded.granted("org.example.music", Grant.CONTROL))
        assertTrue(
            "a live grant is written through to the settings",
            reloaded.granted("org.example.music", Grant.SHARE_SCREEN)
        )
        assertTrue(platform.created.isNotEmpty())
        runtime.close()
    }

    private fun TestScope.runtimeOn(kv: InMemoryKeyValueStore): Pair<AssistantRuntime, AssistantRuntimeTest.CountingPlatform> {
        AssistantSettingsStore(kv).update { it.copy(enabled = true) }
        val platform = AssistantRuntimeTest.CountingPlatform(backgroundScope, kv)
        val clock = Clock { testScheduler.currentTime }
        val vclock = VehicleClock { testScheduler.currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val tiles = dev.quantumbagel.autobahn.core.tile.TileRegistry.builtIn()
        val editor = dev.quantumbagel.autobahn.core.edit.ScreenEditor(
            dev.quantumbagel.autobahn.core.store.InMemoryScreenStore(
                dev.quantumbagel.autobahn.assistant.fake.Screens.row(listOf("tile:clock", "tile:media")), clock,
            ),
            tiles, clock, { dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.WIDE_CAR },
            dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge.parkGate { monitor },
        )
        val runtime = AssistantRuntime(
            platform, backgroundScope,
            AssistantDeps(
                editor = { editor },
                tiles = tiles,
                profile = { dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.WIDE_CAR },
                monitor = monitor,
                rail = dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator(),
                clock = clock,
            ),
        )
        settle()
        assertTrue(runtime.isLive)
        return runtime to platform
    }

    // ------------------------------------------------------------------ 7. typed navigation result

    @Test
    fun `navigation says where it ended up through the typed field, in the reply and its words`() = runTest {
        val launcher = object : IntentLauncher {
            override fun handlerLabel(intent: ViewIntent) = if (intent.uri.startsWith("geo:")) "Maps" else null
            override fun launch(intent: ViewIntent) = true
        }
        val rig = Rig(
            this,
            ScriptedProvider().enqueue(
                ScriptedProvider.call("navigate", obj("address" to "1 Park Road, Columbus, OH", "mode" to "preview")),
                ScriptedProvider.say("Here it is."),
            ),
        ) {
            StandardPorts(
                navigation = IntentNavigation(launcher) { DisplayMode.LOCAL },
                today = FixedToday(DayOfWeek.SATURDAY)
            )
        }
        rig.controller.onIntent(dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent.Send("show me 1 Park Road"))
        settle()
        // A preview opens the map app on the phone, so it is confirmed first (F-28).
        val asked = rig.controller.state.value.confirmation!!
        rig.controller.onIntent(dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent.Answer(asked.id, approved = true))
        settle()
        val reply = rig.entries.filterIsInstance<ConversationEntry.Reply>().last()
        assertEquals(NavigationShown.PLACE_ONLY, reply.navigation)
        assertTrue(reply.report.joinToString(), reply.report.any { it.contains("No route was started") })
        assertEquals(R.string.assistant_nav_place_only, navigationText(NavigationShown.PLACE_ONLY))
        assertEquals(
            "every value has its own words",
            NavigationShown.entries.size, NavigationShown.entries.map(::navigationText).toSet().size,
        )

        fun nav(shown: String?) = ToolResult(
            "r", "navigate", ResultStatus.OK, "m", 0, verified = false,
            facts = shown?.let { mapOf("shown" to JsonPrimitive(it)) } ?: emptyMap(),
        )
        assertEquals(NavigationShown.OPENED_ON_PHONE, TalkReducer.navigationShown(nav("opened_on_phone")))
        assertNull("unspecified adds nothing", TalkReducer.navigationShown(nav("unspecified")))
        assertNull(TalkReducer.navigationShown(nav(null)))
    }

    // ------------------------------------------------------------------ 8, 9. playback honesty

    private class Handle(var state: PlaybackState?) : MediaBrowserHandle {
        override var connected = true
        override suspend fun search(query: String) =
            BrowserSearch.Items(
                listOf(
                    BrowsedItem(
                        "track-1",
                        "Example Song",
                        "Example Band",
                        browsable = false,
                        playable = true
                    )
                )
            )

        override fun playback(): PlaybackState? = state
        override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?) = MediaControlResponse.Sent
        override fun disconnect() {
            connected = false
        }
    }

    @Test
    fun `unknown playback is unverified in the media result and its words, never unchanged`() = runTest {
        val handle = Handle(PlaybackState(PlaybackStatus.PAUSED, "track-old"))
        val gateway = object : MediaBrowserGateway {
            override suspend fun connect(packageName: String) = BrowserConnect.Connected(handle)
        }
        val media = AndroidMediaCatalog(gateway, null, Clock { 0 })
        val search =
            { ScriptedProvider.call("media_search", obj("app" to "org.example.music", "query" to "example band")) }
        val rig = Rig(
            this,
            ScriptedProvider().enqueue(
                search(),
                ScriptedProvider.say("Found it."),
                search(),
                ScriptedProvider.say("Again.")
            )
        ) {
            StandardPorts(media = media, today = FixedToday(DayOfWeek.SATURDAY))
        }
        rig.permissions.grant("org.example.music", Grant.CONTROL)

        // First search: no connection yet, so "before" could not be observed.
        val first = rig.session.submit(UserInput.Typed("search example band without playing anything"))
        settle()
        val facts = first.executions.single().result.facts
        assertEquals(JsonPrimitive("unverified"), facts["playback_change"])
        assertEquals(JsonNull, facts["playback_unchanged"])
        val g1 = rig.entries.filterIsInstance<ConversationEntry.Results>().last().group
        assertEquals(PlaybackChange.UNVERIFIED, g1.playback)
        assertEquals(R.string.assistant_playback_unverified, playbackText(g1.playback!!))
        assertNotEquals(R.string.assistant_playback_unchanged, playbackText(PlaybackChange.UNVERIFIED))

        // Second search: observed paused before and after.
        rig.session.submit(UserInput.Typed("again"))
        settle()
        assertEquals(
            PlaybackChange.UNCHANGED,
            rig.entries.filterIsInstance<ConversationEntry.Results>().last().group.playback
        )

        val missing = ToolResult("r", "media_search", ResultStatus.OK, "m", 0, verified = true)
        assertEquals(
            "a missing fact is never read as unchanged",
            PlaybackChange.UNVERIFIED,
            TalkReducer.playbackChange(missing)
        )
    }

    @Test
    fun `the media adapter reports what it cannot observe as unknown`() = runTest {
        val handle = Handle(null)
        val sessions = object : ActiveSessions {
            override fun accessGranted() = true
            override fun playback(packageName: String): PlaybackState? = null
            override fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse? =
                null
            override fun playsFromSearch(packageName: String) = false
            override fun playFromSearch(packageName: String, query: String) = null
        }
        val media = AndroidMediaCatalog(object : MediaBrowserGateway {
            override suspend fun connect(packageName: String) = BrowserConnect.Connected(handle)
        }, sessions, Clock { 0 })
        assertEquals("never connected", PlaybackStatus.UNKNOWN, media.playback("org.example.music").status)
        media.search("org.example.music", "q", 1)
        assertEquals(
            "a connection without a controller",
            PlaybackStatus.UNKNOWN,
            media.playback("org.example.music").status
        )
        handle.state = PlaybackState(PlaybackStatus.PLAYING)
        handle.connected = false
        assertEquals(
            "a dropped connection is not trusted",
            PlaybackStatus.UNKNOWN,
            media.playback("org.example.music").status
        )
        assertEquals(PlaybackStatus.UNKNOWN, PlaybackStates.of(null))
        assertEquals("an unknown platform state", PlaybackStatus.UNKNOWN, PlaybackStates.of(99))
        assertEquals(
            PlaybackChange.UNVERIFIED,
            PlaybackChange.of(PlaybackState(PlaybackStatus.UNKNOWN), PlaybackState(PlaybackStatus.PAUSED))
        )
    }
}
