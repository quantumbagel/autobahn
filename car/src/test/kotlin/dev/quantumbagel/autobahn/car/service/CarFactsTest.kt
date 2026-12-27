// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.AudioStreamType
import dev.quantumbagel.autobahn.link.message.CodecType
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.MediaSinkService
import dev.quantumbagel.autobahn.link.message.MediaSourceService
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.VideoConfig
import dev.quantumbagel.autobahn.link.session.VideoFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarFactsTest {
    private val media = AudioConfig(48_000, 16, 2)
    private val guidance = AudioConfig(16_000, 16, 1)
    private val mic = AudioConfig(16_000, 16, 1)

    private fun services(
        identity: HeadUnitIdentity = HeadUnitIdentity(),
        sinks: List<ServiceDescriptor> = listOf(
            ServiceDescriptor(
                2,
                mediaSink = MediaSinkService(CodecType.AUDIO_PCM, AudioStreamType.GUIDANCE, listOf(guidance))
            ),
            ServiceDescriptor(
                3,
                mediaSink = MediaSinkService(CodecType.AUDIO_PCM, AudioStreamType.MEDIA, listOf(media, guidance))
            ),
        ),
        microphone: AudioConfig? = mic,
    ) = ServiceDiscoveryResponse(
        services = buildList {
            add(
                ServiceDescriptor(
                    1,
                    mediaSink = MediaSinkService(
                        CodecType.VIDEO_H264_BP,
                        videoConfigs = listOf(VideoConfig(3)),
                        displayType = 0
                    )
                )
            )
            addAll(sinks)
            if (microphone != null) add(
                ServiceDescriptor(
                    4,
                    mediaSource = MediaSourceService(CodecType.AUDIO_PCM, microphone)
                )
            )
        },
        make = identity.make,
        model = identity.model,
        year = identity.year,
        headUnitMake = identity.headUnitMake,
        headUnitModel = identity.headUnitModel,
        softwareBuild = identity.softwareBuild,
        softwareVersion = identity.softwareVersion,
        displayName = identity.displayName,
    )

    @Test
    fun theMicrophoneAndEveryPlaybackSinkAreReportedWithTheirFormats() {
        val f = CarAudioFormats.of(services())
        assertEquals(mic, f.microphone)
        assertEquals(
            listOf(
                PlaybackSink(AudioStreamType.GUIDANCE, listOf(guidance)),
                PlaybackSink(AudioStreamType.MEDIA, listOf(media, guidance)),
            ),
            f.playback,
        )
        assertEquals("the reply format is the media sink's first format, not the first sink's", media, f.reply)
        assertEquals(48_000, f.reply!!.sampleRate)
        assertEquals(2, f.reply!!.channels)
        assertEquals(16, f.reply!!.bitsPerSample)
    }

    @Test
    fun aCarWithoutAudioStatesNoFormats() {
        val f = CarAudioFormats.of(services(sinks = emptyList(), microphone = null))
        assertNull(f.microphone)
        assertEquals(emptyList<PlaybackSink>(), f.playback)
        assertNull(f.reply)
        assertEquals(CarAudioFormats(), f)
    }

    @Test
    fun aCarWithOnlyANonMediaSinkHasNoReplyFormat() {
        val f = CarAudioFormats.of(
            services(
                sinks = listOf(
                    ServiceDescriptor(
                        2,
                        mediaSink = MediaSinkService(CodecType.AUDIO_PCM, AudioStreamType.SYSTEM, listOf(guidance))
                    )
                )
            ),
        )
        assertEquals(1, f.playback.size)
        assertFalse(f.playback.single().isMedia)
        assertNull(f.reply)
    }

    @Test
    fun theVideoSinkIsNotAPlaybackSink() {
        assertEquals(2, CarAudioFormats.of(services()).playback.size)
    }

    @Test
    fun discoveryFillsTheStateAndANewAttemptClearsIt() {
        val identity = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026")
        val before = ProjectionState()
        assertNull(before.carIdentity)
        assertNull(before.audioFormats)

        val after = before.discovered(services(identity))
        assertEquals(identity, after.carIdentity)
        assertEquals("car:make=acme;model=roadster;year=2026", after.carIdentity!!.carKey())
        assertEquals(mic, after.audioFormats!!.microphone)
        assertEquals(media, after.audioFormats!!.reply)

        val saidNothing = before.discovered(services())
        assertNotNull("a car that said nothing is an empty identity, not a missing one", saidNothing.carIdentity)
        assertTrue(saidNothing.carIdentity!!.isEmpty)

        val next = after.forgettingTheLastCar()
        assertNull(next.carIdentity)
        assertNull(next.audioFormats)
    }

    @Test
    fun onlyACarThatSaysSoHasItsDriverOnTheRight() {
        for ((position, right) in listOf(null to false, 0 to false, 1 to true, 2 to false, 3 to false)) {
            val list = HeadUnitProfile.WIDE.copy(driverPosition = position).services()
            val state = ProjectionState().discovered(ServiceDiscoveryResponse.decode(list.encode()))
            assertEquals("$position", right, state.driverOnRight)
            assertFalse("the next car has not said anything yet", state.forgettingTheLastCar().driverOnRight)
            assertEquals("kept for a diagnosis, it names no car", position, list.shape().driverPosition)
        }
    }

    @Test
    fun theStateNeverPrintsTheCarsText() {
        val s = ProjectionState().discovered(services(HeadUnitIdentity(make = "Acme", model = "Roadster")))
        assertFalse(s.toString().contains("Acme"))
        assertFalse(s.toString().contains("Roadster"))
    }

    @Test
    fun thePictureOfferNamesWhatAutobahnCanSendAndOnlyAcceptedPicturesAreChoices() {
        val services = HeadUnitProfile.REAL_SHAPED.services()
        val state = ProjectionState().discovered(services)
        val offer = state.pictureOffer!!
        assertEquals(listOf(Size(1920, 1080), Size(1280, 720), Size(800, 480)), offer.pictures.map { it.frame })
        assertEquals(OfferedPicture(Size(1920, 1080), 176, 360, 240), offer.pictures.first())
        assertEquals(Size(1744, 720), offer.touchscreen)
        assertTrue("nothing to choose before the car accepted anything", offer.sizes.isEmpty() && !offer.hasMargins)

        fun format(p: OfferedPicture) = VideoFormat(
            0, p.frame, 30, p.widthMargin, p.heightMargin, p.densityDpi,
            PicturePlacement.fill(p.frame, p.widthMargin, p.heightMargin)!!, offer.touchscreen,
        )
        val accepted = offer.accepting(listOf(format(offer.pictures[0]), format(offer.pictures[0]), format(offer.pictures[2])))
        assertEquals(listOf(Size(1920, 1080), Size(800, 480)), accepted.sizes)
        assertTrue(accepted.hasMargins)
        assertFalse(offer.accepting(listOf(format(offer.pictures[0]))).hasOddMargin)
        assertTrue(offer.accepting(listOf(format(OfferedPicture(Size(800, 480), 0, 11, 160)))).hasOddMargin)
        assertNull(state.forgettingTheLastCar().pictureOffer)
        assertTrue("no display, no pictures", CarPictureOffer.of(ServiceDiscoveryResponse(emptyList())).pictures.isEmpty())
    }
}
