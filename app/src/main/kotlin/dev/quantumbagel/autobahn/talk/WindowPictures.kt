// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import android.graphics.Bitmap
import android.os.SystemClock
import dev.quantumbagel.autobahn.assistant.android.ports.WindowPicture
import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Pictures of an app's window for the assistant. They are in memory only: nothing here writes one down. */
internal object WindowPictures {
    /** Enough to read a button's words, and about 800 tokens. */
    private const val LONGEST_PX = 1_024
    private const val QUALITY = 75

    /** Side of the grid that tells whether something moved. */
    private const val GRID = 16

    /** Two looks this far apart are compared. A page that slides in moves clearly in that time. */
    private const val LOOK_MS = 200L

    /** A game's page is there by then. What moves after that moves for ever. */
    private const val STILL_MS = 1_800L

    /** Of 255. A figure that breathes in the middle of a game's page is less, a page that slides in is far more. */
    private const val MOVED = 6

    /** What [pane] shows once it stands still. On the main thread. */
    suspend fun of(pane: AppPaneController): WindowPicture? {
        val until = SystemClock.uptimeMillis() + STILL_MS
        var last = glance(pane)
        while (SystemClock.uptimeMillis() < until) {
            delay(LOOK_MS)
            val now = glance(pane) ?: break
            val moved = last?.let { it.differs(now) >= MOVED } != false
            last = now
            if (!moved) break
        }
        val size = pane.displaySize ?: return null
        val shown = pane.picture(LONGEST_PX) ?: pane.picture(LONGEST_PX) ?: return null
        return withContext(Dispatchers.Default) {
            val out = ByteArrayOutputStream()
            if (!shown.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) return@withContext null
            WindowPicture(Picture(out.toByteArray(), shown.width, shown.height, look(shown)), size.width, size.height)
        }
    }

    /** Only how bright it is where, to compare. */
    private suspend fun glance(pane: AppPaneController): Picture? = pane.picture(GRID * 4)?.let { Picture(ByteArray(0), it.width, it.height, look(it)) }

    /** How bright [picture] is in each field of a grid. */
    private fun look(picture: Bitmap): ByteArray {
        val small = Bitmap.createScaledBitmap(picture, GRID, GRID, true)
        val pixels = IntArray(GRID * GRID)
        small.getPixels(pixels, 0, GRID, 0, 0, GRID, GRID)
        return ByteArray(pixels.size) { i ->
            val p = pixels[i]
            (((p shr 16 and 0xff) * 3 + (p shr 8 and 0xff) * 6 + (p and 0xff)) / 10).toByte()
        }
    }
}
