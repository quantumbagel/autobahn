// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import dev.quantumbagel.autobahn.link.wire.Blob
import dev.quantumbagel.autobahn.link.wire.Fields
import dev.quantumbagel.autobahn.link.wire.ProtoReader
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.WireError
import dev.quantumbagel.autobahn.link.wire.raw
import dev.quantumbagel.autobahn.link.wire.toBlob

/** One video format a display accepts. Margins are the columns/rows of the encoded frame it does not show. */
data class VideoConfig(
    val resolution: Int,
    val frameRate: Int = VideoFrameRate.FPS_30,
    val widthMargin: Int = 0,
    val heightMargin: Int = 0,
    val density: Int = 160,
    val realDensity: Int? = null,
    val codec: Int? = null,
) {
    val size: Pair<Int, Int>? get() = VideoResolution.size(resolution)

    fun encode(w: ProtoWriter) {
        w.int32(1, resolution)
        w.int32(2, frameRate)
        w.uint32(3, widthMargin)
        w.uint32(4, heightMargin)
        w.uint32(5, density)
        realDensity?.let { w.uint32(9, it) }
        codec?.let { w.int32(10, it) }
    }

    companion object {
        fun decode(b: ByteArray): VideoConfig {
            val f = Fields(b)
            return VideoConfig(
                f.int(1) ?: 0,
                f.int(2) ?: 0,
                f.int(3) ?: 0,
                f.int(4) ?: 0,
                f.int(5) ?: 0,
                f.int(9),
                f.int(10)
            )
        }
    }
}

data class AudioConfig(val sampleRate: Int, val bitsPerSample: Int, val channels: Int) {
    fun encode(w: ProtoWriter) {
        w.uint32(1, sampleRate)
        w.uint32(2, bitsPerSample)
        w.uint32(3, channels)
    }

    /** Bytes per second of interleaved PCM in this format. */
    val bytesPerSecond: Int get() = sampleRate * channels * (bitsPerSample / 8)

    companion object {
        fun decode(b: ByteArray): AudioConfig {
            val f = Fields(b)
            return AudioConfig(f.int(1) ?: 0, f.int(2) ?: 0, f.int(3) ?: 0)
        }
    }
}

/**
 * A display (video formats) or a speaker route (audio codec + stream type). [codecType] is the sink's
 * `available_type`, 0 when the head unit leaves it out: a display may name its codec there once, or only on each of
 * its formats ([VideoConfig.codec]), as the earlier project's car and Google's desktop head unit do.
 */
data class MediaSinkService(
    val codecType: Int,
    val audioStreamType: Int? = null,
    val audioConfigs: List<AudioConfig> = emptyList(),
    val videoConfigs: List<VideoConfig> = emptyList(),
    val displayId: Int? = null,
    val displayType: Int? = null,
) {
    /** The codec of one format: its own if it names one, else the sink's; null when neither does. */
    fun codecOf(format: VideoConfig): Int? = format.codec ?: codecType.takeIf { it != 0 }

    /** Positions in [videoConfigs] of the formats whose codec ([codecOf]) is H.264 Baseline, in the unit's order. */
    val h264FormatIndices: List<Int>
        get() = videoConfigs.indices.filter { codecOf(videoConfigs[it]) == CodecType.VIDEO_H264_BP }

    /** A main display (type main, or not given) with at least one H.264 Baseline format, wherever it names the codec. */
    val isMainDisplay: Boolean get() = (displayType ?: DISPLAY_MAIN) == DISPLAY_MAIN && h264FormatIndices.isNotEmpty()
    val isMediaAudio: Boolean get() = codecType == CodecType.AUDIO_PCM && audioStreamType == AudioStreamType.MEDIA

    fun encode(w: ProtoWriter) {
        if (codecType != 0) w.int32(1, codecType)
        audioStreamType?.let { w.int32(2, it) }
        audioConfigs.forEach { c -> w.message(3) { c.encode(this) } }
        videoConfigs.forEach { c -> w.message(4) { c.encode(this) } }
        displayId?.let { w.uint32(6, it) }
        displayType?.let { w.int32(7, it) }
    }

    companion object {
        /** Display types: 0 main, 1 instrument cluster, 2 auxiliary. */
        const val DISPLAY_MAIN: Int = 0

        fun decode(b: ByteArray): MediaSinkService {
            val f = Fields(b)
            return MediaSinkService(
                f.int(1) ?: 0,
                f.int(2),
                f.messages(3, AudioConfig::decode),
                f.messages(4, VideoConfig::decode),
                f.int(6),
                f.int(7),
            )
        }
    }
}

