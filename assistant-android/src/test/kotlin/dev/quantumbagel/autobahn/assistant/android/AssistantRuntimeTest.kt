// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.FakeFocus
import dev.quantumbagel.autobahn.assistant.android.audio.FakePermission
import dev.quantumbagel.autobahn.assistant.android.audio.FakeSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.FakeSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.PhoneAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry
import dev.quantumbagel.autobahn.assistant.android.ports.PackageSource
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.ports.garden
import dev.quantumbagel.autobahn.assistant.android.ports.saturday
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.SearchKind
import dev.quantumbagel.autobahn.assistant.android.settings.SearchMode
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessState
import dev.quantumbagel.autobahn.assistant.android.settings.SystemScreens
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun TestScope.runtimeDeps(
    useCarAudio: () -> Boolean = { false },
    captureAllowed: () -> Boolean = { true },
    ringing: () -> Boolean = { false },
): AssistantDeps {
    val clock = Clock { testScheduler.currentTime }
    val vclock = VehicleClock { testScheduler.currentTime }
    val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
    val tiles = TileRegistry.builtIn()
    val editor = ScreenEditor(
        InMemoryScreenStore(Screens.row(listOf("tile:clock", "tile:media")), clock), tiles, clock,
        { DisplayProfiles.WIDE_CAR }, VehicleBridge.parkGate { monitor },
    )
    return AssistantDeps(
        editor = { editor },
        tiles = tiles,
        profile = { DisplayProfiles.WIDE_CAR },
        monitor = monitor,
        rail = FakeRailNavigator(),
        useCarAudio = useCarAudio,
        captureAllowed = captureAllowed,
        ringing = ringing,
        clock = clock,
    )
}

class AssistantRuntimeTest {
    /** Counts every creation of something that could touch the network, the microphone or an optional service. */
    class CountingPlatform(
        scope: CoroutineScope,
        val kv: InMemoryKeyValueStore = InMemoryKeyValueStore(),
        /** Builds the phone port from the poster the runtime bound; null builds the default fake port. */
        private val audioFactory: ((Poster) -> PhoneAudioPort)? = null,
    ) : AssistantPlatform {
        val created = ArrayList<String>()
        val vaults = CredentialField.entries.associateWith { CredentialVault(MemoryStorage(), FakeCipher()) }
        val http = RecordingHttp()
        var audio: PhoneAudioPort? = null
        val input = FakeSpeechInput()
        val output = FakeSpeechOutput()
        var listener: ((A11yEvent) -> Unit)? = null
        override val ownPackage = "dev.quantumbagel.autobahn"
        private var bound: Poster = scope.poster()
        override val poster: Poster get() = bound

        override fun bindPoster(poster: Poster) {
            bound = poster
        }

        override fun settings(): KeyValueStore = kv
        override fun vault(field: CredentialField): CredentialVault = vaults.getValue(field)
        override fun preferences(): PreferenceStore = InMemoryPreferenceStore()
        override fun access(): SpecialAccessControls = object : SpecialAccessControls {
            override fun mediaAccess() = SpecialAccessState()
            override fun setMediaAccessComponent(on: Boolean) {
                created += "media-access-component:$on"
            }

            override fun assistedControl() = SpecialAccessState()
            override fun setAssistedControlComponent(on: Boolean) {
                created += "assisted-component:$on"
            }

            override fun restrictedSettingsLikely() = false
        }

        override fun screens(): SystemScreens = object : SystemScreens {
            override fun notificationAccess() = Unit
            override fun accessibility() = Unit
            override fun appInfo() = Unit
        }

        override fun http(): HttpPort = http.also { created += "http" }
        override fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort {
            created += "phone-audio"
            return (audioFactory?.invoke(poster) ?: PhoneAudioPort(
                input,
                output,
                FakeFocus(),
                FakePermission(),
                poster
            ))
                .also { audio = it }
        }

        override fun carAudio(
            seam: CarAudioSeam,
            permission: () -> MicPermissionRequester?,
            scope: CoroutineScope
        ): ManagedAudioPort {
            created += "car-audio"
            return PhoneAudioPort(FakeSpeechInput(), FakeSpeechOutput(), FakeFocus(), FakePermission(), poster)
        }

        override fun voices(): List<String> = output.voices()
        override fun packages(): PackageSource {
            created += "packages"
            return object : PackageSource {
                override fun entries() = listOf(PackageEntry("org.example.music", "Example Music", true, true))
            }
        }

        override fun mediaGateway(): MediaBrowserGateway {
            created += "media-gateway"
            return object : MediaBrowserGateway {
                override suspend fun connect(packageName: String) = BrowserConnect.Refused
            }
        }

        override fun activeSessions(): ActiveSessions {
            created += "active-sessions"
            return object : ActiveSessions {
                override fun accessGranted() = false
                override fun playback(packageName: String): PlaybackState? = null
                override fun control(packageName: String, action: MediaAction, itemId: String?) = null
                override fun playsFromSearch(packageName: String) = false
                override fun playFromSearch(packageName: String, query: String) = null
            }
        }

        override fun intents(): IntentLauncher {
            created += "intents"
            return object : IntentLauncher {
                override fun handlerLabel(intent: ViewIntent): String? = null
                override fun launch(intent: ViewIntent) = false
            }
        }

        override fun accessibility(): A11yHost? = null.also { created += "accessibility" }
        override fun listenAccessibility(listener: ((A11yEvent) -> Unit)?) {
            created += "a11y-listener:${listener != null}"
            this.listener = listener
        }
    }

