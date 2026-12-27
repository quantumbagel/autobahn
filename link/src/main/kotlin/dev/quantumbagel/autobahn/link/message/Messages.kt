// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import dev.quantumbagel.autobahn.link.wire.Blob
import dev.quantumbagel.autobahn.link.wire.Fields
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.RawMessage
import dev.quantumbagel.autobahn.link.wire.WireError
import dev.quantumbagel.autobahn.link.wire.toBlob

/** A typed protocol message: its id and how its body is encoded. Decoders live on each companion. */
interface LinkMessage {
    val id: Int

    fun encode(): ByteArray

    fun on(channel: Int, control: Boolean = false): RawMessage = RawMessage(channel, id, encode(), control)
}

private fun u16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

private fun requireLength(body: ByteArray, n: Int, what: String) {
    if (body.size < n) throw WireError.Malformed("$what: ${body.size} bytes, needs $n")
}

// ---------------------------------------------------------------------------------------------------------- control

/** Head unit → phone, first message, in the clear. Not protobuf: major and minor as big-endian u16. */
data class VersionRequest(val major: Int, val minor: Int) : LinkMessage {
    override val id: Int get() = ControlId.VERSION_REQUEST
    override fun encode(): ByteArray =
        byteArrayOf((major ushr 8).toByte(), major.toByte(), (minor ushr 8).toByte(), minor.toByte())

    companion object {
        fun decode(body: ByteArray): VersionRequest {
            requireLength(body, 4, "version request")
            return VersionRequest(u16(body, 0), u16(body, 2))
        }
    }
}

/** Phone → head unit. Status 0 accepts, 0xFFFF refuses. */
data class VersionResponse(val major: Int, val minor: Int, val status: Int) : LinkMessage {
    override val id: Int get() = ControlId.VERSION_RESPONSE
    override fun encode(): ByteArray = byteArrayOf(
        (major ushr 8).toByte(),
        major.toByte(),
        (minor ushr 8).toByte(),
        minor.toByte(),
        (status ushr 8).toByte(),
        status.toByte(),
    )

    val accepted: Boolean get() = status == STATUS_MATCH

    companion object {
        const val STATUS_MATCH: Int = 0x0000
        const val STATUS_MISMATCH: Int = 0xFFFF

        fun decode(body: ByteArray): VersionResponse {
            requireLength(body, 6, "version response")
            return VersionResponse(u16(body, 0), u16(body, 2), u16(body, 4))
        }
    }
}

/** TLS handshake records carried in a clear control message. */
data class EncapsulatedSsl(val records: Blob) : LinkMessage {
    override val id: Int get() = ControlId.ENCAPSULATED_SSL
    override fun encode(): ByteArray = records.toByteArray()

    companion object {
        fun decode(body: ByteArray): EncapsulatedSsl = EncapsulatedSsl(body.toBlob())
    }
}

/** Head unit → phone after TLS: 0 (or absent) is success; anything else means it rejected the phone. */
data class AuthComplete(val status: Int = 0) : LinkMessage {
    override val id: Int get() = ControlId.AUTH_COMPLETE
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, status) }

    companion object {
        fun decode(body: ByteArray): AuthComplete = AuthComplete(Fields(body).int(1) ?: 0)
    }
}

data class ServiceDiscoveryRequest(val labelText: String, val deviceName: String) : LinkMessage {
    override val id: Int get() = ControlId.SERVICE_DISCOVERY_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode {
        string(4, labelText)
        string(5, deviceName)
    }

    companion object {
        fun decode(body: ByteArray): ServiceDiscoveryRequest {
            val f = Fields(body)
            return ServiceDiscoveryRequest(f.string(4) ?: "", f.string(5) ?: "")
        }
    }
}

/** Phone → head unit, on a service's own channel with the CONTROL flag. */
data class ChannelOpenRequest(val serviceId: Int, val priority: Int = 0) : LinkMessage {
    override val id: Int get() = ControlId.CHANNEL_OPEN_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode {
        sint32(1, priority)
        int32(2, serviceId)
    }

    companion object {
        fun decode(body: ByteArray): ChannelOpenRequest {
            val f = Fields(body)
            return ChannelOpenRequest(
                f.int(2) ?: throw WireError.Malformed("channel open without a service id"),
                f.sint32(1) ?: 0
            )
        }
    }
}

