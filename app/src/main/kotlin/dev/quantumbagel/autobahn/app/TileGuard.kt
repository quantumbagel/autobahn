// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import kotlinx.coroutines.flow.StateFlow

/**
 * Knows which tile was being drawn when drawing failed. Compose cannot catch a failure in the middle of a composition,
 * so a tile that fails takes the process (or the car's picture) down; this says whose fault it was, and the tile stays
 * stopped until the person tries it again.
 *
 * A tile's first drawing is bracketed by [enter] and [leave]. Later only the part that changed is drawn again, or it is
 * measured or painted, outside the brackets; then the tile is the one whose renderer is in the stack trace ([owners]).
 */
class TileGuard(private val starts: StartGuard) {
    val stopped: StateFlow<Set<String>> get() = starts.stopped

    /** Tile id to the class that draws it. */
    @Volatile
    var owners: Map<String, String> = emptyMap()

    private var drawing: String? = null
    private var drawingOn: Thread? = null

    @Synchronized
    fun enter(tile: String) {
        drawing = tile
        drawingOn = Thread.currentThread()
    }

    @Synchronized
    fun leave(tile: String) {
        if (drawing == tile) drawing = null
    }

    /** The tile [e] came from when it was thrown on [thread], or null when it was none. Stops it. */
    @Synchronized
    fun blame(e: Throwable, thread: Thread = Thread.currentThread()): String? {
        val tile = drawing.takeIf { drawingOn === thread } ?: ownerOf(e)
        drawing = null
        tile?.let(starts::stop)
        return tile
    }

    fun retry(tile: String) = starts.retry(tile)

    private fun ownerOf(e: Throwable): String? = generateSequence(e) { it.cause }.take(8)
        .flatMap { it.stackTrace.asSequence() }
        .firstNotNullOfOrNull { frame ->
            // Also the file's class ("…Kt") and the classes and lambdas inside either.
            owners.entries.firstOrNull { frame.className.startsWith(it.value) }?.key
        }
}