/** The head unit's microphone. */
data class MediaSourceService(val codecType: Int, val audioConfig: AudioConfig?) {
    fun encode(w: ProtoWriter) {
        w.int32(1, codecType)
        audioConfig?.let { c -> w.message(2) { c.encode(this) } }
    }

    companion object {
        fun decode(b: ByteArray): MediaSourceService {
            val f = Fields(b)
            return MediaSourceService(f.int(1) ?: 0, f.message(2, AudioConfig::decode))
        }
    }
}

data class TouchScreenConfig(val width: Int, val height: Int, val type: Int? = null)

/** Touchscreens and the key codes the head unit can send. */
data class InputSourceService(
    val keycodes: List<Int>,
    val touchscreens: List<TouchScreenConfig>,
    val displayId: Int? = null
) {
    fun encode(w: ProtoWriter) {
        keycodes.forEach { w.int32(1, it) }
        touchscreens.forEach { t ->
            w.message(2) {
                int32(1, t.width)
                int32(2, t.height)
                t.type?.let { int32(3, it) }
            }
        }
        displayId?.let { w.uint32(5, it) }
    }

    companion object {
        fun decode(b: ByteArray): InputSourceService {
            val f = Fields(b)
            return InputSourceService(
                f.repeatedInts(1),
                f.messages(2) { tb ->
                    val t = Fields(tb)
                    TouchScreenConfig(t.int(1) ?: 0, t.int(2) ?: 0, t.int(3))
                },
                f.int(5),
            )
        }
    }
}

data class SensorSourceService(val sensorTypes: List<Int>) {
    fun encode(w: ProtoWriter) {
        sensorTypes.forEach { t -> w.message(1) { int32(1, t) } }
    }

    companion object {
        fun decode(b: ByteArray): SensorSourceService =
            SensorSourceService(Fields(b).messages(1) { Fields(it).int(1) ?: 0 })
    }
}

/**
 * One entry of the service list. Its [id] is also the channel number. Services this code does not use (Bluetooth but for its address,
 * navigation status, vendor …) keep their fields in [otherFields], re-encoded verbatim.
 */
data class ServiceDescriptor(
    val id: Int,
    val sensorSource: SensorSourceService? = null,
    val mediaSink: MediaSinkService? = null,
    val inputSource: InputSourceService? = null,
    val mediaSource: MediaSourceService? = null,
    val otherFields: Blob = Blob.EMPTY,
) {
    fun encode(w: ProtoWriter) {
        w.int32(1, id)
        sensorSource?.let { s -> w.message(2) { s.encode(this) } }
        mediaSink?.let { s -> w.message(3) { s.encode(this) } }
        inputSource?.let { s -> w.message(4) { s.encode(this) } }
        mediaSource?.let { s -> w.message(5) { s.encode(this) } }
        ProtoReader.fields(otherFields.toByteArray()).forEach { w.raw(it) }
    }

    companion object {
        fun decode(b: ByteArray): ServiceDescriptor {
            val f = Fields(b)
            val other = ProtoWriter.encode { f.unknown(setOf(1, 2, 3, 4, 5)).forEach { raw(it) } }
            return ServiceDescriptor(
                f.int(1) ?: throw WireError.Malformed("service without an id"),
                f.message(2, SensorSourceService::decode),
                f.message(3, MediaSinkService::decode),
                f.message(4, InputSourceService::decode),
                f.message(5, MediaSourceService::decode),
                other.toBlob(),
            )
        }
    }
}

/**
 * The Bluetooth address the head unit says its hands-free side has (field 6, its field 1), in capitals; null when it gives
 * none or something else. Only a claim: nothing in the session proves it.
 */
private val ServiceDescriptor.bluetoothAddress: String?
    get() = runCatching { Fields(otherFields.toByteArray()).message(6) { Fields(it).string(1) } }.getOrNull()
        ?.trim()?.uppercase()?.takeIf(BLUETOOTH_ADDRESS::matches)

private val BLUETOOTH_ADDRESS = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")

/** The numbers of the fields this code does not read, for a diagnosis. */
val ServiceDescriptor.otherFieldNumbers: List<Int>
    get() = ProtoReader.fields(otherFields.toByteArray()).map { it.number }.distinct()

