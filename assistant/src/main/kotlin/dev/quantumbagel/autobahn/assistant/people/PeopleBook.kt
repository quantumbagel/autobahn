// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.people

import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.port.Contact
import dev.quantumbagel.autobahn.core.Clock

/** What somebody calls a contact: "Mom" for Maria Example. No generated toString: it names a person. */
class KnownAs(val called: String, val contactKey: String, val name: String)

/**
 * What Autobahn itself learned about the person's contacts: what they call somebody, and whom they write to and call here, as a
 * count. It holds no message and no number, stays on this phone and goes to no service. The person can see and forget it under Memory.
 *
 * Its entries are kept like preferences are, in a file of their own. Methods can throw where that can't be written.
 */
class PeopleBook(private val store: PreferenceStore = InMemoryPreferenceStore(), private val clock: Clock = Clock.SYSTEM) {
    fun names(): List<KnownAs> = store.load().filter { it.key.startsWith(CALLED) }.mapNotNull { p ->
        val (key, name) = p.value.split(PARTS, limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
        KnownAs(p.key.removePrefix(CALLED), key, name)
    }.sortedBy { it.called }

    /** Whom [called] stands for, if that was learned. */
    fun known(called: String): KnownAs? = word(called).let { w -> names().firstOrNull { word(it.called) == w } }

    @Synchronized
    fun learn(called: String, contact: Contact) {
        val name = called.trim()
        require(word(name).isNotEmpty() && name.length <= MAX_NAME) { "a name needs 1 to $MAX_NAME characters" }
        val others = store.load().filterNot { it.key.startsWith(CALLED) && word(it.key.removePrefix(CALLED)) == word(name) }
        require(others.count { it.key.startsWith(CALLED) } < MOST_NAMES) { "at most $MOST_NAMES names can be kept" }
        store.save(others + entry(CALLED + name, contact.key + PARTS + contact.name))
    }

    @Synchronized
    fun forget(called: String): Boolean {
        val all = store.load()
        val rest = all.filterNot { it.key.startsWith(CALLED) && word(it.key.removePrefix(CALLED)) == word(called) }
        if (rest.size == all.size) return false
        store.save(rest)
        return true
    }

    /** The person wrote to or called the contact [key] here. */
    @Synchronized
    fun used(key: String) {
        val all = store.load()
        val id = USED + key
        val others = all.filterNot { it.key == id }
        val (counts, names) = others.partition { it.key.startsWith(USED) }
        val kept = counts.sortedByDescending { it.updatedAtMs }.take(MOST_COUNTS - 1)
        store.save(names + kept + entry(id, "${(all.firstOrNull { it.key == id }?.value?.toIntOrNull() ?: 0) + 1}"))
    }

    /** How often that was, by contact. */
    fun counts(): Map<String, Int> = store.load().filter { it.key.startsWith(USED) }
        .associate { it.key.removePrefix(USED) to (it.value.toIntOrNull() ?: 0) }

    /** Also what the store kept aside of a damaged file. */
    @Synchronized
    fun forgetAll() {
        store.save(emptyList())
        store.deleteKeptAside()
    }

    private fun entry(key: String, value: String) = clock.nowMillis().let { Preference(key, value, it, it) }

    private fun word(name: String) = Names.words(name).joinToString(" ")

    private companion object {
        const val CALLED = "called "
        const val USED = "used "
        const val PARTS = "\n"
        const val MAX_NAME = 40
        const val MOST_NAMES = 100
        const val MOST_COUNTS = 100
    }
}
