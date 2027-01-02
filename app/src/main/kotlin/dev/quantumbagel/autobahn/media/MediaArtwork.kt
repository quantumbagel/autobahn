// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadata
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream

/** An owned, software-backed cover for both the phone and car canvases. Never retain a publisher's bitmap. */
class MediaArtwork private constructor(private val cover: Bitmap) {
    internal val image = cover.asImageBitmap()

    // MediaController may parcel a fresh bitmap on every poll, even for an unchanged track.
    override fun equals(other: Any?): Boolean =
        this === other || (other is MediaArtwork && cover.sameAs(other.cover))

    override fun hashCode(): Int = cover.width

    /** For the car's own displays. Small: a Honda Accord of 2026 flashes a logo at each new cover, and for longer the bigger it is. */
    fun jpeg(): ByteArray? = ByteArrayOutputStream().use { out ->
        val small = if (cover.width <= CAR_EDGE) cover else Bitmap.createScaledBitmap(cover, CAR_EDGE, CAR_EDGE, true)
        out.takeIf { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }?.toByteArray()
    }

    internal companion object {
        const val MAX_EDGE = 256
        private const val CAR_EDGE = 64
        private const val MAX_SOURCE_BYTES = 32 * 1024 * 1024
        private val keys = listOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART,
            MediaMetadata.METADATA_KEY_ART,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON,
        )

        /** Only embedded bitmaps. A bad entry must not hide the track or prevent the next fallback. */
        fun read(metadata: MediaMetadata): MediaArtwork? = keys.firstNotNullOfOrNull { key ->
            try {
                metadata.getBitmap(key)?.takeUnless { it.isRecycled }?.let(::thumbnail)
            } catch (_: RuntimeException) {
                null
            }
        }

        private fun thumbnail(source: Bitmap): MediaArtwork? {
            if (source.allocationByteCount > MAX_SOURCE_BYTES) return null
            val crop = coverCrop(source.width, source.height) ?: return null
            // Software canvases cannot draw hardware bitmaps. Never make a full-size staging copy of a large one.
            val input = if (source.config == Bitmap.Config.HARDWARE) {
                if (maxOf(source.width, source.height) > MAX_EDGE) return null
                source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else source
            val edge = crop.edge.coerceAtMost(MAX_EDGE)
            val target = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            val src = Rect(crop.left, crop.top, crop.left + crop.edge, crop.top + crop.edge)
            Canvas(target).drawBitmap(input, src, Rect(0, 0, edge, edge), Paint(Paint.FILTER_BITMAP_FLAG))
            return MediaArtwork(target)
        }
    }
}

internal data class CoverCrop(val left: Int, val top: Int, val edge: Int)

internal fun coverCrop(width: Int, height: Int): CoverCrop? {
    if (width !in 1..4096 || height !in 1..4096) return null
    val edge = minOf(width, height)
    return CoverCrop((width - edge) / 2, (height - edge) / 2, edge)
}
