// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.AssistantDeps
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntime
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntimeTest
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.voice.Microphone
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * H1 on real threads. The fake recognizer and speech output behave like the platform's: any call off their owning
 * thread ("fake-main") throws. The runtime is driven from several dispatchers at once; after every release path the
 * audio port must report the capture closed, the recognizer must be cancelled, nothing may have been called off its
 * thread, and no exception may have escaped.
 */
class AudioThreadingTest {
    private class OwnerThread : AutoCloseable {
        @Volatile
        lateinit var thread: Thread
        private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "fake-main").also { thread = it } }
        val poster = Poster { b -> exec.execute(b) }

        init {
            exec.submit {}.get(5, TimeUnit.SECONDS)
        }

        fun drain() {
            exec.submit {}.get(5, TimeUnit.SECONDS)
        }

        override fun close() = exec.shutdownNow().let { }
    }

    /** A recognizer that, like `SpeechRecognizer`, refuses every call made off its owning thread. */
    private class StrictRecognizer(private val owner: OwnerThread) : SpeechInput {
        val violations: MutableList<String> = Collections.synchronizedList(ArrayList())

        @Volatile
        var listener: SpeechInputListener? = null

        @Volatile
        var open = false
        val starts = AtomicInteger()
        val cancels = AtomicInteger()

        @Volatile
        var failCancel = false
        override val mode = RecognitionMode.ON_DEVICE

        private fun onOwner(what: String) {
            if (Thread.currentThread() !== owner.thread) {
                violations += "$what on ${Thread.currentThread().name}"
                throw RuntimeException("SpeechRecognizer should be used only from the application's main thread")
            }
        }

        override fun start(listener: SpeechInputListener) {
            onOwner("start")
            this.listener = listener
            open = true
            starts.incrementAndGet()
        }

        override fun finish() = onOwner("finish")

        override fun cancel() {
            onOwner("cancel")
            cancels.incrementAndGet()
            open = false
            if (failCancel) throw IllegalStateException("the service died")
        }
    }

    private class StrictOutput(private val owner: OwnerThread) : SpeechOutput {
        val violations: MutableList<String> = Collections.synchronizedList(ArrayList())
        override val available = true
        override fun voices() = emptyList<String>()

        private fun onOwner(what: String) {
            if (Thread.currentThread() !== owner.thread) {
                violations += "$what on ${Thread.currentThread().name}"
                throw RuntimeException("TextToSpeech called off the main thread")
            }
        }

        override fun speak(text: String, voice: String?, onDone: () -> Unit) = onOwner("speak")
        override fun stop() = onOwner("stop")
        override fun shutdown() = onOwner("shutdown")
    }

    private val owner = OwnerThread()
    private val recognizer = StrictRecognizer(owner)
    private val output = StrictOutput(owner)
    private val permission = FakePermission()
    private val wrapperFailures = AtomicInteger()
    private val errors: MutableList<Throwable> = Collections.synchronizedList(ArrayList())
    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> errors += e })
    private val ui = Executors.newSingleThreadExecutor { r -> Thread(r, "ui") }
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "worker") }
    private lateinit var platform: AssistantRuntimeTest.CountingPlatform
    private lateinit var runtime: AssistantRuntime

    @After
    fun tearDown() {
        scope.cancel()
        ui.shutdownNow()
        io.shutdownNow()
        owner.close()
    }

    private fun awaitUntil(what: String, cond: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!cond()) {
            if (System.nanoTime() > deadline) fail("timed out waiting for $what")
            Thread.sleep(2)
        }
    }

    /** Lets the runtime's dispatcher and the owner thread run everything queued, three rounds. */
    private fun drain() = repeat(3) {
        val done = CountDownLatch(1)
        platform.poster.post { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        owner.drain()
    }

    private fun build() {
        val kv = InMemoryKeyValueStore()
        AssistantSettingsStore(kv).update { it.copy(enabled = true) }
        platform = AssistantRuntimeTest.CountingPlatform(scope, kv) { poster ->
            PhoneAudioPort(
                OwnerThreadSpeechInput(recognizer, owner.poster) { _, _ -> wrapperFailures.incrementAndGet() },
                OwnerThreadSpeechOutput(output, owner.poster) { _, _ -> wrapperFailures.incrementAndGet() },
                FakeFocus(), permission, poster,
            )
        }
        val clock = Clock.SYSTEM
        val vclock = VehicleClock { System.currentTimeMillis() }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val tiles = TileRegistry.builtIn()
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:media")), clock), tiles, clock, { DisplayProfiles.WIDE_CAR },
            VehicleBridge.parkGate { monitor },
        )
        runtime = AssistantRuntime(
            platform, scope,
            AssistantDeps(
                editor = { editor },
                tiles = tiles,
                profile = { DisplayProfiles.WIDE_CAR },
                monitor = monitor,
                rail = FakeRailNavigator(),
                clock = clock
            ),
        )
        runtime.onSettingsIntent(
            SettingsIntent.SetEndpoint(
                EndpointField.PROVIDER,
                "https://llm.example.test/v1/chat/completions"
            )
        )
        runtime.onSettingsIntent(SettingsIntent.SetModel("model-x"))
        runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        awaitUntil("ready") { runtime.talk.value.availability == TalkAvailability.READY }
    }

    private fun startListening() {
        permission.isGranted = true
        val before = recognizer.starts.get()
        ui.execute { runtime.onTalkIntent(TalkIntent.Talk) }
        awaitUntil("the recognizer started") { recognizer.starts.get() > before && recognizer.open }
        owner.poster.post { recognizer.listener?.onReady() }
        awaitUntil("listening") { runtime.talk.value.mic == MicState.LISTENING }
    }

    private fun assertReleased(how: String) {
        drain()
        assertTrue("$how: the audio port reports the capture closed", runtime.audioClosed)
        assertFalse("$how: the recognizer is not open", recognizer.open)
        assertNotEquals("$how: not listening", MicState.LISTENING, runtime.talk.value.mic)
        assertEquals("$how: recognizer calls off its thread", emptyList<String>(), recognizer.violations.toList())
        assertEquals("$how: speech calls off their thread", emptyList<String>(), output.violations.toList())
        assertEquals("$how: escaped exceptions", emptyList<Throwable>(), errors.toList())
    }

    @Test
    fun `each release path from a different dispatcher closes the microphone without touching the recognizer off its thread`() {
        build()
        val paths = listOf<Pair<String, () -> Unit>>(
            "talk again (worker)" to { io.execute { runtime.onTalkIntent(TalkIntent.Talk) } },
            "stop (ui)" to { ui.execute { runtime.onTalkIntent(TalkIntent.Stop) } },
            "end (Default)" to { scope.launchOn(Dispatchers.Default) { runtime.onTalkIntent(TalkIntent.End) } },
            "disconnect (IO)" to { scope.launchOn(Dispatchers.IO) { runtime.onDisconnect() } },
            "link drop mutes (worker)" to {
                io.execute {
                    runtime.setMicMutedByPolicy(true); runtime.setMicMutedByPolicy(
                    false
                )
                }
            },
            "permission revoked (plain thread)" to {
                permission.isGranted = false
                Thread { runtime.onMicPermissionRevoked() }.start()
            },
            "rail stop (worker)" to { io.execute { runtime.rail.stop() } },
        )
        for ((how, release) in paths) {
            startListening()
            val cancels = recognizer.cancels.get()
            release()
            awaitUntil("$how cancelled the recognizer") { recognizer.cancels.get() > cancels }
            assertReleased(how)
        }
    }

    @Test
    fun `concurrent stop, end, disconnect, mute and permission loss leave it closed, and reconnect reopens nothing`() {
        build()
        repeat(5) { round ->
            startListening()
            val go = CountDownLatch(1)
            permission.isGranted = false
            listOf<() -> Unit>(
                { runtime.onTalkIntent(TalkIntent.Stop) },
                { runtime.onDisconnect() },
                { runtime.onTalkIntent(TalkIntent.End) },
                { runtime.setMicMutedByPolicy(true) },
                { runtime.onMicPermissionRevoked() },
            ).forEachIndexed { i, call -> Thread({ go.await(); call() }, "caller-$i").start() }
            go.countDown()
            awaitUntil("round $round released") { !recognizer.open && runtime.audioClosed }
            assertReleased("round $round")
            runtime.setMicMutedByPolicy(false)

            val starts = recognizer.starts.get()
            io.execute { runtime.onReconnect() }
            drain()
            assertEquals("round $round: reconnect never reopens the microphone", starts, recognizer.starts.get())
            assertTrue(runtime.audioClosed)
        }
    }

    @Test
    fun `a recognizer that throws while being cancelled still ends closed, and the next Talk works`() {
        build()
        startListening()
        recognizer.failCancel = true
        io.execute { runtime.onTalkIntent(TalkIntent.Stop) }
        awaitUntil("cancelled") { recognizer.cancels.get() == 1 }
        assertReleased("failing cancel")
        assertEquals("the wrapper caught it on the owner thread", 1, wrapperFailures.get())
        recognizer.failCancel = false
        startListening()
        io.execute { runtime.onTalkIntent(TalkIntent.End) }
        awaitUntil("ended") { !recognizer.open }
        assertReleased("after a failing cancel")
    }

    @Test
    fun `the strict fakes really refuse a call off their thread`() {
        try {
            recognizer.start(object : SpeechInputListener {
                override fun onReady() = Unit
                override fun onSpeechBegin() = Unit
                override fun onResult(text: String) = Unit
                override fun onNoSpeech() = Unit
                override fun onError(error: SpeechError) = Unit
            })
            fail("expected a refusal")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("main thread"))
        }
    }

    @Test
    fun `a port whose platform steps all throw still releases completely`() {
        val throwingFocus = object : AudioFocus {
            override fun request(purpose: FocusPurpose, onLoss: () -> Unit) = true
            override fun abandon() = throw IllegalStateException("focus")
        }
        val input = object : SpeechInput {
            override val mode = RecognitionMode.ON_DEVICE
            override fun start(listener: SpeechInputListener) = Unit
            override fun finish() = throw IllegalStateException("finish")
            override fun cancel() = throw IllegalStateException("cancel")
        }
        val out = object : SpeechOutput {
            override val available = true
            override fun voices() = emptyList<String>()
            override fun speak(text: String, voice: String?, onDone: () -> Unit) = Unit
            override fun stop() = throw IllegalStateException("stop")
            override fun shutdown() = throw IllegalStateException("shutdown")
        }
        val queue = ArrayList<() -> Unit>()
        val port = PhoneAudioPort(input, out, throwingFocus, FakePermission(), Poster { queue += it })
        val metrics = AssistantMetrics()
        val mic = Microphone(port, Clock { 0 }, metrics)
        port.events = mic::onAudio
        fun run() {
            while (queue.isNotEmpty()) queue.removeAt(0)()
        }
        mic.talk()
        run()
        assertTrue(port.capturing)
        mic.stop()
        run()
        assertTrue(port.captureClosed)
        assertEquals(MicState.OFF, mic.state.value)
        assertTrue("cancel and abandon threw and were skipped over", port.releaseFailures >= 2)
        port.speak("a reply", null)
        port.close()
        assertTrue(port.captureClosed)
        assertFalse(port.speaking)
    }

    @Test
    fun `the car port releases completely when its recognizer throws`() {
        val queue = ArrayList<() -> Unit>()
        var collecting = false
        val pcm = object : PcmRecognizer {
            override val support = SuppliedAudioSupport.Supported
            override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
                collecting = true
            }

            override fun finish() = Unit
            override fun cancel() {
                collecting = false
                throw IllegalStateException("the service died")
            }
        }
        val sink = object : PcmSink {
            override fun begin(format: PcmFormat) = Unit
            override suspend fun write(chunk: ByteArray) = Unit
            override fun end() = Unit
            override fun abort() = throw IllegalStateException("abort")
        }
        val port = CarAudioPort(
            CarAudioSeam({ emptyFlow() }, PcmFormat(16_000, 1), sink),
            pcm,
            null,
            FakePermission(),
            scope,
            Poster { queue += it })
        val mic = Microphone(port, Clock { 0 }, AssistantMetrics())
        port.events = mic::onAudio
        mic.talk()
        while (queue.isNotEmpty()) queue.removeAt(0)()
        assertTrue(port.capturing)
        mic.onAudio(AudioEvent.CaptureStarted)
        mic.disconnect()
        assertFalse(collecting)
        assertTrue(port.captureClosed)
        assertEquals(1, port.releaseFailures)
        port.close()
        assertTrue(port.captureClosed)
    }
}

private fun CoroutineScope.launchOn(d: kotlinx.coroutines.CoroutineDispatcher, block: () -> Unit) {
    launch(d) { block() }
}
