// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.people

import dev.quantumbagel.autobahn.assistant.port.CallsPort
import dev.quantumbagel.autobahn.assistant.port.Contact
import dev.quantumbagel.autobahn.assistant.port.ContactNumber
import dev.quantumbagel.autobahn.assistant.port.MissedCall
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.PeoplePorts
import dev.quantumbagel.autobahn.assistant.port.WaitingConversation
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.sha
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

/**
 * Somebody to write to or call. [number] is null for a [conversation], which is answered in its app.
 *
 * @param sure the name that was said is this one's. Otherwise it only sounds like it.
 * @param key the contact, if there is one.
 */
internal class Reach(
    val name: String,
    val number: String? = null,
    val kind: NumberKind? = null,
    val key: String? = null,
    val sure: Boolean = true,
    val conversation: WaitingConversation? = null,
) {
    /** What tells this one from another of the same name, on the screen. */
    val detail: String get() = conversation?.app ?: listOfNotNull(kind?.takeIf { it != NumberKind.OTHER }?.word, number).joinToString(", ")

    /** The same person at the same number, whoever asks. */
    val id: String = "person-" + sha("${key ?: name}|${number ?: conversation?.id}")
}

internal val NumberKind.word: String get() = name.lowercase()

/** Who was meant. */
internal sealed interface Meant {
    class One(val who: Reach) : Meant

    class Which(val question: String, val among: List<Reach>) : Meant

    /** [why] is a sentence. */
    class Nobody(val why: String) : Meant
}

/**
 * Who a name means, for every tool about people, and what they have to know of each other: which message was read out last, and whom
 * the person was asked to choose from. All of it is in memory, and gone when the conversation ends.
 *
 * It never guesses between two people. Names are compared on the phone ([Names]), and no more than [MOST] of them ever leave here.
 */
internal class PeopleDesk(val ports: PeoplePorts, val book: PeopleBook) {
    /** The conversation the person heard last, which "reply" is about. */
    var reading: String? = null

