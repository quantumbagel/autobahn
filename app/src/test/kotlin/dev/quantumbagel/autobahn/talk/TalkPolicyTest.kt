// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.DrivingVerdict
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.car.service.CarAudioFormats
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkPolicyTest {
    @Test
    fun onlyALostCarLinkMutesTheMicrophoneVoiceStaysUsableWhileDriving() {
        assertTrue(TalkPolicy.micMuted(DrivingDecision.Unknown(UnknownCause.LINK_LOST)))
        assertFalse(TalkPolicy.micMuted(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)))
        assertFalse(TalkPolicy.micMuted(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA)))
        assertFalse(TalkPolicy.micMuted(DrivingDecision.OffTrip))
    }

    @Test
    fun ownTilesAreReportedAtOnceAndTheEditorDecidesTheOutcome() = runTest {
        val editor = ScreenEditor(
            InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 0L }),
            // A test's own allow-all check: there is none in any main source set.
            TileRegistry.builtIn(), Clock { 0L }, { DisplayProfiles.TABLET }, DrivingCheck { DrivingVerdict.Allowed },
        )
        val r = editor.submit(
            EditRequest(
                "r1",
                EditSource.VOICE,
                editor.live.revision,
                EditOp.ReplaceContent(PaneId("p1"), PaneContent.Tile("counter"))
            )
        )
        r as EditResult.Committed
        val outcome = TileOutcomeWatcher(timeoutMillis = 1).await(editor, "r1", r.affectedPanes)
        assertEquals(EditOutcome.AllAppeared("r1", setOf(PaneId("p1"))), outcome)
    }

    private class FakeCarAudio(override val formats: CarAudioFormats) : CarAudioLink {
        val played = ArrayList<Pair<AudioConfig, List<ByteArray>>>()
        var playable: (AudioConfig) -> Boolean = { true }
        override fun microphone(): Flow<ByteArray> = emptyFlow()
        override fun canPlay(source: AudioConfig) = playable(source)
        override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig) {
            played += source to pcm.toList()
        }
    }

    @Test
    fun theCarMicrophoneFormatIsTheOneTheCarStatedNotAnAssumption() {
        val link = FakeCarAudio(CarAudioFormats(microphone = AudioConfig(48_000, 16, 2)))
        val seam = CarAudioBridge(link, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).seam()
        assertEquals(PcmFormat(sampleRate = 48_000, channels = 2, bitsPerSample = 16), seam!!.microphoneFormat)
    }

    @Test
    fun aCarWithoutAMicrophoneGivesNoSeamSoThePhoneMicrophoneIsUsed() {
        val link = FakeCarAudio(CarAudioFormats(microphone = null))
        assertNull(CarAudioBridge(link, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).seam())
    }

    @Test
    fun repliesGoToCarsConvertingPlayReplyWithTheirSourceFormatOrNotAtAll() = runTest {
        val link = FakeCarAudio(CarAudioFormats(microphone = AudioConfig(16_000, 16, 1)))
        val seam = CarAudioBridge(link, backgroundScope).seam()!!

        // A 22.05 kHz reply is handed over with its own format; :car converts it.
        seam.replies.begin(PcmFormat(22_050, 1, 16))
        seam.replies.write(byteArrayOf(1, 2))
        seam.replies.write(byteArrayOf(3))
        seam.replies.end()
        runCurrent()
        val (format, chunks) = link.played.single()
        assertEquals(AudioConfig(22_050, 16, 1), format)
        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3)), chunks.map { it.toList() })

        // One :car says it cannot convert is not sent at all.
        link.playable = { false }
        seam.replies.begin(PcmFormat(8_000, 1, 8))
        seam.replies.write(byteArrayOf(9))
        seam.replies.end()
        runCurrent()
        assertEquals(1, link.played.size)
    }
}