data class ChannelOpenResponse(val status: Int = 0) : LinkMessage {
    override val id: Int get() = ControlId.CHANNEL_OPEN_RESPONSE
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, status) }
    val ok: Boolean get() = status == 0

    companion object {
        fun decode(body: ByteArray): ChannelOpenResponse = ChannelOpenResponse(Fields(body).int(1) ?: 0)
    }
}

/** An empty-bodied message identified by its id alone. */
data class EmptyMessage(override val id: Int) : LinkMessage {
    override fun encode(): ByteArray = ByteArray(0)

    companion object {
        val CHANNEL_CLOSE: EmptyMessage = EmptyMessage(ControlId.CHANNEL_CLOSE_NOTIFICATION)
        val BYE_BYE_RESPONSE: EmptyMessage = EmptyMessage(ControlId.BYE_BYE_RESPONSE)
        val UNEXPECTED: EmptyMessage = EmptyMessage(ControlId.UNEXPECTED_MESSAGE)
        val MEDIA_STOP: EmptyMessage = EmptyMessage(MediaId.STOP)
        val AUDIO_UNDERFLOW: EmptyMessage = EmptyMessage(MediaId.AUDIO_UNDERFLOW)
    }
}

data class PingRequest(val timestamp: Long, val data: Blob? = null) : LinkMessage {
    override val id: Int get() = ControlId.PING_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode {
        varint(1, timestamp)
        data?.let { bytes(3, it.toByteArray()) }
    }

    companion object {
        fun decode(body: ByteArray): PingRequest {
            val f = Fields(body)
            return PingRequest(f.long(1) ?: 0, f.bytes(3)?.toBlob())
        }
    }
}

data class PingResponse(val timestamp: Long, val data: Blob? = null) : LinkMessage {
    override val id: Int get() = ControlId.PING_RESPONSE
    override fun encode(): ByteArray = ProtoWriter.encode {
        varint(1, timestamp)
        data?.let { bytes(2, it.toByteArray()) }
    }

    companion object {
        fun decode(body: ByteArray): PingResponse {
            val f = Fields(body)
            return PingResponse(f.long(1) ?: 0, f.bytes(2)?.toBlob())
        }
    }
}

/**
 * Navigation focus. Field 1 = type, 1 projected / 2 native. The ids come from our notes; the field layout is
 * NOT confirmed there (see PROVENANCE.md).
 */
data class NavFocus(override val id: Int, val type: Int) : LinkMessage {
    init {
        require(id == ControlId.NAV_FOCUS_REQUEST || id == ControlId.NAV_FOCUS_NOTIFICATION) { "not a nav focus id: $id" }
    }

    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, type) }

    companion object {
        const val PROJECTED: Int = 1
        const val NATIVE: Int = 2

        fun decode(id: Int, body: ByteArray): NavFocus = NavFocus(id, Fields(body).int(1) ?: 0)
    }
}

/** Orderly shutdown. Reasons: 1 user selection, 2 device switch, 3 not supported, 4 not currently supported, 5 probe. */
data class ByeByeRequest(val reason: Int) : LinkMessage {
    override val id: Int get() = ControlId.BYE_BYE_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, reason) }

    companion object {
        const val USER_SELECTION: Int = 1

        fun decode(body: ByteArray): ByeByeRequest = ByeByeRequest(Fields(body).int(1) ?: 0)
    }
}

/** Phone → head unit, unanswered. 1 start, 2 end. */
data class VoiceSessionNotification(val status: Int) : LinkMessage {
    override val id: Int get() = ControlId.VOICE_SESSION_NOTIFICATION
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, status) }

    companion object {
        const val START: Int = 1
        const val END: Int = 2

        fun decode(body: ByteArray): VoiceSessionNotification = VoiceSessionNotification(Fields(body).int(1) ?: 0)
    }
}

