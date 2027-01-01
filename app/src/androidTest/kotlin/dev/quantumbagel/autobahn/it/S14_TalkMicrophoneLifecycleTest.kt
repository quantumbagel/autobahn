// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.graphics.Bitmap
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
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.render.EdgePlace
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
 * Talk listens from the edge, where its place is filled while the microphone is open. Its page comes out only when there is
 * something to read, or when it is pulled out; the page says "Listening" in words.
 *
 * - t1: pulling Talk out of the edge starts it; releasing the finger must not also press Talk, which would stop listening.
 *   Close releases capture.
 * - t2: an accessibility click on Talk, then system Back while listening: Talk closes and capture is released.
 * - t3: activity recreation (a configuration change) while listening with the page out: capture is released, Talk stays open
 *   with its indicator showing "off", and nothing restarts listening.
 * - t4: the bench car's Back key while Talk listens on the car: Talk closes there and capture is released.
 * - t5: pulling the page out while Talk listens goes on with the same capture until Close.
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
        override fun speak(text: String, voice: String?, onHeard: (Int) -> Unit, onDone: () -> Unit) = onDone()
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
        settings(
            SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY),
            SettingsIntent.SetEndpoint(EndpointField.PROVIDER, ""),
            SettingsIntent.SetModel(""),
            SettingsIntent.SetEnabled(false),
        )
        Device.await("assistant off") { !assistant.runtime.isLive }
        AssistantPlatformSeam.phoneAudio = null
    }

    private val listening get() = Device.string(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_mic_listening)

    /** Talk's place on the edge is filled, which is how an open microphone is seen whether or not its page is out. */
    private fun edgeListens(activity: Activity): Boolean {
        val place = Device.edgeRect(activity, EdgePlace.TALK)
        val shot = Device.ui.takeScreenshot()!!.copy(Bitmap.Config.ARGB_8888, false)
        // Just inside the filled square, beside the glyph, against a corner of the place that is never filled.
        val side = (minOf(place.width(), place.height()) - Device.dp(16f)) / 2 - Device.dp(4f)
        val inside = shot.getPixel((place.exactCenterX() + side).toInt(), place.centerY())
        return inside != shot.getPixel(place.left + 2, place.top + 2)
    }

    /** Pulls Talk's page out of the edge. The finger is still down while [whileDown] runs. */
    private fun pullOut(activity: Activity, whileDown: () -> Unit) {
        val place = Device.edgeRect(activity, EdgePlace.TALK)
        val far = Device.dp(120f)
        val (dx, dy) = when (Device.solved().rail.dock) {
            DockPosition.START -> far to 0f
            DockPosition.END -> -far to 0f
            DockPosition.BOTTOM -> 0f to -far
        }
        Device.holdDrag(place.exactCenterX(), place.exactCenterY()) { moveTo ->
            moveTo(place.exactCenterX() + dx, place.exactCenterY() + dy)
            whileDown()
        }
    }

    /** Listening on the phone: by pulling Talk's page out ([pull]), or else by a click on Talk, which leaves the page in. */
    private fun listenOnThePhone(activity: Activity, pull: Boolean = false) {
        Device.await("Home ready with a document") { Device.home.ready && Device.home.document != null }
        Device.awaitDashboard()
        Device.awaitNode(Device.string(R.string.edge_talk))
        assertFalse("the edge shows an open microphone before Talk", edgeListens(activity))
        val starts = recognizer.starts.get()
        fun awaitCapture() {
            Device.await("Talk open on the phone without a sheet") {
                assistant.openOn.value == TalkSurfaceKind.PHONE && Device.home.sheet == null
            }
            Device.await("the recognizer started") { recognizer.starts.get() == starts + 1 && recognizer.open }
            Device.onMain { recognizer.listener!!.onReady() }
            Device.await("listening") { talk.mic == MicState.LISTENING }
            Device.await("the edge shows the open microphone") { edgeListens(activity) }
        }
        if (pull) {
            // Let the edge recompose to Listening before ACTION_UP. Release must not press Talk again.
            pullOut(activity) {
                awaitCapture()
                Device.awaitNode(listening)
            }
            assertEquals(TalkSurfaceKind.PHONE, assistant.openOn.value)
            assertNull("release opened a sheet", Device.home.sheet)
            assertEquals(MicState.LISTENING, talk.mic)
            assertEquals(starts + 1, recognizer.starts.get())
            assertTrue("release stopped capture", recognizer.open)
            Device.awaitNode(listening)
        } else {
            Device.clickOnEdge(R.string.edge_talk)
            awaitCapture()
        }
        observe(name, "listening, texts", Device.texts())
    }

    private fun assertReleased(how: String, talkOpen: TalkSurfaceKind?, activity: Activity) {
        Device.await("$how: capture released") { !recognizer.open && assistant.runtime.audioClosed }
        Device.await("$how: indicator off") { talk.mic == MicState.OFF }
        assertEquals("$how: Talk open on", talkOpen, assistant.openOn.value)
        // Nothing reopens it by itself.
        val starts = recognizer.starts.get()
        SystemClock.sleep(2_000)
        assertEquals("$how: listening restarted by itself", starts, recognizer.starts.get())
        assertFalse("$how: microphone open", recognizer.open)
        val shown = Device.node(listening)
        if (shown != null) observe(name, "$how: '$listening' still listed at $shown; texts", Device.texts())
        assertNull("$how: the indicator still says listening", shown)
        assertFalse("$how: the edge still shows an open microphone", edgeListens(activity))
        observe(
            name,
            "$how: mic / open on / recognizer starts, cancels",
            "${talk.mic} / ${assistant.openOn.value} / ${recognizer.starts} ${recognizer.cancels}"
        )
    }

    @Test
    fun t1_aPressBesideThePageReleasesTheMicrophone() = Device.launch().use { scenario ->
        val activity = Device.activity(scenario)
        listenOnThePhone(activity, pull = true)
        // Talk has no Close of its own. A press on the windows around its page closes it.
        Device.tapNode(Device.string(R.string.panel_outside))
        assertReleased("a press beside the page", talkOpen = null, activity)
        assertTrue("the recognizer was cancelled", recognizer.cancels.get() >= 1)
    }

    @Test
    fun t2_systemBackReleasesTheMicrophone() = Device.launch().use { scenario ->
        val activity = Device.activity(scenario)
        listenOnThePhone(activity)
        Device.ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        assertReleased("system Back", talkOpen = null, activity)
        Device.awaitDashboard()
        assertNull("Back must not open a sheet", Device.home.sheet)
    }

    @Test
    fun t3_recreationWhileListeningReleasesCaptureKeepsTalkOpenAndRestartsNothing() = Device.launch().use { scenario ->
        val before = Device.activity(scenario)
        listenOnThePhone(before, pull = true)
        scenario.recreate()
        Device.instrumentation.waitForIdleSync()
        val after = Device.activity(scenario)
        assertTrue("the activity was recreated", before !== after)
        assertReleased("recreation", talkOpen = TalkSurfaceKind.PHONE, after)
        observe(name, "after recreation, texts", Device.texts())
        assertEquals("one capture in all", 1, recognizer.starts.get())
    }

    @Test
    fun t5_pullingThePageOutKeepsTheSameCaptureUntilClose() = Device.launch().use { scenario ->
        val activity = Device.activity(scenario)
        listenOnThePhone(activity)
        val starts = recognizer.starts.get()
        val cancels = recognizer.cancels.get()
        // Who never asked anything gets the page with the examples at once. Pulled at, it stays out.
        pullOut(activity) { Device.awaitNode(listening) }
        Device.awaitNode(listening)
        assertTrue(recognizer.open)
        assertEquals(starts, recognizer.starts.get())
        assertEquals(cancels, recognizer.cancels.get())
        Device.tapNode(Device.string(R.string.panel_outside))
        assertReleased("a press beside the page after pulling it out", talkOpen = null, activity)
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
        // A voice key before this opens no microphone, because nobody could see that it's on. It isn't kept for later.
        Device.await("the car can show Talk", 30_000) { assistant.isOnScreen(TalkSurfaceKind.CAR) }
        // The bench is simulated, so Talk on the car uses the phone's (here: the recording) microphone.
        runBlocking { sim.key(KeyCode.SEARCH) }
        Device.await("voice key opens Talk on the car") { assistant.openOn.value == TalkSurfaceKind.CAR }
        Device.await("the recognizer started") { recognizer.starts.get() == 1 && recognizer.open }
        Device.onMain { recognizer.listener!!.onReady() }
        Device.await("listening on the car") { talk.mic == MicState.LISTENING }
        runBlocking { sim.key(KeyCode.BACK) }
        assertReleased("car Back", talkOpen = null, Device.activity(scenario))
        scenario.close()
    }
}
