// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.replace
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The backgrounds drawn behind the dashboard. A document names one in `ThemeRef.wallpaper`; nothing else is stored in
 * it. [BUILT_IN] ones are drawn in code (no bundled images); a picked picture is copied into app-private storage as
 * `user-<n>`, downscaled and size-capped by the platform side before it is written here. Profiles carry the **name
 * only**: a profile imported on another phone shows no picture until one is picked there.
 */
enum class BuiltInWallpaper(val id: String) {
    DUSK("builtin-dusk"),
    GRID("builtin-grid"),
    CONTOURS("builtin-contours"),
    ;

    companion object {
        fun of(name: String?): BuiltInWallpaper? = entries.firstOrNull { it.id == name }
    }
}

/**
 * Where picked pictures are kept, by name. Not thread-confined; every call is a small file operation. A picture is
 * written through `:vehicle`'s [StoreFiles.replace] (forced to storage before the rename), under a name no picture in
 * [dir] has yet, so two picks never replace each other whatever [now] says.
 */
class WallpaperStore(
    private val dir: Path,
    private val files: StoreFiles = StoreFiles.SYSTEM,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun exists(name: String): Boolean =
        BuiltInWallpaper.of(name) != null || (valid(name) && Files.isRegularFile(dir.resolve("$name.$EXT")))

    fun path(name: String): Path? = dir.resolve("$name.$EXT").takeIf { valid(name) && Files.isRegularFile(it) }

    /** Stores an already downscaled JPEG and returns its name; refuses anything over [MAX_BYTES]. */
    @Synchronized
    fun put(jpeg: ByteArray): String {
        if (jpeg.isEmpty() || jpeg.size > MAX_BYTES) throw IOException("the picture is ${jpeg.size / 1024} KB; at most ${MAX_BYTES / 1024} KB")
        files.createDirectories(dir)
        // Time-based for readability; the first number no stored picture uses, so nothing is ever replaced.
        val start = now() % NAME_RANGE
        val name = generateSequence(start) { (it + 1) % NAME_RANGE }.take(MAX_TRIES)
            .map { "user-$it" }
            .firstOrNull { !files.exists(dir.resolve("$it.$EXT")) }
            ?: throw IOException("no free picture name; remove a picture first")
        files.replace(dir.resolve("$name.$EXT"), jpeg)
        return name
    }

    /**
     * Removes every picked picture except those in [keep]: the one just picked and the one it replaced (so Undo of
     * the theme change still finds its picture).
     */
    fun prune(keep: Set<String>) {
        if (!Files.isDirectory(dir)) return
        Files.list(dir).use { files ->
            files.filter { it.fileName.toString().removeSuffix(".$EXT") !in keep }.forEach { Files.deleteIfExists(it) }
        }
    }

    private fun valid(name: String) = ScreenLimits.WALLPAPER.matches(name) && name.startsWith("user-")

    companion object {
        /** Longest side of a stored picture, in px. */
        const val MAX_SIDE: Int = 1920

        const val MAX_BYTES: Int = 2 * 1024 * 1024
        private const val EXT = "jpg"

        /** `user-<n>` with n below this stays within the document's wallpaper name limit. */
        private const val NAME_RANGE = 1_000_000_000L
        private const val MAX_TRIES = 10_000
    }
}

/** What the renderer draws behind the dashboard for a document's wallpaper name. */
sealed interface Backdrop {
    data object Plain : Backdrop

    data class BuiltIn(val wallpaper: BuiltInWallpaper) : Backdrop

    /** A picked picture kept as [name] in the [WallpaperStore]. */
    data class Picture(val name: String) : Backdrop

    /** The document names a picture this phone does not have (an imported profile): plain, and the page says so. */
    data class Missing(val name: String) : Backdrop

    companion object {
        /**
         * [name] on [appearance]. High contrast always draws plain: contrast comes before decoration. A picture is
         * drawn only when [exists] says the store has it.
         */
        fun of(name: String?, appearance: Appearance, exists: (String) -> Boolean): Backdrop = when {
            name == null || appearance == Appearance.HIGH_CONTRAST -> Plain
            BuiltInWallpaper.of(name) != null -> BuiltIn(BuiltInWallpaper.of(name)!!)
            exists(name) -> Picture(name)
            else -> Missing(name)
        }
    }
}

/** How a picked picture is shrunk before it is stored: a power-of-two decode, then an exact fit to [WallpaperStore.MAX_SIDE]. */
object WallpaperScaling {
    /** The largest power of two that keeps the decoded picture at least [max] on its longer side. */
    fun sampleSize(width: Int, height: Int, max: Int = WallpaperStore.MAX_SIDE): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= max) sample *= 2
        return sample
    }

    /** [width] × [height] scaled down (never up) so the longer side is at most [max], aspect kept. */
    fun target(width: Int, height: Int, max: Int = WallpaperStore.MAX_SIDE): Pair<Int, Int> {
        val longer = maxOf(width, height)
        if (longer <= max || longer <= 0) return width to height
        val f = max.toDouble() / longer
        return maxOf(1, Math.round(width * f).toInt()) to maxOf(1, Math.round(height * f).toInt())
    }
}

/** The dashboard's text size: the document's choice times Android's font size, together no more than [LARGEST]. */
object TextScaling {
    /** Pane minimums are validated at the document's scale; Android's own size is honoured within this range. */
    val SYSTEM_RANGE: ClosedFloatingPointRange<Float> = 0.85f..2f

    /** As large as Android's own sizes go. Larger still, the windows would hold single words. */
    const val LARGEST: Float = 2f

    fun effective(documentScale: Double, systemFontScale: Float): Float =
        (documentScale.toFloat() * systemFontScale.coerceIn(SYSTEM_RANGE.start, SYSTEM_RANGE.endInclusive))
            .coerceAtMost(LARGEST)

    /**
     * [effective] inside one window. A tile is laid out for [least] times its text size, and only the document's part of
     * that is checked when a layout is edited: Android's larger text is followed as far as the window has room, so that
     * no label is cut off, and never below the document's own size.
     */
    fun inWindow(effective: Float, documentScale: Double, widthDp: Double, heightDp: Double, least: DpSize): Float =
        effective.coerceAtMost(maxOf(documentScale, minOf(widthDp / least.width, heightDp / least.height)).toFloat())
}