/** Phone → head unit: 1 gain, 2 gain transient, 3 transient may duck, 4 release. */
data class AudioFocusRequest(val type: Int) : LinkMessage {
    override val id: Int get() = ControlId.AUDIO_FOCUS_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, type) }

    companion object {
        const val GAIN: Int = 1
        const val GAIN_TRANSIENT: Int = 2
        const val GAIN_TRANSIENT_MAY_DUCK: Int = 3
        const val RELEASE: Int = 4

        fun decode(body: ByteArray): AudioFocusRequest = AudioFocusRequest(Fields(body).int(1) ?: 0)
    }
}

/**
 * Head unit → phone: 1 gain, 2 gain transient, 3 loss, 4 loss transient can duck, 5 loss transient, 6 gain for media
 * only (not navigation guidance), 7 gain transient for guidance only (not media).
 */
data class AudioFocusNotification(val state: Int, val unsolicited: Boolean = false) : LinkMessage {
    override val id: Int get() = ControlId.AUDIO_FOCUS_NOTIFICATION
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, state)
        if (unsolicited) bool(2, true)
    }

    /** Whether the phone's media audio (the only stream Autobahn plays) may play: not on guidance only (7). */
    val isGain: Boolean get() = state == GAIN || state == GAIN_TRANSIENT || state == GAIN_MEDIA_ONLY

    companion object {
        const val GAIN: Int = 1
        const val GAIN_TRANSIENT: Int = 2
        const val LOSS: Int = 3
        const val LOSS_TRANSIENT_CAN_DUCK: Int = 4
        const val LOSS_TRANSIENT: Int = 5
        const val GAIN_MEDIA_ONLY: Int = 6
        const val GAIN_TRANSIENT_GUIDANCE_ONLY: Int = 7

        fun decode(body: ByteArray): AudioFocusNotification {
            val f = Fields(body)
            return AudioFocusNotification(f.int(1) ?: 0, f.bool(2) ?: false)
        }
    }
}

// ------------------------------------------------------------------------------------------------------------ media

/** Video, audio or microphone data: an 8-byte big-endian timestamp in microseconds, then the payload. */
data class MediaData(val timestampMicros: Long, val payload: Blob) : LinkMessage {
    override val id: Int get() = MediaId.DATA
    override fun encode(): ByteArray {
        val p = payload.toByteArray()
        val out = ByteArray(8 + p.size)
        for (i in 0 until 8) out[i] = (timestampMicros ushr (56 - 8 * i)).toByte()
        p.copyInto(out, 8)
        return out
    }

    companion object {
        fun decode(body: ByteArray): MediaData {
            requireLength(body, 8, "media data")
            var ts = 0L
            for (i in 0 until 8) ts = (ts shl 8) or (body[i].toLong() and 0xFF)
            return MediaData(ts, body.copyOfRange(8, body.size).toBlob())
        }
    }
}

/** H.264 parameter sets (SPS/PPS with start codes), raw, no timestamp. */
data class CodecConfig(val payload: Blob) : LinkMessage {
    override val id: Int get() = MediaId.CODEC_CONFIG
    override fun encode(): ByteArray = payload.toByteArray()

    companion object {
        fun decode(body: ByteArray): CodecConfig = CodecConfig(body.toBlob())
    }
}

data class MediaSetup(val codecType: Int) : LinkMessage {
    override val id: Int get() = MediaId.SETUP
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, codecType) }

    companion object {
        fun decode(body: ByteArray): MediaSetup =
            MediaSetup(Fields(body).int(1) ?: throw WireError.Malformed("setup without a codec"))
    }
}

data class MediaStart(val sessionId: Int = 1, val configIndex: Int) : LinkMessage {
    override val id: Int get() = MediaId.START
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, sessionId)
        uint32(2, configIndex)
    }

    companion object {
        fun decode(body: ByteArray): MediaStart {
            val f = Fields(body)
            return MediaStart(f.int(1) ?: 0, f.int(2) ?: 0)
        }
    }
}

/** Receiver's answer to setup: status 1 wait / 2 ready, the acknowledgement window, usable configuration indices. */
data class MediaConfig(val status: Int, val maxUnacked: Int? = null, val configIndices: List<Int> = emptyList()) :
    LinkMessage {
    override val id: Int get() = MediaId.CONFIG
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, status)
        maxUnacked?.let { uint32(2, it) }
        configIndices.forEach { uint32(3, it) }
    }

    val ready: Boolean get() = status == READY

    /** The window in force: missing or 0 means 1. */
    val window: Int get() = maxOf(1, maxUnacked ?: 1)

    companion object {
        const val WAIT: Int = 1
        const val READY: Int = 2

        fun decode(body: ByteArray): MediaConfig {
            val f = Fields(body)
            return MediaConfig(f.int(1) ?: 0, f.int(2), f.repeatedInts(3))
        }
    }
}

