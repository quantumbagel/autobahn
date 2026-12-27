// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which service is the display. Head units name the video codec in one of two places: once on the display's sink
 * (`available_type`, field 1), or on each of its formats (`video_codec_type`, field 10) with nothing on the sink, as the
 * earlier project's car and Google's desktop head unit do. Both shapes are a display.
 */
class DisplaySelectionTest {
    private fun list(vararg sinks: Pair<Int, MediaSinkService>) =
        ServiceDiscoveryResponse(sinks.map { (id, s) -> ServiceDescriptor(id, mediaSink = s) })

    private fun fmt(resolution: Int, codec: Int? = null) = VideoConfig(resolution, codec = codec)

    @Test
    fun aDisplayNamingItsCodecOnlyOnEachFormatIsTheDisplay() {
        val sink = MediaSinkService(
            codecType = 0,
            videoConfigs = listOf(fmt(3, CodecType.VIDEO_H264_BP), fmt(2, CodecType.VIDEO_H264_BP)),
            displayId = 0,
            displayType = 0,
        )
        val sdr = list(24 to sink)
        assertNotNull(sdr.display)
        assertEquals(24, sdr.display!!.id)
        assertEquals(listOf(0, 1), sink.h264FormatIndices)
    }

    @Test
    fun aDisplayNamingItsCodecOnceOnTheSinkIsTheDisplay() {
        val sdr = list(3 to MediaSinkService(CodecType.VIDEO_H264_BP, videoConfigs = listOf(fmt(2))))
        assertEquals(3, sdr.display?.id)
    }

    @Test
    fun aFormatsOwnCodecWinsOverTheSinks() {
        val sink = MediaSinkService(
            CodecType.VIDEO_H264_BP,
            videoConfigs = listOf(fmt(3, codec = VIDEO_H265), fmt(2)),
        )
        assertEquals("only the second format is H.264", listOf(1), sink.h264FormatIndices)
        assertNotNull(list(5 to sink).display)
    }

    @Test
    fun aDisplayWithoutAnyH264FormatIsNotUsable() {
        val h265 = MediaSinkService(0, videoConfigs = listOf(fmt(3, VIDEO_H265)))
        val noCodecAnywhere = MediaSinkService(0, videoConfigs = listOf(fmt(3)))
        assertNull(list(1 to h265).display)
        assertNull(list(1 to noCodecAnywhere).display)
        assertTrue(list(1 to h265).whyNoDisplay().contains("H.264"))
    }

    @Test
    fun aClusterIsNotTheMainDisplayButAMainOneAfterItIs() {
        val cluster = MediaSinkService(0, videoConfigs = listOf(fmt(1, 3)), displayType = 1)
        val main = MediaSinkService(0, videoConfigs = listOf(fmt(3, 3)))
        assertEquals(8, list(7 to cluster, 8 to main).display?.id)
        assertNull(list(7 to cluster).display)
        assertTrue(list(7 to cluster).whyNoDisplay().contains("main"))
    }

    @Test
    fun aSpeakerIsNotADisplay() {
        val speaker = MediaSinkService(CodecType.AUDIO_PCM, AudioStreamType.MEDIA, listOf(AudioConfig(48_000, 16, 2)))
        val sdr = list(4 to speaker)
        assertNull(sdr.display)
        assertTrue(sdr.whyNoDisplay(), sdr.whyNoDisplay().contains("no service has video formats"))
    }

    private companion object {
        const val VIDEO_H265 = 7
    }
}
