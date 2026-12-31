// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ports.PermissionRequester
import dev.quantumbagel.autobahn.assistant.port.CalendarAccess
import dev.quantumbagel.autobahn.assistant.port.CalendarEvent
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.port.NewEvent
import dev.quantumbagel.autobahn.assistant.port.OwnCalendar
import java.time.ZoneId
import dev.quantumbagel.autobahn.assistant.android.AssistantPlatform
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntime
import dev.quantumbagel.autobahn.assistant.android.audio.AudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermission
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadPcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSink
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSynthesizer
import dev.quantumbagel.autobahn.assistant.android.audio.PhoneAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechError
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInputListener
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.SuppliedAudioSupport
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.journal.JournalFiles
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry
import dev.quantumbagel.autobahn.assistant.android.ports.PackageSource
import dev.quantumbagel.autobahn.assistant.android.ports.ViewIntent
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.provider.SecretStorage
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessState
import dev.quantumbagel.autobahn.assistant.android.settings.SystemScreens
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayList
import dev.quantumbagel.autobahn.assistant.day.DayState
import dev.quantumbagel.autobahn.assistant.day.KeptFile
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.Moment
import dev.quantumbagel.autobahn.assistant.fake.MemoryFiles
import dev.quantumbagel.autobahn.assistant.fake.FakePeople
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.assistant.port.PageOpening
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.panes.PhoneLock
import dev.quantumbagel.autobahn.vehicle.automation.Surroundings
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path
import java.time.ZoneOffset

/** The platform's main thread: speech calls queue here until the rig lets them run (or a test delivers them late). */
class MainQueue {
    private val queue = ArrayDeque<() -> Unit>()
    val poster = Poster { queue.addLast(it) }
    val pending: Int get() = queue.size

    /** Runs after every call, for what must hold at each moment. */
    var ran: () -> Unit = {}

    fun run() {
        while (queue.isNotEmpty()) {
            queue.removeFirst().invoke()
            ran()
        }
    }
}

/**
 * What the platform's recognizers do with their listener: a result, "no speech" or an error is the end of that
 * utterance, so the recognizer stops listening ([end]) before it reports it.
 */
private fun ending(listener: SpeechInputListener, end: () -> Unit) = object : SpeechInputListener {
    override fun onReady() = listener.onReady()
    override fun onSpeechBegin() = listener.onSpeechBegin()
    override fun onHearing(words: String) = listener.onHearing(words)
    override fun onQuiet(now: Boolean) = listener.onQuiet(now)
    override fun onResult(text: String, others: List<String>) {
        end()
        listener.onResult(text, others)
    }

    override fun onNoSpeech() {
        end()
        listener.onNoSpeech()
    }

    override fun onError(error: SpeechError) {
        end()
        listener.onError(error)
    }
}

/**
 * The phone's recognizer: open between a start and the end of that utterance (its own result or error, or a cancel).
 * Keeps every listener, so a test can call an old one late.
 */
class RecordingRecognizer : SpeechInput {
    override var mode: RecognitionMode = RecognitionMode.ON_DEVICE
    val listeners = ArrayList<SpeechInputListener>()
    var starts = 0
    var cancels = 0
    var open = false
    var failStart: (() -> Exception)? = null

    override fun start(listener: SpeechInputListener) {
        failStart?.let { throw it() }
        val id = ++starts
        open = true
        listeners += ending(listener) { if (id == starts) open = false }
    }

    override fun finish() = Unit

    override fun cancel() {
        cancels++
        open = false
    }

    fun ready() = listeners.last().onReady()

    fun result(text: String) = listeners.last().onResult(text)

    fun error(e: SpeechError) = listeners.last().onError(e)
}

/** Speech output whose completions the test delivers (or delivers late). */
class RecordingVoice : SpeechOutput {
    override var available: Boolean = true
    val spoken = ArrayList<String>()
    val completions = ArrayList<() -> Unit>()
    var speaking = false
    var failSpeak = false