    private fun TestScope.runtime(platform: CountingPlatform) =
        AssistantRuntime(platform, backgroundScope, runtimeDeps())

    @Test
    fun `a ringing phone and a setting silence every sound, and a car without audio gets none from the phone`() = runTest {
        var ringing = false
        var inCar = false
        lateinit var wanted: () -> Boolean
        val platform = CountingPlatform(backgroundScope)
        val here = object : TalkSounds by TalkSounds.NONE {}
        val runtime = AssistantRuntime(
            object : AssistantPlatform by platform {
                override fun bindSounds(scope: CoroutineScope, on: () -> Boolean) {
                    wanted = on
                }

                override fun sounds(car: CarAudioSeam?) = here
            },
            backgroundScope, runtimeDeps(useCarAudio = { inCar }, ringing = { ringing }),
        )
        settle()
        assertTrue(wanted())
        ringing = true
        assertFalse(wanted())
        ringing = false
        runtime.onSettingsIntent(SettingsIntent.SetSounds(false))
        settle()
        assertFalse(wanted())
        assertSame(here, runtime.sounds())
        inCar = true
        assertSame(TalkSounds.NONE, runtime.sounds())
    }

    @Test
    fun `with the assistant off nothing networked, audio or optional is created`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val runtime = runtime(platform)
        settle()
        assertTrue("created: ${platform.created}", platform.created.isEmpty())
        assertFalse(runtime.isLive)
        assertNull(runtime.session)
        assertEquals(TalkAvailability.OFF, runtime.talk.value.availability)

        runtime.onTalkIntent(TalkIntent.Talk)
        runtime.onTalkIntent(TalkIntent.Send("hello"))
        runtime.onTalkIntent(TalkIntent.Stop)
        runtime.rail.talk()
        runtime.rail.stop()
        runtime.onDisconnect()
        runtime.onReconnect()
        settle()
        assertEquals(TalkNotice.ASSISTANT_OFF, runtime.talk.value.notice)
        assertEquals(MicState.OFF, runtime.talk.value.mic)
        assertTrue(runtime.talk.value.entries.isEmpty())
        assertTrue("created: ${platform.created}", platform.created.isEmpty())
        assertTrue(platform.http.requests.isEmpty())

