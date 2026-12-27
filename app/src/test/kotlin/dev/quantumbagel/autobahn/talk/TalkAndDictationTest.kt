// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ScriptedGemini
import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadPcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.caughtUp
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.banners.BannerSlot
import dev.quantumbagel.autobahn.banners.CarSpeechInput
import dev.quantumbagel.autobahn.banners.Dictation
import dev.quantumbagel.autobahn.banners.Ear
import dev.quantumbagel.autobahn.banners.FakePermission
import dev.quantumbagel.autobahn.banners.FakeSound
import dev.quantumbagel.autobahn.banners.MessageEar
import dev.quantumbagel.autobahn.banners.SpokenMessages
import dev.quantumbagel.autobahn.banners.TalkActivity
import dev.quantumbagel.autobahn.banners.VoiceRig
import dev.quantumbagel.autobahn.banners.VoiceTurn
import dev.quantumbagel.autobahn.banners.talkActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Talk and a dictated reply use one microphone: whichever the person asked for last has it, and the other one has closed
 * it by then. Talk's sounds are off throughout, so nothing but the hand-over itself keeps the two apart.
 */
class TalkAndDictationTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** Gemini Live's recorder, whose release takes [RELEASE_MS] on its own thread. */
    private class Recorder : LivePcm {
        var open = false
        override suspend fun permission() = MicAnswer.GRANTED
        override fun capture(): Flow<ByteArray> = flow {
            open = true
            try {
                emit(ByteArray(640))
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(RELEASE_MS) }
                open = false
            }
        }

        override suspend fun play(pcm24: Flow<ByteArray>) = pcm24.collect {}
        override fun close() = Unit
    }

    /** Both, wired as the app wires them, on the phone or [onCar]. The app's main thread runs what it is given at once. */
    private inner class Both(private val test: TestScope, private val onCar: Boolean, live: Boolean = false) {
        private val surface = if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE
        val recorder = Recorder()
        private val gemini = if (live) ScriptedGemini() else null
        val rig = TalkRig(test, temp.newFolder().toPath(), phone = RigPhone(gemini = gemini, livePcm = { recorder })).ready()
        private val phoneRecognizer = RecordingRecognizer()
        private val carRecognizer = RecordingCarRecognizer(test.backgroundScope)
        private val ear = MessageEar(
            {
                Ear(
                    if (onCar) CarSpeechInput(
                        OwnerThreadPcmRecognizer(carRecognizer, rig.main.poster), { rig.carMic.flow() }, PcmFormat(16_000, 1),
                    ) else OwnerThreadSpeechInput(phoneRecognizer, rig.main.poster),
                )
            },
            FakePermission(), settled = rig.main.poster::caughtUp,
        ) { FakeSound() }
        private val activity = rig.host.openOn.flatMapLatest { open ->
            if (open == null) flowOf(TalkActivity.NONE) else rig.runtime.talk.map { talkActivity(it.mic) }
        }.distinctUntilChanged()
        private val messages: SpokenMessages = SpokenMessages(
            CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler)),
            BannerSlot(test), VoiceTurn(activity) { rig.host.quiet() }, VoiceRig().voice, ear,
        )
        val dictation = messages.dictation()

        val dictating get() = phoneRecognizer.open || carRecognizer.open
        val talking get() = rig.phoneRecognizer.open || rig.carRecognizer.open || recorder.open

        init {
            rig.freeMicrophone = { messages.giveWay() }
            if (onCar) rig.projectRealCar()
            if (live) {
                rig.runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.GEMINI_LIVE_KEY, "rig-voice-0000"))
                rig.runtime.onSettingsIntent(SettingsIntent.SetLiveModel("live-model"))
                rig.runtime.onSettingsIntent(SettingsIntent.SetLiveVoice("Puck"))
                rig.runtime.onSettingsIntent(SettingsIntent.SetGeminiLive(true))
            }
            rig.main.ran = { assertFalse("two open microphones, car: $onCar", dictating && talking) }
            rig.step()
        }

        fun talk() = rig.host.openTalk(surface)

        fun dictate() = dictation.start {}

        fun settle() {
            rig.step()
            if (gemini != null && gemini.connections > 0 && rig.runtime.talk.value.mic == MicState.REQUESTING) gemini.ready()
            repeat(5) {
                test.advanceTimeBy(RELEASE_MS / 2)
                rig.step()
            }
        }

        fun assertOnlyDictation() {
            assertTrue("car: $onCar: the reply is heard", dictating)
            assertFalse("car: $onCar: Talk listens too", talking)
            assertTrue(dictation.state.value.listening)
            assertEquals(MicState.OFF, rig.runtime.talk.value.mic)
        }

        fun assertOnlyTalk() {
            assertTrue("car: $onCar: Talk listens", talking)
            assertFalse("car: $onCar: the reply is heard too", dictating)
            assertEquals("nothing is said to be wrong", Dictation.State(), dictation.state.value)
            assertNull(ear.microphone.value)
        }
    }

    private fun onBoth(live: Boolean = false, check: Both.() -> Unit) = runTest {
        for (onCar in listOf(false, true)) Both(this, onCar, live).check()
    }

    @Test
    fun talkPressedWhileDictatingClosesTheDictationFirst() = onBoth {
        dictate()
        settle()
        assertOnlyDictation()
        talk()
        settle()
        assertOnlyTalk()
    }

    @Test
    fun geminiLivePressedWhileDictatingClosesTheDictationFirst() = onBoth(live = true) {
        dictate()
        settle()
        assertOnlyDictation()
        talk()
        settle()
        assertOnlyTalk()
    }

    @Test
    fun dictatingWhileTalkListensClosesTalkFirst() = onBoth {
        talk()
        settle()
        assertOnlyTalk()
        dictate()
        settle()
        assertOnlyDictation()
    }

    @Test
    fun dictatingWaitsUntilGeminiLivesRecorderIsReleased() = onBoth(live = true) {
        talk()
        settle()
        assertOnlyTalk()
        dictate()
        settle()
        assertOnlyDictation()
    }

    @Test
    fun dictatingBeforeTheAssistantGotToAPressOfTalkStillWins() = onBoth {
        talk()
        dictate()
        settle()
        assertOnlyDictation()
    }

    @Test
    fun dictatingRightAfterTalkWasClosedWaitsUntilItsMicrophoneIs() = onBoth {
        talk()
        settle()
        rig.host.closeTalk()
        dictate()
        settle()
        assertOnlyDictation()
    }

    private companion object {
        const val RELEASE_MS = 40L
    }
}