    override fun voices(): List<String> = emptyList()

    override fun speak(text: String, voice: String?, onHeard: (Int) -> Unit, onDone: () -> Unit) {
        if (failSpeak) throw IllegalStateException("the speech engine is gone")
        spoken += text
        speaking = true
        completions += {
            onHeard(text.length)
            onDone()
        }
    }

    override fun stop() {
        speaking = false
    }

    override fun shutdown() {
        speaking = false
    }
}

object GrantingFocus : AudioFocus {
    override fun request(purpose: FocusPurpose, onLoss: () -> Unit) = true
    override fun abandon() = Unit
}

/** RECORD_AUDIO: granted or not; a prompt's answer is held until the test delivers it. */
class HeldPermission(var isGranted: Boolean = true) : MicPermission {
    val prompts = ArrayList<(Boolean) -> Unit>()
    override fun granted() = isGranted
    override fun request(onResult: (Boolean) -> Unit) {
        prompts += onResult
    }
}

/** Recognition of the car's microphone: collecting [CarAudioSeam.microphone] is what keeps the car microphone open. */
class RecordingCarRecognizer(private val scope: CoroutineScope) : PcmRecognizer {
    override var support: SuppliedAudioSupport = SuppliedAudioSupport.Supported
    val listeners = ArrayList<SpeechInputListener>()
    var starts = 0
    var cancels = 0
    private var job: Job? = null
    val open: Boolean get() = job?.isActive == true

    override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
        val id = ++starts
        val pump = scope.launch { audio.collect { } }
        job = pump
        listeners += ending(listener) { if (id == starts) pump.cancel() }
    }

    override fun finish() = Unit

    override fun cancel() {
        cancels++
        job?.cancel()
        job = null
    }

    fun ready() = listeners.last().onReady()

    fun result(text: String) = listeners.last().onResult(text)
}

/** The car's microphone channel as `:car` offers it: counts opens, and can refuse. */
class CarMicrophone {
    var opens = 0
    var closes = 0
    var refuse = false
    val isOpen: Boolean get() = opens > closes

    fun flow(): Flow<ByteArray> = flow {
        if (refuse) throw IllegalStateException("the car refused its microphone")
        opens++
        try {
            emit(ByteArray(4))
            awaitCancellation()
        } finally {
            closes++
        }
    }
}

object DiscardingSink : PcmSink {
    override fun begin(format: PcmFormat) = Unit
    override suspend fun write(chunk: ByteArray) = Unit
    override fun end() = Unit
    override fun abort() = Unit
}

/** The provider endpoint: streams one reply, after [gate] when one is set; fails when [fail] is set. What [calls] of the model come before it. */
class ScriptedEndpoint : HttpPort {
    val requests = ArrayList<HttpRequest>()
    var gate: CompletableDeferred<Unit>? = null
    var fail = false
    var reply = "Done."
    private val calls = ArrayDeque<Pair<String, JsonObject>>()

    /** The model answers the next request by calling [tool]. */
    fun calls(tool: String, vararg args: Pair<String, String>) = calls.addLast(tool to obj(*args))

    override suspend fun post(request: HttpRequest): HttpResponse {
        requests += request
        gate?.await()
        return if (fail) HttpResponse(500, "{}") else HttpResponse(
            200,
            """{"choices":[{"message":{"content":"$reply"}}]}"""
        )
    }

    override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
        requests += request
        gate?.await()
        if (fail) return 500
        calls.removeFirstOrNull()?.let { (tool, args) ->
            val function = obj("name" to tool, "arguments" to args.toString())
            onLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-${requests.size}","function":$function}]},"finish_reason":"tool_calls"}]}""")
            onLine("data: [DONE]")
            return 200
        }
        onLine("""data: {"choices":[{"delta":{"content":"$reply"}}]}""")
        onLine("data: [DONE]")
        return 200
    }
}

/** A synthetic credential, not shaped like any real provider's key. */
const val RIG_KEY = "rig-credential-0000"