/** Receiver → sender. [ack] is a count of messages acknowledged (missing = 1). */
data class MediaAck(val sessionId: Int = 1, val ack: Int = 1) : LinkMessage {
    override val id: Int get() = MediaId.ACK
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, sessionId)
        uint32(2, ack)
    }

    companion object {
        fun decode(body: ByteArray): MediaAck {
            val f = Fields(body)
            return MediaAck(f.int(1) ?: 0, f.int(2) ?: 1)
        }
    }
}

/** Phone → head unit on the microphone channel. Opening sends `open=true, max_unacked=1`; no setup precedes it. */
data class MicrophoneRequest(
    val open: Boolean,
    val ancEnabled: Boolean? = null,
    val ecEnabled: Boolean? = null,
    val maxUnacked: Int? = null,
) : LinkMessage {
    override val id: Int get() = MediaId.MICROPHONE_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode {
        bool(1, open)
        ancEnabled?.let { bool(2, it) }
        ecEnabled?.let { bool(3, it) }
        maxUnacked?.let { int32(4, it) }
    }

    companion object {
        fun decode(body: ByteArray): MicrophoneRequest {
            val f = Fields(body)
            return MicrophoneRequest(f.bool(1) ?: false, f.bool(2), f.bool(3), f.int(4))
        }
    }
}

data class MicrophoneResponse(val status: Int = 0, val sessionId: Int? = null) : LinkMessage {
    override val id: Int get() = MediaId.MICROPHONE_RESPONSE
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, status)
        sessionId?.let { int32(2, it) }
    }

    companion object {
        fun decode(body: ByteArray): MicrophoneResponse {
            val f = Fields(body)
            return MicrophoneResponse(f.int(1) ?: 0, f.int(2))
        }
    }
}

/** Head unit → phone: 1 projected, 2 native, 3 native transient, 4 projected without input focus. */
data class VideoFocusNotification(val focus: Int, val unsolicited: Boolean = false) : LinkMessage {
    override val id: Int get() = MediaId.VIDEO_FOCUS_NOTIFICATION
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, focus)
        if (unsolicited) bool(2, true)
    }

    /** Whether the phone may send video. */
    val projected: Boolean get() = focus == PROJECTED || focus == PROJECTED_NO_INPUT

    companion object {
        const val PROJECTED: Int = 1
        const val NATIVE: Int = 2
        const val NATIVE_TRANSIENT: Int = 3
        const val PROJECTED_NO_INPUT: Int = 4

        fun decode(body: ByteArray): VideoFocusNotification {
            val f = Fields(body)
            return VideoFocusNotification(f.int(1) ?: 0, f.bool(2) ?: false)
        }
    }
}

// ------------------------------------------------------------------------------------------------------------ input

data class Pointer(val x: Int, val y: Int, val pointerId: Int)

/** Touch actions: 0 down, 1 up, 2 moved, 5 pointer down, 6 pointer up. */
object TouchAction {
    const val DOWN: Int = 0
    const val UP: Int = 1
    const val MOVED: Int = 2
    const val POINTER_DOWN: Int = 5
    const val POINTER_UP: Int = 6

    val KNOWN: Set<Int> = setOf(DOWN, UP, MOVED, POINTER_DOWN, POINTER_UP)
}

data class TouchEvent(val pointers: List<Pointer>, val actionIndex: Int, val action: Int)

data class KeyEvent(val keycode: Int, val down: Boolean, val metastate: Int = 0, val longPress: Boolean = false)

data class RelativeEvent(val keycode: Int, val delta: Int)

