// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import java.text.Normalizer

/** What somebody means who names something to play. Code decides it from what the app found, so that nothing plays by a guess. */
internal object NamedMedia {
    /** [one] is clearly meant. Without it, [among] is what there is to choose from. */
    class Found(val one: MediaItem?, val among: List<MediaItem>)

    private const val MOST = 5
    private val MARKS = Regex("\\p{M}+")
    private val ARTICLES = setOf("the", "a", "an")
    private val BETWEEN = setOf("by", "from", "von", "de", "di", "van", "par", "per")
    private val KINDS = mapOf(
        "song" to MediaKind.TRACK, "track" to MediaKind.TRACK, "album" to MediaKind.ALBUM, "artist" to MediaKind.ARTIST,
        "band" to MediaKind.ARTIST, "playlist" to MediaKind.PLAYLIST, "podcast" to MediaKind.PODCAST, "episode" to MediaKind.EPISODE,
    )

    /** "Chlorine (Live)", "Chlorine - Remastered 2019": the same song to whoever asks for it. */
    private val VERSION = Regex("\\s*(\\(|\\[| - ).*$")

    /** What stands between an artist and more about the song in one line. */
    private val PARTS = Regex(" [\u2022\u00b7|-] |,")

    private fun words(text: String?): List<String> {
        val all = PersonWords.of(text?.let { Normalizer.normalize(it, Normalizer.Form.NFD).replace(MARKS, "") }).map { it.replace("'", "") }
        return all.filter { it !in ARTICLES }.ifEmpty { all }
    }

    /** [name] is what [title] is called, or that with its [artist]. */
    private fun calls(name: List<String>, title: String?, artist: String?): Boolean {
        val called = words(title).ifEmpty { return false }
        val by = words(artist)
        return name == called || called.all { it in name } && name.all { it in called || it in by || it in BETWEEN || it in KINDS }
    }

    /** [name] without what only says what kind of thing it is, for an app that looks for every word. Null when that leaves it as it was. */
    fun bare(name: String): String? {
        val all = PersonWords.of(name)
        return all.filter { it !in ARTICLES && it !in BETWEEN && it !in KINDS }.takeIf { it.isNotEmpty() && it.size < all.size }?.joinToString(" ")
    }

    fun of(name: String, items: List<MediaItem>): Found {
        val said = words(name)
        val playable = items.filter { it.playable }
        val called = playable.filter { calls(said, it.title, it.artist) }
            .ifEmpty { playable.filter { calls(said, it.title.replace(VERSION, ""), it.artist) } }
        val kind = said.firstNotNullOfOrNull(KINDS::get)
        val meant = called.filter { it.kind == kind }.ifEmpty { called }
        // On a single and on an album it is one song to the person, and the app lists the one it would play first.
        if (meant.isNotEmpty() && meant.map { words(it.artist?.split(PARTS)?.first()) }.distinct().size == 1) return Found(meant.first(), meant)
        if (meant.isNotEmpty()) return Found(null, meant.take(MOST))
        val telling = said.filter { it !in BETWEEN && it !in KINDS }.ifEmpty { said }
        val fitting = playable.filter { item -> telling.all { it in words(item.title) || it in words(item.artist) } }
        return Found(fitting.singleOrNull(), fitting.ifEmpty { playable }.take(MOST))
    }

    /** What plays [now] is [wanted], by its id or by what the app calls it. */
    fun plays(now: PlaybackState, wanted: MediaItem): Boolean =
        now.itemId == wanted.id || now.title != null && calls(words(wanted.title), now.title, now.artist)

    /** For a list to choose from: two songs can have one title. */
    fun label(item: MediaItem): String = item.artist?.let { "${item.title}, $it" }
        ?: if (item.kind == MediaKind.OTHER) item.title else "${item.title}, ${item.kind.name.lowercase()}"
}
