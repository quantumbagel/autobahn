// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaSession as AndroidSession
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaArtworkTest {
    private fun bitmap(width: Int, height: Int, color: Int) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test
    fun albumArtWinsAndTheRetainedImageIsAnIndependentBoundedSquare() {
        val album = bitmap(900, 600, Color.BLUE)
        val metadata = MediaMetadata.Builder()
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, album)
            .putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap(64, 64, Color.RED))
            .build()
        val cover = requireNotNull(MediaArtwork.read(metadata))
        val image = cover.image.asAndroidBitmap()
        assertEquals(256, image.width)
        assertEquals(256, image.height)
        assertEquals(Color.BLUE, image.getPixel(0, 0))
        assertEquals(cover, MediaArtwork.read(metadata))
        album.eraseColor(Color.GREEN)
        assertEquals(Color.BLUE, image.getPixel(0, 0))
        assertNotEquals(cover, MediaArtwork.read(metadata))
    }

    @Test
    fun backgroundArtMustComeFromTheSameMediaSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val player = AndroidSession(context, "player")
        val other = AndroidSession(context, "other")
        try {
            val notification = Notification.Builder(context, "music")
                .setStyle(Notification.MediaStyle().setMediaSession(player.sessionToken))
                .setLargeIcon(bitmap(360, 320, Color.BLUE)).build()
            assertNull(MediaArtwork.read(context, notification, other.sessionToken))
            val cover = requireNotNull(MediaArtwork.read(context, notification, player.sessionToken))
            assertEquals(Color.BLUE, cover.image.asAndroidBitmap().getPixel(0, 0))
        } finally {
            player.release()
            other.release()
        }
    }

    @Test
    fun unusableArtFallsThroughToAnEmbeddedIconButNeverToALocation() {
        val icon = bitmap(48, 48, Color.GREEN)
        val metadata = MediaMetadata.Builder()
            .putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap(4097, 2, Color.RED))
            .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, icon)
            .build()
        val image = requireNotNull(MediaArtwork.read(metadata)).image.asAndroidBitmap()
        assertNotSame(icon, image)
        assertEquals(48, image.width)
        assertEquals(Color.GREEN, image.getPixel(0, 0))
        val locationOnly = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, "content://example/cover")
            .build()
        assertNull(MediaArtwork.read(locationOnly))
    }
}
