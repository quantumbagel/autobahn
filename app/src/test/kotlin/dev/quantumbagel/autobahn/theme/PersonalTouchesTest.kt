// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files

class PersonalTouchesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun theBackdropIsPlainInHighContrastAndForAPictureThisPhoneDoesNotHave() {
        val has = { name: String -> name == "user-1" }
        assertEquals(Backdrop.Plain, Backdrop.of(null, Appearance.DAY, has))
        assertEquals(Backdrop.BuiltIn(BuiltInWallpaper.GRID), Backdrop.of("builtin-grid", Appearance.NIGHT, has))
        assertEquals(Backdrop.Picture("user-1"), Backdrop.of("user-1", Appearance.DAY, has))
        assertEquals(Backdrop.Missing("user-2"), Backdrop.of("user-2", Appearance.DAY, has))
        for (name in listOf("builtin-dusk", "user-1", "user-2")) {
            assertEquals(Backdrop.Plain, Backdrop.of(name, Appearance.HIGH_CONTRAST, has))
        }
        // Every built-in name is a valid document wallpaper reference.
        BuiltInWallpaper.entries.forEach { assertTrue(it.id, ScreenLimits.WALLPAPER.matches(it.id)) }
    }

    @Test
    fun aPickedPictureIsDecodedSmallerAndFittedToTheLongestSideWithoutUpscaling() {
        assertEquals(1, WallpaperScaling.sampleSize(1920, 1080))
        assertEquals(2, WallpaperScaling.sampleSize(4032, 3024))
        assertEquals(4, WallpaperScaling.sampleSize(8000, 6000))
        assertEquals(1920 to 1440, WallpaperScaling.target(4032, 3024))
        assertEquals(1080 to 1920, WallpaperScaling.target(2160, 3840))
        assertEquals(800 to 600, WallpaperScaling.target(800, 600))
        val (w, h) = WallpaperScaling.target(2016, 1512)
        assertTrue(maxOf(w, h) <= WallpaperStore.MAX_SIDE)
    }

    @Test
    fun theStoreKeepsOnlyNamedPicturesUnderTheCapAndPrunesAllButTheOnesInUse() {
        val dir = folder.root.toPath().resolve("wallpapers")
        val store = WallpaperStore(dir)
        assertFalse(store.exists("user-1"))
        assertTrue(store.exists("builtin-dusk"))
        val a = store.put(byteArrayOf(1, 2, 3))
        val b = store.put(byteArrayOf(4, 5))
        assertTrue(ScreenLimits.WALLPAPER.matches(a))
        assertTrue(store.exists(a) && store.exists(b))
        try {
            store.put(ByteArray(WallpaperStore.MAX_BYTES + 1))
            throw AssertionError("an oversized picture was stored")
        } catch (expected: IOException) {
        }
        val c = store.put(byteArrayOf(6))
        store.prune(setOf(c, b))
        assertFalse(store.exists(a))
        assertTrue(store.exists(b) && store.exists(c))
        // Names are never paths: anything that is not a user-<n> name is not looked up on disk.
        assertNull(store.path("../screens/current"))
        assertNull(store.path("builtin-dusk"))
        assertEquals(2L, Files.list(dir).use { it.count() })
    }

    @Test
    fun systemFontScaleIsHonouredWithinItsRangeOnTopOfTheDocumentsChoice() {
        assertEquals(1.0f, TextScaling.effective(1.0, 1.0f), 1e-6f)
        assertEquals("Android's largest size is followed", 2f, TextScaling.effective(1.0, 2.0f), 1e-6f)
        assertEquals("both together end there too", 2f, TextScaling.effective(1.5, 2.0f), 1e-6f)
        assertEquals(0.85f, TextScaling.effective(1.0, 0.5f), 1e-6f)
        assertEquals(1.5f * 1.15f, TextScaling.effective(1.5, 1.15f), 1e-6f)
    }

    @Test
    fun aTilesTextGrowsWithAndroidsOnlyAsFarAsItsWindowHasRoomForItsLabels() {
        val least = DpSize(200.0, 140.0)
        assertEquals("room for all of it", 2f, TextScaling.inWindow(2f, 1.0, 400.0, 280.0, least), 1e-6f)
        assertEquals("as far as the shorter side goes", 1.5f, TextScaling.inWindow(2f, 1.0, 900.0, 210.0, least), 1e-6f)
        assertEquals("never below the person's own choice", 1.15f, TextScaling.inWindow(2f, 1.15, 210.0, 150.0, least), 1e-6f)
        assertEquals("a smaller size is left alone", 0.85f, TextScaling.inWindow(0.85f, 1.0, 900.0, 900.0, least), 1e-6f)
        assertEquals(1, labelLines(LARGE_TEXT_FROM))
        assertEquals(2, labelLines(2f))
    }

    @Test
    fun theSystemBarsGetDarkIconsOnlyOnTheDayTheme() {
        assertTrue(ThemeResolver.lightBackground(ThemeResolver.palette(Appearance.DAY, "#3D7BFF")))
        assertFalse(ThemeResolver.lightBackground(ThemeResolver.palette(Appearance.NIGHT, "#3D7BFF")))
        assertFalse(ThemeResolver.lightBackground(ThemeResolver.palette(Appearance.HIGH_CONTRAST, "#3D7BFF")))
    }
}
