// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.ways

import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A way through [app] that a model found and that worked. [said] is the form of the sentence it was asked for with, [steps] and [then] are what
 * `app_action` takes, both with gaps for what the person says ([WayWords]).
 */
@Serializable
data class Way(val app: String, val version: Long, val said: String, val steps: List<String>, val then: String? = null) {
    /** It only names something to play, so it is good for every sentence that asks for that. */
    val plays: Boolean get() = steps.singleOrNull()?.startsWith("play ") == true

    /** The form of the sentence for a person to read, with [label] for the app's name. */
    fun shown(label: String): String = said.replace(Regex("\\{#?\\d\\}"), "\u2026").replace(WayWords.APP, label).replaceFirstChar { it.uppercase() }
}

/** What a sentence means by a [way] that is known: the app by its name, and the steps to take. */
class KnownWay(val way: Way, val label: String, val steps: List<String>, val then: String?)

/**
 * The ways through apps that worked, so that the next time needs no model. They stay on this phone and go to no service, and hold nothing the person
 * said. One belongs to a version of an app: another version can look different. The person can see and forget them under Memory.
 *
 * Kept as preferences are, in a file of its own. It is read once. Methods that write can throw where that isn't possible.
 */
class WayBook(private val store: PreferenceStore = InMemoryPreferenceStore(), private val clock: Clock = Clock.SYSTEM) {
    private var read: List<Pair<Way, Long>>? = null

    private fun all(): List<Pair<Way, Long>> = read ?: store.load().mapNotNull { p ->
        runCatching { Json.decodeFromString(Way.serializer(), p.value) }.getOrNull()?.takeIf(WayWords::clean)?.let { it to p.updatedAtMs }
    }.also { read = it }

    @Synchronized
    fun view(): List<Way> = all().map { it.first }

    /** The way that [words] ask for. They have to name its app, by what [labelOf] calls it, and it has to be from the app's present version. */
    @Synchronized
    fun find(words: String, labelOf: (app: String) -> String?, versionOf: (app: String) -> Long): KnownWay? =
        all().sortedByDescending { it.second }.sortedBy { it.first.plays }.firstNotNullOfOrNull { (way, _) ->
            val label = labelOf(way.app) ?: return@firstNotNullOfOrNull null
            val (steps, then) = WayWords.fill(way, label, words) ?: return@firstNotNullOfOrNull null
            KnownWay(way, label, steps, then).takeIf { versionOf(way.app) == way.version }
        }

    /** Keeps the way that [steps] and [then] were for [words], if it can be told without anything the person said. True when it is new. */
    @Synchronized
    fun learn(words: String, app: String, label: String, version: Long, steps: List<String>, then: String?): Boolean {
        val found = WayWords.learn(words, label, steps, then) ?: return false
        val way = Way(app, version, found.said, found.steps, found.then?.ifEmpty { null }).takeIf(WayWords::clean) ?: return false
        val others = all().filterNot { (w, _) -> w.app == app && (w.version != version || w.said == way.said || w.plays && way.plays) }
        val new = all().none { it.first == way }
        save(others.sortedByDescending { it.second }.take(MOST - 1) + (way to clock.nowMillis()))
        return new
    }

    @Synchronized
    fun used(way: Way) = save(all().map { (w, at) -> w to if (w == way) clock.nowMillis() else at })

    @Synchronized
    fun forget(way: Way) = save(all().filterNot { it.first == way })

    /** Every way through [app]. */
    @Synchronized
    fun forgetApp(app: String) = save(all().filterNot { it.first.app == app })

    /** Also what the store kept aside of a damaged file. */
    @Synchronized
    fun forgetAll() {
        save(emptyList())
        store.deleteKeptAside()
    }

    private fun save(ways: List<Pair<Way, Long>>) {
        read = null
        store.save(ways.map { (w, at) -> Preference("${w.app} ${w.version} ${w.said}", Json.encodeToString(Way.serializer(), w), at, at) })
        read = ways
    }

    private companion object {
        /** More than anybody has apps they ask for in this way. The one that wasn't used for longest goes. */
        const val MOST = 60
    }
}