/** Head unit → phone. Touch coordinates are in the touchscreen's own units; the timestamp is the head unit's. */
data class InputReport(
    val timestamp: Long,
    val touch: TouchEvent? = null,
    val keys: List<KeyEvent> = emptyList(),
    val relative: List<RelativeEvent> = emptyList(),
) : LinkMessage {
    override val id: Int get() = InputId.REPORT
    override fun encode(): ByteArray = ProtoWriter.encode {
        varint(1, timestamp)
        touch?.let { t ->
            message(3) {
                t.pointers.forEach { p ->
                    message(1) {
                        uint32(1, p.x)
                        uint32(2, p.y)
                        uint32(3, p.pointerId)
                    }
                }
                uint32(2, t.actionIndex)
                int32(3, t.action)
            }
        }
        if (keys.isNotEmpty()) message(4) {
            keys.forEach { k ->
                message(1) {
                    uint32(1, k.keycode)
                    bool(2, k.down)
                    uint32(3, k.metastate)
                    bool(4, k.longPress)
                }
            }
        }
        if (relative.isNotEmpty()) message(6) {
            relative.forEach { r ->
                message(1) {
                    uint32(1, r.keycode)
                    int32(2, r.delta)
                }
            }
        }
    }

    companion object {
        fun decode(body: ByteArray): InputReport {
            val f = Fields(body)
            val touch = f.message(3) { b ->
                val t = Fields(b)
                TouchEvent(
                    t.messages(1) { pb ->
                        val p = Fields(pb)
                        Pointer(p.int(1) ?: 0, p.int(2) ?: 0, p.int(3) ?: 0)
                    },
                    t.int(2) ?: 0,
                    t.int(3) ?: TouchAction.DOWN,
                )
            }
            val keys = f.message(4) { b ->
                Fields(b).messages(1) { kb ->
                    val k = Fields(kb)
                    KeyEvent(k.int(1) ?: 0, k.bool(2) ?: false, k.int(3) ?: 0, k.bool(4) ?: false)
                }
            } ?: emptyList()
            val rel = f.message(6) { b ->
                Fields(b).messages(1) { rb ->
                    val r = Fields(rb)
                    RelativeEvent(r.int(1) ?: 0, r.int(2) ?: 0)
                }
            } ?: emptyList()
            return InputReport(f.long(1) ?: 0, touch, keys, rel)
        }
    }
}

data class KeyBindingRequest(val keycodes: List<Int>) : LinkMessage {
    override val id: Int get() = InputId.KEY_BINDING_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode { keycodes.forEach { int32(1, it) } }

    companion object {
        fun decode(body: ByteArray): KeyBindingRequest = KeyBindingRequest(Fields(body).repeatedInts(1))
    }
}

data class KeyBindingResponse(val status: Int = 0) : LinkMessage {
    override val id: Int get() = InputId.KEY_BINDING_RESPONSE
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, status) }

    companion object {
        fun decode(body: ByteArray): KeyBindingResponse = KeyBindingResponse(Fields(body).int(1) ?: 0)
    }
}

// ----------------------------------------------------------------------------------------------------------- sensor

data class SensorStartRequest(val sensorType: Int, val minUpdatePeriod: Long = 0) : LinkMessage {
    override val id: Int get() = SensorId.START_REQUEST
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, sensorType)
        varint(2, minUpdatePeriod)
    }

    companion object {
        fun decode(body: ByteArray): SensorStartRequest {
            val f = Fields(body)
            return SensorStartRequest(f.int(1) ?: 0, f.long(2) ?: 0)
        }
    }
}

data class SensorStartResponse(val status: Int = 0) : LinkMessage {
    override val id: Int get() = SensorId.START_RESPONSE
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, status) }

    companion object {
        fun decode(body: ByteArray): SensorStartResponse = SensorStartResponse(Fields(body).int(1) ?: 0)
    }
}

/**
 * The fuel gauge as sent: [level] thought to be percent, [range] in a unit the message does not name. A field the car
 * left out is null, never zero: a car that omits zeros and one that does not know look the same. The layout is
 * uncertain (PROVENANCE.md); whoever shows it checks that the value is plausible.
 */
data class FuelReading(val level: Int? = null, val range: Int? = null, val low: Boolean? = null)

/** Distances as sent, thought to be km × 10. Absent fields are null. The layout is uncertain (PROVENANCE.md). */
data class OdometerReading(val totalKmE1: Int? = null, val tripKmE1: Int? = null)

