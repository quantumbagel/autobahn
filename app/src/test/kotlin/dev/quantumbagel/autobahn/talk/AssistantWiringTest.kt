// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.ui.ConfirmationUi
import dev.quantumbagel.autobahn.core.edit.ANY
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import java.util.Locale
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.android.AssistantPlatform
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntime
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry
import dev.quantumbagel.autobahn.assistant.android.ports.PackageSource
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.provider.SecretStorage
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SearchKind
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.isSetUp
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SystemScreens
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.RanPress
import dev.quantumbagel.autobahn.home.RanState
import dev.quantumbagel.autobahn.media.ConnectMusic
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.CarState
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.HoldReason
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.RunStatus
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.replay.SyntheticDrives
import dev.quantumbagel.autobahn.vehicle.replay.TimelinePlayer
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssistantWiringTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** Records every creation of something network-, microphone- or optional-service-related. */
    internal class CountingPlatform(scope: CoroutineScope) : AssistantPlatform {
        val created = ArrayList<String>()
        override val ownPackage = "dev.quantumbagel.autobahn"
        override val poster: Poster = Poster { block -> scope.launch { block() } }
        val kv = InMemoryKeyValueStore()

        /** The sealed keys by the names they are kept under. */
        val sealed = HashMap<String, MemorySecrets>()

        override fun settings(): KeyValueStore = kv
        override fun vault(field: CredentialField) = CredentialVault(sealed.getOrPut(field.name.lowercase()) { MemorySecrets() }, PlainCipher())
        override fun preferences(): PreferenceStore = InMemoryPreferenceStore()
        override fun peopleStore(): PreferenceStore = InMemoryPreferenceStore()
        override fun wayStore(): PreferenceStore = InMemoryPreferenceStore()
        override fun access(): SpecialAccessControls = object : SpecialAccessControls {
            override fun mediaAccess() = false
            override fun assistedControl() = ServiceState.OFF
            override fun restrictedSettingsLikely() = false
        }

        override fun screens(): SystemScreens = object : SystemScreens {
            override fun notificationAccess() = false
            override fun accessibility() = Unit
            override fun appInfo() = Unit
        }

        private fun refuse(what: String): Nothing {
            created += what
            error("$what must not be created while the assistant is off")
        }

        override fun http(): HttpPort = refuse("http")
        override fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort = refuse("phone-audio")
        override fun carAudio(
            seam: CarAudioSeam,
            permission: () -> MicPermissionRequester?,
            scope: CoroutineScope
        ): ManagedAudioPort =
            refuse("car-audio")

        override fun voices(): List<String> = emptyList()
        override fun packages(): PackageSource = refuse("packages")
        override fun mediaGateway(): MediaBrowserGateway = refuse("media")
        override fun activeSessions(): ActiveSessions = refuse("sessions")
        override fun intents(): IntentLauncher = refuse("intents")
        override fun accessibility(): A11yHost? = null
        override fun listenAccessibility(listener: ((A11yEvent) -> Unit)?) {
            if (listener != null) created += "accessibility-listener"
        }
    }

    internal class MemorySecrets : SecretStorage {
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
    }

    private val openMusic = ActionSpec(ScreenEditorActionExecutor.OPEN_APP, mapOf("package" to MUSIC, "label" to "Music"))

    private val HomeUiState.hasMusic: Boolean get() = document!!.openPanes.any { (it.content as? PaneContent.App)?.packageName == MUSIC }

    private class Setup(
        scope: TestScope,
        dir: java.nio.file.Path,
        live: () -> Boolean = { true },
        tickMs: Long = 60_000,
        val platform: CountingPlatform = CountingPlatform(scope.backgroundScope),
        ports: AutomationPorts = NoAutomationPorts,
    ) {
        val home = HomeFixture(scope)
        lateinit var deps: dev.quantumbagel.autobahn.assistant.android.AssistantDeps
        val car = MutableStateFlow(CarStatus())
        val editorScope =
            CoroutineScope(scope.backgroundScope.coroutineContext + StandardTestDispatcher(scope.testScheduler))
        val host = AssistantHost(
            editorScope = editorScope,
            controller = home.controller,
            capability = home.capability,
            registry = home.registry,
            monitor = home.localMonitor,
            signals = SignalRegistry.standard(),
            vehicleClock = home.vehicleClock,
            clock = Clock { 0L },
            car = car,
            carAudio = { null },
            micPermission = { null },
            dataDir = { dir },
            create = { s, d -> deps = d; AssistantRuntime(platform, s, d) },
            tickMs = tickMs,
            automationsLive = live,
            automationPorts = ports,
        )

        init {
            home.controller.talkHook = object : HomeController.TalkHook {
                override fun talk(onCar: Boolean) =
                    host.openTalk(if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)

                override fun paneTapped(pane: PaneId, onCar: Boolean) =
                    host.onPaneTapped(pane, if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)
            }
        }
    }

    @Test
    fun withTheAssistantOffTalkExplainsItselfAndNothingNetworkOrMicrophoneIsCreated() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        assertTrue("whoever never set it up finds it on the phone's edge", s.host.offered.value && !s.host.enabled.value)

        // Rail Talk on the phone opens the phone's Talk surface, in its explained off state.
        s.home.send(SurfaceIntent.RailTapped(RailItem.Talk))
        runCurrent()
        assertEquals(TalkSurfaceKind.PHONE, s.host.openOn.value)
        assertNull("the fixed off sheet is replaced by the assistant's own surface", s.home.state.sheet)
        val talk = s.host.runtime.talk.value
        assertEquals(TalkAvailability.OFF, talk.availability)
        assertEquals(TalkNotice.ASSISTANT_OFF, talk.notice)

        // Talk from the car's display (the rail there, or its voice key) opens it on the car.
        s.home.connectCar()
        s.home.sendOnCar(SurfaceIntent.RailTapped(RailItem.Talk))
        runCurrent()
        assertEquals(TalkSurfaceKind.CAR, s.host.openOn.value)

        // Pane taps, link drops and reconnects reach the assistant and start nothing.
        s.home.send(SurfaceIntent.PaneTapped(PaneId("p1"), 5.0, 5.0))
        s.host.onCarDisconnected()
        s.host.onCarReconnected()
        runCurrent()
        assertEquals(emptyList<String>(), s.platform.created)
        assertEquals(TalkMicrophone.PHONE, s.host.microphone())

        s.host.runtime.onSettingsIntent(SettingsIntent.SetEndpoint(EndpointField.PROVIDER, "https://llm.example.test/v1/chat/completions"))
        runCurrent()
        assertTrue("an address alone is no assistant yet", s.host.offered.value)
    }

    @Test
    fun aKeyThatIsRefusedLeavesTalkWhereItWasAndOnlyAGoodTestSetsTheAssistantUp() = runTest {
        val service = ScriptedEndpoint().apply { fail = true }
        val s = TalkRig(this, temp.root.toPath(), phone = RigPhone(model = service))
        s.home.controller.start()
        s.host.start()
        s.step()
        fun setUp() = s.runtime.settings.value.isSetUp
        fun connect(key: String) {
            s.runtime.onSettingsIntent(SettingsIntent.Connect("https://llm.example.test/v1/chat/completions", "model-x", key))
            s.step()
        }
        connect(RIG_KEY)
        assertEquals(listOf(true, false, false), listOf(s.host.offered.value, s.host.enabled.value, setUp()))

        service.fail = false
        connect("")
        assertEquals(listOf(true, true, true), listOf(s.host.offered.value, s.host.enabled.value, setUp()))
        s.runtime.onSettingsIntent(SettingsIntent.SetEnabled(false))
        s.step()
        assertFalse("set up and off, it is gone from the edge", s.host.offered.value)
        assertTrue(setUp())

        // Another key has to show first that it works.
        service.fail = true
        connect("$RIG_KEY-2")
        assertEquals(listOf(true, false), listOf(s.host.offered.value, setUp()))
        // Turned on without a test, its first answer is one.
        service.fail = false
        s.runtime.onSettingsIntent(SettingsIntent.SetEnabled(true))
        s.step()
        s.host.onTalkIntent(TalkIntent.Send("what's new?"))
        s.step()
        assertTrue(setUp())
    }

    @Test
    fun theAssistantChangesTheLayoutOfTheDisplayTalkWasOpenedOn() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        s.home.send(SurfaceIntent.RailTapped(RailItem.Talk))
        runCurrent()
        assertTrue(s.deps.editor() === s.home.controller.editor)
        assertNull("one display needs no name", s.deps.display())

        s.home.connectCar()
        s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR, "usb")
        s.home.sendOnCar(SurfaceIntent.RailTapped(RailItem.Talk))
        runCurrent()
        assertTrue(s.deps.editor() === s.home.controller.carEditor)
        assertEquals("your car display", s.deps.display())
        assertEquals(DisplayProfiles.WIDE_CAR, s.deps.profile())

        // It stays the car's after Talk was closed there, until the phone asks or the car is gone.
        s.host.closeTalk()
        assertTrue(s.deps.editor() === s.home.controller.carEditor)
        s.home.disconnectCar()
        s.host.onCarGone()
        runCurrent()
        assertTrue(s.deps.editor() === s.home.controller.editor)
    }

    /** A tunnel, with the phone locked in a pocket: neither the model nor the app's window can be waited for. */
    @Test
    fun openingAnAppOnTheCarAnswersAtOnceWithoutANetworkAndBehindTheLock() = runTest {
        val music = PackageEntry("com.example.music", "Music", launchable = true, mediaBrowserService = false)
        val rig = TalkRig(this, temp.root.toPath(), phone = RigPhone(packages = listOf(music), displayOf = { _, _ -> null })).ready()
        rig.home.appWindowsOn = true
        rig.home.connectCar()
        rig.projectRealCar()
        rig.host.openTalk(TalkSurfaceKind.CAR)
        rig.step()
        rig.home.phoneLocked = true
        rig.offline = true
        val from = testScheduler.currentTime
        rig.host.onTalkIntent(TalkIntent.Send("open Music"))
        testScheduler.advanceTimeBy(1_000)
        rig.step()

        val outcome = rig.runtime.session!!.lastOutcome!!
        assertTrue(outcome.reply, outcome.reply.startsWith("Music is open beside Clock on your car display. Unlock your phone to see the app."))
        assertTrue(testScheduler.currentTime - from <= 1_000)
        assertTrue(rig.home.onCar.document!!.layout.panes.any { (it.content as? PaneContent.App)?.packageName == music.packageName })
        assertTrue("the model was not asked", rig.endpoint.requests.isEmpty())

        // Where the car's windows go on behind the lock, that is true of the car alone.
        rig.home.carGoesOn = true
        assertNull(rig.phoneLock.away())
        rig.host.openTalk(TalkSurfaceKind.PHONE)
        rig.step()
        assertEquals(PhoneAway.LOCKED, rig.phoneLock.away())
    }

    @Test
    fun aReplyFromTheCarBehindTheLockIsShownWholeAndGoesAfterAYesOrAfterSecondsToStopIt() = runTest {
        val phone = RigPhone(carSynthesizer = TalkLifecycleTest.CarVoice)
        val rig = TalkRig(this, temp.root.toPath(), phone = phone).ready()
        rig.home.connectCar()
        rig.projectRealCar()
        rig.host.openTalk(TalkSurfaceKind.CAR)
        rig.home.phoneLocked = true
        // The commonest words need no network either.
        rig.offline = true
        fun send(words: String, aloud: Boolean = false): ConfirmationUi? {
            rig.host.onTalkIntent(TalkIntent.Send(words, aloud = aloud))
            rig.step()
            return rig.runtime.talk.value.confirmation
        }
        fun reply(aloud: Boolean = true): ConfirmationUi {
            rig.people.wrote("Signal", "Anna", "Where are you?")
            send("read my messages")
            return send("reply that I'm late", aloud)!!
        }
        fun answer(c: ConfirmationUi, yes: Boolean) {
            rig.host.onTalkIntent(TalkIntent.Answer(c.id, yes))
            rig.step()
        }
        val asked = reply()
        assertEquals(listOf("Anna", "Signal", "I'm late"), asked.draft!!.run { listOf(name, how, words.text) })
        testScheduler.advanceTimeBy(20_000)
        rig.step()
        assertTrue("a question waits", !asked.goes && rig.people.replies.isEmpty())
        answer(asked, true)
        assertEquals(listOf("Anna" to "I'm late"), rig.people.replies)

        rig.home.phoneLocked = false
        rig.runtime.onSettingsIntent(SettingsIntent.SetAskingPreset(AskingPreset.NEVER))
        rig.step()

        val silent = reply(aloud = false)
        assertFalse("a silent request needs an explicit Yes", silent.goes)
        answer(silent, false)
        rig.people.waiting.clear()
        val stopped = reply()
        assertTrue("the same is shown, and goes by itself", stopped.goes && stopped.draft == asked.draft)
        answer(stopped, false)
        rig.people.waiting.clear()
        val held = reply()
        rig.host.onTalkIntent(TalkIntent.Hold(held.id))
        testScheduler.advanceTimeBy(20_000)
        rig.step()
        assertFalse("somebody is changing it", rig.runtime.talk.value.confirmation!!.goes)
        answer(held, false)
        assertEquals(1, rig.people.replies.size)
        rig.people.waiting.clear()

        reply()
        testScheduler.advanceTimeBy(5_001)
        rig.step()
        assertNull(rig.runtime.talk.value.confirmation)
        assertEquals(2, rig.people.replies.size)
    }

    @Test
    fun aChoiceInWhenToAskCountsAtOnceAndTheLockChangesNothing() = runTest {
        val rig = TalkRig(this, temp.root.toPath()).ready()
        fun asked(words: String): Boolean {
            rig.host.onTalkIntent(TalkIntent.Send(words))
            rig.step()
            return rig.runtime.talk.value.confirmation != null
        }
        fun choose(preset: AskingPreset) {
            rig.runtime.onSettingsIntent(SettingsIntent.SetAskingPreset(preset))
            rig.host.onTalkIntent(TalkIntent.Stop)
            rig.step()
            assertEquals(preset, rig.runtime.settings.value.settings.asking.preset)
        }
        var names = 0

        /** Whether it asks before it keeps something new, and before it forgets something. */
        fun keepsAndForgets(): Pair<Boolean, Boolean> {
            rig.runtime.session!!.memory.remember("old_${++names}", "jazz")
            fun asksFor(words: String) = asked(words).also { rig.host.onTalkIntent(TalkIntent.Stop); rig.step() }
            rig.endpoint.calls("remember_preference", "key" to "new_$names", "value" to "blues")
            val keeps = asksFor("Remember that I like blues")
            rig.endpoint.calls("forget_preference", "key" to "old_$names")
            return keeps to asksFor("Forget that I like jazz")
        }
        assertEquals("whoever never chose", AskingPreset.WHAT_MATTERS, rig.runtime.settings.value.settings.asking.preset)
        val choices = mapOf(
            AskingPreset.WHAT_MATTERS to (false to true), AskingPreset.EVERYTHING to (true to true), AskingPreset.NEVER to (false to false),
        )
        for ((preset, asks) in choices) {
            choose(preset)
            assertEquals("$preset", asks, keepsAndForgets())
        }
        // Locked on the phone, and in the car where apps go on behind the lock.
        rig.home.phoneLocked = true
        for ((preset, asks) in choices) {
            choose(preset)
            assertEquals("$preset, locked", asks, keepsAndForgets())
        }
        rig.home.connectCar()
        rig.projectRealCar()
        rig.home.carGoesOn = true
        rig.host.openTalk(TalkSurfaceKind.CAR)
        rig.step()
        assertNull("apps show there", rig.phoneLock.away())
        for ((preset, asks) in choices) {
            choose(preset)
            assertEquals("$preset, in the car", asks, keepsAndForgets())
        }
    }

    @Test
    fun keepingAKindOfDataOnThePhoneCutsTheConversationAndCountsFromTheNextRequestOn() = runTest {
        val rig = TalkRig(this, temp.root.toPath()).ready()
        fun request(words: String): String {
            rig.host.onTalkIntent(TalkIntent.Send(words))
            rig.step()
            return rig.endpoint.requests.last().body
        }
        fun share(on: Boolean) {
            rig.runtime.onSettingsIntent(SettingsIntent.SetSharing(PrivateData.NOW_PLAYING, on))
            rig.step()
        }
        request("tell me about owls")
        val shared = request("and who sings this")
        assertTrue("owls" in shared && "completes_request" !in shared)
        assertEquals(
            "a row for each kind that a tool can bring in",
            rig.runtime.session!!.registry.all.flatMap { it.holds }.toSet(), rig.runtime.settings.value.privateData,
        )

        share(on = false)
        val kept = request("and who sings this now")
        assertFalse(kept, "owls" in kept)
        assertTrue("completes_request" in kept)
        assertEquals(setOf(PrivateData.NOW_PLAYING), rig.runtime.settings.value.settings.onPhone)
        share(on = true)
        val again = request("and what else")
        assertTrue("nothing has to go for that", "who sings this now" in again && "completes_request" !in again)
    }

    @Test
    fun webSearchIsThereWithTheKeyThatIsThereAndNobodyInTheCarIsOfferedToOpenAPage() = runTest {
        val service = ScriptedEndpoint()
        val rig = TalkRig(this, temp.root.toPath(), phone = RigPhone(model = service)).ready()
        fun press(intent: SettingsIntent) = rig.runtime.onSettingsIntent(intent).also { rig.step() }
        press(SettingsIntent.Open(SettingsPage.SEARCH))
        press(SettingsIntent.TestSearch(SearchKind.WEB))
        assertTrue("this service can't search, so its key goes nowhere", service.requests.isEmpty())
        rig.host.onTalkIntent(TalkIntent.Send("who won?"))
        rig.step()
        assertTrue("and the model says so", "No web search service is set up" in service.requests.single().body)

        press(SettingsIntent.Connect("https://api.anthropic.com/v1/chat/completions", "claude-haiku-5-5", RIG_KEY))
        press(SettingsIntent.Open(SettingsPage.SEARCH))
        service.requests.clear()
        press(SettingsIntent.TestSearch(SearchKind.WEB))
        assertEquals("https://api.anthropic.com/v1/messages", service.requests.single().url)
        val check = rig.runtime.settings.value.searchCheck!!
        assertEquals("it was tried, and this one didn't search", "Claude answered without searching", check.failure)

        fun request(): String {
            service.requests.clear()
            rig.host.onTalkIntent(TalkIntent.Send("what's new?"))
            rig.step()
            return service.requests.single().body
        }
        val notHere = "can't be opened on the car display"
        assertTrue(request().let { "\"web_search\"" in it && notHere !in it })
        rig.projectRealCar()
        rig.host.openTalk(TalkSurfaceKind.CAR)
        rig.step()
        assertTrue(request().let { "\"web_search\"" in it && notHere in it })
    }

    @Test
    fun typedSendGoesThroughWhateverIsKnownAboutPark() = runTest {
        val rig = TalkRig(this, temp.root.toPath()).ready()
        TimelinePlayer(SyntheticDrives.DRIVE, rig.home.vehicleClock, rig.home.localMonitor).advanceBy(3_000)
        rig.step()
        assertTrue(rig.home.localMonitor.decision.value is DrivingDecision.VerifiedPark)
        // Stale, and nothing has looked since: the published decision still says Park.
        rig.home.vehicleClock.advance(60_000)
        rig.step()
        assertTrue(rig.home.localMonitor.decision.value is DrivingDecision.VerifiedPark)
        rig.host.onTalkIntent(TalkIntent.Send("test"))
        rig.step()
        assertEquals(1, rig.endpoint.requests.size)
        assertNull(rig.runtime.talk.value.notice)
    }

    @Test
    fun automationEditingStillRequiresReviewedApprovalAndNeverInventsPark() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        val rule = AutomationRule(
            id = "park-only", name = "Park only", trigger = Trigger.BecameParked(),
            actions = listOf(openMusic),
        )
        val engine = s.host.engine
        engine.propose(rule)
        val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, engine)
        player.advanceBy(8_000)
        assertTrue(s.home.localMonitor.decision.value is DrivingDecision.Driving)
        fun approve(fingerprint: String) {
            s.host.onAutomationIntent(AutomationIntent.TurnOn(rule.id, fingerprint))
            testScheduler.runCurrent()
        }
        assertEquals("proposed is not approved", false, engine.rule(rule.id)!!.isApproved)
        approve("stale review")
        assertEquals(false, engine.rule(rule.id)!!.isApproved)
        approve(rule.fingerprint)
        assertTrue(engine.rule(rule.id)!!.isApproved)
        player.runTo("stopped-at-light")
        player.advanceBy(2_000)
        assertTrue(s.home.localMonitor.decision.value.restricted)
        assertTrue(player.outcomes.isEmpty())
        assertNull(engine.explain(rule.id)!!.lastRun)

        // A change of it in the editor is that rule and no copy, and what was approved holds until it is saved.
        val units = Units(UnitSystem.METRIC, Locale.ROOT)
        val editor = AutomationEditor(engine, SignalRegistry.standard(), ScreenEditorActionExecutor(CapabilityCheck.ANY) { error("nothing runs here") }) { units }
        val open = editor.edit(rule.id)!!.let { editor.change(it, it.draft.copy(name = "At seven", trigger = Trigger.TimeOfDay(420))) }
        assertEquals(rule.fingerprint, engine.rules().single().approval?.fingerprint)
        editor.save(open, open.preview!!.fingerprint)
        assertEquals(listOf(rule.id to "At seven"), engine.rules().map { it.id to it.name })
        assertTrue("whoever saves it wants it", engine.rules().single().isActive)

        engine.pause(rule.id)
        fun rename() = editor.edit(rule.id)!!.let { editor.change(it, it.draft.copy(name = "Morning")) }
        val paused = rename()
        assertEquals(PageChange.Done, editor.save(paused, paused.preview!!.fingerprint).change)
        assertTrue(engine.rules().single().paused)
        val stale = rename().let { editor.change(it, it.draft.copy(name = "Earlier")) }
        engine.edit(rule.id, RuleEdit(trigger = Trigger.TimeOfDay(510)))
        assertTrue(editor.save(stale, stale.preview!!.fingerprint).change is PageChange.Refused)
        assertEquals(Trigger.TimeOfDay(510), engine.rule(rule.id)!!.trigger)
        engine.delete(rule.id)
        val gone = editor.refreshed(stale)
        assertFalse(gone.ready)
        assertTrue(editor.save(gone, gone.preview!!.fingerprint).change is PageChange.Refused)
        assertTrue(engine.rules().isEmpty())
    }

    @Test
    fun aRouteNeedsTheSavedDestinationEvenAfterSomeoneReusesItsName() = runTest {
        val places = mutableMapOf("original" to "Lake")
        val s = Setup(this, temp.root.toPath(), ports = object : AutomationPorts by NoAutomationPorts {
            override fun savedPlaceId(label: String) = places.entries.singleOrNull { it.value == label }?.key
            override fun savedPlaceName(id: String) = places[id]
            override fun canNavigate() = true
        })
        val engine = s.host.engine
        val byName = ActionSpec("navigate", mapOf("place" to "Lake"))
        val rule = AutomationRule("lake", "Trip", Trigger.CarConnected, actions = listOf(byName))
        assertTrue("old labels need a fresh choice", engine.preview(rule).problems.isNotEmpty())
        val chosen = rule.copy(actions = listOf(engine.bind(byName)))
        engine.propose(chosen)
        assertTrue(engine.approve(rule.id, chosen.fingerprint) is RuleChange.Changed)
        engine.pause(rule.id)
        places["original"] = "Cove"
        assertTrue("a rename follows the saved place", "Cove" in engine.preview(rule.id)!!.actions.single())
        places.remove("original")
        places["different"] = "Lake"
        assertTrue(engine.resume(rule.id) is RuleChange.Invalid)
        assertTrue(engine.rule(rule.id)!!.paused)
    }

    @Test
    fun anApprovedParkOnlyActionIsHeldBackWhileDriving() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        val engine = s.host.engine
        val rule = AutomationRule(
            id = "on-drive", name = "Park-only action", trigger = Trigger.SignalCrossed("speed", Trigger.Direction.ABOVE, 10.0),
            conditions = listOf(Condition.While(CarState.PARKED)),
            actions = listOf(openMusic),
        )
        engine.propose(rule)
        engine.approve(rule.id, rule.fingerprint)
        TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, engine).advanceBy(8_000)
        val last = checkNotNull(engine.explain(rule.id)?.lastRun)
        assertEquals(RunStatus.HELD_BACK, last.status)
        assertEquals(HoldReason.POLICY_RESTRICTED, last.holdReason)
    }

    @Test
    fun anApprovedAutomationEditsThroughTheOneEditorOnALiveReplayedDrive() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        s.home.appWindowsOn = true

        val rule = AutomationRule(
            id = "on-park",
            name = "Music when I park",
            trigger = Trigger.BecameParked(),
            actions = listOf(openMusic),
        )
        s.host.engine.propose(rule)
        s.host.refreshAutomations()
        runCurrent()
        val preview = s.host.automations.value.rules.single().preview
        s.host.onAutomationIntent(AutomationIntent.TurnOn("on-park", preview.fingerprint))
        runCurrent()
        assertEquals(
            dev.quantumbagel.autobahn.vehicle.automation.ApprovalState.APPROVED,
            s.host.automations.value.rules.single().state,
        )

        // The bundled drive, replayed into the live monitor and engine: driving, a light, then verified Park.
        val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, s.host.engine)
        s.editorScope.launch { player.runTo("parked-again"); player.advanceBy(2_000) }
        runCurrent()

        assertTrue(s.home.state.hasMusic)
        val runs = player.outcomes
        assertEquals(1, runs.size)
        assertEquals(
            "without Android nothing draws the app, and the run says so",
            RunStatus.EXECUTED_REDUCED,
            (runs.single() as dev.quantumbagel.autobahn.vehicle.automation.RunOutcome.Finished).record.status
        )
        assertEquals(emptyList<String>(), s.platform.created)
    }

    /** Until 31 December 2026 a rule could switch to a saved layout. One that was kept is still listed, and changes nothing. */
    @Test
    fun aRuleThatSwitchedALayoutDoesNothingAndSaysSo() = runTest {
        val old = AutomationRule(
            id = "old", name = "Weekend when I park", trigger = Trigger.BecameParked(),
            actions = listOf(ActionSpec("switch_screen", mapOf("name" to "Weekend"))),
        )
        RuleFile(temp.root.toPath().resolve("automations/rules.json")).save(listOf(old.approvedAs("user", 0)))
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        val before = s.home.state.document
        val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, s.host.engine)
        s.editorScope.launch { player.runTo("parked-again"); player.advanceBy(2_000) }
        runCurrent()
        assertEquals(RunStatus.FAILED, s.host.engine.explain("old")!!.lastRun!!.status)
        assertEquals(before, s.home.state.document)
        s.host.refreshAutomations()
        runCurrent()
        assertTrue(s.host.automations.value.rules.single().preview.problems.isNotEmpty())
    }

    /** A car's own layout opens a moment after it connects, and is put away a moment after it is gone. */
    @Test
    fun aRuleAboutTheCarComingOrGoingFindsTheRightDisplay() = runTest {
        val s = Setup(this, temp.root.toPath(), tickMs = 250)
        s.home.controller.start()
        s.host.start()
        s.home.appWindowsOn = true
        runCurrent()
        for ((id, trigger) in listOf("come" to Trigger.CarConnected, "go" to Trigger.CarDisconnected)) {
            val rule = AutomationRule(id = id, name = id, trigger = trigger, actions = listOf(openMusic))
            s.host.engine.propose(rule)
            s.host.engine.approve(rule.id, rule.fingerprint)
        }
        fun after(millis: Long) {
            s.home.vehicleClock.advance(millis)
            testScheduler.advanceTimeBy(millis)
            runCurrent()
        }
        after(1_000)

        s.car.value = CarStatus(CarLinkPhase.CONNECTED, opening = true)
        s.home.localMonitor.onLink(LinkEvent.LinkUp("car-1"))
        after(1_000)
        assertFalse("it waits for the car's display", s.home.state.hasMusic)
        s.home.connectCar()
        runCurrent()
        s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR)
        after(1_000)
        assertTrue(s.home.onCar.hasMusic)
        assertFalse(s.home.state.hasMusic)
        val left = s.home.onCar.document

        s.home.localMonitor.onLink(LinkEvent.LinkDown("car-1"))
        s.home.localMonitor.onLink(LinkEvent.SurfaceReleased("car-1"))
        s.car.value = CarStatus()
        after(1_000)
        assertEquals("the car's windows stay as they were left", left, s.home.controller.carEditor!!.live)
        assertTrue(s.home.state.hasMusic)
    }

    @Test
    fun aCarActionNeverFallsBackToThePhoneOrAReplacementCarWhileWaiting() = runTest {
        for (end in listOf("timeout", "unplug", "replace")) {
            val s = Setup(this, temp.root.toPath().resolve(end), tickMs = 250)
            s.home.controller.start()
            s.host.start()
            s.home.appWindowsOn = true
            runCurrent()
            val rule = AutomationRule("come", "Music", Trigger.CarConnected, actions = listOf(openMusic), once = true)
            s.host.engine.propose(rule)
            s.host.engine.approve(rule.id, rule.fingerprint)
            fun after(ms: Long) {
                s.home.vehicleClock.advance(ms)
                testScheduler.advanceTimeBy(ms)
                runCurrent()
            }
            s.car.value = CarStatus(CarLinkPhase.CONNECTED, opening = true)
            s.home.localMonitor.onLink(LinkEvent.LinkUp("car-1"))
            after(1_000)
            if (end != "timeout") {
                s.home.localMonitor.onLink(LinkEvent.SurfaceReleased("car-1"))
                s.car.value = CarStatus()
                if (end == "replace") {
                    s.home.localMonitor.onLink(LinkEvent.LinkUp("car-2"))
                    s.home.connectCar()
                    s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR)
                }
            }
            after(25_000)
            assertFalse(end, s.home.state.hasMusic)
            if (end == "replace") assertFalse(end, s.home.onCar.hasMusic)
            assertEquals(end, RunStatus.FAILED, s.host.engine.explain(rule.id)!!.lastRun!!.status)
        }
    }

    /** Music comes over a connection of its own, later than the picture, and a player can take a key and stay silent. */
    @Test
    fun musicThatStartsWithTheCarIsToldOnceItSoundsAndUndoPausesIt() = runTest {
        val keys = ArrayList<MediaKey>()
        var sounds = false
        var player = "first"
        var came: (ConnectMusic?) -> Unit = {}
        val s = Setup(this, temp.root.toPath(), tickMs = 250, ports = object : AutomationPorts by NoAutomationPorts {
            override suspend fun music(key: MediaKey, current: () -> Boolean, late: (ConnectMusic?) -> Unit): MediaKeyResult? {
                assertTrue(current())
                keys += key
                came = late
                return null
            }

            override fun playing() = sounds
            override fun playingSession() = player.takeIf { sounds }
            override suspend fun pauseSession(token: Any): Boolean {
                assertEquals(player, token)
                keys += MediaKey.PAUSE
                sounds = false
                return true
            }
        })
        s.home.controller.start()
        s.host.start()
        runCurrent()
        val rule = AutomationRule(id = "come", name = "come", trigger = Trigger.CarConnected, actions = listOf(ActionSpec("play_music"), openMusic))
        s.host.engine.propose(rule)
        s.host.engine.approve(rule.id, rule.fingerprint)
        fun after(millis: Long) {
            s.home.vehicleClock.advance(millis)
            testScheduler.advanceTimeBy(millis)
            runCurrent()
        }
        fun line() = s.home.onCar.ran?.let { it.state to it.press }
        after(1_000)
        s.home.connectCar()
        // The app is there already, so opening it is nothing to tell.
        s.home.appWindowsOn = true
        s.home.send(AppPaneIntent.Mode(true))
        s.home.sendOnCar(ShellIntent.OpenApp(MUSIC, "Music"))
        s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR)
        runCurrent()
        s.home.localMonitor.onLink(LinkEvent.LinkUp("car-1"))
        after(1_000)
        assertEquals(RanState.WAITS to null, line())
        after(20_000)
        assertNull("it doesn't stand there until the car's sound comes", line())

        came(ConnectMusic.SILENT)
        after(200)
        assertEquals(RanState.FAILED to RanPress.AGAIN, line())
        assertEquals(RunStatus.PARTIAL, s.host.engine.explain(rule.id)!!.lastRun!!.status)
        after(12_000)
        assertEquals("covered cards still have their full time", RanState.FAILED to RanPress.AGAIN, line())
        s.host.onRanVisible(s.home.onCar.ran!!.id, true)
        s.host.onRanPress(s.home.onCar.ran!!.id, RanPress.AGAIN)
        after(200)
        assertEquals(RanState.WAITS to null, line())
        sounds = true
        came(null)
        after(200)
        assertEquals(RanState.DONE to RanPress.UNDO, line())
        assertEquals(RunStatus.EXECUTED, s.host.engine.explain(rule.id)!!.lastRun!!.status)
        s.host.onRanPress(s.home.onCar.ran!!.id, RanPress.UNDO)
        after(200)
        assertNull(line())
        assertEquals(listOf(MediaKey.PLAY, MediaKey.PLAY, MediaKey.PAUSE), keys)
        assertNull("the phone is away", s.home.state.ran)

        after(61_000)
        s.home.localMonitor.onLink(LinkEvent.LinkUp("car-2"))
        after(1_000)
        sounds = true
        came(null)
        after(200)
        assertEquals(RanState.DONE to RanPress.UNDO, line())
        player = "someone else"
        s.host.onRanPress(s.home.onCar.ran!!.id, RanPress.UNDO)
        after(200)
        assertTrue("Undo can't pause another player", sounds)
        assertEquals(1, keys.count { it == MediaKey.PAUSE })
    }

    /**
     * A simulated drive in a debug build (design question D6): approved automations are not carried out,
     * unless the developer allows it. The drive is played into the live monitor as the app's SimulatedDrive does (no
     * engine of its own); only the host's ticker could run the rule.
     */
    @Test
    fun aSimulatedDriveRunsNoAutomationUnlessTheDeveloperAllowsIt() = runTest {
        var real = false
        val s = Setup(this, temp.root.toPath(), live = { real }, tickMs = 250)
        s.home.controller.start()
        s.host.start()
        runCurrent()
        s.home.appWindowsOn = true
        val rule = AutomationRule(
            id = "on-park", name = "Music when I park", trigger = Trigger.BecameParked(),
            actions = listOf(openMusic),
        )
        s.host.engine.propose(rule)
        s.host.engine.approve(rule.id, rule.fingerprint)

        suspend fun drive() {
            val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor)
            while (!player.isFinished) {
                player.advanceBy(250)
                // Keep the ticker's virtual time in step with the drive's clock.
                testScheduler.advanceTimeBy(250)
                runCurrent()
            }
        }

        drive()
        assertFalse("nothing carried out on a simulated drive", s.home.state.hasMusic)
        assertTrue(s.host.engine.explain("on-park")!!.lastRun == null)

        real = true
        drive()
        assertTrue("with the developer's switch on, the same drive runs it", s.home.state.hasMusic)
    }

    @Test
    fun ruleFilesRoundTripAndAnUnreadableOneIsKeptAside() {
        val dir = temp.root.toPath()
        val file = RuleFile(dir.resolve("a/rules.json"))
        assertEquals(RuleLoad(emptyList()), file.load())
        val rule = AutomationRule(
            "r",
            "R",
            Trigger.BecameParked(),
            actions = listOf(ActionSpec("switch_screen", mapOf("name" to "X")))
        )
        file.save(listOf(rule))
        assertEquals(listOf(rule), file.load().rules)

        // One of a later version is named, kept by a save, and gone once somebody deletes it.
        val path = dir.resolve("a/rules.json")
        val later = String(java.nio.file.Files.readAllBytes(path)).replace("\"rules\": [", "\"rules\": [ {\"name\": \"Wash\", \"wax\": 1},")
        java.nio.file.Files.write(path, later.toByteArray())
        assertEquals(RuleLoad(listOf(rule)), file.load())
        file.save(emptyList())
        file.load()
        assertEquals(listOf("Wash"), file.unusable.map { it.name })
        file.forget(file.unusable.single(), listOf(rule))
        assertEquals(RuleLoad(listOf(rule)), file.load())
        assertTrue(file.unusable.isEmpty())

        java.nio.file.Files.write(dir.resolve("a/rules.json"), "{ nope".toByteArray())
        val (rules, problem) = file.load()
        assertTrue(rules.isEmpty())
        assertTrue(problem != null)
        assertTrue(java.nio.file.Files.exists(dir.resolve("a/rules.json.unreadable")))
    }

    @Test
    fun anUnreadableRunHistoryIsKeptAsideAndTheAutomationsPageSaysSo() = runTest {
        val dir = temp.root.toPath()
        java.nio.file.Files.createDirectories(dir.resolve("automations"))
        java.nio.file.Files.write(dir.resolve("automations/ledger.json"), "{\"schemaVersion\":1,\"rec".toByteArray())
        val s = Setup(this, dir)
        s.home.controller.start()
        s.host.start()
        runCurrent()
        s.host.refreshAutomations()
        runCurrent()
        val problem = checkNotNull(s.host.automations.value.runHistory) { "the page says nothing" }
        assertEquals("ledger.json.unreadable", problem.keptAs)
        assertEquals(
            "{\"schemaVersion\":1,\"rec",
            String(java.nio.file.Files.readAllBytes(dir.resolve("automations/ledger.json.unreadable"))),
        )
    }

    @Test
    fun theCarMicrophoneIsUsedOnlyWhileARealCarIsProjecting() = runTest {
        val s = Setup(this, temp.root.toPath())
        assertEquals(TalkMicrophone.PHONE, s.host.microphone())
        s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR, "bench", simulated = true)
        assertEquals("the bench has no car microphone", TalkMicrophone.PHONE, s.host.microphone())
    }

    /** They were found without anybody asking for it and are in no list, so this is how a person is rid of them. */
    @Test
    fun forgetEverythingAlsoForgetsTheWaysThroughApps() = runTest {
        val rig = TalkRig(this, temp.root.toPath()).ready()
        WayBook(rig.ways).learn("play Skylark season 2 episode 2 in Tunes", "com.example.tunes", "Tunes", 0, listOf("play Skylark season 2 episode 2"), "plays")
        assertEquals(1, rig.ways.load().size)
        rig.runtime.onSettingsIntent(SettingsIntent.ForgetAllMemory)
        rig.step()
        assertEquals("also in the file", emptyList<Any>(), rig.ways.load())
    }

    private companion object {
        const val MUSIC = "com.example.music"
    }
}
