// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import dev.quantumbagel.autobahn.link.wire.Blob
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.WireError
import dev.quantumbagel.autobahn.link.wire.hex
import dev.quantumbagel.autobahn.link.wire.hexBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesTest {
    private fun <T : LinkMessage> check(message: T, id: Int, golden: String?, decode: (ByteArray) -> T) {
        assertEquals(id, message.id)
        val bytes = message.encode()
        if (golden != null) assertEquals(message.toString(), golden.replace(" ", ""), bytes.hex())
        assertEquals(message, decode(bytes))
    }

    @Test
    fun control() {
        check(VersionRequest(1, 7), ControlId.VERSION_REQUEST, "0001 0007", VersionRequest::decode)
        check(VersionResponse(1, 7, 0), ControlId.VERSION_RESPONSE, "0001 0007 0000", VersionResponse::decode)
        check(VersionResponse(2, 0, 0xFFFF), ControlId.VERSION_RESPONSE, "0002 0000 ffff", VersionResponse::decode)
        check(
            EncapsulatedSsl(Blob(hexBytes("16030300"))),
            ControlId.ENCAPSULATED_SSL,
            "16030300",
            EncapsulatedSsl::decode
        )
        check(AuthComplete(0), ControlId.AUTH_COMPLETE, "0800", AuthComplete::decode)
        check(AuthComplete(-3), ControlId.AUTH_COMPLETE, "08fdffffffffffffffff01", AuthComplete::decode)
        check(
            ServiceDiscoveryRequest("Autobahn", "Autobahn"), ControlId.SERVICE_DISCOVERY_REQUEST,
            "2208 4175746f6261686e 2a08 4175746f6261686e", ServiceDiscoveryRequest::decode
        )
        check(
            ChannelOpenRequest(serviceId = 3),
            ControlId.CHANNEL_OPEN_REQUEST,
            "0800 1003",
            ChannelOpenRequest::decode
        )
        check(ChannelOpenResponse(0), ControlId.CHANNEL_OPEN_RESPONSE, "0800", ChannelOpenResponse::decode)
        check(PingRequest(1234, Blob(byteArrayOf(9))), ControlId.PING_REQUEST, "08d209 1a0109", PingRequest::decode)
        check(PingResponse(1234, Blob(byteArrayOf(9))), ControlId.PING_RESPONSE, "08d209 120109", PingResponse::decode)
        check(
            NavFocus(ControlId.NAV_FOCUS_REQUEST, NavFocus.PROJECTED),
            ControlId.NAV_FOCUS_REQUEST,
            "0801"
        ) { NavFocus.decode(ControlId.NAV_FOCUS_REQUEST, it) }
        check(
            NavFocus(ControlId.NAV_FOCUS_NOTIFICATION, NavFocus.NATIVE),
            ControlId.NAV_FOCUS_NOTIFICATION,
            "0802"
        ) { NavFocus.decode(ControlId.NAV_FOCUS_NOTIFICATION, it) }
        check(ByeByeRequest(ByeByeRequest.USER_SELECTION), ControlId.BYE_BYE_REQUEST, "0801", ByeByeRequest::decode)
        check(
            VoiceSessionNotification(VoiceSessionNotification.START),
            ControlId.VOICE_SESSION_NOTIFICATION,
            "0801",
            VoiceSessionNotification::decode
        )
        check(
            AudioFocusRequest(AudioFocusRequest.GAIN),
            ControlId.AUDIO_FOCUS_REQUEST,
            "0801",
            AudioFocusRequest::decode
        )
        check(
            AudioFocusNotification(AudioFocusNotification.GAIN, unsolicited = true),
            ControlId.AUDIO_FOCUS_NOTIFICATION,
            "0801 1001",
            AudioFocusNotification::decode
        )
        assertEquals(ControlId.BYE_BYE_RESPONSE, EmptyMessage.BYE_BYE_RESPONSE.id)
        assertEquals(0, EmptyMessage.CHANNEL_CLOSE.encode().size)
        assertEquals(0x00FF, EmptyMessage.UNEXPECTED.id)
    }

    @Test
    fun missingFieldsReadAsSuccessOrZero() {
        assertEquals(0, AuthComplete.decode(ByteArray(0)).status)
        assertTrue(ChannelOpenResponse.decode(ByteArray(0)).ok)
        assertEquals(1, MediaAck.decode(hexBytes("0801")).ack)
        assertEquals(1, MediaConfig.decode(hexBytes("0802")).window)
        assertEquals(1, MediaConfig(MediaConfig.READY, 0).window)
        assertEquals(0, KeyBindingResponse.decode(ByteArray(0)).status)
    }

    @Test
    fun media() {
        check(
            MediaData(0x0102030405060708, Blob(byteArrayOf(0, 0, 0, 1, 0x65))),
            MediaId.DATA,
            "0102030405060708 0000000165",
            MediaData::decode
        )
        check(CodecConfig(Blob(byteArrayOf(0, 0, 0, 1, 0x67))), MediaId.CODEC_CONFIG, "0000000167", CodecConfig::decode)
        check(MediaSetup(CodecType.VIDEO_H264_BP), MediaId.SETUP, "0803", MediaSetup::decode)
        check(MediaStart(1, 0), MediaId.START, "0801 1000", MediaStart::decode)
        check(
            MediaConfig(MediaConfig.READY, 16, listOf(0, 2)),
            MediaId.CONFIG,
            "0802 1010 1800 1802",
            MediaConfig::decode
        )
        check(MediaAck(1, 1), MediaId.ACK, "0801 1001", MediaAck::decode)
        check(
            MicrophoneRequest(open = true, maxUnacked = 1),
            MediaId.MICROPHONE_REQUEST,
            "0801 2001",
            MicrophoneRequest::decode
        )
        check(MicrophoneRequest(open = false), MediaId.MICROPHONE_REQUEST, "0800", MicrophoneRequest::decode)
        check(MicrophoneResponse(0, 1), MediaId.MICROPHONE_RESPONSE, "0800 1001", MicrophoneResponse::decode)
        check(
            VideoFocusNotification(VideoFocusNotification.PROJECTED),
            MediaId.VIDEO_FOCUS_NOTIFICATION,
            "0801",
            VideoFocusNotification::decode
        )
        assertTrue(VideoFocusNotification(VideoFocusNotification.PROJECTED_NO_INPUT).projected)
        assertFalse(VideoFocusNotification(VideoFocusNotification.NATIVE).projected)
        assertThrows(WireError.Malformed::class.java) { MediaData.decode(ByteArray(7)) }
    }

    @Test
    fun input() {
        val tap = InputReport(1000, TouchEvent(listOf(Pointer(872, 360, 0)), 0, TouchAction.DOWN))
        check(tap, InputId.REPORT, "08e807 1a0e 0a08 08e806 10e802 1800 1000 1800", InputReport::decode)
        val two = InputReport(5, TouchEvent(listOf(Pointer(1, 2, 0), Pointer(3, 4, 1)), 1, TouchAction.POINTER_DOWN))
        check(two, InputId.REPORT, null, InputReport::decode)
        val key = InputReport(
            7,
            keys = listOf(KeyEvent(KeyCode.HOME, true), KeyEvent(KeyCode.MEDIA, false, longPress = true))
        )
        check(key, InputId.REPORT, null, InputReport::decode)
        val knob = InputReport(8, relative = listOf(RelativeEvent(KeyCode.ROTARY_CONTROLLER, -2)))
        check(knob, InputId.REPORT, null, InputReport::decode)
        check(
            KeyBindingRequest(listOf(4, 3, 84)),
            InputId.KEY_BINDING_REQUEST,
            "0804 0803 0854",
            KeyBindingRequest::decode
        )
        check(KeyBindingRequest(emptyList()), InputId.KEY_BINDING_REQUEST, "", KeyBindingRequest::decode)
        check(KeyBindingResponse(0), InputId.KEY_BINDING_RESPONSE, "0800", KeyBindingResponse::decode)
        // Unknown fields inside a touch are skipped.
        val withExtra = ProtoWriter.encode {
            varint(1, 3)
            message(3) {
                message(1) { uint32(1, 5); uint32(2, 6); uint32(3, 0); uint32(9, 99) }
                int32(3, TouchAction.UP)
                string(15, "vendor")
            }
            int32(30, 1)
        }
        assertEquals(
            InputReport(3, TouchEvent(listOf(Pointer(5, 6, 0)), 0, TouchAction.UP)),
            InputReport.decode(withExtra)
        )
    }

    @Test
    fun sensors() {
        check(SensorStartRequest(SensorType.GEAR), SensorId.START_REQUEST, "0808 1000", SensorStartRequest::decode)
        check(SensorStartResponse(0), SensorId.START_RESPONSE, "0800", SensorStartResponse::decode)
        val batch = SensorBatch(
            speedE3 = listOf(13_889),
            gear = listOf(SensorBatch.GEAR_DRIVE),
            parkingBrake = listOf(false),
            nightMode = listOf(true),
            drivingStatus = listOf(31)
        )
        check(batch, SensorId.BATCH, "1a03 08c16c 3a02 0800 4202 0864 5202 0801 6a02 081f", SensorBatch::decode)
        check(SensorError(SensorType.SPEED, 2), SensorId.ERROR, "0803 1002", SensorError::decode)
        assertTrue(SensorBatch().isEmpty)
    }

    @Test
    fun fuelOdometerAndEnvironment() {
        val batch = SensorBatch(
            fuel = listOf(FuelReading(level = 62, low = false)),
            odometer = listOf(OdometerReading(totalKmE1 = 482_104, tripKmE1 = 0)),
            environment = listOf(EnvironmentReading(7_500)),
        )
        check(batch, SensorId.BATCH, "3204 083e 1800 2a06 08b8b61d 1000 5a03 08cc3a", SensorBatch::decode)
        check(SensorBatch(environment = listOf(EnvironmentReading(-12_500))), SensorId.BATCH, null, SensorBatch::decode)
        assertTrue(!batch.isEmpty)
    }

    @Test
    fun aFieldTheCarLeftOutIsAbsentNotZero() {
        val read = SensorBatch.decode(hexBytes("3200 2a00 5a00".replace(" ", "")))
        assertEquals(listOf(FuelReading()), read.fuel)
        assertEquals(listOf(OdometerReading()), read.odometer)
        assertEquals(listOf(EnvironmentReading()), read.environment)
    }

    @Test
    fun anUnreadableFuelMessageNeverCostsTheGearInTheSameBatch() {
        // Fuel's inner message ends in the middle of a varint, and the odometer's in the middle of a field.
        val read = SensorBatch.decode(hexBytes("3202 08ff 2a02 0a7f 4202 0865".replace(" ", "")))
        assertEquals(listOf(SensorBatch.GEAR_PARK), read.gear)
        assertTrue(read.fuel.isEmpty() && read.odometer.isEmpty())
        // Text where a number belongs reads as absent.
        assertEquals(listOf(FuelReading()), SensorBatch.decode(hexBytes("32030a0141")).fuel)
    }

    @Test
    fun serviceDiscovery() {
        val list = ServiceDiscoveryResponse(
            services = listOf(
                ServiceDescriptor(
                    1,
                    mediaSink = MediaSinkService(
                        CodecType.VIDEO_H264_BP,
                        videoConfigs = listOf(VideoConfig(3, VideoFrameRate.FPS_60, 176, 360, 240)),
                        displayType = 0
                    )
                ),
                ServiceDescriptor(
                    2,
                    mediaSink = MediaSinkService(
                        CodecType.AUDIO_PCM,
                        AudioStreamType.MEDIA,
                        listOf(AudioConfig(48_000, 16, 2))
                    )
                ),
                ServiceDescriptor(
                    3,
                    inputSource = InputSourceService(listOf(4, 84), listOf(TouchScreenConfig(1744, 720, 1)))
                ),
                ServiceDescriptor(7, mediaSource = MediaSourceService(CodecType.AUDIO_PCM, AudioConfig(16_000, 16, 1))),
                ServiceDescriptor(5, sensorSource = SensorSourceService(listOf(13, 3, 8))),
                // An unused service (e.g. Bluetooth) keeps its bytes.
                ServiceDescriptor(9, otherFields = Blob(ProtoWriter.encode { message(6) { string(1, "AA:BB") } })),
            ),
            make = "Example", model = "Sim", year = "2026", headUnitMake = "Example", headUnitModel = "HU",
            softwareBuild = "1", softwareVersion = "2", displayName = "Car",
        )
        check(list, ControlId.SERVICE_DISCOVERY_RESPONSE, null, ServiceDiscoveryResponse::decode)
        assertEquals(1, list.display!!.id)
        assertEquals(3, list.input!!.id)
        assertEquals(2, list.mediaAudio!!.id)
        assertEquals(7, list.microphone!!.id)
        assertEquals(5, list.sensors!!.id)
        assertEquals(1920 to 1080, list.display!!.mediaSink!!.videoConfigs[0].size)
        // Re-encoding is stable.
        assertEquals(list.encode().hex(), ServiceDiscoveryResponse.decode(list.encode()).encode().hex())
        assertNull(ServiceDiscoveryResponse(emptyList()).display)
        assertThrows(WireError.Malformed::class.java) {
            ServiceDescriptor.decode(ProtoWriter.encode {
                string(
                    2,
                    "x"
                )
            })
        }
    }

    @Test
    fun idsMatchTheNotes() {
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0xB, 0xC, 0xD, 0xE, 0xF, 0x10, 0x11, 0x12, 0x13, 0xFF), listOf(
                ControlId.VERSION_REQUEST,
                ControlId.VERSION_RESPONSE,
                ControlId.ENCAPSULATED_SSL,
                ControlId.AUTH_COMPLETE,
                ControlId.SERVICE_DISCOVERY_REQUEST,
                ControlId.SERVICE_DISCOVERY_RESPONSE,
                ControlId.CHANNEL_OPEN_REQUEST,
                ControlId.CHANNEL_OPEN_RESPONSE,
                ControlId.CHANNEL_CLOSE_NOTIFICATION,
                ControlId.PING_REQUEST,
                ControlId.PING_RESPONSE,
                ControlId.NAV_FOCUS_REQUEST,
                ControlId.NAV_FOCUS_NOTIFICATION,
                ControlId.BYE_BYE_REQUEST,
                ControlId.BYE_BYE_RESPONSE,
                ControlId.VOICE_SESSION_NOTIFICATION,
                ControlId.AUDIO_FOCUS_REQUEST,
                ControlId.AUDIO_FOCUS_NOTIFICATION,
                ControlId.UNEXPECTED_MESSAGE,
            )
        )
        assertEquals(
            listOf(0, 1, 0x8000, 0x8001, 0x8002, 0x8003, 0x8004, 0x8005, 0x8006, 0x8007, 0x8008, 0x800B), listOf(
                MediaId.DATA,
                MediaId.CODEC_CONFIG,
                MediaId.SETUP,
                MediaId.START,
                MediaId.STOP,
                MediaId.CONFIG,
                MediaId.ACK,
                MediaId.MICROPHONE_REQUEST,
                MediaId.MICROPHONE_RESPONSE,
                MediaId.VIDEO_FOCUS_REQUEST,
                MediaId.VIDEO_FOCUS_NOTIFICATION,
                MediaId.AUDIO_UNDERFLOW,
            )
        )
        assertEquals(1920 to 1080, VideoResolution.size(3))
        assertEquals(2, VideoResolution.code(1280, 720))
        assertEquals(60, VideoFrameRate.fps(1))
    }
}
