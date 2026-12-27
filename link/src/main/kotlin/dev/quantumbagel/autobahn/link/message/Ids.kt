// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

/** Channel 0 carries control messages. Every other channel number is a service id from the head unit's list. */
const val CONTROL_CHANNEL: Int = 0

/** Message ids on the control channel (and channel open/close, which travel on service channels with CONTROL set). */
object ControlId {
    const val VERSION_REQUEST: Int = 0x0001
    const val VERSION_RESPONSE: Int = 0x0002
    const val ENCAPSULATED_SSL: Int = 0x0003
    const val AUTH_COMPLETE: Int = 0x0004
    const val SERVICE_DISCOVERY_REQUEST: Int = 0x0005
    const val SERVICE_DISCOVERY_RESPONSE: Int = 0x0006
    const val CHANNEL_OPEN_REQUEST: Int = 0x0007
    const val CHANNEL_OPEN_RESPONSE: Int = 0x0008
    const val CHANNEL_CLOSE_NOTIFICATION: Int = 0x0009
    const val PING_REQUEST: Int = 0x000B
    const val PING_RESPONSE: Int = 0x000C
    const val NAV_FOCUS_REQUEST: Int = 0x000D
    const val NAV_FOCUS_NOTIFICATION: Int = 0x000E
    const val BYE_BYE_REQUEST: Int = 0x000F
    const val BYE_BYE_RESPONSE: Int = 0x0010
    const val VOICE_SESSION_NOTIFICATION: Int = 0x0011
    const val AUDIO_FOCUS_REQUEST: Int = 0x0012
    const val AUDIO_FOCUS_NOTIFICATION: Int = 0x0013
    const val UNEXPECTED_MESSAGE: Int = 0x00FF
}

/** Ids on media sink (video, audio) and media source (microphone) channels. */
object MediaId {
    const val DATA: Int = 0x0000
    const val CODEC_CONFIG: Int = 0x0001
    const val SETUP: Int = 0x8000
    const val START: Int = 0x8001
    const val STOP: Int = 0x8002
    const val CONFIG: Int = 0x8003
    const val ACK: Int = 0x8004
    const val MICROPHONE_REQUEST: Int = 0x8005
    const val MICROPHONE_RESPONSE: Int = 0x8006
    const val VIDEO_FOCUS_REQUEST: Int = 0x8007
    const val VIDEO_FOCUS_NOTIFICATION: Int = 0x8008
    const val AUDIO_UNDERFLOW: Int = 0x800B
}

/** Ids on the input channel. */
object InputId {
    const val REPORT: Int = 0x8001
    const val KEY_BINDING_REQUEST: Int = 0x8002
    const val KEY_BINDING_RESPONSE: Int = 0x8003
}

/** Ids on the sensor channel. */
object SensorId {
    const val START_REQUEST: Int = 0x8001
    const val START_RESPONSE: Int = 0x8002
    const val BATCH: Int = 0x8003
    const val ERROR: Int = 0x8004
}

/** Media codec types as carried in setup and the service list. */
object CodecType {
    const val AUDIO_PCM: Int = 1
    const val VIDEO_H264_BP: Int = 3
}

/** Audio stream types of a media sink. Only MEDIA is used by Autobahn. */
object AudioStreamType {
    const val GUIDANCE: Int = 1
    const val SYSTEM: Int = 2
    const val MEDIA: Int = 3
    const val TELEPHONY: Int = 4
}

/** Video resolutions by enum value, as (width, height). */
object VideoResolution {
    private val sizes = mapOf(
        1 to (800 to 480), 2 to (1280 to 720), 3 to (1920 to 1080), 4 to (2560 to 1440), 5 to (3840 to 2160),
        6 to (720 to 1280), 7 to (1080 to 1920), 8 to (1440 to 2560), 9 to (2160 to 3840),
    )

    fun size(code: Int): Pair<Int, Int>? = sizes[code]

    fun code(width: Int, height: Int): Int? = sizes.entries.firstOrNull { it.value == (width to height) }?.key
}

/** Frame-rate enum: 1 = 60 fps, 2 = 30 fps. */
object VideoFrameRate {
    const val FPS_60: Int = 1
    const val FPS_30: Int = 2

    fun fps(code: Int): Int? = when (code) {
        FPS_60 -> 60
        FPS_30 -> 30
        else -> null
    }
}

/** Sensor types, which are also the field numbers of each reading in a sensor batch. */
object SensorType {
    const val LOCATION: Int = 1
    const val SPEED: Int = 3
    const val RPM: Int = 4
    const val ODOMETER: Int = 5
    const val FUEL: Int = 6
    const val PARKING_BRAKE: Int = 7
    const val GEAR: Int = 8
    const val NIGHT_MODE: Int = 10
    const val ENVIRONMENT: Int = 11
    const val DRIVING_STATUS: Int = 13

    /** Only shown to the person. Asked for last, so a car that is slow or refuses here delays nothing Park needs. */
    val CAR_DATA: List<Int> = listOf(FUEL, ODOMETER, ENVIRONMENT)

    /** The order the phone asks for them, one at a time, of those offered. */
    val REQUEST_ORDER: List<Int> = listOf(DRIVING_STATUS, SPEED, GEAR, PARKING_BRAKE, NIGHT_MODE) + CAR_DATA
}

/** Key codes: Android `KeyEvent` codes, plus Android Auto's own from 65 536. */
object KeyCode {
    const val HOME: Int = 3
    const val BACK: Int = 4
    const val CALL: Int = 5
    const val END_CALL: Int = 6
    const val DPAD_UP: Int = 19
    const val DPAD_DOWN: Int = 20
    const val DPAD_LEFT: Int = 21
    const val DPAD_RIGHT: Int = 22
    const val DPAD_CENTER: Int = 23
    const val ENTER: Int = 66

    /** The steering-wheel voice ("talk") button. */
    const val SEARCH: Int = 84
    const val MEDIA_PLAY_PAUSE: Int = 85
    const val MEDIA_STOP: Int = 86
    const val MEDIA_NEXT: Int = 87
    const val MEDIA_PREVIOUS: Int = 88
    const val MEDIA_REWIND: Int = 89
    const val MEDIA_FAST_FORWARD: Int = 90
    const val MEDIA_PLAY: Int = 126
    const val MEDIA_PAUSE: Int = 127

    /** The knob. It comes as a relative event with how many steps it turned, not as a press. */
    const val ROTARY_CONTROLLER: Int = 65536
    const val MEDIA: Int = 65537
    const val NAVIGATION: Int = 65538
    const val TEL: Int = 65540

    /** What the phone binds, of what the head unit offers. HOME is not offered by every car (the 2023 Accord). */
    val BOUND_BY_DEFAULT: List<Int> = listOf(
        BACK,
        HOME,
        MEDIA_PLAY_PAUSE,
        MEDIA_STOP,
        MEDIA_NEXT,
        MEDIA_PREVIOUS,
        MEDIA_REWIND,
        MEDIA_FAST_FORWARD,
        MEDIA_PLAY,
        MEDIA_PAUSE,
        DPAD_UP,
        DPAD_DOWN,
        DPAD_LEFT,
        DPAD_RIGHT,
        DPAD_CENTER,
        ENTER,
        ROTARY_CONTROLLER,
        SEARCH,
        MEDIA,
        NAVIGATION,
    )
}
