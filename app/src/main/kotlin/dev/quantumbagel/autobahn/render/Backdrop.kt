// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.BuiltInWallpaper
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor

/**
 * Pictures the renderer draws but does not own: a picked wallpaper and pinned apps' icons. Both are loaded on demand,
 * off the main thread, and may be absent; the renderer then draws plain or a monogram. Hosts without them (tests)
 * use [NONE].
 */
interface DashboardImages {
    /** The picked wallpaper [name], decoded, or null when this phone does not have it. */
    suspend fun wallpaper(name: String): ImageBitmap?

    /** [packageName]'s launcher icon, or null (not installed or not visible to Autobahn). */
    suspend fun appIcon(packageName: String): ImageBitmap?

    /** [appIcon] if it was loaded before, without waiting. */
    fun readyIcon(packageName: String): ImageBitmap? = null

    companion object {
        val NONE: DashboardImages = object : DashboardImages {
            override suspend fun wallpaper(name: String): ImageBitmap? = null
            override suspend fun appIcon(packageName: String): ImageBitmap? = null
        }
    }
}

/** Whether panes are drawn slightly see-through so a wallpaper shows (never in high contrast). */
internal fun wallpaperShows(name: String?, palette: Palette): Boolean =
    name != null && palette.appearance != Appearance.HIGH_CONTRAST

/**
 * The layer behind the panes: nothing, one of the built-in backgrounds drawn in code (flat bands, a grid, contour
 * rings in the palette's own colours; no bundled images, nothing animated), or the picked picture under a scrim in
 * the background colour so text over it keeps its contrast. High contrast always draws nothing.
 */
@Composable
internal fun BackdropLayer(name: String?, palette: Palette, images: DashboardImages) {
    if (name == null || !wallpaperShows(name, palette)) return
    val builtIn = BuiltInWallpaper.of(name)
    if (builtIn != null) {
        Canvas(Modifier.fillMaxSize()) { drawBuiltIn(builtIn, palette) }
        return
    }
    val picture by produceState<ImageBitmap?>(null, name) { value = images.wallpaper(name) }
    picture?.let {
        Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(palette.background.toColor().copy(alpha = SCRIM)))
    }
}

private const val SCRIM = 0.5f

private fun DrawScope.drawBuiltIn(wallpaper: BuiltInWallpaper, palette: Palette) {
    val line = palette.outline.toColor()
    val accent = palette.accent.toColor()
    when (wallpaper) {
        // Three flat bands along the bottom, the accent at low strength: a horizon, not a gradient.
        BuiltInWallpaper.DUSK -> {
            val band = size.height * 0.14f
            listOf(0.07f, 0.11f, 0.16f).forEachIndexed { i, alpha ->
                val top = size.height - band * (3 - i)
                drawRect(accent.copy(alpha = alpha), Offset(0f, top), Size(size.width, band))
            }
        }

        BuiltInWallpaper.GRID -> {
            val step = 40.dp.toPx()
            val c = line.copy(alpha = 0.35f)
            var x = 0f
            while (x <= size.width) {
                drawLine(c, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                x += step
            }
            var y = 0f
            while (y <= size.height) {
                drawLine(c, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                y += step
            }
        }

        BuiltInWallpaper.CONTOURS -> {
            val step = 56.dp.toPx()
            val centre = Offset(size.width, size.height)
            val c: Color = line.copy(alpha = 0.4f)
            var r = step
            val far = size.width + size.height
            while (r < far) {
                drawCircle(c, radius = r, center = centre, style = Stroke(width = 1.5.dp.toPx()))
                r += step
            }
        }
    }
}
