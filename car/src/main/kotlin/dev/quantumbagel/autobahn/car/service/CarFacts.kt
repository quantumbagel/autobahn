// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.output.VideoStats
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.AudioStreamType
import dev.quantumbagel.autobahn.link.message.CodecType
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.otherFieldNumbers
import dev.quantumbagel.autobahn.link.session.VideoFormat

/** What tells this car from another, besides its names. Every part may be missing, and all of it says whose car this is: never log it. */
data class CarMarks(
    /**
     * SHA-256 of the head unit's certificate. In this session's handshake it proved that it holds the certificate's private key.
     * The maker may have put the same key into many cars.
     */
    val certificate: String?,
    /** The Bluetooth address the head unit says it has. Nothing proves it. */
    val bluetooth: String?,
    /** Wireless: the address of the paired Bluetooth device this session was set up with, over a link that needs the key from pairing. */
    val paired: String?,
) {
    override fun toString(): String = "CarMarks(redacted)"
}

/** The state once service discovery has completed: who the car says it is, and the audio and picture formats it stated. */
internal fun ProjectionState.discovered(services: ServiceDiscoveryResponse, certificate: String?, paired: String?): ProjectionState =
    copy(
        carIdentity = services.identity, carMarks = CarMarks(certificate, services.bluetoothAddress, paired), audioFormats = CarAudioFormats.of(services), pictureOffer = CarPictureOffer.of(services),
        driverOnRight = services.driverOnRight,
        otherServices = services.services.flatMap { s -> runCatching { s.otherFieldNumbers }.getOrDefault(emptyList()) }.distinct().sorted(),
    )

/** A new attempt begins: what the previous car said is no longer about this one. */
internal fun ProjectionState.forgettingTheLastCar(): ProjectionState =
    copy(
        carIdentity = null, carMarks = null, audioFormats = null, pictureOffer = null, video = VideoStats(), output = null,
        loadChanges = emptyList(), driverOnRight = false, otherServices = emptyList(),
    )

/** One picture the car offers: the encoded [frame] and how much of it the car's screen leaves out. */
data class OfferedPicture(val frame: Size, val widthMargin: Int, val heightMargin: Int, val densityDpi: Int)

/**
 * The [pictures] in the car's service list that Autobahn can send, in the car's order, and its touchscreen's size.
 * [accepted]: those the car then agreed to, which are the ones to choose from; empty until a picture was started.
 */
data class CarPictureOffer(
    val pictures: List<OfferedPicture>,
    val touchscreen: Size?,
    val accepted: List<OfferedPicture> = emptyList(),
) {
    /** The different picture sizes to choose from. */
    val sizes: List<Size> get() = accepted.map { it.frame }.distinct()

    /** Whether the touchscreen can be read in two ways: over the shown part only, or over the whole frame. */
    val hasMargins: Boolean get() = accepted.any { it.widthMargin > 0 || it.heightMargin > 0 }

    /** Whether some margin cannot be split evenly, so the picture may sit one pixel off. */
    val hasOddMargin: Boolean get() = accepted.any { it.widthMargin % 2 == 1 || it.heightMargin % 2 == 1 }

    fun accepting(formats: List<VideoFormat>): CarPictureOffer =
        copy(accepted = formats.map { OfferedPicture(it.frame, it.widthMargin, it.heightMargin, it.densityDpi) }.distinct())

    companion object {
        fun of(services: ServiceDiscoveryResponse): CarPictureOffer {
            val sink = services.display?.mediaSink
            return CarPictureOffer(
                pictures = sink?.h264FormatIndices.orEmpty().mapNotNull { i ->
                    val format = sink?.videoConfigs?.get(i) ?: return@mapNotNull null
                    val (w, h) = format.size ?: return@mapNotNull null
                    OfferedPicture(Size(w, h), format.widthMargin, format.heightMargin, format.density)
                }.distinct(),
                touchscreen = services.input?.inputSource?.touchscreens?.firstOrNull()?.let { Size(it.width, it.height) },
            )
        }
    }
}

/** One playback route the car offers: what it is for ([streamType], an `AudioStreamType` value) and the PCM formats it takes. */
data class PlaybackSink(val streamType: Int?, val formats: List<AudioConfig>) {
    val isMedia: Boolean get() = streamType == AudioStreamType.MEDIA
}

/**
 * The audio formats the head unit stated in service discovery, known as soon as discovery completes, so a caller can
 * prepare audio (pick a synthesiser rate, size a buffer) without opening the microphone or playing anything.
 */
data class CarAudioFormats(
    /**
     * The format the car's microphone will deliver (its media-source service), or null when the car offers no
     * microphone. Opening the microphone returns frames in exactly this format.
     */
    val microphone: AudioConfig? = null,
    /** Every PCM playback sink the car offers, in the order it listed them. Empty when it offers none. */
    val playback: List<PlaybackSink> = emptyList(),
) {
    /**
     * The format `CarProjection.playReply` plays into: the first format of the first media sink (the stream the session
     * opens), or null when the car has no media audio sink. Replies in any other 16-bit PCM format are converted to it.
     */
    val reply: AudioConfig? get() = playback.firstOrNull { it.isMedia }?.formats?.firstOrNull()

    companion object {
        /** What [services] says. A car that states no audio at all gives `CarAudioFormats()`. */
        fun of(services: ServiceDiscoveryResponse): CarAudioFormats = CarAudioFormats(
            microphone = services.microphone?.mediaSource?.audioConfig,
            playback = services.services.mapNotNull { it.mediaSink }
                .filter { it.codecType == CodecType.AUDIO_PCM }
                .map { PlaybackSink(it.audioStreamType, it.audioConfigs) },
        )
    }
}
