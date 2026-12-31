// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.ui.ConfirmationUi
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
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry
import dev.quantumbagel.autobahn.assistant.android.ports.PackageSource
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.provider.SecretStorage
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SearchMode
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessState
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
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.HoldReason
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RunOutcome
import dev.quantumbagel.autobahn.vehicle.automation.RunStatus
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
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

        /** Starts of the app that tried to remove old keys. The first one fails. */
        val removals = ArrayList<String>()

        override fun settings(): KeyValueStore = kv
        override fun vault(field: CredentialField) = CredentialVault(sealed.getOrPut(field.name.lowercase()) { MemorySecrets() }, PlainCipher())
        override fun removeOldKey(name: String): Boolean {
            removals += name
            if (removals.count { it == name } < 2) return false
            sealed.remove(name)
            return true
        }

        override fun preferences(): PreferenceStore = InMemoryPreferenceStore()
        override fun access(): SpecialAccessControls = object : SpecialAccessControls {
            override fun mediaAccess() = SpecialAccessState()
            override fun setMediaAccessComponent(on: Boolean) {
                created += "media-access:$on"
            }

            override fun assistedControl() = SpecialAccessState()
            override fun setAssistedControlComponent(on: Boolean) {
                created += "assisted:$on"
            }

            override fun restrictedSettingsLikely() = false
        }

        override fun screens(): SystemScreens = object : SystemScreens {
            override fun notificationAccess() = Unit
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

    private class Setup(
        scope: TestScope,
        dir: java.nio.file.Path,
        live: () -> Boolean = { true },
        tickMs: Long = 60_000,
        val platform: CountingPlatform = CountingPlatform(scope.backgroundScope),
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
        assertFalse("set up and off, it is gone from there", s.host.offered.value)
    }

    @Test
    fun whoeverUsedAVoiceServiceGetsAndroidSpeechIsToldOnceAndOnlyItsKeyGoes() = runTest {
        for (used in listOf("live.enabled" to "true", "duplex.provider" to "REALTIME", null)) {
            val platform = CountingPlatform(backgroundScope)
            // Every settings file has these. A key could be saved without using it.
            platform.kv.put("live.enabled", "false")
            platform.kv.put("live.model", "voice-x")
            platform.kv.put("duplex.provider", "OFF")
            used?.let { (key, value) -> platform.kv.put(key, value) }
            // The same key for both, as Google lets people have it.
            platform.vault(CredentialField.PROVIDER_KEY).set(RIG_KEY)
            platform.sealed["gemini_live_key"] = MemorySecrets().also { CredentialVault(it, PlainCipher()).set(RIG_KEY) }
            for (start in 1..3) {
                val s = Setup(this, temp.newFolder().toPath(), platform = platform)
                s.home.controller.start()
                s.host.start()
                runCurrent()
                val now = s.host.runtime.settings.value
                assertEquals("$used, start $start", used != null && start < 3, now.settings.voiceServiceGone)
                assertEquals("$used, start $start", start == 1, now.oldKeysLeft)
                assertTrue(now.credentials[CredentialField.PROVIDER_KEY] is VaultState.Configured)
                assertEquals(emptyList<String>(), platform.created)
                if (start == 2) s.host.runtime.onSettingsIntent(SettingsIntent.VoiceServiceGoneRead)
                runCurrent()
            }
            assertEquals("asked for again only until it worked", 2, platform.removals.count { it == "gemini_live_key" })
            assertEquals(2, platform.removals.count { it == "duplex_key" })
            assertNull(platform.sealed["gemini_live_key"])
            assertEquals(emptyList<String>(), platform.kv.keys().filter { it.startsWith("live") || it.startsWith("duplex") })
        }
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
        assertEquals(mapOf("display" to "car"), s.deps.automation!!.actionPlace)

        // It stays the car's after Talk was closed there, until the phone asks or the car is gone.
        s.host.closeTalk()
        assertTrue(s.deps.editor() === s.home.controller.carEditor)
        s.home.disconnectCar()
        s.host.onCarGone()
        runCurrent()
        assertTrue(s.deps.editor() === s.home.controller.editor)
        assertEquals(mapOf("display" to "phone"), s.deps.automation!!.actionPlace)
    }

    /** A tunnel, with the phone locked in a pocket: neither the model nor the app's window can be waited for. */
    @Test
    fun openingAnAppOnTheCarAnswersAtOnceWithoutANetworkAndBehindTheLock() = runTest {
        val music = PackageEntry("com.example.music", "Music", launchable = true, mediaBrowserService = false)
        val rig = TalkRig(this, temp.root.toPath(), phone = RigPhone(packages = listOf(music), displayOf = { _, _ -> null })).ready()
        rig.home.appWindowsOn = true
        rig.home.connectCar(first = listOf("com.example.other"))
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
        val rig = TalkRig(this, temp.root.toPath()).ready()
        rig.home.connectCar()
        rig.projectRealCar()
        rig.host.openTalk(TalkSurfaceKind.CAR)
        rig.home.phoneLocked = true
        // The commonest words need no network either.
        rig.offline = true
        fun send(words: String): ConfirmationUi? {
            rig.host.onTalkIntent(TalkIntent.Send(words))
            rig.step()
            return rig.runtime.talk.value.confirmation
        }
        fun reply(): ConfirmationUi {
            rig.people.wrote("Signal", "Anna", "Where are you?")
            send("read my messages")
            return send("reply that I'm late")!!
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
        val music = PackageEntry("com.example.music", "Music", launchable = true, mediaBrowserService = false)
        val rig = TalkRig(this, temp.root.toPath(), phone = RigPhone(packages = listOf(music))).ready()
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
            val old = "Old tunes ${++names}"
            rig.runtime.session!!.workflows.add(Workflow(old, listOf(WorkflowStep(WorkflowOp.PLACE, "app:${music.packageName}"))))
            val asks = listOf("Remember app Music as New tunes $names", "Forget workflow $old").map { words ->
                asked(words).also { rig.host.onTalkIntent(TalkIntent.Stop); rig.step() }
            }
            return asks[0] to asks[1]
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
    fun webSearchIsOneButtonWithTheKeyThatIsThereAndNobodyInTheCarIsOfferedToOpenAPage() = runTest {
        val service = ScriptedEndpoint()
        val rig = TalkRig(this, temp.root.toPath(), phone = RigPhone(model = service)).ready()
        fun press(intent: SettingsIntent) = rig.runtime.onSettingsIntent(intent).also { rig.step() }
        press(SettingsIntent.Open(SettingsPage.SEARCH))
        press(SettingsIntent.UseWebSearch(SearchMode.SERVICE))
        assertTrue("this service can't search, so its key goes nowhere", service.requests.isEmpty() && rig.runtime.settings.value.searchCheck == null)

        press(SettingsIntent.Connect("https://api.anthropic.com/v1/chat/completions", "claude-haiku-5-5", RIG_KEY))
        press(SettingsIntent.Open(SettingsPage.SEARCH))
        service.requests.clear()
        press(SettingsIntent.UseWebSearch(SearchMode.SERVICE))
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
        s.home.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val rule = AutomationRule(
            id = "park-only", name = "Park only", trigger = Trigger.BecameParked(),
            actions = listOf(ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Weekend"))),
        )
        val engine = s.host.engine
        engine.propose(rule)
        val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, engine)
        player.advanceBy(8_000)
        assertTrue(s.home.localMonitor.decision.value is DrivingDecision.Driving)
        fun approve(fingerprint: String) {
            s.host.onAutomationIntent(AutomationIntent.Approve(rule.id, fingerprint))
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
        val editor = AutomationEditor(engine, SignalRegistry.standard(), ScreenEditorActionExecutor { error("nothing runs here") }) { units }
        val open = editor.edit(rule.id)!!.let { editor.change(it, it.draft.copy(name = "At seven", trigger = Trigger.TimeOfDay(420))) }
        assertEquals(rule.fingerprint, engine.rules().single().approval?.fingerprint)
        editor.save(open, open.preview!!.fingerprint, turnOn = false)
        assertEquals(listOf(rule.id to "At seven"), engine.rules().map { it.id to it.name })
        assertFalse("saved and not approved, it is off", engine.rules().single().isActive)
    }

    @Test
    fun anApprovedParkOnlyActionIsHeldBackWhileDrivingAlthoughInteractionIsAllowed() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        s.home.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val engine = s.host.engine
        val rule = AutomationRule(
            id = "on-drive", name = "Park-only action", trigger = Trigger.StartedDriving(),
            actions = listOf(ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Weekend"))),
        )
        engine.propose(rule)
        engine.approve(rule.id, rule.fingerprint)
        TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, engine).advanceBy(8_000)
        val last = checkNotNull(engine.explain(rule.id)?.lastRun)
        assertEquals(RunStatus.HELD_BACK, last.status)
        assertEquals(HoldReason.POLICY_RESTRICTED, last.holdReason)
        assertTrue(s.home.interactions.allowed())
    }

    @Test
    fun anApprovedAutomationEditsThroughTheOneEditorOnALiveReplayedDrive() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        // A saved screen to switch to, and a different one active.
        s.home.send(
            EditIntent.SaveAs("Weekend"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty),
            EditIntent.SaveAs("Work")
        )
        runCurrent()
        val weekend = s.home.state.namedScreens
        assertEquals(listOf("Weekend", "Work"), weekend)

        val rule = AutomationRule(
            id = "on-park",
            name = "Weekend screen when I park",
            trigger = Trigger.BecameParked(),
            actions = listOf(ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Weekend"))),
            limits = Limits(cooldownMs = 0),
        )
        s.host.engine.propose(rule)
        s.host.refreshAutomations()
        runCurrent()
        val preview = s.host.automations.value.rules.single().preview
        s.host.onAutomationIntent(AutomationIntent.Approve("on-park", preview.fingerprint))
        runCurrent()
        assertEquals(
            dev.quantumbagel.autobahn.vehicle.automation.ApprovalState.APPROVED,
            s.host.automations.value.rules.single().state,
        )

        // The bundled drive, replayed into the live monitor and engine: driving, a light, then verified Park.
        val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, s.host.engine)
        s.editorScope.launch { player.runTo("parked-again"); player.advanceBy(2_000) }
        runCurrent()

        assertEquals("Weekend", s.home.state.document!!.activeScreen)
        val runs = player.outcomes
        assertEquals(1, runs.size)
        assertEquals(
            RunStatus.EXECUTED,
            (runs.single() as dev.quantumbagel.autobahn.vehicle.automation.RunOutcome.Finished).record.status
        )

        // The dry run against a bundled drive executes nothing and reports one would-be run.
        s.host.onAutomationIntent(AutomationIntent.DryRun("on-park", SyntheticDrives.DRIVE.name))
        runCurrent()
        val report = s.host.automations.value.dryRun!!
        assertTrue(report, report.contains("It would run once"))
        assertEquals(emptyList<String>(), s.platform.created)
    }

    /** The theme is one for both, and "the layout before" is each display's own: a rule still changes only its display. */
    @Test
    fun aRuleChangesThemeAndLayoutOnTheDisplayItIsForOnly() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.controller.start()
        s.host.start()
        runCurrent()
        val day = s.home.state.document!!.theme.copy(mode = ThemeMode.DAY)
        s.home.send(EditIntent.SetTheme(day), EditIntent.SaveAs("Work"))
        runCurrent()
        s.home.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        s.home.connectCar()
        s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR, "usb")
        runCurrent()
        s.home.sendOnCar(EditIntent.SwitchTo("Work"))
        runCurrent()

        suspend fun run(id: String, vararg actions: ActionSpec): RunStatus {
            val rule = AutomationRule(
                id = id, name = id, trigger = Trigger.StartedDriving(), actions = actions.toList(), limits = Limits(cooldownMs = 0),
            )
            s.host.engine.propose(rule)
            s.host.engine.approve(rule.id, rule.fingerprint)
            val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, s.host.engine)
            s.editorScope.launch { player.advanceBy(8_000) }
            runCurrent()
            s.host.engine.delete(rule.id)
            return (player.outcomes.single() as RunOutcome.Finished).record.status
        }
        fun action(command: String, on: TalkSurfaceKind, vararg p: Pair<String, String>) =
            ActionSpec(command, mapOf(*p) + DisplayActionExecutor.place(on), Allowance.ANY_STATE)

        val status = run(
            "car", action("set_theme", TalkSurfaceKind.CAR, "mode" to "night"), action("previous_screen", TalkSurfaceKind.CAR),
        )
        assertEquals(RunStatus.EXECUTED, status)
        assertEquals(ThemeMode.NIGHT, s.home.onCar.document!!.theme.mode)
        assertEquals("Weekend", s.home.onCar.document!!.activeScreen)
        assertEquals(ThemeMode.DAY, s.home.state.document!!.theme.mode)
        assertEquals("Weekend", s.home.state.document!!.activeScreen)

        run("phone", action("set_theme", TalkSurfaceKind.PHONE, "mode" to "auto"), action("previous_screen", TalkSurfaceKind.PHONE))
        assertEquals(ThemeMode.AUTO, s.home.state.document!!.theme.mode)
        assertEquals("Work", s.home.state.document!!.activeScreen)
        assertEquals(ThemeMode.NIGHT, s.home.onCar.document!!.theme.mode)
        assertEquals("Weekend", s.home.onCar.document!!.activeScreen)
    }

    /** A car's own layout opens a moment after it connects, and is put away a moment after it is gone. */
    @Test
    fun aRuleAboutTheCarComingOrGoingFindsTheRightDisplay() = runTest {
        val s = Setup(this, temp.root.toPath(), tickMs = 250)
        s.home.controller.start()
        s.host.start()
        s.home.send(EditIntent.SaveAs("Drive"), EditIntent.SaveAs("Desk"), EditIntent.SaveAs("Phone"))
        runCurrent()
        for ((id, trigger, name) in listOf(
            Triple("come", Trigger.CarConnected, "Drive"), Triple("go", Trigger.CarDisconnected, "Desk"),
        )) {
            val switch = ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to name), Allowance.ANY_STATE)
            val rule = AutomationRule(id = id, name = id, trigger = trigger, actions = listOf(switch))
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
        assertEquals("it waits for the car's display", "Phone", s.home.state.document!!.activeScreen)
        s.home.connectCar()
        runCurrent()
        s.car.value = CarStatus(CarLinkPhase.CONNECTED, DisplayProfiles.WIDE_CAR)
        after(1_000)
        assertEquals("Drive", s.home.onCar.document!!.activeScreen)
        assertEquals("Phone", s.home.state.document!!.activeScreen)

        s.home.localMonitor.onLink(LinkEvent.LinkDown("car-1"))
        s.home.localMonitor.onLink(LinkEvent.SurfaceReleased("car-1"))
        s.car.value = CarStatus()
        after(1_000)
        assertEquals("the car's layout stays as it was left", "Drive", s.home.controller.carEditor!!.live.activeScreen)
        assertEquals("Desk", s.home.state.document!!.activeScreen)
    }

    @Test
    fun anOpenAppAutomationBringsBackAMinimizedWindowWithoutCallingItPlaced() = runTest {
        val s = Setup(this, temp.root.toPath())
        s.home.appWindowsOn = true
        s.home.controller.start()
        s.host.start()
        runCurrent()
        val music = PaneContent.App("com.example.music", HostingMode.SHORTCUT, "Music")
        s.home.send(EditIntent.ChooseContent(PaneId("p1"), music), EditIntent.MinimizePane(PaneId("p1")))
        runCurrent()
        val before = s.home.state.document!!.layout
        assertEquals(PaneId("p1"), before.minimized)

        val rule = AutomationRule(
            id = "on-park", name = "Music when I park", trigger = Trigger.BecameParked(),
            actions = listOf(
                ActionSpec(
                    ScreenEditorActionExecutor.OPEN_APP,
                    mapOf("package" to music.packageName, "label" to "Music", "mode" to "shortcut"),
                ),
            ),
            limits = Limits(cooldownMs = 0),
        )
        s.host.engine.propose(rule)
        s.host.engine.approve(rule.id, rule.fingerprint)
        val player = TimelinePlayer(SyntheticDrives.DRIVE, s.home.vehicleClock, s.home.localMonitor, s.host.engine)
        s.editorScope.launch { player.runTo("parked-again"); player.advanceBy(2_000) }
        runCurrent()

        assertEquals(before.copy(minimized = null), s.home.controller.editor!!.live.layout)
        s.host.refreshAutomations()
        runCurrent()
        assertEquals("Music is back on your layout as a shortcut.", s.host.automations.value.rules.single().reducedDetail)
    }

    /**
     * A simulated drive in a debug build (design question D6): approved automations are dry-run, not carried out,
     * unless the developer allows it. The drive is played into the live monitor as the app's SimulatedDrive does (no
     * engine of its own); only the host's ticker could run the rule.
     */
    @Test
    fun aSimulatedDriveDryRunsAutomationsUnlessTheDeveloperAllowsRealOnes() = runTest {
        var real = false
        val s = Setup(this, temp.root.toPath(), live = { real }, tickMs = 250)
        s.home.controller.start()
        s.host.start()
        runCurrent()
        s.home.send(
            EditIntent.SaveAs("Weekend"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty),
            EditIntent.SaveAs("Work")
        )
        runCurrent()
        val rule = AutomationRule(
            id = "on-park", name = "Weekend when I park", trigger = Trigger.BecameParked(),
            actions = listOf(ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Weekend"))),
            limits = Limits(cooldownMs = 0),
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
        assertEquals("nothing carried out on a simulated drive", "Work", s.home.state.document!!.activeScreen)
        assertTrue(s.host.engine.explain("on-park")!!.lastRun == null)
        s.host.dryRunForSimulation(SyntheticDrives.DRIVE)
        runCurrent()
        assertTrue(
            "${s.host.simulationDryRun.value}",
            s.host.simulationDryRun.value.single().contains("It would run once")
        )

        real = true
        drive()
        assertEquals(
            "with the developer's switch on, the same drive runs it",
            "Weekend",
            s.home.state.document!!.activeScreen
        )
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

    /** They were found without anybody asking for it, so the person has to see them, and be rid of them, where everything remembered is. */
    @Test
    fun theWaysThroughAppsAreShownUnderMemoryAndForgottenThereOneByOneAndWithTheRest() = runTest {
        val rig = TalkRig(this, temp.root.toPath()).ready()
        fun learn(app: String) = WayBook(rig.ways).learn("play Skylark season 2 episode 2 in $app", "com.example.${app.lowercase()}", app, 0, listOf("play Skylark season 2 episode 2"), "plays")
        learn("Reelhouse")
        learn("Tunes")
        fun shown() = rig.runtime.settings.value.ways.map { it.label to it.sentences }
        fun tell(intent: SettingsIntent) = rig.runtime.onSettingsIntent(intent).also { rig.step() }

        tell(SettingsIntent.Open(SettingsPage.MEMORY))
        val names = listOf("com.example.reelhouse", "com.example.tunes")
        assertEquals("by the package where the app is gone", names.map { it to listOf("Play \u2026 season \u2026 episode \u2026 in $it") }, shown())
        tell(SettingsIntent.ForgetWays(names[0]))
        assertEquals(listOf(names[1]), shown().map { it.first })
        tell(SettingsIntent.ForgetAllMemory)
        assertEquals(emptyList<Any>(), shown())
        assertEquals("and in the file", emptyList<Any>(), rig.ways.load())
    }
}
