// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.store.CarScreenStores
import dev.quantumbagel.autobahn.core.store.FileCarScreenStores
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryCarScreenStores
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import java.io.IOException
import java.nio.file.Path

/** Why the saved screens are not exactly what was last written. */
sealed interface StoreProblem {
    /** `:core` moved an unreadable file aside and opened the backup or the default; [detail] is its own account. */
    data class Recovered(val detail: String) : StoreProblem

    /** The directory could not be used at all; this session runs on an in-memory store. */
    data class Unavailable(val detail: String) : StoreProblem
}

/** The phone's screens in [store], and where each car's own current layout is kept in [cars]. */
data class OpenedStore(
    val store: ScreenStore, val problem: StoreProblem?, val cars: CarScreenStores = InMemoryCarScreenStores(Clock.SYSTEM),
)

object Storage {
    /**
     * Opens `:core`'s file store in [directory] (the app's private files). Never throws: a corrupt file is recovered by
     * the store itself and reported; an unusable directory falls back to memory so Home still opens. Stored windows of
     * our own that are not in [tiles] are left out.
     */
    fun open(directory: Path, clock: Clock, tiles: TileRegistry, defaults: () -> ScreenDocument): OpenedStore = try {
        val store = FileScreenStore.open(directory, clock, tiles, defaults)
        val problem = (store.loadReport as? LoadReport.Recovered)?.let {
            StoreProblem.Recovered("${it.problem}. Opened ${it.recoveredFrom} instead.")
        }
        OpenedStore(store, problem, FileCarScreenStores(directory, clock, tiles))
    } catch (e: IOException) {
        inMemory(clock, defaults, e)
    } catch (e: RuntimeException) {
        // Whatever is wrong with the files, without a store there would be no Home at all.
        inMemory(clock, defaults, e)
    }

    private fun inMemory(clock: Clock, defaults: () -> ScreenDocument, e: Exception) =
        OpenedStore(InMemoryScreenStore(defaults(), clock), StoreProblem.Unavailable(e.message ?: e.javaClass.simpleName))
}
