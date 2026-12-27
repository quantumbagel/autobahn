// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock

import androidx.test.ext.junit.runners.AndroidJUnit4

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.AssistantPlatformSeam
import dev.quantumbagel.autobahn.assistant.android.audio.AudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.MainPoster
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermission
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.PhoneAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInputListener
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechOutput
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.atomic.AtomicInteger

/**
 * Scenario 14: the Talk microphone's lifecycle in the real app, on the phone and on the bench car. The phone's audio
 * port is the real `PhoneAudioPort` over a recording recognizer, injected through `:assistant-android`'s debug-only
 * `AssistantPlatformSeam` before the assistant is switched on, so nothing needs the RECORD_AUDIO permission, a speech
 * recognizer, a provider or the network: the provider settings are synthetic (`llm.example.test`, a made-up key in the
 * vault) and no turn is ever sent. Every test removes them again.
 *
 * - t1: holding Home starts Talk; releasing the finger must not also tap Home. Close releases capture.
 * - t2: accessible Apps → Talk, then system Back while listening: Talk closes and capture is released.
 * - t3: activity recreation (a configuration change) while listening: capture is released, Talk stays open with its
 *   indicator showing "off", and nothing restarts listening.
 * - t4: the bench car's Back key while Talk listens on the car: Talk closes there and capture is released.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S14_TalkMicrophoneLifecycleTest {
    private val name = "S14"

    /** The platform recognizer's stand-in: open from start until cancel. Called on the main thread by the port. */
    private class RecordingRecognizer : SpeechInput {
        override val mode = RecognitionMode.ON_DEVICE
        val starts = AtomicInteger()
        val cancels = AtomicInteger()

        @Volatile
        var open = false

        @Volatile
        var listener: SpeechInputListener? = null

        override fun start(listener: SpeechInputListener) {
            starts.incrementAndGet()
            open = true
            this.listener = listener
        }

        override fun finish() = Unit

        override fun cancel() {
            cancels.incrementAndGet()
            open = false
        }
    }

    /** No speech engine: replies stay text (none is produced here anyway). */
    private object NoVoice : SpeechOutput {
        override val available = false
        override fun voices() = emptyList<String>()
        override fun speak(text: String, voice: String?, onDone: () -> Unit) = onDone()
        override fun stop() = Unit
        override fun shutdown() = Unit
    }

    private object Focus : AudioFocus {
        override fun request(purpose: FocusPurpose, onLoss: () -> Unit) = true
        override fun abandon() = Unit
    }

    /** Stands in for RECORD_AUDIO, which this test never asks Android for. */
    private object Granted : MicPermission {
        override fun granted() = true
        override fun request(onResult: (Boolean) -> Unit) = onResult(true)
    }

    private val recognizer = RecordingRecognizer()
    private val assistant get() = Device.container.assistant
    private val talk get() = assistant.runtime.talk.value

    private fun settings(vararg intents: SettingsIntent) = intents.forEach { assistant.runtime.onSettingsIntent(it) }

    @Before
    fun injectTheRecordingAudioPortAndSwitchTheAssistantOn() {
        Device.await("Home ready") { Device.home.ready }
        // The port is built when the assistant is switched on: off first, so the next switch-on uses the seam.
        settings(SettingsIntent.SetEnabled(false))
        Device.await("assistant off") { !assistant.runtime.isLive }
        AssistantPlatformSeam.phoneAudio = { poster ->
            PhoneAudioPort(
                OwnerThreadSpeechInput(recognizer, MainPoster()),
                OwnerThreadSpeechOutput(NoVoice, MainPoster()),
                Focus,
                Granted,
                poster,
            )
        }
        settings(
            SettingsIntent.SetEnabled(true),
            SettingsIntent.SetEndpoint(EndpointField.PROVIDER, "https://llm.example.test/v1/chat/completions"),
            SettingsIntent.SetModel("synthetic-model"),
            SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, "synthetic-test-credential-0000"),
        )
        Device.await("assistant on and ready") {
            assistant.runtime.isLive && talk.availability == TalkAvailability.READY
        }
    }

    /** Leaves the assistant as a fresh install has it: off, no endpoint, no model, no key, and the seam cleared. */
    @After
    fun switchTheAssistantOffAndForgetTheSyntheticProvider() {
        Device.developer.bench.stop()
        Device.await("bench released", 15_000) { Device.container.car.state.value.phase == CarLinkPhase.NONE }
        if (assistant.openOn.value != null) assistant.closeTalk()
        if (Device.home.sheetFor(onCar = false) == Sheet.HomeMenu) {
            Device.container.controller.onIntent(ShellIntent.CloseSheet)
        }
        settings(
            SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY),
            SettingsIntent.SetEndpoint(EndpointField.PROVIDER, ""),
            SettingsIntent.SetModel(""),
            SettingsIntent.SetEnabled(false),
        )
        Device.await("assistant off") { !assistant.runtime.isLive }
        AssistantPlatformSeam.phoneAudio = null
    }

    private fun listenOnThePhone(holdHome: Boolean = false) {
        Device.await("Home ready with a document") { Device.home.ready && Device.home.document != null }
        val starts = recognizer.starts.get()
        val listening = Device.string(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_mic_listening)
        fun awaitCapture() {
            Device.await("Talk open on the phone without a sheet") {
                assistant.openOn.value == TalkSurfaceKind.PHONE && Device.home.sheet == null
            }
            Device.await("the recognizer started") { recognizer.starts.get() == starts + 1 && recognizer.open }
            Device.onMain { recognizer.listener!!.onReady() }
            Device.await("listening") { talk.mic == MicState.LISTENING }
            Device.awaitNode(listening)
        }
        if (holdHome) {
            // Let the rail recompose to Listening before ACTION_UP. Release must not trigger Home or toggle Talk.
            Device.holdHome {
                Device.await("Home hold handled before release") {
                    assistant.openOn.value != null || Device.home.sheet != null
                }
                assertNull("holding Home opened a sheet instead of Talk", Device.home.sheet)
                awaitCapture()
            }
            assertEquals(TalkSurfaceKind.PHONE, assistant.openOn.value)
            assertNull("release opened Apps", Device.home.sheet)
            assertEquals(MicState.LISTENING, talk.mic)
            assertEquals(starts + 1, recognizer.starts.get())
            assertTrue("release stopped capture", recognizer.open)
            Device.awaitNode(listening)
        } else {
            Device.openTalkFromApps()
            awaitCapture()
        }
        observe(name, "listening, texts", Device.texts())
    }

    private fun assertReleased(how: String, talkOpen: TalkSurfaceKind?) {
        Device.await("$how: capture released") { !recognizer.open && assistant.runtime.audioClosed }
        Device.await("$how: indicator off") { talk.mic == MicState.OFF }
        assertEquals("$how: Talk open on", talkOpen, assistant.openOn.value)
        // Nothing reopens it by itself.
        val starts = recognizer.starts.get()
        SystemClock.sleep(2_000)
        assertEquals("$how: listening restarted by itself", starts, recognizer.starts.get())
        assertFalse("$how: microphone open", recognizer.open)
        val listening = Device.string(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_mic_listening)
        val shown = Device.node(listening)
        if (shown != null) observe(name, "$how: '$listening' still listed at $shown; texts", Device.texts())
        assertNull("$how: the indicator still says listening", shown)
        observe(
            name,
            "$how: mic / open on / recognizer starts, cancels",
            "${talk.mic} / ${assistant.openOn.value} / ${recognizer.starts} ${recognizer.cancels}"
        )
    }

    @Test
    fun t1_theCloseControlReleasesTheMicrophone() = Device.launch().use {
        listenOnThePhone(holdHome = true)
        Device.tapNode(Device.string(R.string.action_close))
        assertReleased("Close", talkOpen = null)
        assertTrue("the recognizer was cancelled", recognizer.cancels.get() >= 1)
    }

    @Test
    fun t2_systemBackReleasesTheMicrophone() = Device.launch().use {
        listenOnThePhone()
        Device.ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        assertReleased("system Back", talkOpen = null)
        Device.awaitHomeButton()
        assertNull("Back must not reopen Apps", Device.home.sheet)
    }

    @Test
    fun t3_recreationWhileListeningReleasesCaptureKeepsTalkOpenAndRestartsNothing() = Device.launch().use { scenario ->
        listenOnThePhone()
        val before = Device.activity(scenario)
        scenario.recreate()
        Device.instrumentation.waitForIdleSync()
        val after = Device.activity(scenario)
        assertTrue("the activity was recreated", before !== after)
        assertReleased("recreation", talkOpen = TalkSurfaceKind.PHONE)
        // The recreated surface shows Talk again, with the indicator saying the microphone is off.
        Device.awaitNode(Device.string(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_mic_off))
        observe(name, "after recreation, texts", Device.texts())
        assertEquals("one capture in all", 1, recognizer.starts.get())
    }

    @Test
    fun t5_expandingAndMinimizingKeepTheSameCaptureUntilClose() = Device.launch().use {
        listenOnThePhone()
        val listening = Device.string(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_mic_listening)
        val minimize = Device.string(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_collapse_talk)
        val starts = recognizer.starts.get()
        assertNull("Talk opens as a bar", Device.node(minimize))
        Device.tapNode(listening)
        Device.awaitNode(minimize)
        assertTrue(recognizer.open)
        Device.tapNode(minimize)
        Device.await("bar restored") { Device.node(minimize) == null && Device.node(listening) != null }
        assertTrue(recognizer.open)
        assertEquals(starts, recognizer.starts.get())
        Device.tapNode(Device.string(R.string.action_close))
        assertReleased("Close after minimize", talkOpen = null)
    }

    @Test
    fun t4_theCarBackKeyClosesTalkOnTheCarAndReleasesTheMicrophone() {
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        assertTrue("bench starts (no USB car)", Device.developer.bench.connect(HeadUnitProfile.WIDE))
        val bench = Device.developer.bench.active!!
        Device.await("car picture composed and showing", 30_000) {
            Device.container.car.state.value.profile != null && bench.host.state.value.surface.phase == SurfacePhase.SHOWING
        }
        val sim = bench.sim!!
        // The bench is simulated, so Talk on the car uses the phone's (here: the recording) microphone.
        runBlocking { sim.key(KeyCode.SEARCH) }
        Device.await("voice key opens Talk on the car") { assistant.openOn.value == TalkSurfaceKind.CAR }
        Device.await("the recognizer started") { recognizer.starts.get() == 1 && recognizer.open }
        Device.onMain { recognizer.listener!!.onReady() }
        Device.await("listening on the car") { talk.mic == MicState.LISTENING }
        runBlocking { sim.key(KeyCode.BACK) }
        assertReleased("car Back", talkOpen = null)
        scenario.close()
    }
}
