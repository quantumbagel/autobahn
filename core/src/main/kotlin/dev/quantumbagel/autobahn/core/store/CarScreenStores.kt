// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** Where each car's own screen is kept, by the per-car key the host uses. */
interface CarScreenStores {
    /** The cars that have a screen of their own. */
    fun cars(): Set<String>

    /** The store of [car], with [first] as its screen when it has none yet. Throws [IOException] when it cannot be kept. */
    fun open(car: String, first: () -> ScreenDocument): ScreenStore

    fun forget(car: String)
}

class InMemoryCarScreenStores(private val clock: Clock) : CarScreenStores {
    private val stores = LinkedHashMap<String, ScreenStore>()

    override fun cars(): Set<String> = stores.keys.toSet()

    override fun open(car: String, first: () -> ScreenDocument): ScreenStore =
        stores.getOrPut(car) { InMemoryScreenStore(first(), clock) }

    override fun forget(car: String) {
        stores.remove(car)
    }
}

/**
 * One [FileScreenStore] per car, each in a directory of its own under [directory]`/`[DIRECTORY], beside the phone's
 * `screens.json`. That file does not change: a build that knows nothing of this reads the phone's screen and the saved
 * layouts exactly as before and leaves these directories alone, so nothing is lost going back or coming forward again.
 * A damaged car file is recovered by its own store and touches neither the phone's screen nor another car's.
 */
class FileCarScreenStores(
    directory: Path, private val clock: Clock, private val tiles: TileRegistry = TileRegistry.EMPTY,
) : CarScreenStores {
    private val root: Path = directory.resolve(DIRECTORY)

    override fun cars(): Set<String> {
        if (!Files.isDirectory(root)) return emptySet()
        val homes = Files.newDirectoryStream(root).use { it.toList() }
        return homes.mapNotNull { home ->
            try {
                String(Files.readAllBytes(home.resolve(KEY)), Charsets.UTF_8).takeIf { home(it) == home }
            } catch (e: IOException) {
                null
            }
        }.toSet()
    }

    override fun open(car: String, first: () -> ScreenDocument): ScreenStore {
        val home = home(car)
        Files.createDirectories(home)
        if (!Files.exists(home.resolve(KEY))) Files.write(home.resolve(KEY), car.toByteArray(Charsets.UTF_8))
        return FileScreenStore.open(home, clock, tiles, first)
    }

    override fun forget(car: String) {
        val home = home(car)
        if (!Files.isDirectory(home)) return
        Files.newDirectoryStream(home).use { files -> files.forEach(Files::delete) }
        Files.delete(home)
    }

    /** A key is what a car says about itself, of any length and with any characters, so its name on disk is a digest. */
    private fun home(car: String): Path {
        val digest = MessageDigest.getInstance("SHA-256").digest(car.toByteArray(Charsets.UTF_8))
        return root.resolve(digest.take(16).joinToString("") { "%02x".format(it) })
    }

    companion object {
        const val DIRECTORY: String = "cars"
        private const val KEY = "car"
    }
}