        // Settings work while off, without creating anything either (keys go to the vault only).
        runtime.onSettingsIntent(
            SettingsIntent.SetEndpoint(
                dev.quantumbagel.autobahn.assistant.android.settings.EndpointField.PROVIDER,
                "https://llm.example.test/v1/chat/completions"
            )
        )
        runtime.onSettingsIntent(SettingsIntent.SetModel("model-x"))
        runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        runtime.onSettingsIntent(SettingsIntent.Open(SettingsPage.MEMORY))
        settle()
        assertTrue("created: ${platform.created}", platform.created.isEmpty())
        assertFalse(platform.kv.dump().contains(TEST_KEY))
        assertEquals(TalkAvailability.OFF, runtime.talk.value.availability)
    }

    @Test
    fun `switching on builds the session, switching off releases it`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val runtime = runtime(platform)
        runtime.onSettingsIntent(SettingsIntent.SetEnabled(true))
        settle()
        assertTrue(runtime.isLive)
        assertTrue(platform.created.containsAll(listOf("http", "phone-audio", "media-gateway", "intents", "packages")))
        assertEquals("on, but no provider yet", TalkAvailability.NEEDS_PROVIDER, runtime.talk.value.availability)
        assertTrue("no request without a provider", platform.http.requests.isEmpty())
        runtime.onTalkIntent(TalkIntent.Talk)
        settle()
        assertEquals(TalkNotice.NEEDS_PROVIDER, runtime.talk.value.notice)
        assertFalse("no microphone without a provider", platform.audio!!.capturing)

        runtime.onSettingsIntent(
            SettingsIntent.SetEndpoint(
                dev.quantumbagel.autobahn.assistant.android.settings.EndpointField.PROVIDER,
                "https://llm.example.test/v1/chat/completions"
            )
        )
        runtime.onSettingsIntent(SettingsIntent.SetModel("model-x"))
        runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        settle()
        assertEquals(TalkAvailability.READY, runtime.talk.value.availability)

        // A grant set in settings reaches the live session's permissions.
        runtime.onSettingsIntent(SettingsIntent.SetGrant("org.example.music", Grant.CONTROL, true))
        settle()
        assertTrue(runtime.session!!.permissions.controlGranted("org.example.music"))
        assertFalse(runtime.session!!.permissions.shareGranted("org.example.music"))

        runtime.onSettingsIntent(SettingsIntent.SetEnabled(false))
        settle()
        assertFalse(runtime.isLive)
        assertNull(runtime.session)
        assertEquals(1, platform.output.shutdowns)
        assertEquals(TalkAvailability.OFF, runtime.talk.value.availability)
        assertEquals("a11y-listener:false", platform.created.last())
    }

    @Test
    fun `an app allowed in the conversation is followed and shown in settings like one allowed there`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val watched = ArrayList<Set<String>>()
        val runtime = AssistantRuntime(
            object : AssistantPlatform by platform {
                override fun watchAccessibility(packages: Set<String>) {
                    watched += packages
                }
            },
            backgroundScope, runtimeDeps(),
        )
        runtime.onSettingsIntent(SettingsIntent.SetEnabled(true))
        settle()
        runtime.session!!.permissions.grant("org.example.music", Grant.CONTROL)
        settle()
        assertEquals(setOf("org.example.music"), watched.last())
        assertTrue(runtime.settings.value.settings.granted("org.example.music", Grant.CONTROL))
        runtime.onSettingsIntent(SettingsIntent.SetGrant("org.example.music", Grant.CONTROL, false))
        settle()
        assertEquals(emptySet<String>(), watched.last())
    }

    @Test
    fun `optional services are only switched by the person`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val runtime = runtime(platform)
        runtime.onSettingsIntent(SettingsIntent.SetMediaAccess(true))
        runtime.onSettingsIntent(SettingsIntent.SetAssistedControl(true))
        settle()
        assertEquals(listOf("media-access-component:true", "assisted-component:true"), platform.created)
        assertTrue(runtime.settings.value.settings.mediaAccessOptIn)
        assertTrue(runtime.settings.value.settings.assistedControlOptIn)
    }

    @Test
    fun `search probes require an explicit request and do not send conversation data or contact the model`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val r = runtime(platform)
        r.onSettingsIntent(SettingsIntent.Open(SettingsPage.SEARCH))
        r.onSettingsIntent(SettingsIntent.SetSearchMode(SearchKind.WEB, SearchMode.DIRECT))
        r.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.TAVILY_KEY, TEST_KEY))
        r.onSettingsIntent(SettingsIntent.TestSearch(SearchKind.WEB))
        settle()
        assertTrue(platform.created.isEmpty())
        r.onSettingsIntent(SettingsIntent.SetEnabled(true))
        settle()
        assertTrue(platform.http.requests.isEmpty())
        platform.http.respond = { HttpResponse(200, """{"results":[{"title":"test","url":"https://example.test"}]}""") }
        r.onSettingsIntent(SettingsIntent.TestSearch(SearchKind.WEB))
        settle()
        assertEquals(1, r.settings.value.searchCheck?.count)
        assertNull(r.settings.value.searchCheck?.failure)
        assertTrue(platform.http.requests.single().body.contains(SearchKind.WEB.sample))
        assertFalse(platform.kv.dump().contains(TEST_KEY))
        assertEquals(SearchMode.DIRECT, AssistantSettingsStore(platform.kv).state.value.webMode)
        assertTrue(r.session!!.messages.isEmpty())
        assertTrue(r.audioClosed)
        r.onSettingsIntent(SettingsIntent.SetSearchMode(SearchKind.WEB, SearchMode.OFF))
        settle()
        assertNull(r.settings.value.searchCheck)
        r.onSettingsIntent(SettingsIntent.TestSearch(SearchKind.WEB))
        settle()
        assertEquals(1, platform.http.requests.size)
    }

    @Test
    fun `tool smoke uses saved streaming transport but cannot dispatch a model action`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val r = runtime(platform)
        r.onSettingsIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        r.onSettingsIntent(
            SettingsIntent.SetEndpoint(
                EndpointField.PROVIDER,
                "https://chat.example.test/v1/chat/completions"
            )
        )
        r.onSettingsIntent(SettingsIntent.SetModel("fixture"))
        r.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        r.onSettingsIntent(SettingsIntent.TestTools)
        settle()
        assertTrue(platform.http.requests.isEmpty())
        r.onSettingsIntent(SettingsIntent.SetEnabled(true))
        settle()
        fun stream(name: String) = listOf(
            "data: " + obj(
                "choices" to listOf(
                    obj(
                        "delta" to obj(
                            "tool_calls" to listOf(
                                obj(
                                    "index" to 0, "id" to "one", "type" to "function",
                                    "function" to obj("name" to name, "arguments" to obj("number" to 7).toString()),
                                )
                            )
                        ), "finish_reason" to "tool_calls"
                    )
                )
            ),
            "data: [DONE]",
        )
        platform.http.lines = stream("sample_number")
        r.onSettingsIntent(SettingsIntent.TestTools)
        settle()
        assertTrue(r.settings.value.toolCheck!!.matched)
        val request = platform.http.requests.single()
        assertTrue(request.body.contains("sample_number"))
        assertFalse(request.body.contains("layout_place"))
        assertFalse(request.body.contains(TEST_KEY))
        platform.http.lines = stream("layout_reset")
        r.onSettingsIntent(SettingsIntent.TestTools)
        settle()
        assertFalse(r.settings.value.toolCheck!!.matched)
        assertEquals(2, platform.http.requests.size)
        assertTrue(r.session!!.messages.isEmpty())
        assertNull(r.talk.value.confirmation)
        assertTrue(r.audioClosed)
    }

    @Test
    fun `chat to places to comparison to tapped hours uses one directory call and no location`() = runTest {
        val platform = CountingPlatform(backgroundScope)
        val r = runtime(platform)
        val model = "https://chat.example.test/v1/chat/completions"
        r.onSettingsIntent(SettingsIntent.SetEndpoint(EndpointField.PROVIDER, model))
        r.onSettingsIntent(SettingsIntent.SetModel("fixture"))
        r.onSettingsIntent(SettingsIntent.SetStreaming(false))
        r.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        r.onSettingsIntent(SettingsIntent.SetEnabled(true))
        settle()
        // Configure after the session starts: no restart and no probe on save.
        r.onSettingsIntent(SettingsIntent.SetSearchMode(SearchKind.PLACES, SearchMode.DIRECT))
        r.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.GOOGLE_PLACES_KEY, TEST_KEY + "-places"))
        settle()
        assertTrue(platform.http.requests.isEmpty())
        fun call(name: String, args: JsonObject) = obj(
            "choices" to listOf(
                obj(
                    "finish_reason" to "tool_calls",
                    "message" to obj(
                        "role" to "assistant", "content" to null, "tool_calls" to listOf(
                            obj(
                                "type" to "function",
                                "id" to name,
                                "function" to obj("name" to name, "arguments" to args.toString()),
                            )
                        )
                    )
                )
            )
        ).toString()

        val done = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Found."}}]}"""
        val replies = ArrayDeque(
            listOf(
                call("places_search", obj("query" to "gardens", "near" to "Test City", "open_on" to "saturday")), done,
                call("places_compare", obj("by" to "closes_latest")), done,
                call("place_hours", obj("place" to "that one")), done,
                call("place_hours", obj("place" to "that one", "day" to "sunday")), done,
            )
        )
        val places = listOf(garden("a", saturday(17)), garden("b", saturday(19)), garden("unknown", "[]"))
        platform.http.respond = { req ->
            if (req.url == model) HttpResponse(200, replies.removeFirst())
            else HttpResponse(200, """{"places":[${places.joinToString()}]}""")
        }
        val session = r.session!!
        suspend fun ask(text: String) = session.submit(UserInput.Typed(text)).executions.single().result
        val found = ask("Gardens open Saturday in Test City")
        assertEquals(2, found.items.size)
        assertEquals(2, found.sources.size)
        assertTrue(found.facts.getValue("hours_unknown_ids").toString().contains("unknown"))
        assertEquals(JsonPrimitive("b"), ask("Which closes later?").facts["winner_id"])
        settle()
        assertEquals("b", r.talk.value.selection?.second)
        r.onTalkIntent(TalkIntent.TapResult(found.resultId, found.items.first().id))
        settle()
        val hours = ask("What are that one's hours?")
        assertEquals(ResultStatus.OK, hours.status)
        assertEquals(JsonPrimitive("a"), hours.facts["place_id"])
        assertTrue(hours.message.contains("17:00"))
        assertEquals(found.sources.first(), hours.sources.single())
        assertTrue(ask("And on Sunday?").message.contains("closed"))
        val lookup = platform.http.requests.single { it.url != model }
        assertEquals(TEST_KEY + "-places", lookup.headers["X-Goog-Api-Key"])
        assertTrue(platform.http.requests.filter { it.url == model }.none { it.body.contains(TEST_KEY) })
        assertTrue(replies.isEmpty())
    }
}
