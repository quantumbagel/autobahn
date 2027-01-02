// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Rect
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.AudioStreamType
import dev.quantumbagel.autobahn.link.message.CodecType
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.InputSourceService
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.MediaSinkService
import dev.quantumbagel.autobahn.link.message.MediaSourceService
import dev.quantumbagel.autobahn.link.message.SensorSourceService
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.TouchScreenConfig
import dev.quantumbagel.autobahn.link.message.VideoConfig
import dev.quantumbagel.autobahn.link.message.VideoFrameRate
import dev.quantumbagel.autobahn.link.message.VideoResolution
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.toBlob
import kotlin.math.roundToLong

/** One audio sink the simulated head unit offers. */
data class AudioSink(val streamType: Int, val format: AudioConfig)

/**
 * What a simulated head unit offers. Service ids double as channel numbers. Presets are synthetic: they reproduce the
 * shapes in our notes (a 1744×720 picture in a 1920×1080 frame; an 800×480 compact car; an Accord-like key
 * list without HOME) and nothing recorded from a real car.
 */
data class HeadUnitProfile(
    val name: String,
    val frame: Size,
    val widthMargin: Int,
    val heightMargin: Int,
    val densityDpi: Int,
    val frameRate: Int = VideoFrameRate.FPS_30,
    /** Null: a head unit without a touchscreen, driven by its knob and keys ([keycodes]) alone. */
    val touchscreen: Size?,
    val touchConvention: TouchConvention = TouchConvention.SHOWN_AREA,
    val keycodes: List<Int>,
    val audioSinks: List<AudioSink> = listOf(AudioSink(AudioStreamType.MEDIA, AudioConfig(48_000, 16, 2))),
    val microphone: AudioConfig? = AudioConfig(16_000, 16, 1),
    val sensors: List<Int> = listOf(
        SensorType.DRIVING_STATUS,
        SensorType.SPEED,
        SensorType.GEAR,
        SensorType.PARKING_BRAKE,
        SensorType.NIGHT_MODE,
        SensorType.FUEL,
        SensorType.ODOMETER,
        SensorType.ENVIRONMENT,
    ),
    val ackWindow: Int = 4,
    val protocolMajor: Int = 1,
    val protocolMinor: Int = 7,
    val displayService: Int = 1,
    val audioService: Int = 2,
    val inputService: Int = 3,
    val microphoneService: Int = 4,
    val sensorService: Int = 5,
    /**
     * What this head unit says about itself in service discovery. Synthetic: made-up names (no real manufacturer or
     * model), distinct per preset so tests can tell two simulated cars apart. `identity = HeadUnitIdentity()` is a head
     * unit that says nothing.
     */
    val identity: HeadUnitIdentity = SYNTHETIC_IDENTITY,
    /** `ServiceDiscoveryResponse.driverPosition`; null: it says nothing, as the presets do. */
    val driverPosition: Int? = null,
    /** How it behaves: [HeadUnitBehavior.BENCH_LIKE] (the simulator as it always was) unless a test says otherwise. */
    val behavior: HeadUnitBehavior = HeadUnitBehavior.BENCH_LIKE,
) {
    init {
        requireNotNull(VideoResolution.code(frame.width, frame.height)) { "no resolution code for $frame" }
    }

    /** The shown part of the frame; with Autobahn's Fill policy also where its picture goes. */
    val visible: Rect get() = requireNotNull(PicturePlacement.fill(frame, widthMargin, heightMargin)).picture

    val placement: PicturePlacement get() = requireNotNull(PicturePlacement.fill(frame, widthMargin, heightMargin))

    /** Frame pixel → touchscreen units, as this head unit's panel would report a finger there. */
    fun frameToTouch(fx: Int, fy: Int): Pair<Int, Int> {
        val panel = checkNotNull(touchscreen) { "$name has no touchscreen" }
        fun axis(f: Int, touchLen: Int, visStart: Int, visLen: Int, frameLen: Int): Int = when (touchConvention) {
            TouchConvention.SHOWN_AREA -> ((f - visStart).toDouble() * (touchLen - 1) / (visLen - 1)).roundToLong()
                .toInt()

            TouchConvention.FULL_FRAME -> (f.toDouble() * (touchLen - 1) / (frameLen - 1)).roundToLong().toInt()
        }
        return axis(fx, panel.width, visible.x, visible.width, frame.width) to
                axis(fy, panel.height, visible.y, visible.height, frame.height)
    }

    /**
     * The video formats offered: the profile's frame first, then (with [HeadUnitBehavior.smallerFormats]) the smaller
     * standard landscape sizes, each with margins that keep the shown part's shape and a density scaled with it.
     */
    fun videoFormats(): List<VideoConfig> {
        val codec = if (behavior.codecOnFormatsOnly) CodecType.VIDEO_H264_BP else null
        val main = VideoConfig(
            VideoResolution.code(frame.width, frame.height)!!, frameRate, widthMargin, heightMargin, densityDpi,
            codec = codec,
        )
        if (!behavior.smallerFormats) return listOf(main)
        val shownW = (frame.width - widthMargin).toLong()
        val shownH = (frame.height - heightMargin).toLong()
        val fitting = listOf(1280 to 720, 800 to 480).filter { (w, h) -> w < frame.width && h < frame.height }
        val smaller = fitting.map { (w, h) ->
            // The largest area of the shown shape that fits w×h.
            val fitW = minOf(w.toLong(), h * shownW / shownH).toInt()
            val fitH = minOf(h.toLong(), w * shownH / shownW).toInt()
            VideoConfig(
                VideoResolution.code(w, h)!!, frameRate, w - fitW, h - fitH, densityDpi * h / frame.height,
                codec = codec,
            )
        }
        return listOf(main) + smaller
    }

    fun services(): ServiceDiscoveryResponse {
        val list = ArrayList<ServiceDescriptor>()
        list += ServiceDescriptor(
            displayService,
            mediaSink = MediaSinkService(
                if (behavior.codecOnFormatsOnly) 0 else CodecType.VIDEO_H264_BP,
                videoConfigs = videoFormats(),
                displayId = if (behavior.codecOnFormatsOnly) 0 else null,
                displayType = 0,
            ),
        )
        audioSinks.forEachIndexed { i, sink ->
            list += ServiceDescriptor(
                if (i == 0) audioService else 20 + i,
                mediaSink = MediaSinkService(CodecType.AUDIO_PCM, sink.streamType, audioConfigs = listOf(sink.format)),
            )
        }
        list += ServiceDescriptor(
            inputService,
            inputSource = InputSourceService(
                keycodes,
                listOfNotNull(touchscreen?.let { TouchScreenConfig(it.width, it.height, 1) }),
            )
        )
        microphone?.let {
            list += ServiceDescriptor(
                microphoneService,
                mediaSource = MediaSourceService(CodecType.AUDIO_PCM, it)
            )
        }
        if (sensors.isNotEmpty()) list += ServiceDescriptor(sensorService, sensorSource = SensorSourceService(sensors))
        if (behavior.extraServices) list += extraServices()
        return ServiceDiscoveryResponse(
            list,
            make = identity.make,
            model = identity.model,
            year = identity.year,
            headUnitMake = identity.headUnitMake,
            headUnitModel = identity.headUnitModel,
            softwareBuild = identity.softwareBuild,
            softwareVersion = identity.softwareVersion,
            displayName = identity.displayName,
            headUnitInfo = if (behavior.extraServices) identity.copy(displayName = null) else null,
            driverPosition = driverPosition,
        )
    }

    /** The service list as sent: [services], plus (with [HeadUnitBehavior.extraServices]) top-level fields not read. */
    fun serviceListBytes(): ByteArray {
        val body = services().encode()
        if (!behavior.extraServices) return body
        // Field 16, shaped like a ping configuration (four small numbers): synthetic values, never read by Autobahn.
        return body + ProtoWriter.encode { message(16) { uint32(1, 2_500); uint32(2, 900); uint32(3, 150); uint32(4, 4) } }
    }

    /**
     * Services a real list carries beside picture, sound, touch and sensors, and a second audio sink; contents synthetic. Ids are clear of the profile's own.
     */
    private fun extraServices(): List<ServiceDescriptor> {
        fun other(id: Int, build: ProtoWriter.() -> Unit) = ServiceDescriptor(id, otherFields = ProtoWriter.encode(build).toBlob())
        val used = setOf(displayService, audioService, inputService, microphoneService, sensorService)
        val ids = (40..60).filter { it !in used }.iterator()
        return listOf(
            // Bluetooth-like: an address of the locally administered, all-zero kind, and two numbers.
            other(ids.next()) { message(6) { string(1, "02:00:00:00:00:01"); int32(2, 1); int32(2, 4) } },
            // A vendor extension: a made-up name and an opaque payload.
            other(ids.next()) { message(12) { string(1, "dev.example.simulated.extension"); bytes(2, ByteArray(12) { it.toByte() }) } },
            // Where a car shows what plays, turns (every 500 ms at most) and calls by itself.
            other(ids.next()) { message(9) {} },
            other(ids.next()) { message(8) { int32(1, 500); int32(2, 1) } },
            other(ids.next()) { message(10) {} },
            // A guidance speaker: an audio sink Autobahn does not use.
            ServiceDescriptor(
                ids.next(),
                mediaSink = MediaSinkService(CodecType.AUDIO_PCM, AudioStreamType.GUIDANCE, listOf(AudioConfig(16_000, 16, 1))),
            ),
        )
    }

    /**
     * The same shape, behaving as [HeadUnitBehavior.REAL_SHAPED]: version 4.1, a video window larger than the bench's and
     * a different audio one (12 and 20, synthetic values), and service ids spread out as a real list's are (none of them
     * the evidence's own numbers).
     */
    fun realShaped(): HeadUnitProfile = copy(
        name = "$name-real-shaped",
        protocolMajor = 4,
        protocolMinor = 1,
        ackWindow = 12,
        behavior = HeadUnitBehavior.REAL_SHAPED,
        displayService = 26,
        audioService = 6,
        inputService = 27,
        microphoneService = 11,
        sensorService = 2,
    )

    companion object {
        /** Made-up values for a profile that does not set its own; "Testmark" and "Simhead" are not real makes. */
        val SYNTHETIC_IDENTITY: HeadUnitIdentity = HeadUnitIdentity(
            make = "Testmark",
            model = "Simulated Car",
            year = "2026",
            headUnitMake = "Simhead",
            headUnitModel = "SH-0",
            softwareBuild = "sim-build-0",
            softwareVersion = "0.0.0-sim",
            displayName = "Simulated Car",
        )

        private val FULL_KEYS = listOf(
            KeyCode.BACK,
            KeyCode.HOME,
            KeyCode.SEARCH,
            KeyCode.MEDIA_PLAY_PAUSE,
            KeyCode.MEDIA_NEXT,
            KeyCode.MEDIA_PREVIOUS,
            KeyCode.MEDIA,
            KeyCode.NAVIGATION,
        )

        /** 1744×720 picture inside a 1920×1080 frame (margins 176/360), touchscreen 1744×720, 240 dpi. */
        val WIDE: HeadUnitProfile = HeadUnitProfile(
            name = "wide", frame = Size(1920, 1080), widthMargin = 176, heightMargin = 360, densityDpi = 240,
            touchscreen = Size(1744, 720), keycodes = FULL_KEYS,
            identity = SYNTHETIC_IDENTITY.copy(
                model = "Wide Sedan", year = "2026", headUnitModel = "SH-W1", displayName = "Simulated Wide Sedan",
            ),
        )

        /** 800×480 frame, no margins, touchscreen 800×480, 160 dpi. */
        val COMPACT: HeadUnitProfile = HeadUnitProfile(
            name = "compact", frame = Size(800, 480), widthMargin = 0, heightMargin = 0, densityDpi = 160,
            touchscreen = Size(800, 480), keycodes = FULL_KEYS,
            identity = SYNTHETIC_IDENTITY.copy(
                model = "Compact Hatch",
                year = "2024",
                headUnitModel = "SH-C1",
                displayName = "Simulated Compact Hatch",
            ),
        )

        /** The wide shape with the key list our notes give for the 2023 Accord: no HOME. */
        val WIDE_NO_HOME: HeadUnitProfile = WIDE.copy(
            name = "wide-no-home",
            identity = WIDE.identity.copy(
                model = "Wide Sedan LE", headUnitModel = "SH-W1-LE", displayName = "Simulated Wide Sedan LE",
            ),
            keycodes = listOf(
                KeyCode.BACK,
                KeyCode.SEARCH,
                KeyCode.MEDIA_NEXT,
                KeyCode.MEDIA_PREVIOUS,
                KeyCode.MEDIA_PLAY,
                KeyCode.MEDIA_PAUSE,
                KeyCode.MEDIA,
                KeyCode.NAVIGATION,
                KeyCode.TEL
            ),
        )

        /**
         * The wide shape with the key list without HOME, behaving as [HeadUnitBehavior.REAL_SHAPED] (see
         * [realShaped]); its sensor service offers, as a real list does, kinds Autobahn does not ask for besides those
         * it does (a synthetic list). Synthetic identity.
         */
        val REAL_SHAPED: HeadUnitProfile = WIDE_NO_HOME.realShaped().copy(
            name = "real-shaped",
            sensors = listOf(1, 3, 5, 7, 8, 10, 13, 15, 17),
            identity = SYNTHETIC_IDENTITY.copy(
                model = "Shaped Sedan", year = "2025", headUnitModel = "SH-R1", displayName = "Simulated Shaped Sedan",
            ),
        )

        /**
         * The wide shape without a touchscreen: a knob that turns, tilts four ways and is pressed, with Back, Home and
         * the voice key beside it. Synthetic, like the others: no recording of a real knob car exists here.
         */
        val WIDE_NO_TOUCH: HeadUnitProfile = WIDE.copy(
            name = "wide-no-touch",
            touchscreen = null,
            identity = WIDE.identity.copy(
                model = "Wide Sedan Knob", headUnitModel = "SH-W1-K", displayName = "Simulated Wide Sedan Knob",
            ),
            keycodes = listOf(
                KeyCode.ROTARY_CONTROLLER,
                KeyCode.DPAD_UP,
                KeyCode.DPAD_DOWN,
                KeyCode.DPAD_LEFT,
                KeyCode.DPAD_RIGHT,
                KeyCode.DPAD_CENTER,
                KeyCode.BACK,
                KeyCode.HOME,
                KeyCode.SEARCH,
                KeyCode.MEDIA_NEXT,
                KeyCode.MEDIA_PREVIOUS,
            ),
        )

        /**
         * The bench-like presets with a touchscreen. [WIDE_NO_TOUCH] and [REAL_SHAPED] are apart: one takes no touch, the
         * other's behaviour, not its shape, differs.
         */
        val PRESETS: List<HeadUnitProfile> = listOf(WIDE, COMPACT, WIDE_NO_HOME)
    }
}
