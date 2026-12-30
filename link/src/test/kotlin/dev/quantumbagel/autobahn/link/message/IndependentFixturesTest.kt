// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Byte-level fixtures that `:link` did not encode: annotated hex in `src/test/resources/fixtures/headunit/`, written by
 * an encoder of their own (`src/test/fixtures/make_headunit_fixtures.py`) from the documented field numbers, every
 * value synthetic. Each is decoded by the production decoder, so encoder and decoder cannot agree by construction.
 */
class IndependentFixturesTest {
    /** The fixture's message id (its first two bytes) and body. Comments ("#" to the end of a line) are ignored. */
    private fun load(name: String): Pair<Int, ByteArray> {
        val text = requireNotNull(javaClass.getResourceAsStream("/fixtures/headunit/$name")) { "no fixture $name" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val hex = text.lineSequence().map { it.substringBefore('#') }.joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        val bytes = ByteArray(hex.size) { hex[it].toInt(16).toByte() }
        val id = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        return id to bytes.copyOfRange(2, bytes.size)
    }

    @Test
    fun aRealShapedServiceList() {
        val (id, body) = load("real-shaped-service-discovery.hex")
        assertEquals(ControlId.SERVICE_DISCOVERY_RESPONSE, id)
        val sdr = ServiceDiscoveryResponse.decode(body)
        assertEquals(0, sdr.skippedServices)
        assertEquals(listOf(2, 6, 8, 11, 41, 42, 26, 27), sdr.services.map { it.id })

        val display = sdr.display
        assertNotNull("a display that names its codec only on its formats is the display", display)
        assertEquals(26, display!!.id)
        val sink = display.mediaSink!!
        assertEquals("no available type on the sink", 0, sink.codecType)
        assertEquals(listOf(0, 1, 2), sink.h264FormatIndices)
        assertEquals(listOf(3, 2, 1), sink.videoConfigs.map { it.resolution })
        val first = sink.videoConfigs[0]
        assertEquals(VideoFrameRate.FPS_60, first.frameRate)
        assertEquals(176, first.widthMargin)
        assertEquals(360, first.heightMargin)
        assertEquals(240, first.density)
        assertEquals(240, first.realDensity)
        assertEquals(0, sink.displayId)
        assertEquals(0, sink.displayType)

        val input = sdr.input!!.inputSource!!
        assertEquals("packed key codes", listOf(4, 84, 87, 88, 126, 127, 65537, 65538, 65540), input.keycodes)
        assertEquals(listOf(TouchScreenConfig(1744, 720, 1)), input.touchscreens)
        assertEquals(0, input.displayId)

        assertEquals(6, sdr.mediaAudio!!.id)
        assertEquals(listOf(AudioConfig(48_000, 16, 2)), sdr.mediaAudio!!.mediaSink!!.audioConfigs)
        assertEquals(11, sdr.microphone!!.id)
        assertEquals(AudioConfig(16_000, 16, 1), sdr.microphone!!.mediaSource!!.audioConfig)
        assertEquals(listOf(1, 3, 5, 7, 8, 10, 13, 15, 17), sdr.sensors!!.sensorSource!!.sensorTypes)
        assertTrue("unused services keep their fields", sdr.services.first { it.id == 41 }.otherFields.size > 0)
        assertEquals("02:00:00:00:00:01", sdr.bluetoothAddress)

        val idn = sdr.identity
        assertEquals("Testmark", idn.make)
        assertEquals("Fixture Sedan", idn.model)
        assertEquals("2025", idn.year)
        assertEquals("Simhead", idn.headUnitMake)
        assertEquals("SH-F1", idn.headUnitModel)
        assertEquals("Fixture Car", idn.displayName)
        assertEquals("car:make=testmark;model=fixture sedan;year=2025;hu-make=simhead;hu-model=sh-f1", idn.carKey())
        assertEquals("Simhead", sdr.headUnitInfo!!.headUnitMake)
        assertFalse("the vehicle id is never read", sdr.toString().contains("00000000000000000"))
    }

    @Test
    fun aVersionRequestFor41() {
        val (id, body) = load("version-request-4-1.hex")
        assertEquals(ControlId.VERSION_REQUEST, id)
        assertEquals(VersionRequest(4, 1), VersionRequest.decode(body))
    }

    @Test
    fun aSensorBatch() {
        val (id, body) = load("sensor-batch.hex")
        assertEquals(SensorId.BATCH, id)
        val batch = SensorBatch.decode(body)
        assertEquals(listOf(2_500), batch.speedE3)
        assertEquals(listOf(SensorBatch.GEAR_DRIVE), batch.gear)
        assertEquals(listOf(false), batch.parkingBrake)
        assertEquals(listOf(true), batch.nightMode)
        assertEquals(listOf(1), batch.drivingStatus)
    }

    @Test
    fun aTouchEvent() {
        val (id, body) = load("touch-event.hex")
        assertEquals(InputId.REPORT, id)
        val report = InputReport.decode(body)
        assertEquals(123_456_789L, report.timestamp)
        assertEquals(TouchEvent(listOf(Pointer(872, 360, 0)), 0, TouchAction.DOWN), report.touch)
        assertTrue(report.keys.isEmpty())
    }

    @Test
    fun aKeyPressWithoutRelease() {
        val (id, body) = load("key-press-only.hex")
        assertEquals(InputId.REPORT, id)
        val report = InputReport.decode(body)
        assertNull(report.touch)
        assertEquals(listOf(KeyEvent(KeyCode.SEARCH, down = true, metastate = 0, longPress = false)), report.keys)
    }

    @Test
    fun anAudioFocusNotification() {
        val (id, body) = load("audio-focus-notification.hex")
        assertEquals(ControlId.AUDIO_FOCUS_NOTIFICATION, id)
        val n = AudioFocusNotification.decode(body)
        assertEquals(AudioFocusNotification(AudioFocusNotification.LOSS, unsolicited = true), n)
        assertFalse(n.isGain)
    }

    @Test
    fun aVideoFocusNotification() {
        val (id, body) = load("video-focus-notification.hex")
        assertEquals(MediaId.VIDEO_FOCUS_NOTIFICATION, id)
        val n = VideoFocusNotification.decode(body)
        assertEquals(VideoFocusNotification(VideoFocusNotification.PROJECTED, unsolicited = true), n)
        assertTrue(n.projected)
    }
}
