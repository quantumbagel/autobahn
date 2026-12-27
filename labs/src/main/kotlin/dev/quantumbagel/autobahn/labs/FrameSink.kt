// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import java.util.concurrent.atomic.AtomicInteger

/**
 * An ImageReader that stands in for the encoder: it counts frames the display produced and checks, with a
 * cheap sampled luma variance, whether they are more than a uniform fill. Pixels are analysed in memory
 * and never written to disk.
 */
class FrameSink(val width: Int, val height: Int, handler: Handler) : AutoCloseable {
    val reader: ImageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)
    private val frameCount = AtomicInteger()
    private val nonUniformCount = AtomicInteger()
    private val lock = Any()
    private var closed = false

    @Volatile
    var maxVariance = 0.0
        private set

    @Volatile
    var lastVariance = 0.0
        private set

    /** Hash of the sampled pixels of the latest frame; changes when anything visible changes. */
    @Volatile
    var lastHash = 0L
        private set

    val frames: Int get() = frameCount.get()
    val nonUniformFrames: Int get() = nonUniformCount.get()

    init {
        reader.setOnImageAvailableListener(
            { r ->
                // close() takes the same lock, so the reader is never torn down while a frame is being read.
                synchronized(lock) {
                    if (!closed) {
                        try {
                            val image = r.acquireLatestImage()
                            if (image != null) {
                                try {
                                    analyze(image)
                                } finally {
                                    image.close()
                                }
                            }
                        } catch (_: IllegalStateException) {
                            // The reader was closed underneath us; the frame is simply not counted.
                        }
                    }
                }
            },
            handler,
        )
    }

    fun resetCounters() {
        frameCount.set(0)
        nonUniformCount.set(0)
        maxVariance = 0.0
    }

    private fun analyze(image: Image) {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        var n = 0
        var sum = 0.0
        var sumSq = 0.0
        var hash = -0x340d631b7bdddcdbL
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                val offset = y * rowStride + x * pixelStride
                val r = buffer.get(offset).toInt() and 0xFF
                val g = buffer.get(offset + 1).toInt() and 0xFF
                val b = buffer.get(offset + 2).toInt() and 0xFF
                val luma = (r * 299 + g * 587 + b * 114) / 1000.0
                n++
                sum += luma
                sumSq += luma * luma
                hash = (hash xor ((r shl 16 or (g shl 8) or b).toLong())) * 0x100000001b3L
                x += SAMPLE_STEP
            }
            y += SAMPLE_STEP
        }
        val mean = sum / n
        val variance = sumSq / n - mean * mean
        frameCount.incrementAndGet()
        lastVariance = variance
        lastHash = hash
        if (variance > UNIFORM_VARIANCE_LIMIT) {
            nonUniformCount.incrementAndGet()
            if (variance > maxVariance) maxVariance = variance
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            reader.close()
        }
    }

    private companion object {
        const val SAMPLE_STEP = 8

        /** Luma variance above this is treated as "something is drawn", below as a uniform fill. */
        const val UNIFORM_VARIANCE_LIMIT = 0.5
    }
}