/** The air outside as sent, thought to be °C × 1000. Absent is null. The layout is uncertain (PROVENANCE.md). */
data class EnvironmentReading(val temperatureE3: Int? = null)

/**
 * Readings by kind. Each list holds the readings of one kind in this batch (usually zero or one). Speed is m/s × 1000;
 * gear is 0 neutral, 1–10 numbered, 100 drive, 101 park, 102 reverse; driving status is non-zero when restricted.
 * A fuel, odometer or environment reading that cannot be read is dropped alone: the rest of the batch still counts.
 */
data class SensorBatch(
    val speedE3: List<Int> = emptyList(),
    val gear: List<Int> = emptyList(),
    val parkingBrake: List<Boolean> = emptyList(),
    val nightMode: List<Boolean> = emptyList(),
    val drivingStatus: List<Int> = emptyList(),
    val fuel: List<FuelReading> = emptyList(),
    val odometer: List<OdometerReading> = emptyList(),
    val environment: List<EnvironmentReading> = emptyList(),
) : LinkMessage {
    override val id: Int get() = SensorId.BATCH
    override fun encode(): ByteArray = ProtoWriter.encode {
        speedE3.forEach { v -> message(SensorType.SPEED) { int32(1, v) } }
        parkingBrake.forEach { v -> message(SensorType.PARKING_BRAKE) { bool(1, v) } }
        gear.forEach { v -> message(SensorType.GEAR) { int32(1, v) } }
        nightMode.forEach { v -> message(SensorType.NIGHT_MODE) { bool(1, v) } }
        drivingStatus.forEach { v -> message(SensorType.DRIVING_STATUS) { int32(1, v) } }
        fuel.forEach { v ->
            message(SensorType.FUEL) {
                v.level?.let { int32(1, it) }
                v.range?.let { int32(2, it) }
                v.low?.let { bool(3, it) }
            }
        }
        odometer.forEach { v ->
            message(SensorType.ODOMETER) {
                v.totalKmE1?.let { int32(1, it) }
                v.tripKmE1?.let { int32(2, it) }
            }
        }
        environment.forEach { v -> message(SensorType.ENVIRONMENT) { v.temperatureE3?.let { int32(1, it) } } }
    }

    val isEmpty: Boolean get() = this == EMPTY

    companion object {
        const val GEAR_NEUTRAL: Int = 0
        const val GEAR_DRIVE: Int = 100
        const val GEAR_PARK: Int = 101
        const val GEAR_REVERSE: Int = 102

        private val EMPTY = SensorBatch()

        /** The readings of [type], without those that are not a readable message. */
        private fun <T> Fields.readable(type: Int, decode: (Fields) -> T): List<T> = messages(type) {
            try {
                decode(Fields(it))
            } catch (_: WireError) {
                null
            }
        }.filterNotNull()

        fun decode(body: ByteArray): SensorBatch {
            val f = Fields(body)
            return SensorBatch(
                speedE3 = f.messages(SensorType.SPEED) { Fields(it).int(1) ?: 0 },
                gear = f.messages(SensorType.GEAR) { Fields(it).int(1) ?: 0 },
                parkingBrake = f.messages(SensorType.PARKING_BRAKE) { Fields(it).bool(1) ?: false },
                nightMode = f.messages(SensorType.NIGHT_MODE) { Fields(it).bool(1) ?: false },
                drivingStatus = f.messages(SensorType.DRIVING_STATUS) { Fields(it).int(1) ?: 0 },
                fuel = f.readable(SensorType.FUEL) { FuelReading(it.int(1), it.int(2), it.bool(3)) },
                odometer = f.readable(SensorType.ODOMETER) { OdometerReading(it.int(1), it.int(2)) },
                environment = f.readable(SensorType.ENVIRONMENT) { EnvironmentReading(it.int(1)) },
            )
        }
    }
}

data class SensorError(val sensorType: Int, val errorType: Int) : LinkMessage {
    override val id: Int get() = SensorId.ERROR
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, sensorType)
        int32(2, errorType)
    }

    companion object {
        fun decode(body: ByteArray): SensorError {
            val f = Fields(body)
            return SensorError(f.int(1) ?: 0, f.int(2) ?: 0)
        }
    }
}