/**
 * The head unit's service list. Read leniently ([Fields]): a service without an id, or whose own fields are not
 * protobuf, is left out and counted in [skippedServices]; only a list that is not protobuf at all is refused.
 */
data class ServiceDiscoveryResponse(
    val services: List<ServiceDescriptor>,
    val make: String? = null,
    val model: String? = null,
    val year: String? = null,
    val headUnitMake: String? = null,
    val headUnitModel: String? = null,
    val softwareBuild: String? = null,
    val softwareVersion: String? = null,
    val displayName: String? = null,
    /**
     * The head-unit info block (field 17), which newer head units fill as well as, or instead of, the top-level
     * fields: make 1, model 2, year 3, head-unit make 5 and model 6, software build 7 and version 8. Field 4 of the block
     * is a vehicle id and is never read. [identity] takes each part from the top level and falls back on this. Null when
     * the block is absent or is not protobuf (it then says nothing; the services do not depend on it).
     */
    val headUnitInfo: HeadUnitIdentity? = null,
    /**
     * Where the driver sits: 0 left, [DRIVER_RIGHT] right, 2 in the middle; null when the head unit does not say. From
     * public descriptions of field 6, not from a car: see `PROVENANCE.md` for what older receivers mean by it.
     */
    val driverPosition: Int? = null,
    /** Services left out because they had no id or their fields were not protobuf. */
    val skippedServices: Int = 0,
) : LinkMessage {
    override val id: Int get() = ControlId.SERVICE_DISCOVERY_RESPONSE
    override fun encode(): ByteArray = ProtoWriter.encode {
        services.forEach { s -> message(1) { s.encode(this) } }
        make?.let { string(2, it) }
        model?.let { string(3, it) }
        year?.let { string(4, it) }
        driverPosition?.let { int32(6, it) }
        headUnitMake?.let { string(7, it) }
        headUnitModel?.let { string(8, it) }
        softwareBuild?.let { string(9, it) }
        softwareVersion?.let { string(10, it) }
        displayName?.let { string(14, it) }
        headUnitInfo?.let { i ->
            message(17) {
                i.make?.let { string(1, it) }
                i.model?.let { string(2, it) }
                i.year?.let { string(3, it) }
                i.headUnitMake?.let { string(5, it) }
                i.headUnitModel?.let { string(6, it) }
                i.softwareBuild?.let { string(7, it) }
                i.softwareVersion?.let { string(8, it) }
            }
        }
    }

    /**
     * What the head unit says about itself (every part may be missing). Each part is the top-level field, or, when that
     * is missing or blank, the same part of [headUnitInfo]. See [HeadUnitIdentity] for how to treat it.
     */
    val identity: HeadUnitIdentity
        get() {
            fun pick(top: String?, info: String?): String? = if (HeadUnitIdentity.clean(top) != null) top else info ?: top
            val i = headUnitInfo
            return HeadUnitIdentity(
                make = pick(make, i?.make),
                model = pick(model, i?.model),
                year = pick(year, i?.year),
                headUnitMake = pick(headUnitMake, i?.headUnitMake),
                headUnitModel = pick(headUnitModel, i?.headUnitModel),
                softwareBuild = pick(softwareBuild, i?.softwareBuild),
                softwareVersion = pick(softwareVersion, i?.softwareVersion),
                displayName = displayName,
            )
        }

    /**
     * The list without anything that says whose car this is: no text at all, and of the fields this code does not read
     * (a Bluetooth service carries the car's address, a vendor one a name) only their numbers. Long lists are cut.
     */
    fun shape(): ServiceDiscoveryResponse = ServiceDiscoveryResponse(
        services.take(MAX_SHAPE).map { s ->
            s.copy(
                sensorSource = s.sensorSource?.let { SensorSourceService(it.sensorTypes.take(MAX_SHAPE)) },
                mediaSink = s.mediaSink?.let {
                    it.copy(audioConfigs = it.audioConfigs.take(MAX_SHAPE), videoConfigs = it.videoConfigs.take(MAX_SHAPE))
                },
                inputSource = s.inputSource?.let {
                    it.copy(keycodes = it.keycodes.take(MAX_SHAPE), touchscreens = it.touchscreens.take(MAX_SHAPE))
                },
                otherFields = ProtoWriter.encode {
                    ProtoReader.fields(s.otherFields.toByteArray()).map { it.number }.distinct().take(MAX_SHAPE)
                        .forEach { varint(it, 0) }
                }.toBlob(),
            )
        },
        driverPosition = driverPosition,
        skippedServices = skippedServices,
    )

    /** What the head unit says its own Bluetooth address is. It tells one car from another of the same kind: never log it. */
    val bluetoothAddress: String? get() = services.firstNotNullOfOrNull { it.bluetoothAddress }

    /** Only a head unit that says so has its driver on the right. */
    val driverOnRight: Boolean get() = driverPosition == DRIVER_RIGHT

    /** The services Autobahn uses, chosen as the notes describe: the first of each kind. */
    val display: ServiceDescriptor? get() = services.firstOrNull { it.mediaSink?.isMainDisplay == true }

    /** A touchscreen if there is one, else a service with keys alone: a car driven by a knob or a pad has no other input. */
    val input: ServiceDescriptor?
        get() = services.firstOrNull { it.inputSource?.touchscreens?.isNotEmpty() == true }
            ?: services.firstOrNull { it.inputSource?.keycodes?.isNotEmpty() == true }
    val mediaAudio: ServiceDescriptor? get() = services.firstOrNull { it.mediaSink?.isMediaAudio == true }
    val microphone: ServiceDescriptor? get() = services.firstOrNull { it.mediaSource?.codecType == CodecType.AUDIO_PCM }
    val sensors: ServiceDescriptor? get() = services.firstOrNull { it.sensorSource != null }

    /** Where the car shows what plays, turns and calls by itself. Their fields are 9, 8 and 10. */
    val playbackStatus: ServiceDescriptor? get() = offering(9)
    val navigationStatus: ServiceDescriptor? get() = offering(8)
    val phoneStatus: ServiceDescriptor? get() = offering(10)

    /** The least time between two updates of a turn, as the car asks for it. */
    val turnMillis: Int
        get() = navigationStatus?.let { s -> runCatching { Fields(s.otherFields.toByteArray()).message(8) { Fields(it).int(1) } }.getOrNull() } ?: 0

    private fun offering(field: Int) = services.firstOrNull { s -> runCatching { field in s.otherFieldNumbers }.getOrDefault(false) }

    /**
     * Service ids and which identity parts are present, never the car's text (it says which car the person drives;
     * see [HeadUnitIdentity]), so a log line of this or of a `CarEvent.ServicesDiscovered` is safe.
     */
    override fun toString(): String =
        "ServiceDiscoveryResponse(services=${services.map { it.id }}, identity=$identity, skippedServices=$skippedServices)"

    /** When [display] is null: what the list lacks, in words for a diagnosis detail (no text of the car's in it). */
    fun whyNoDisplay(): String {
        val video = services.mapNotNull { it.mediaSink }.filter { it.videoConfigs.isNotEmpty() }
        if (video.isEmpty()) return "no service has video formats (${services.size} services)"
        val main = video.filter { (it.displayType ?: MediaSinkService.DISPLAY_MAIN) == MediaSinkService.DISPLAY_MAIN }
        if (main.isEmpty()) return "no main display (display types ${video.map { it.displayType }})"
        val codecs = main.flatMap { s -> s.videoConfigs.map { s.codecOf(it) } }.distinct()
        return "no H.264 Baseline format on the main display (codecs named: $codecs)"
    }

    companion object {
        /** Longer than any list seen; a hostile one is cut here before it is stored. */
        private const val MAX_SHAPE = 48

        const val DRIVER_RIGHT: Int = 1

        fun decode(body: ByteArray): ServiceDiscoveryResponse {
            val f = Fields(body)
            var skipped = 0
            val services = f.messages(1) { b ->
                try {
                    ServiceDescriptor.decode(b)
                } catch (e: WireError) {
                    skipped++ // counted, and the rest of the list is still usable
                    null
                }
            }.filterNotNull()
            val info = try {
                f.message(17) { b ->
                    val i = Fields(b)
                    HeadUnitIdentity(
                        make = i.string(1), model = i.string(2), year = i.string(3),
                        headUnitMake = i.string(5), headUnitModel = i.string(6),
                        softwareBuild = i.string(7), softwareVersion = i.string(8),
                    )
                }
            } catch (e: WireError) {
                null // an unreadable info block says nothing; the services do not depend on it
            }
            return ServiceDiscoveryResponse(
                services,
                f.string(2),
                f.string(3),
                f.string(4),
                f.string(7),
                f.string(8),
                f.string(9),
                f.string(10),
                f.string(14),
                info,
                f.int(6),
                skipped,
            )
        }
    }
}