/** A phone whose calendar has nothing in it. */
private object EmptyCalendar : CalendarPort {
    override val zone: ZoneId = ZoneId.of("UTC")
    override val hour24 = true
    override fun access() = CalendarAccess.OPEN
    override suspend fun ask() = true
    override suspend fun between(fromMs: Long, toMs: Long) = emptyList<CalendarEvent>()
    override suspend fun any() = true
    override suspend fun calendars() = emptyList<OwnCalendar>()
    override suspend fun chosen(): Long? = null
    override suspend fun choose(calendar: Long) = Unit
    override suspend fun add(event: NewEvent): Long? = null
    override suspend fun move(event: CalendarEvent, startMs: Long, endMs: Long, allDay: Boolean) = false
    override suspend fun remove(event: CalendarEvent) = false
}

/** What the rig's phone has besides a microphone and a voice. Nothing, unless a test says so. */
class RigPhone(
    val packages: List<PackageEntry> = emptyList(),
    val sessions: ActiveSessions = NoSessions,
    val accessibility: A11yHost? = null,
    /** The virtual display of a running app, by its number and attempt; null: App windows is not there. */
    val displayOf: ((Int, Int) -> Int?)? = null,
    /** In place of [ScriptedEndpoint]. */
    val model: HttpPort? = null,
    val carSpeaker: PcmSink = DiscardingSink,
    val carSynthesizer: PcmSynthesizer? = null,
    /** Where recordings go; null: this phone has none. */
    val recordings: ((facts: () -> Map<String, Any?>) -> JournalFiles)? = null,
) {
    /** Where the platform reports what happens on an app's screen. */
    var accessibilityEvents: (A11yEvent) -> Unit = {}
    val backs = ArrayList<HostedWindow>()

    object NoSessions : ActiveSessions {
        override fun accessGranted() = false
        override fun playback(packageName: String): PlaybackState? = null
        override fun control(packageName: String, action: MediaAction, itemId: String?) = null
        override fun playsFromSearch(packageName: String) = false
        override fun playFromSearch(packageName: String, query: String) = null
    }
}

/**
 * The app's assistant glue ([AssistantHost]) over the real `:assistant-android` runtime, with the real phone and car
 * ports over recording fakes of the platform's recognizer, speech output and car microphone. The assistant is on, with
 * a synthetic provider, so Talk really listens; nothing touches the network, a device or real time.
 */
