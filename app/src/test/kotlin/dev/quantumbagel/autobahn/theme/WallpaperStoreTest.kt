// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.talk.FaultyStoreFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files

/** Picked pictures are kept apart and survive a cut; names never collide. */
class WallpaperStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun picturesPickedInTheSameMillisecondNeverReplaceEachOther() {
        val store = WallpaperStore(folder.root.toPath().resolve("wallpapers"))
        val names = (1..20).map { store.put(byteArrayOf(it.toByte())) }
        assertEquals(names.toString(), 20, names.toSet().size)
        names.forEachIndexed { i, n ->
            assertArrayEquals(n, byteArrayOf((i + 1).toByte()), Files.readAllBytes(store.path(n)!!))
        }
    }

    @Test
    fun aClockThatStandsStillOrWrapsStillGivesFreshNames() {
        val store = WallpaperStore(folder.root.toPath().resolve("wallpapers"), now = { 999_999_999L })
        assertEquals("user-999999999", store.put(byteArrayOf(1)))
        assertEquals("user-0", store.put(byteArrayOf(2)))
        assertEquals("user-1", store.put(byteArrayOf(3)))
        assertTrue(store.exists("user-999999999") && store.exists("user-0") && store.exists("user-1"))
    }

    @Test
    fun aPictureIsForcedToStorageBeforeItIsRenamedAndACutLeavesNoPicture() {
        val files = FaultyStoreFiles()
        val store = WallpaperStore(folder.root.toPath().resolve("wallpapers"), files, now = { 5L })
        assertEquals("user-5", store.put(byteArrayOf(1, 2)))
        assertEquals(listOf("user-5.jpg.tmp"), files.writes)

        for (step in listOf(FaultyStoreFiles.Step.WRITE, FaultyStoreFiles.Step.FSYNC, FaultyStoreFiles.Step.RENAME)) {
            files.broken = step
            assertThrows(step.name, IOException::class.java) { store.put(byteArrayOf(3)) }
            files.broken = null
            assertFalse(step.name, store.exists("user-6"))
            assertArrayEquals(step.name, byteArrayOf(1, 2), Files.readAllBytes(store.path("user-5")!!))
        }
    }
}
