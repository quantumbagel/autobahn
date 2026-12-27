// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import dev.quantumbagel.autobahn.app.SafeStart
import dev.quantumbagel.autobahn.theme.WallpaperStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Which photos are left after another one was picked. */
class BackgroundPhotosTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { WallpaperStore(folder.root.toPath().resolve("wallpapers"), now = { 1L }) }

    @Test
    fun aSafeStartNeverDeletesThePhotoOfTheSavedLayout() {
        val saved = store.put(byteArrayOf(1))
        val picked = store.put(byteArrayOf(2))
        // The stand-in document has no photo, so it cannot say that the saved one is still needed.
        dropUnusedPhotos(store, picked, SafeStart.layout().theme.wallpaper, safeStart = true)
        assertTrue(store.exists(saved))
        assertTrue(store.exists(picked))
    }

    @Test
    fun otherwiseTheNewPhotoAndTheOneUndoNeedsStay() {
        val older = store.put(byteArrayOf(1))
        val replaced = store.put(byteArrayOf(2))
        val picked = store.put(byteArrayOf(3))
        dropUnusedPhotos(store, picked, replaced, safeStart = false)
        assertFalse(store.exists(older))
        assertTrue(store.exists(replaced))
        assertTrue(store.exists(picked))
    }
}