class TalkRig(
    val scope: TestScope,
    dir: Path,
    tickMs: Long = 60_000,
    val home: HomeFixture = HomeFixture(scope),
    private val phone: RigPhone = RigPhone(),
) {
    val main = MainQueue()
    val phoneRecognizer = RecordingRecognizer()
    val voice = RecordingVoice()
    val permission = HeldPermission()
    val carMic = CarMicrophone()
    val carRecognizer = RecordingCarRecognizer(scope.backgroundScope)
    val endpoint = ScriptedEndpoint()

    /** Who writes and calls, and whom the person knows. */
    val people = FakePeople { scope.testScheduler.currentTime }
    val car = MutableStateFlow(CarStatus())
    val seam = CarAudioSeam({ carMic.flow() }, PcmFormat(16_000, 1), phone.carSpeaker)
    val carPorts = ArrayList<CarAudioPort>()
    var phonePort: PhoneAudioPort? = null

    val editorScope =
        CoroutineScope(scope.backgroundScope.coroutineContext + StandardTestDispatcher(scope.testScheduler))

    /** The ways through apps that worked. */
    val ways = InMemoryPreferenceStore()

    private val platform = object : AssistantPlatform {
        private val kv = InMemoryKeyValueStore()
        private var bound: Poster = Poster { b -> scope.backgroundScope.launch { b() } }
        override val ownPackage = "dev.quantumbagel.autobahn"
        override val poster: Poster get() = bound
        override fun bindPoster(poster: Poster) {
            bound = poster
        }

        override fun settings(): KeyValueStore = kv
        override fun vault(field: CredentialField) = CredentialVault(Secrets(), PlainCipher())
        override fun preferences(): PreferenceStore = InMemoryPreferenceStore()
        override fun wayStore(): PreferenceStore = ways
        override fun access(): SpecialAccessControls = object : SpecialAccessControls {
            override fun mediaAccess() = SpecialAccessState()
            override fun setMediaAccessComponent(on: Boolean) = Unit
            override fun assistedControl() = SpecialAccessState()
            override fun setAssistedControlComponent(on: Boolean) = Unit
            override fun restrictedSettingsLikely() = false
        }

        override fun screens(): SystemScreens = object : SystemScreens {
            override fun notificationAccess() = Unit
            override fun accessibility() = Unit
            override fun appInfo() = Unit
        }

        override fun http(): HttpPort = phone.model ?: endpoint
        override fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort = PhoneAudioPort(
            OwnerThreadSpeechInput(phoneRecognizer, main.poster),
            OwnerThreadSpeechOutput(voice, main.poster),
            GrantingFocus,
            this@TalkRig.permission,
            poster,
        ).also { phonePort = it }

        override fun carAudio(
            seam: CarAudioSeam,
            permission: () -> MicPermissionRequester?,
            scope: CoroutineScope,
        ): ManagedAudioPort = CarAudioPort(
            seam, OwnerThreadPcmRecognizer(carRecognizer, main.poster), phone.carSynthesizer, this@TalkRig.permission, scope, poster,
        ).also { carPorts += it }

        override fun voices(): List<String> = emptyList()
        override suspend fun speechLanguages() = listOf("en-US", "de-DE")
        override fun packages(): PackageSource = object : PackageSource {
            override fun entries() = phone.packages
        }

        override fun mediaGateway(): MediaBrowserGateway = object : MediaBrowserGateway {
            override suspend fun connect(packageName: String) = BrowserConnect.Refused
        }

        override fun activeSessions(): ActiveSessions = phone.sessions
        override fun offline() = this@TalkRig.offline
        override fun recordings(facts: () -> Map<String, Any?>) = phone.recordings?.invoke(facts)
        override fun contacts() = people.ports.contacts
        override fun texting() = people.ports.texting

        override fun intents(): IntentLauncher = object : IntentLauncher {
            override fun handlerLabel(intent: ViewIntent): String? = null
            override fun launch(intent: ViewIntent) = false
        }

        override fun calendar(ask: () -> PermissionRequester?): CalendarPort = EmptyCalendar
        override fun accessibility(): A11yHost? = phone.accessibility
        override fun listenAccessibility(listener: ((A11yEvent) -> Unit)?) {
            phone.accessibilityEvents = listener ?: {}
        }
    }

    /** The person's timers, reminders and lists, by the rig's clock. */
    val day: Day = MemoryFiles().let { files ->
        val now = { scope.testScheduler.currentTime.let { Moment(it, it, "boot", ZoneOffset.UTC) } }
        Day(
            DayBook(KeptFile(Path.of("time"), DayState.serializer(), DayState(), files), now, {}),
            ListBook(KeptFile(Path.of("lists"), ListSerializer(DayList.serializer()), emptyList(), files)) { scope.testScheduler.currentTime }, now,
        )
    }

    val host: AssistantHost = AssistantHost(
        editorScope = editorScope,
        controller = home.controller,
        capability = home.capability,
        registry = home.registry,
        monitor = home.localMonitor,
        signals = SignalRegistry.standard(),
        vehicleClock = home.vehicleClock,
        clock = Clock { scope.testScheduler.currentTime },
        car = car,
        carAudio = { if (car.value.projecting && !car.value.simulated) seam else null },
        micPermission = { null },
        dataDir = { dir },
        create = { s, deps -> phoneLock = deps.phoneLock; AssistantRuntime(platform, s, deps) },
        tickMs = tickMs,
        surroundings = { Surroundings(localTime) },
        messages = people.ports.messages,
        calls = people.ports.calls,
        freeMicrophone = { freeMicrophone() },
        phoneLock = {
            if (home.phoneLocked && !(it == TalkSurfaceKind.CAR && home.carGoesOn)) PhoneLock.LOCKED else PhoneLock.OPEN
        },
        sayMicrophoneNotAllowed = { microphoneNotAllowedSaid++ },
        day = { day },
        openPage = { _, _ -> PageOpening.HandedOver("Surfer") },
        // As the app wires it: the windows of the display Talk was asked from.
        appPaneHosting = if (phone.displayOf == null) AppPaneHosting.NONE else AppWindowsHosting(
            { home.controller }, { display() == TalkSurfaceKind.CAR }, phone.displayOf, { phone.backs += it }, { ModeState.On("1", emptySet()) },
        ),
    )

    /** The phone has no network. */
    var offline = false

    /** How often it was said aloud that the microphone isn't allowed. */
    var microphoneNotAllowedSaid = 0

    /** What the assistant is told of the phone's lock. */
    var phoneLock: PhoneLockPort = PhoneLockPort { null }
        private set

    /** What else of the app's may have the microphone gives it up. */
    var freeMicrophone: suspend () -> Unit = {}

    private fun display() = host.display

    /** The wall clock automations see; null: there is none. */
    @Volatile
    var localTime: java.time.LocalDateTime? = null

    val runtime: AssistantRuntime get() = host.runtime

    val testScheduler get() = scope.testScheduler

    init {
        home.controller.talkHook = object : HomeController.TalkHook {
            override fun talk(onCar: Boolean) = host.openTalk(if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)
            override fun paneTapped(pane: PaneId, onCar: Boolean) =
                    host.onPaneTapped(pane, if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)
        }
    }

    /** Runs the assistant's dispatcher and the main thread until neither has anything left. */
    fun step() {
        do {
            scope.runCurrent()
            val ran = main.pending > 0
            main.run()
        } while (ran)
        scope.runCurrent()
    }

    /** Home is open, the assistant is on with a (synthetic) provider: Talk is ready. */
    fun ready(): TalkRig {
        home.controller.start()
        host.start()
        step()
        runtime.onSettingsIntent(SettingsIntent.SetEnabled(true))
        runtime.onSettingsIntent(
            SettingsIntent.SetEndpoint(EndpointField.PROVIDER, "https://llm.example.test/v1/chat/completions"),
        )
        runtime.onSettingsIntent(SettingsIntent.SetModel("model-x"))
        runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, RIG_KEY))
        step()
        assertEquals(TalkAvailability.READY, runtime.talk.value.availability)
        // Home is on the phone's screen, as TalkOverlay reports it.
        host.onSurfaceShown(TalkSurfaceKind.PHONE, true)
        return this
    }

    /** For what is about a question, whichever: keeping something new has none for whoever never chose. */
    fun askingEverything(): TalkRig {
        runtime.onSettingsIntent(SettingsIntent.SetAskingPreset(AskingPreset.EVERYTHING))
        step()
        return this
    }

    /** A real car (not the bench) is projecting Autobahn's picture: Talk uses the car's microphone. */
    fun projectRealCar() {
        car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR, "usb", simulated = false)
        host.onSurfaceShown(TalkSurfaceKind.CAR, true)
    }

    /** Is any microphone (the phone's recognizer, the car's microphone channel) open now? */
    val phoneCapturing: Boolean get() = phoneRecognizer.open
    val carCapturing: Boolean get() = carMic.isOpen || carRecognizer.open
    val capturing: Boolean get() = phoneCapturing || carCapturing

    private class Secrets : SecretStorage {
        var bytes: ByteArray? = null
        override fun read(): ByteArray? = bytes
        override fun write(bytes: ByteArray) {
            this.bytes = bytes
        }

        override fun delete() {
            bytes = null
        }
    }

    private class PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.copyOf()
        override fun decrypt(sealed: ByteArray) = sealed.copyOf()
        override fun destroyKey() = Unit

        /** It has none, so nothing is left of it. */
        override fun keyExists() = false
    }
}