    private val offered = object : LinkedHashMap<String, Reach>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Reach>?) = size > 32
    }

    fun clear() {
        reading = null
        offered.clear()
    }

    /** [who], one after the other to choose from. */
    fun offer(who: List<Reach>): List<ResultItem> = who.map { r ->
        offered[r.id] = r
        // A name that is there twice can only be told apart with more.
        val twice = who.count { it.name == r.name } > 1
        ResultItem(
            r.id, PERSON,
            mapOf("name" to JsonPrimitive(if (twice && r.detail.isNotEmpty()) "${r.name}, ${r.detail}" else r.name), "how" to JsonPrimitive(r.detail)),
        )
    }

    fun offered(id: String): Reach? = offered[id]

    /** Everybody whose name fits [said], the best fit alone: somebody it only sounds like is nobody while another one is called that. */
    suspend fun contacts(said: String): Pair<Names.Fit, List<Contact>>? {
        val port = ports.contacts?.takeIf { it.off == null } ?: return null
        val all = port.all()
        val known = quietly { book.known(said) }
        if (known != null) all.firstOrNull { it.key == known.contactKey }?.let { return Names.Fit.WHOLE to listOf(it) }
        val fits = all.mapNotNull { c -> (listOf(c.name) + c.also).mapNotNull { Names.fit(said, it) }.minOrNull()?.let { it to c } }
        val best = fits.minOfOrNull { it.first } ?: return null
        val counts = quietly { book.counts() }.orEmpty()
        return best to fits.filter { it.first == best }.map { it.second }.distinctBy { it.key }
            .sortedWith(compareByDescending<Contact> { counts[it.key] ?: 0 }.thenByDescending { it.starred }.thenBy { it.name })
    }

    /** The number [said] is, as somebody says or types one. */
    fun number(said: String): String? = said.trim().takeIf { NUMBER.matches(it) && it.count(Char::isDigit) >= 3 }

    /**
     * Whom to reach by telephone. [kind]: which of their numbers was asked for. For a text message a mobile number does without a
     * question.
     */
    suspend fun byPhone(said: String, kind: NumberKind?, text: Boolean): Meant {
        number(said)?.let { n -> return Meant.One(Reach(n, n)) }
        ports.contacts?.off?.let { return Meant.Nobody(it) }
        val (fit, people) = contacts(said) ?: return Meant.Nobody(nobody(said))
        val reachable = people.filter { it.numbers.isNotEmpty() }
        if (reachable.isEmpty()) {
            return Meant.Nobody(if (people.size == 1) "${people.single().name} has no number in your contacts." else "Nobody called $said has a number in your contacts.")
        }
        val one = reachable.singleOrNull() ?: return Meant.Which(
            "Which ${said.trim().replaceFirstChar { it.uppercase() }}?",
            reachable.take(MOST).mapNotNull { reach(it, kind, text, fit.sure) },
        )
        if (kind != null && one.numbers.none { it.kind == kind }) return Meant.Nobody("${one.name} has no ${kind.word} number in your contacts.")
        fun reach(n: ContactNumber) = Reach(one.name, n.number, n.kind, one.key, fit.sure)
        best(one, kind, text)?.let { return Meant.One(reach(it)) }
        val among = if (kind == null) one.numbers else one.numbers.filter { it.kind == kind }
        return Meant.Which("Which number of ${one.name}?", among.take(MOST).map(::reach))
    }

    /** What is said where the contacts have nobody like that. A nickname is learned by saying whom it means. */
    fun nobody(said: String) = "There's no \"${said.trim()}\" in your contacts. If you call somebody that, tell me who it is."

    /** [c] at the number that fits best, for a choice between people. Null: they have none. */
    fun reach(c: Contact, kind: NumberKind?, text: Boolean, sure: Boolean): Reach? =
        (best(c, kind, text) ?: c.numbers.firstOrNull())?.let { Reach(c.name, it.number, it.kind, c.key, sure) }

    /** The number there is no question about: the only one, the one the person prefers, or the only mobile one. */
    private fun best(c: Contact, kind: NumberKind?, text: Boolean): ContactNumber? {
        val all = c.numbers.filter { kind == null || it.kind == kind }.distinctBy { digits(it.number) }
        return all.singleOrNull() ?: all.firstOrNull { it.preferred && (!text || it.kind != NumberKind.HOME) }
            ?: all.filter { it.kind == NumberKind.MOBILE }.singleOrNull()
    }

    /** Whom to call back: the ones the phone app says were missed. */
    suspend fun missed(calls: CallsPort): Meant {
        // They stand in the notifications too. Without a look at those nobody can say that there is none.
        ports.messages?.off?.let { return Meant.Nobody(it) }
        val all = calls.missed().distinctBy { it.number ?: it.who }
        if (all.isEmpty()) return Meant.Nobody("I don't see a missed call in your notifications.")
        val found = all.take(MOST).map { it to back(it) }
        found.singleOrNull()?.let { (_, meant) -> return meant }
        val people = found.mapNotNull { (_, meant) -> (meant as? Meant.One)?.who }
        return if (people.isEmpty()) found.first().second else people.singleOrNull()?.let { Meant.One(it) } ?: Meant.Which("Whom do you want to call back?", people)
    }

    private suspend fun back(call: MissedCall): Meant {
        call.number?.let { return Meant.One(Reach(call.who, it)) }
        return byPhone(call.who, null, text = false).let { m ->
            if (m is Meant.Nobody) Meant.Nobody("${call.who} called, but I have no number for that name.") else m
        }
    }

    /** The conversations that wait with somebody [said] means, the best fit alone. */
    fun among(all: List<WaitingConversation>, said: String): Pair<Names.Fit, List<WaitingConversation>>? {
        val known = quietly { book.known(said) }?.name
        val fits = all.mapNotNull { c -> listOfNotNull(Names.fit(said, c.who), known?.let { Names.fit(it, c.who) }).minOrNull()?.let { it to c } }
        val best = fits.minOfOrNull { it.first } ?: return null
        return best to fits.filter { it.first == best }.map { it.second }
    }

    fun used(who: Reach) {
        val key = who.key ?: return
        quietly { book.used(key) }
    }

    /** What can't be read or written of the book is no reason not to call somebody. */
    private fun <T> quietly(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val MOST = 5
        const val PERSON = "person"
        private val NUMBER = Regex("\\+?[0-9][0-9 ()./*#-]*")

        fun digits(number: String): String = number.filter(Char::isDigit).takeLast(9)
    }
}
