// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.AssistantRuntimeTest.CountingPlatform
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSink
import dev.quantumbagel.autobahn.assistant.android.live.TalkEvent
import dev.quantumbagel.autobahn.assistant.android.live.TalkWire
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField.DUPLEX_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField.GEMINI_LIVE_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField.PROVIDER_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.DuplexProvider
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.settings.VoiceMode
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.preview
import dev.quantumbagel.autobahn.core.screen.leaves
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoModelRuntimeTest {
    private class TaskModel(val endpoint: String, val model: String, val key: String) {
        val provider get() = SettingsIntent.SetTaskProvider(endpoint, model)
        val credential get() = SettingsIntent.SetCredential(PROVIDER_KEY, key)
    }

    private class DuplexModel(val setup: SettingsIntent.SaveDuplex, val key: String) {
        val credential get() = SettingsIntent.SetCredential(DUPLEX_KEY, key)
    }

    private companion object {
        const val ENDPOINT = "https://task.example.test/v1/chat/completions"
        const val VOICE_KEY = "voice-credential-5678"
        val task = SettingsIntent.SetTaskProvider(ENDPOINT, "task-model")
        val taskKey = SettingsIntent.SetCredential(PROVIDER_KEY, TEST_KEY)
        val voiceKey = SettingsIntent.SetCredential(GEMINI_LIVE_KEY, VOICE_KEY)
        val tasks = listOf(
            TaskModel(ENDPOINT, "task-model", TEST_KEY),
            TaskModel("https://other.example.test/v1/chat/completions", "org/other-task", "other-task-credential-9012"),
        )
        val gemini = DuplexModel(
            SettingsIntent.SaveDuplex(DuplexProvider.GEMINI, "", "gemini-live-1", "Puck"), "gemini-duplex-credential-3456",
        )
        val realtime = DuplexModel(
            SettingsIntent.SaveDuplex(
                DuplexProvider.REALTIME, "wss://voice.example.test/v1/realtime", "org/voice-model", "",
            ),
            "realtime-credential-7890",
        )
        val duplexModels = listOf(gemini, realtime)
        val keys = tasks.map { it.key } + duplexModels.map { it.key } + VOICE_KEY
        val workbench = Workflow("Workbench", listOf(WorkflowStep(WorkflowOp.SWAP, "tile:clock", "tile:media")))
    }

    private class Pcm(
        private val answer: MicAnswer,
        val duplex: Boolean = false,
        private val onClose: (CompletableJob) -> Unit = { it.complete() },
    ) : LivePcm {
        private val teardown = Job()
        override val released: Job? get() = teardown.takeIf { duplex }

        /** An open microphone delivers at once; "listening" is only said then. */
        val frames = Channel<ByteArray>(Channel.UNLIMITED).also { it.trySend(ByteArray(640)) }
        val played = mutableListOf<ByteArray>()
        var starts = 0
        var capturing = false
        var closed = false

        override suspend fun permission() = answer
        override fun capture() = frames.receiveAsFlow()
            .onStart { starts++; capturing = true }
            .onCompletion { capturing = false }

        override suspend fun play(pcm24: Flow<ByteArray>) = pcm24.collect { played.add(it) }
        override fun close() {
            closed = true
            onClose(teardown)
        }
    }

    private class Wire(
        val vault: CredentialVault,
        val model: String,
        val voice: String,
        override val duplex: Boolean = false,
        val settings: AssistantSettings? = null,
        val instruction: String = "",
        val tools: List<JsonObject> = emptyList(),
    ) : TalkWire {
        val incoming = Channel<TalkEvent>(Channel.UNLIMITED)
        override val events = incoming.receiveAsFlow()
        val sent = mutableListOf<String>()
        val replies = mutableListOf<Triple<String, String, JsonObject>>()
        val news = mutableListOf<Pair<String, JsonObject>>()
        var closed = false

        override fun begin() = sent.add("begin")
        override fun audio(pcm16: ByteArray) = sent.add("pcm:${pcm16.size}")
        override fun finish() = sent.add("finish")
        override fun respond(id: String, name: String, result: JsonObject) = replies.add(Triple(id, name, result))
        override fun progress(id: String, name: String, result: JsonObject) = duplex && news.add(id to result)
        override fun close() {
            closed = true
        }
    }

    private class Fixture(private val scope: TestScope) {
        val platform = CountingPlatform(scope.backgroundScope)
        val pcms = mutableListOf<Pcm>()
        val wires = mutableListOf<Wire>()
        var permission = MicAnswer.GRANTED
        var visible = true
        var carExpected = false
        var reachable = true
        var carSeam: CarAudioSeam? = null

        /** Whether this phone or car can listen and play at the same time. */
        var duplexRoute = true
        val duplexRoutesAsked = mutableListOf<CarAudioSeam?>()

        /** How long the next duplex route holds its devices after close, in virtual time. Its capture ends at once. */
        var teardownMs = 0L

        /** Whether the duplex adapter keeps the duplex contract. */
        var duplexWire = true

        /** What a duplex service says at once instead of getting ready. */
        var opening: TalkEvent? = null
        private val deps =
            scope.runtimeDeps(useCarAudio = { carExpected }, captureAllowed = { visible }).withCar { carSeam }

        /** What the windows show, from left to right. */
        val shown: List<String>
            get() = deps.editor()!!.live.layout.let { layout ->
                layout.wide.leaves().map { DashboardHost.descriptor(layout.content(it)!!) }
            }
        val kept get() = runtime.session!!.workflows.view()
        val listed get() = runtime.settings.value.workflows
        val runtime = AssistantRuntime(
            object : AssistantPlatform by platform {
                override fun livePcm(permission: () -> MicPermissionRequester?, car: CarAudioSeam?) =
                    Pcm(this@Fixture.permission).also { pcms.add(it) }

                override fun duplexPcm(permission: () -> MicPermissionRequester?, car: CarAudioSeam?): LivePcm? {
                    duplexRoutesAsked.add(car)
                    if (!duplexRoute) return null
                    val ms = teardownMs
                    return Pcm(this@Fixture.permission, duplex = true) { teardown ->
                        scope.backgroundScope.launch {
                            delay(ms)
                            teardown.complete()
                        }
                    }.also { pcms.add(it) }
                }
            },
            scope.backgroundScope,
            deps,
            AssistantProviders(duplex = { settings, vault, instruction, tools, _ ->
                Wire(vault, settings.duplexModel, settings.duplexVoice, duplexWire, settings, instruction, tools).also { wire ->
                    wires.add(wire)
                    opening?.let { wire.incoming.trySend(it) }
                }
            }),
        ) { vault, model, voice, _, _, _ ->
            Wire(vault, model, voice).also {
                wires.add(it)
                if (!reachable) it.incoming.trySend(TalkEvent.Failed)
            }
        }

        init {
            platform.http.respond = {
                HttpResponse(
                    200,
                    """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Private task answer."}}]}"""
                )
            }
        }

        fun save(vararg intents: SettingsIntent) {
            intents.forEach(runtime::onSettingsIntent)
            scope.settle()
        }

        fun configure() = save(
            task, taskKey, SettingsIntent.SetStreaming(false), voiceKey,
            SettingsIntent.SetLiveModel("voice-model"), SettingsIntent.SetLiveVoice("Puck"),
            SettingsIntent.SetGeminiLive(true), SettingsIntent.SetEnabled(true),
        )

        /** With [legacy] Gemini Live stays set up and on as well: whatever falls back to it would work, and show. */
        fun configureDuplex(voice: DuplexModel, to: TaskModel = tasks[0], legacy: Boolean = true) {
            save(
                to.provider, to.credential, SettingsIntent.SetStreaming(false), voiceKey,
                SettingsIntent.SetGeminiLive(legacy), SettingsIntent.SetEnabled(true),
                voice.setup, voice.credential, SettingsIntent.SetDuplex(true),
            )
            assertDuplexDisclosed()
        }

        fun assertDuplexDisclosed() {
            assertTrue("a service hears Talk", runtime.talk.value.geminiLive)
            assertTrue("with an open microphone", runtime.talk.value.duplex)
        }

        /** Neither Gemini Live nor Android's recognizer took over, and no task ran. */
        fun assertNoFallback() {
            assertTrue(wires.all { it.settings != null && it.closed })
            assertTrue(pcms.all { it.duplex && it.closed && it.starts == 0 })
            assertEquals(0, platform.input.starts)
            assertTrue(platform.http.requests.isEmpty())
            assertTrue(runtime.audioClosed)
            assertEquals(MicState.ERROR, runtime.talk.value.mic)
            assertDuplexDisclosed()
        }

        suspend fun listenDuplex(voice: DuplexModel): Wire {
            val before = wires.size
            press()
            assertEquals(before + 1, wires.size)
            val wire = wires.last()
            val pcm = pcms.last()
            assertTrue(wire.duplex && pcm.duplex)
            assertEquals("not before the service is ready", 0, pcm.starts)
            assertSame(platform.vault(DUPLEX_KEY), wire.vault)
            assertEquals(voice.key, wire.vault.use { it.reveal() })
            wire.incoming.send(TalkEvent.Ready)
            scope.settle()
            assertTrue(pcm.capturing)
            assertEquals(MicState.LISTENING, runtime.talk.value.mic)
            assertDuplexDisclosed()
            return wire
        }

        /** The person says [text], and the Talk model hands it to the task agent. */
        suspend fun delegate(turn: String, text: String, call: String = "call-$turn") {
            pcms.last().frames.send(ByteArray(640))
            wires.last().incoming.run {
                send(TalkEvent.InputStarted(turn))
                send(TalkEvent.FinalInput(turn, text))
                send(TalkEvent.Call(call, "delegate_task", JsonObject(emptyMap()), turn))
            }
            scope.settle()
        }

        /** The next task asks to remember something, which needs a yes. */
        fun taskAsksFirst() = taskCallsFirst(REMEMBER)

        private fun taskCallsFirst(call: String) {
            val answer = platform.http.respond
            platform.http.respond = {
                if (platform.http.requests.size == 1) HttpResponse(200, call) else answer(it)
            }
        }

        /** With the Memory page open, the task model swaps the windows and the person asks to keep that. */
        suspend fun askToKeep(voice: DuplexModel, to: TaskModel): Wire {
            configureDuplex(voice, to)
            save(SettingsIntent.Open(SettingsPage.MEMORY))
            taskCallsFirst(SWAP)
            assertEquals(listOf("tile:clock", "tile:media"), shown)
            val wire = listenDuplex(voice)
            delegate("u1", "Set up my desk", call = "arrange")
            assertEquals(listOf("tile:media", "tile:clock"), shown)
            assertEquals(2, platform.http.requests.size)
            assertTaskRequest("Set up my desk", to, platform.http.requests.first())
            assertEquals(
                listOf(
                    Triple(
                        "arrange", "delegate_task",
                        obj("status" to "completed", "actions" to listOf("The windows changed places.")),
                    ),
                ),
                wire.replies,
            )
            wire.replies.clear()
            delegate("u2", "Remember that as Workbench", call = "keep")
            return wire
        }

        fun press() {
            runtime.onTalkIntent(TalkIntent.Talk)
            scope.settle()
        }

        fun assertNoVoice() {
            assertTrue(wires.isEmpty())
            assertTrue(pcms.isEmpty())
            assertEquals(0, platform.input.starts)
            assertTrue(runtime.audioClosed)
        }

        suspend fun listen() {
            press()
            assertEquals(0, pcms.single().starts)
            wires.single().incoming.send(TalkEvent.Ready)
            scope.settle()
            assertTrue(pcms.single().capturing)
            assertEquals(MicState.LISTENING, runtime.talk.value.mic)
            assertFalse(runtime.audioClosed)
        }

        fun assertReleased() {
            assertTrue(wires.single().closed)
            assertTrue(pcms.single().closed)
            assertFalse(pcms.single().capturing)
            assertTrue(runtime.audioClosed)
            assertEquals(0, platform.input.starts)
        }

        fun assertTaskRequest(
            text: String,
            to: TaskModel = tasks[0],
            request: HttpRequest = platform.http.requests.single(),
        ) {
            assertEquals(to.endpoint, request.url)
            assertEquals("Bearer ${to.key}", request.headers["Authorization"])
            assertFalse(request.headers.values.any { header -> (keys - to.key).any { it in header } })
            assertFalse(keys.any { it in request.body })
            val body = Json.parseToJsonElement(request.body).jsonObject
            assertEquals(JsonPrimitive(to.model), body["model"])
            val last = body.getValue("messages").jsonArray.last().jsonObject
            assertEquals(JsonPrimitive("user"), last["role"])
            assertEquals(JsonPrimitive(text), last["content"])
        }
    }

    @Test
    fun `saving both keys does not opt into Live or start audio`() = runTest {
        val f = Fixture(this)
        f.save(task, taskKey, voiceKey)
        f.press()
        assertTrue(f.platform.created.isEmpty())
        f.save(SettingsIntent.SetEnabled(true))
        assertFalse(f.runtime.talk.value.geminiLive)
        f.assertNoVoice()
        f.press()
        assertEquals(1, f.platform.input.starts)
        assertTrue(f.wires.isEmpty())
        assertTrue(f.pcms.isEmpty())
        assertTrue(f.platform.http.requests.isEmpty())
        f.runtime.onTalkIntent(TalkIntent.Stop)
        settle()
    }

    @Test
    fun `Live requires a task target and both credentials before opening audio`() = runTest {
        val f = Fixture(this)
        f.save(SettingsIntent.SetEnabled(true), SettingsIntent.SetGeminiLive(true), voiceKey, taskKey)
        fun blocked() {
            f.press()
            assertEquals(TalkNotice.LIVE_SETUP, f.runtime.talk.value.notice)
            f.assertNoVoice()
            assertTrue(f.platform.http.requests.isEmpty())
        }
        blocked()
        f.save(SettingsIntent.RemoveCredential(PROVIDER_KEY), task)
        assertEquals(TalkAvailability.NEEDS_PROVIDER, f.runtime.talk.value.availability)
        blocked()
        f.save(taskKey, SettingsIntent.RemoveCredential(GEMINI_LIVE_KEY))
        assertEquals(TalkAvailability.READY, f.runtime.talk.value.availability)
        blocked()
    }

    @Test
    fun `hidden or muted Talk cannot open Live and denied permission prevents connection`() = runTest {
        val f = Fixture(this)
        f.configure()
        f.visible = false
        f.press()
        f.assertNoVoice()
        f.visible = true
        f.runtime.setMicMutedByPolicy(true)
        f.press()
        f.assertNoVoice()
        f.runtime.setMicMutedByPolicy(false)
        f.permission = MicAnswer.DENIED
        f.press()
        assertEquals(AudioProblem.PERMISSION_DENIED, f.runtime.talk.value.micProblem)
        assertTrue(f.pcms.single().closed)
        assertEquals(0, f.pcms.single().starts)
        assertTrue(f.wires.isEmpty())
        assertTrue(f.runtime.audioClosed)
        assertEquals(0, f.platform.input.starts)
    }

    @Test
    fun `missing car route refuses Live without falling back to phone audio`() = runTest {
        val f = Fixture(this)
        f.carExpected = true
        f.configure()
        f.press()
        assertEquals(AudioProblem.CAR_MICROPHONE_REFUSED, f.runtime.talk.value.micProblem)
        f.assertNoVoice()
        assertTrue(f.platform.http.requests.isEmpty())
    }

    @Test
    fun `Live delegates one spoken turn with separate credentials and gets only status not Android speech`() = runTest {
        val f = Fixture(this)
        f.configure()
        val saved = AssistantSettingsStore(f.platform.kv).state.value
        assertTrue(saved.geminiLive)
        assertEquals(ENDPOINT, saved.provider.endpoint)
        assertEquals("task-model", saved.provider.model)
        assertEquals("voice-model", saved.liveModel)
        assertEquals("Puck", saved.liveVoice)
        assertFalse(TEST_KEY in f.platform.kv.dump() || VOICE_KEY in f.platform.kv.dump())
        f.assertNoVoice()
        f.listen()
        val wire = f.wires.single()
        assertSame(f.platform.vault(GEMINI_LIVE_KEY), wire.vault)
        assertEquals(VOICE_KEY, wire.vault.use { it.reveal() })
        assertEquals(saved.liveModel, wire.model)
        assertEquals(saved.liveVoice, wire.voice)
        val pcm = f.pcms.single()
        // 16 kHz mono PCM16: 60 ms speech followed by 900 ms quiet. Leave the source open.
        pcm.frames.send(ByteArray(960 * 2) { 8 })
        pcm.frames.send(ByteArray(14_400 * 2))
        settle()
        assertEquals(listOf("begin", "pcm:640", "pcm:1920", "pcm:28800", "finish"), wire.sent)
        assertFalse(pcm.capturing)
        val text = "Compare the opening hours of the two gardens"
        wire.incoming.send(TalkEvent.Input(text))
        settle()
        assertTrue(f.platform.http.requests.isEmpty())
        wire.incoming.send(TalkEvent.Call("1", "delegate_task", JsonObject(emptyMap())))
        settle()
        f.assertTaskRequest(text)
        assertEquals(
            "a status and Autobahn's own words, not the agent's answer",
            Triple("1", "delegate_task", obj("status" to "completed", "result" to "The answer is on the screen.")),
            wire.replies.single(),
        )
        val reply = byteArrayOf(1, 2, 3, 4)
        wire.incoming.send(TalkEvent.Pcm(reply))
        wire.incoming.send(TalkEvent.TurnComplete)
        settle()
        assertArrayEquals(reply, pcm.played.single())
        assertTrue(f.platform.output.spoken.isEmpty())
        assertEquals(0, f.platform.input.starts)
        assertEquals(1, f.platform.http.requests.size)
        assertTrue(f.runtime.audioClosed)
    }

    @Test
    fun `typed input needs no Live credential even when Live is selected`() = runTest {
        val f = Fixture(this)
        f.save(
            task,
            taskKey,
            SettingsIntent.SetStreaming(false),
            SettingsIntent.SetGeminiLive(true),
            SettingsIntent.SetEnabled(true)
        )
        val text = "Compare these routes"
        f.runtime.onTalkIntent(TalkIntent.Send(text))
        settle()
        f.assertTaskRequest(text)
        f.assertNoVoice()
        assertTrue(f.platform.output.spoken.isEmpty())
    }

    @Test
    fun `typed send closes Live and goes directly to the task provider`() = runTest {
        val f = Fixture(this)
        f.configure()
        f.listen()
        val text = "Explain the difference between these routes"
        f.runtime.onTalkIntent(TalkIntent.Send(text))
        settle()
        f.assertReleased()
        f.assertTaskRequest(text)
        assertTrue(f.wires.single().replies.isEmpty())
        assertEquals("only what the microphone heard until then", listOf("begin", "pcm:640"), f.wires.single().sent)
        assertTrue(f.platform.output.spoken.isEmpty())
    }

    @Test
    fun `without a connection the same press listens on the phone, and Gemini is tried again after a minute`() = runTest {
        val f = Fixture(this)
        f.configure()
        f.reachable = false
        f.press()
        assertEquals(1, f.wires.size)
        assertEquals("Gemini's own microphone never opened", 0, f.pcms.single().starts)
        assertEquals(1, f.platform.input.starts)
        assertEquals(TalkNotice.LIVE_UNREACHABLE, f.runtime.talk.value.notice)
        assertFalse("the surface does not say that Google hears this", f.runtime.talk.value.geminiLive)
        f.platform.input.ready()
        f.platform.input.result("what is a heat pump")
        settle()
        f.assertTaskRequest("what is a heat pump")
        f.platform.output.finish()
        settle()

        f.press()
        assertEquals("not tried again at once", 1, f.wires.size)
        assertEquals(2, f.platform.input.starts)
        f.runtime.onTalkIntent(TalkIntent.Stop)
        settle(60_000)
        assertTrue(f.runtime.talk.value.geminiLive)
        f.reachable = true
        f.press()
        assertEquals(2, f.wires.size)
        assertEquals(2, f.platform.input.starts)
    }

    private suspend fun TestScope.checkRelease(voice: DuplexModel? = null, interrupt: AssistantRuntime.() -> Unit) {
        val f = Fixture(this)
        if (voice == null) {
            f.configure()
            f.listen()
        } else {
            f.configureDuplex(voice)
            f.listenDuplex(voice)
        }
        f.runtime.interrupt()
        settle()
        f.assertReleased()
        assertTrue(f.platform.http.requests.isEmpty())
    }

    @Test
    fun `Talk pressed on the other display starts there instead of only stopping here`() = runTest {
        val f = Fixture(this)
        f.configure()
        f.listen()
        f.runtime.onDisplayChanged(tapped = null)
        f.press()
        assertTrue(f.wires.first().closed && f.pcms.first().closed)
        assertEquals(2, f.wires.size)
        f.wires.last().incoming.send(TalkEvent.Ready)
        settle()
        assertTrue(f.pcms.last().capturing)
        f.runtime.onTalkIntent(TalkIntent.Close)
        settle()
    }

    @Test
    fun `stop releases Live`() = runTest { checkRelease { onTalkIntent(TalkIntent.Stop) } }

    @Test
    fun `hiding Talk releases Live`() = runTest { checkRelease { onTalkHidden() } }

    @Test
    fun `disconnect releases Live and reconnect does not restart it`() = runTest {
        checkRelease { onDisconnect(); onReconnect() }
    }

    @Test
    fun `revoking mic permission releases Live`() = runTest { checkRelease { onMicPermissionRevoked() } }

    @Test
    fun `changing either model or opting out releases the active conversation`() = runTest {
        checkRelease { onSettingsIntent(SettingsIntent.SetTaskProvider(ENDPOINT, "other-task")) }
        checkRelease { onSettingsIntent(SettingsIntent.SetLiveModel("other-voice")) }
        checkRelease { onSettingsIntent(SettingsIntent.SetGeminiLive(false)) }
        checkRelease { onSettingsIntent(SettingsIntent.UseVoice(VoiceMode.ANDROID)) }
        checkRelease { onSettingsIntent(SettingsIntent.SetEnabled(false)) }
    }

    @Test
    fun `removing either credential releases Live`() = runTest {
        checkRelease { onSettingsIntent(SettingsIntent.RemoveCredential(PROVIDER_KEY)) }
        checkRelease { onSettingsIntent(SettingsIntent.RemoveCredential(GEMINI_LIVE_KEY)) }
    }

    // ------------------------------------------------------------------ duplex Talk

    @Test
    fun `every duplex service works with every task model, each with its own key, one task per turn`() = runTest {
        for (voice in duplexModels) for (to in tasks) {
            val f = Fixture(this)
            f.configureDuplex(voice, to)
            f.assertNoVoice()
            assertFalse(keys.any { it in f.platform.kv.dump() })
            val wire = f.listenDuplex(voice)
            val used = wire.settings!!
            assertEquals(
                voice.setup,
                SettingsIntent.SaveDuplex(used.duplexProvider, used.duplexEndpoint, used.duplexModel, used.duplexVoice),
            )
            assertTrue(JsonPrimitive("delegate_task") in wire.tools.map { it["name"] })
            assertFalse(keys.any { it in wire.instruction || it in wire.tools.toString() })

            val text = "Compare the opening hours of the two gardens"
            f.delegate("u1", text, call = "1")
            wire.incoming.send(TalkEvent.Call("1", "delegate_task", JsonObject(emptyMap()), "u1"))
            wire.incoming.send(TalkEvent.Call("2", "delegate_task", JsonObject(emptyMap()), "u1"))
            wire.incoming.send(TalkEvent.Call("3", "delegate_task", JsonObject(emptyMap())))
            settle()
            f.assertTaskRequest(text, to)
            assertEquals(
                listOf(
                    Triple("1", "delegate_task", obj("status" to "completed", "result" to "The answer is on the screen.")),
                    Triple("2", "delegate_task", obj("status" to "not_permitted")),
                    Triple("3", "delegate_task", obj("status" to "not_permitted")),
                ),
                wire.replies,
            )

            val reply = byteArrayOf(1, 2, 3, 4)
            wire.incoming.send(TalkEvent.Pcm(reply, "r1"))
            wire.incoming.send(TalkEvent.TurnComplete)
            settle()
            assertArrayEquals(reply, f.pcms.single().played.single())
            assertTrue("the microphone stays open", f.pcms.single().capturing)
            assertFalse("finish" in wire.sent)
            assertTrue(f.platform.output.spoken.isEmpty())
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
            f.assertReleased()
        }
    }

    @Test
    fun `a duplex service that fails is said and tried again by the next press, never replaced`() = runTest {
        for (voice in duplexModels) for (fault in listOf(TalkEvent.Refused, TalkEvent.Failed)) {
            val f = Fixture(this)
            f.configureDuplex(voice)
            f.opening = fault
            repeat(2) { attempt ->
                f.press()
                assertEquals(attempt + 1, f.wires.size)
                assertEquals(TalkNotice.LIVE_CONNECTION, f.runtime.talk.value.notice)
                f.assertNoFallback()
            }
            f.opening = null
            f.listenDuplex(voice)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `a missing duplex key or a service that is not duplex opens nothing else`() = runTest {
        for (voice in duplexModels) {
            val keyless = Fixture(this)
            keyless.configureDuplex(voice)
            keyless.save(SettingsIntent.RemoveCredential(DUPLEX_KEY))
            keyless.press()
            assertEquals(TalkNotice.LIVE_SETUP, keyless.runtime.talk.value.notice)
            keyless.assertNoVoice()
            keyless.assertNoFallback()

            val turns = Fixture(this)
            turns.configureDuplex(voice)
            turns.duplexWire = false
            turns.press()
            assertEquals(1, turns.wires.size)
            assertEquals(TalkNotice.LIVE_SETUP, turns.runtime.talk.value.notice)
            turns.assertNoFallback()
        }
    }

    @Test
    fun `a route without duplex refuses Talk instead of taking turns or using the phone`() = runTest {
        val seam = CarAudioSeam({ emptyFlow() }, PcmFormat(16_000, 1), NoSink)
        for (voice in duplexModels) for ((car, carSeam) in listOf(false to null, true to seam, true to null)) {
            val f = Fixture(this)
            f.duplexRoute = false
            f.carExpected = car
            f.carSeam = carSeam
            f.configureDuplex(voice)
            f.press()
            val said = f.runtime.talk.value
            assertTrue("it says why", said.notice != null || said.micProblem != null)
            f.assertNoVoice()
            f.assertNoFallback()
            if (car) assertFalse("the phone's route is not asked for a car", null in f.duplexRoutesAsked)
        }
    }

    @Test
    fun `a failed task is reported once and leaves duplex Talk open`() = runTest {
        for (voice in duplexModels) for (to in tasks) {
            val f = Fixture(this)
            f.configureDuplex(voice, to)
            val answer = f.platform.http.respond
            f.platform.http.respond = { HttpResponse(401, "{}") }
            val wire = f.listenDuplex(voice)
            f.delegate("u1", "Compare the two gardens")
            f.assertTaskRequest("Compare the two gardens", to)
            assertEquals(JsonPrimitive("provider_failed"), wire.replies.single().third["status"])
            assertFalse(keys.any { it in wire.replies.toString() })
            assertTrue(f.pcms.single().capturing)

            f.platform.http.respond = answer
            f.delegate("u2", "Compare the two museums")
            assertEquals(2, f.platform.http.requests.size)
            f.assertTaskRequest("Compare the two museums", to, f.platform.http.requests.last())
            assertEquals(JsonPrimitive("completed"), wire.replies.last().third["status"])
            assertEquals(1, f.wires.size)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `another task model keeps the duplex service and its key`() = runTest {
        for (voice in duplexModels) {
            val f = Fixture(this)
            f.configureDuplex(voice, tasks[0])
            val first = f.listenDuplex(voice)
            f.delegate("u1", "Compare the two gardens")
            f.assertTaskRequest("Compare the two gardens", tasks[0])

            f.save(SettingsIntent.RemoveCredential(PROVIDER_KEY), tasks[1].provider, tasks[1].credential)
            f.assertReleased()
            f.assertDuplexDisclosed()
            val second = f.listenDuplex(voice)
            assertEquals(first.settings!!.copy(provider = second.settings!!.provider), second.settings)
            f.delegate("u1", "Compare the two museums")
            assertEquals(2, f.platform.http.requests.size)
            f.assertTaskRequest("Compare the two museums", tasks[1], f.platform.http.requests.last())
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `another duplex service needs its own key and opt in, and keeps the task model`() = runTest {
        for ((from, next) in listOf(gemini to realtime, realtime to gemini)) for (to in tasks) {
            val f = Fixture(this)
            f.configureDuplex(from, to)
            f.listenDuplex(from)
            f.delegate("u1", "Compare the two gardens")
            f.assertTaskRequest("Compare the two gardens", to)

            f.save(next.setup, SettingsIntent.SetDuplex(true))
            f.assertReleased()
            assertFalse("the old key is not the new service's", f.platform.vault(DUPLEX_KEY).isConfigured)
            assertFalse("and it is not on", f.runtime.talk.value.duplex)
            f.save(next.credential)
            assertFalse("a key is not the opt-in", f.runtime.talk.value.duplex)
            f.save(SettingsIntent.SetDuplex(true))
            assertEquals("nothing opened by itself", 1, f.wires.size)

            val wire = f.listenDuplex(next)
            assertEquals(next.setup.provider, wire.settings!!.duplexProvider)
            f.delegate("u1", "Compare the two museums")
            assertEquals(2, f.platform.http.requests.size)
            f.assertTaskRequest("Compare the two museums", to, f.platform.http.requests.last())
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `whatever ends Live or changes a model releases duplex Talk`() = runTest {
        for (voice in duplexModels) {
            checkRelease(voice) { onTalkIntent(TalkIntent.Stop) }
            checkRelease(voice) { onTalkHidden() }
            checkRelease(voice) { onDisconnect(); onReconnect() }
            checkRelease(voice) { onMicPermissionRevoked() }
            checkRelease(voice) { setMicMutedByPolicy(true) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.SetTaskProvider(ENDPOINT, "other-task")) }
            checkRelease(voice) { onSettingsIntent(voice.setup.copy(voice = "Kore")) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.SetDuplex(false)) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.UseVoice(VoiceMode.ANDROID)) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.UseVoice(VoiceMode.GEMINI_LIVE)) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.SetEnabled(false)) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.RemoveCredential(PROVIDER_KEY)) }
            checkRelease(voice) { onSettingsIntent(SettingsIntent.RemoveCredential(DUPLEX_KEY)) }
        }
        checkRelease(realtime) { onSettingsIntent(realtime.setup.copy(model = "org/other-voice")) }
    }

    @Test
    fun `Talk right after Stop opens the microphone only when every earlier route let go`() = runTest {
        for (voice in duplexModels) for (rounds in 1..2) {
            val f = Fixture(this)
            f.configureDuplex(voice, legacy = false)
            f.teardownMs = 3_000
            f.listenDuplex(voice)
            // A later route that lets go sooner must not hide the first one.
            f.teardownMs = 1_000
            repeat(rounds) {
                f.runtime.onTalkIntent(TalkIntent.Stop)
                f.runtime.onTalkIntent(TalkIntent.Talk)
            }
            settle()
            assertEquals(1 + rounds, f.pcms.size)
            f.wires.last().incoming.send(TalkEvent.Ready)
            settle(1_500)
            assertFalse("its capture is over, its route is not", f.pcms.first().capturing)
            assertFalse(f.pcms.first().released!!.isCompleted)
            assertEquals(0, f.pcms.last().starts)
            assertEquals(MicState.REQUESTING, f.runtime.talk.value.mic)

            settle(500)
            assertTrue(f.pcms.first().released!!.isCompleted)
            assertEquals(1, f.pcms.last().starts)
            assertEquals(MicState.LISTENING, f.runtime.talk.value.mic)
            f.assertDuplexDisclosed()
            assertEquals(0, f.platform.input.starts)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `quiet returns after the slow teardown, and neither a second one nor Talk deadlocks with it`() = runTest {
        for (voice in duplexModels) {
            val f = Fixture(this)
            f.configureDuplex(voice, legacy = false)
            f.teardownMs = 3_000
            f.listenDuplex(voice)
            val quiet = List(2) { backgroundScope.launch { f.runtime.quiet() } }
            settle()
            assertTrue(f.wires.single().closed && f.pcms.single().closed)
            assertFalse(f.pcms.single().capturing)
            assertEquals(MicState.OFF, f.runtime.talk.value.mic)
            assertTrue("the route is still held", quiet.all { it.isActive })

            f.press()
            assertEquals("the runtime still answers", 2, f.wires.size)
            f.wires.last().incoming.send(TalkEvent.Ready)
            settle(500)
            assertTrue(quiet.all { it.isActive })
            assertEquals(0, f.pcms.last().starts)

            settle(500)
            assertTrue(quiet.all { it.isCompleted && !it.isCancelled })
            assertTrue(f.pcms.last().capturing)
            assertEquals(MicState.LISTENING, f.runtime.talk.value.mic)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `Android's recognizer waits for the duplex route too`() = runTest {
        val f = Fixture(this)
        f.configureDuplex(realtime, legacy = false)
        f.teardownMs = 3_000
        f.listenDuplex(realtime)
        f.save(SettingsIntent.SetDuplex(false))
        assertFalse(f.runtime.talk.value.geminiLive || f.runtime.talk.value.duplex)
        f.press()
        assertEquals(0, f.platform.input.starts)
        settle()
        assertEquals(1, f.platform.input.starts)
        assertEquals(1, f.wires.size)
        f.runtime.onTalkIntent(TalkIntent.Stop)
        settle()
    }

    @Test
    fun `a question in duplex Talk is answered by touch, not by a spoken yes or by Talk`() = runTest {
        for (voice in duplexModels) for (to in tasks) {
            val f = Fixture(this)
            f.configureDuplex(voice, to)
            f.taskAsksFirst()
            val wire = f.listenDuplex(voice)
            assertTrue("A spoken yes does not answer it." in wire.instruction)
            f.delegate("u1", "Remember that I like the wide layout", call = "job")
            val asked = f.runtime.talk.value.confirmation!!
            assertEquals("job", wire.news.single().first)
            assertEquals(JsonPrimitive("question"), wire.news.single().second["status"])
            assertFalse("what it is about stays on the screen", "wide" in wire.news.toString())

            f.delegate("u2", "yes", call = "yes")
            assertEquals(listOf(Triple("yes", "delegate_task", obj("status" to "busy"))), wire.replies)
            assertEquals(asked, f.runtime.talk.value.confirmation)
            f.press()
            assertFalse("Talk only closes the microphone", f.pcms.single().capturing)
            assertEquals(TalkNotice.CONFIRMATION_PENDING, f.runtime.talk.value.notice)
            assertEquals(asked, f.runtime.talk.value.confirmation)
            assertEquals(0, f.platform.input.starts)
            assertEquals(1, f.platform.http.requests.size)
            assertNull(f.runtime.session!!.lastOutcome)

            f.runtime.onTalkIntent(TalkIntent.Answer(asked.id, approved = true))
            settle()
            assertNull(f.runtime.talk.value.confirmation)
            assertEquals(ResultStatus.OK, f.runtime.session!!.lastOutcome!!.executions.single().result.status)
            assertEquals("job", wire.replies.last().first)
            assertEquals(JsonPrimitive("completed"), wire.replies.last().third["status"])
            assertEquals(2, f.platform.http.requests.size)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `a question that outlives the duplex connection is still answered by touch alone`() = runTest {
        for (voice in duplexModels) {
            val f = Fixture(this)
            f.configureDuplex(voice)
            f.taskAsksFirst()
            val wire = f.listenDuplex(voice)
            f.delegate("u1", "Remember that I like the wide layout")
            val asked = f.runtime.talk.value.confirmation!!
            f.opening = TalkEvent.Refused
            wire.incoming.send(TalkEvent.Failed)
            settle()
            assertEquals(TalkNotice.LIVE_CONNECTION, f.runtime.talk.value.notice)
            val connections = f.wires.size

            f.press()
            assertEquals(TalkNotice.CONFIRMATION_PENDING, f.runtime.talk.value.notice)
            assertEquals(asked, f.runtime.talk.value.confirmation)
            assertEquals(connections, f.wires.size)
            assertEquals("Android's recognizer would take a spoken yes", 0, f.platform.input.starts)
            assertTrue(f.runtime.audioClosed)
            f.runtime.onTalkIntent(TalkIntent.Answer(asked.id, approved = true))
            settle()
            assertEquals(ResultStatus.OK, f.runtime.session!!.lastOutcome!!.executions.single().result.status)
        }
    }

    // ------------------------------------------------------------------ workflows in duplex Talk

    @Test
    fun `a voice reply without handoff is not success and late calls never replay the workflow`() = runTest {
        for (voice in duplexModels) for (lateTranscript in listOf(true, false)) {
            val f = Fixture(this)
            f.configureDuplex(voice)
            f.runtime.session!!.workflows.add(workbench)
            val wire = f.listenDuplex(voice)
            val heard = TalkEvent.FinalInput("u1", "Run workflow Workbench")
            wire.incoming.run {
                send(TalkEvent.InputStarted("u1"))
                if (!lateTranscript) send(heard)
                send(TalkEvent.Output("Done", "r1"))
                send(TalkEvent.TurnComplete)
                if (lateTranscript) send(heard)
            }
            settle()
            assertEquals(TalkNotice.WORKFLOW_NOT_SENT, f.runtime.talk.value.notice)
            wire.incoming.send(TalkEvent.Call("late", "delegate_task", obj(), "u1"))
            settle()
            assertEquals("not_permitted", wire.replies.single().third["status"]?.jsonPrimitive?.content)
            assertEquals(listOf("tile:clock", "tile:media"), f.shown)
            f.delegate("u2", "Run workflow Workbench")
            assertEquals(listOf("tile:media", "tile:clock"), f.shown)
            assertTrue(f.platform.http.requests.isEmpty())
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `a silent voice service cannot keep a workflow armed indefinitely`() = runTest {
        for (voice in duplexModels) {
            val f = Fixture(this)
            f.configureDuplex(voice)
            f.runtime.session!!.workflows.add(workbench)
            val wire = f.listenDuplex(voice)
            wire.incoming.send(TalkEvent.InputStarted("u1"))
            wire.incoming.send(TalkEvent.FinalInput("u1", "Run workflow Workbench"))
            settle()
            testScheduler.advanceTimeBy(5_001)
            settle()
            assertEquals(TalkNotice.WORKFLOW_NOT_SENT, f.runtime.talk.value.notice)
            wire.incoming.send(TalkEvent.Call("late", "delegate_task", obj(), "u1"))
            settle()
            assertEquals("not_permitted", wire.replies.single().third["status"]?.jsonPrimitive?.content)
            assertEquals(listOf("tile:clock", "tile:media"), f.shown)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `workflow words cannot be used to authorize a different direct action`() = runTest {
        for (voice in duplexModels) {
            val f = Fixture(this)
            f.configureDuplex(voice)
            val wire = f.listenDuplex(voice)
            wire.incoming.run {
                send(TalkEvent.InputStarted("u1"))
                send(TalkEvent.FinalInput("u1", "Start recording workflow Workbench"))
                send(TalkEvent.Call("wrong", "layout_fullscreen", obj("pane" to "p1"), "u1"))
            }
            settle()
            assertEquals(TalkNotice.WORKFLOW_NOT_SENT, f.runtime.talk.value.notice)
            assertEquals("not_permitted", wire.replies.single().third["status"]?.jsonPrimitive?.content)
            assertNull(f.runtime.session!!.dashboard!!.view().fullscreen)
            assertTrue(f.platform.http.requests.isEmpty())
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `a workflow is kept by touch, not by a spoken yes, and Talk hears neither its name nor its steps`() = runTest {
        for (voice in duplexModels) for (to in tasks) {
            val f = Fixture(this)
            val wire = f.askToKeep(voice, to)
            val asked = f.runtime.talk.value.confirmation!!
            assertEquals(ConsequenceKind.REMEMBER_PREFERENCE, asked.kind)
            assertTrue(asked.whatWillHappen, workbench.name in asked.whatWillHappen)
            assertTrue(asked.whatWillHappen, workbench.preview() in asked.whatWillHappen)
            assertEquals("the gate waits", 1, f.runtime.session!!.pendingConfirmations)
            f.runtime.onTalkIntent(TalkIntent.Send("Run workflow Workbench"))
            settle()
            assertFalse("a queued command must not disconnect the pending approval", wire.closed)
            assertEquals(TalkNotice.CONFIRMATION_PENDING, f.runtime.talk.value.notice)
            assertEquals(asked, f.runtime.talk.value.confirmation)
            val question = obj("status" to "question", "result" to "A question is waiting on the screen. Remember that?")
            assertEquals(listOf("keep" to question), wire.news)
            assertTrue(wire.replies.isEmpty())

            f.delegate("u3", "yes", call = "yes")
            val busy = Triple("yes", "delegate_task", obj("status" to "busy"))
            assertEquals(listOf(busy), wire.replies)
            assertEquals(asked, f.runtime.talk.value.confirmation)
            assertEquals(1, f.runtime.session!!.pendingConfirmations)
            assertEquals(emptyList<Workflow>(), f.kept)
            assertEquals(emptyList<Workflow>(), f.listed)

            f.runtime.onTalkIntent(TalkIntent.Answer(asked.id, approved = true))
            settle()
            assertNull(f.runtime.talk.value.confirmation)
            assertEquals(0, f.runtime.session!!.pendingConfirmations)
            assertEquals(listOf(workbench), f.kept)
            assertEquals("the open Memory page shows it at once", listOf(workbench), f.listed)
            val saved = Triple("keep", "delegate_task", obj("status" to "completed", "result" to "Workflow saved."))
            assertEquals(listOf(busy, saved), wire.replies)
            assertEquals("asked once", listOf("keep" to question), wire.news)
            assertEquals("the task model is not asked", 2, f.platform.http.requests.size)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }

    @Test
    fun `a kept workflow runs after End without the task model until the Memory page forgets it`() = runTest {
        for (voice in duplexModels) for (to in tasks) {
            val f = Fixture(this)
            f.askToKeep(voice, to)
            f.runtime.onTalkIntent(TalkIntent.Answer(f.runtime.talk.value.confirmation!!.id, approved = true))
            settle()
            f.runtime.onTalkIntent(TalkIntent.End)
            settle()
            f.assertReleased()
            assertTrue("the conversation is gone", f.runtime.talk.value.entries.isEmpty())
            assertEquals(listOf(workbench), f.listed)

            val wire = f.listenDuplex(voice)
            f.delegate("u1", "Run workflow Workbench", call = "run")
            assertEquals("swapped back", listOf("tile:clock", "tile:media"), f.shown)
            val ran = f.runtime.session!!.lastOutcome!!.executions.single()
            assertEquals("layout_swap", ran.tool)
            assertEquals(ResultStatus.OK, ran.result.status)
            assertTrue(ran.result.verified)
            val done = Triple("run", "delegate_task", obj("status" to "completed", "result" to "The step was done."))
            assertEquals("no name, tool or argument", listOf(done), wire.replies)
            assertEquals("the task model is not asked", 2, f.platform.http.requests.size)

            f.save(SettingsIntent.ForgetWorkflow(workbench.name))
            assertNull(f.runtime.settings.value.workflowProblem)
            assertEquals(emptyList<Workflow>(), f.listed)
            assertEquals(emptyList<Workflow>(), f.kept)
            f.delegate("u2", "Run workflow Workbench", call = "again")
            val missing = Triple(
                "again", "delegate_task",
                obj("status" to "not_done", "result" to "No saved workflow matches that name."),
            )
            assertEquals(listOf(done, missing), wire.replies)
            assertTrue(f.runtime.session!!.lastOutcome!!.executions.isEmpty())
            assertEquals(listOf("tile:clock", "tile:media"), f.shown)
            assertTrue("nothing was asked", wire.news.isEmpty())
            assertEquals(2, f.platform.http.requests.size)
            f.runtime.onTalkIntent(TalkIntent.Stop)
            settle()
        }
    }
}

private const val SWAP =
    """{"choices":[{"message":{"content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"layout_swap","arguments":"{\"first\":\"p1\",\"second\":\"p2\"}"}}]}}]}"""

private const val REMEMBER =
    """{"choices":[{"message":{"content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"remember_preference","arguments":"{\"key\":\"screen\",\"value\":\"wide\"}"}}]}}]}"""

private object NoSink : PcmSink {
    override fun begin(format: PcmFormat) = Unit
    override suspend fun write(chunk: ByteArray) = Unit
    override fun end() = Unit
    override fun abort() = Unit
}

private fun AssistantDeps.withCar(seam: () -> CarAudioSeam?) = AssistantDeps(
    editor = editor, tiles = tiles, profile = profile, monitor = monitor, rail = rail, carAudio = seam,
    useCarAudio = useCarAudio, captureAllowed = captureAllowed, clock = clock,
)
