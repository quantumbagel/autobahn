// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import dev.quantumbagel.autobahn.car.output.EncodedUnit
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Average Y, U, V of a small square of a decoded frame. */
data class Yuv(val y: Int, val u: Int, val v: Int) {
    /** Strongly blue: high Cb, low-ish Cr. */
    val blue: Boolean get() = u > 170 && v < 150

    /** Strongly red: high Cr, low-ish Cb. */
    val red: Boolean get() = v > 170 && u < 150

    val neutral: Boolean get() = u in 108..148 && v in 108..148
}

class DecodedFrame(val ptsMicros: Long, val samples: List<Yuv>)

/**
 * Decodes an H.264 stream (codec config first) with a real `MediaCodec` decoder into an `ImageReader`, one frame at a
 * time, and samples [points] (frame pixels) of every decoded picture.
 */
object H264Decode {
    private fun decoderName(): String? = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
        .let { list -> (list.firstOrNull { !it.isHardwareAccelerated } ?: list.firstOrNull())?.name }

    fun decode(units: List<EncodedUnit>, width: Int, height: Int, points: List<Pair<Int, Int>>): List<DecodedFrame> {
        val thread = HandlerThread("h264-check").also { it.start() }
        val images = LinkedBlockingQueue<List<Yuv>>()
        val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 3)
        reader.setOnImageAvailableListener({ r ->
            r.acquireNextImage()
                ?.let { img -> img.use { images.put(points.map { p -> sample(it, p.first, p.second) }) } }
        }, Handler(thread.looper))
        val codec = decoderName()?.let { MediaCodec.createByCodecName(it) }
            ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val out = ArrayList<DecodedFrame>()
        try {
            codec.configure(
                MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height),
                reader.surface,
                null,
                0
            )
            codec.start()
            val info = MediaCodec.BufferInfo()
            fun drain(untilEos: Boolean) {
                while (true) {
                    val idx = codec.dequeueOutputBuffer(info, if (untilEos) 50_000 else 5_000)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (untilEos) continue else return
                    }
                    if (idx < 0) continue
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val render = info.size > 0
                    val pts = info.presentationTimeUs
                    codec.releaseOutputBuffer(idx, render)
                    if (render) images.poll(3, TimeUnit.SECONDS)?.let { out += DecodedFrame(pts, it) }
                    if (eos) return
                }
            }
            for (u in units) {
                var inIdx: Int
                do {
                    inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx < 0) drain(false)
                } while (inIdx < 0)
                codec.getInputBuffer(inIdx)!!.apply {
                    clear()
                    put(u.bytes)
                }
                codec.queueInputBuffer(
                    inIdx, 0, u.bytes.size, u.ptsMicros,
                    if (u.isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0,
                )
                drain(false)
            }
            var eosIdx: Int
            do {
                eosIdx = codec.dequeueInputBuffer(10_000)
                if (eosIdx < 0) drain(false)
            } while (eosIdx < 0)
            codec.queueInputBuffer(eosIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            reader.close()
            thread.quitSafely()
        }
        return out
    }

    private fun sample(img: Image, x: Int, y: Int, r: Int = 3): Yuv {
        val crop = img.cropRect
        val cx = (x + crop.left).coerceIn(r, img.width - 1 - r)
        val cy = (y + crop.top).coerceIn(r, img.height - 1 - r)
        fun plane(i: Int, px: Int, py: Int): Int {
            val p = img.planes[i]
            return p.buffer.get(py * p.rowStride + px * p.pixelStride).toInt() and 0xFF
        }

        var ys = 0
        var us = 0
        var vs = 0
        var n = 0
        for (dy in -r..r) for (dx in -r..r) {
            val px = cx + dx
            val py = cy + dy
            ys += plane(0, px, py)
            us += plane(1, px / 2, py / 2)
            vs += plane(2, px / 2, py / 2)
            n++
        }
        return Yuv(ys / n, us / n, vs / n)
    }
}
