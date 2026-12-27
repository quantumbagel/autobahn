// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.core.screen.ScreenNames

/**
 * One car on the Car screen page's "Screen each car opens with": [key] is the per-car key, [name] what the head unit
 * called itself when it is connected now, [chosen] the named screen picked for it (null: the one used last there), and
 * [missing] the picked name when that screen no longer exists (it is then skipped on connect, not guessed).
 */
data class CarDefaultRow(
    val key: String,
    val name: String?,
    val connected: Boolean,
    val chosen: String?,
    val missing: String?,
)

/**
 * How a remembered car is named on the Car page when it is not connected: only its stored key is left. A key of a car
 * that named itself becomes its words; a car that did not is told apart by its display size; anything else is
 * [Unnamed]. Never invented: the words are the ones the car sent, as stored.
 */
sealed interface CarLabel {
    data class Named(val text: String) : CarLabel
    data class UnnamedDisplay(val widthPx: Int, val heightPx: Int) : CarLabel
    data object Unnamed : CarLabel
}

object CarDefaultScreens {
    private val PICTURE = Regex("""picture:(\d+)x(\d+)@\d+""")

    /**
     * [CarLabel] of a per-car key: `make/model/year` (`:vehicle`'s form; an `unknown` year is left out),
     * `partial:k=v;…` and `car:k=v;…` (the parts' values in order), or `picture:WxH@dpi` (the display size).
     */
    fun label(key: String): CarLabel {
        PICTURE.matchEntire(key)?.let { m ->
            return CarLabel.UnnamedDisplay(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        val words = when {
            key.startsWith("partial:") || key.startsWith("car:") ->
                key.substringAfter(':').split(';').mapNotNull { it.substringAfter('=', "").takeIf(String::isNotBlank) }

            '/' in key -> key.split('/').let { parts ->
                if (parts.size == 3 && parts[2] == "unknown") parts.take(2) else parts
            }.filter { it.isNotBlank() }

            else -> listOf(key).filter { it.isNotBlank() }
        }
        return if (words.isEmpty()) CarLabel.Unnamed else CarLabel.Named(words.joinToString(" "))
    }

    /** The connected car first (even before anything is remembered for it), then every remembered car by key. */
    fun rows(
        remembered: Map<String, CarPreference>,
        connectedKey: String?,
        connectedName: String?,
        namedScreens: List<String>,
    ): List<CarDefaultRow> {
        fun row(key: String, connected: Boolean): CarDefaultRow {
            val wanted = remembered[key]?.defaultScreen
            val exists = wanted?.let { w -> namedScreens.firstOrNull { ScreenNames.same(it, w) } }
            return CarDefaultRow(
                key = key,
                name = if (connected) connectedName else null,
                connected = connected,
                chosen = exists,
                missing = wanted.takeIf { it != null && exists == null },
            )
        }

        val others = remembered.keys.filter { it != connectedKey }.sorted().map { row(it, false) }
        return listOfNotNull(connectedKey?.let { row(it, true) }) + others
    }
}
