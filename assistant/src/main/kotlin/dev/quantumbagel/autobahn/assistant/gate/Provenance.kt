// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.gate

import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.prompt.PREFERENCES_NOTICE
import dev.quantumbagel.autobahn.assistant.prompt.SUPERSEDED
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.WordsOut
import dev.quantumbagel.autobahn.assistant.tools.LookupIntent
import dev.quantumbagel.autobahn.assistant.tools.PersonWords
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer

/**
 * What the model had been given when it made a call, by whose words they are.
 *
 * It is worked out from that request itself. Text that was trimmed, replaced or cleared from the history is therefore not in
 * it, and neither is a result that came back since, which the model hasn't read yet.
 */
class Provenance(request: ModelRequest, registry: ToolRegistry) {
    /** One private text, or all of one kind that a result brought. [kind] is null for what the person had remembered. */
    private class Source(val from: String, val kind: OutsideText?, texts: List<String>) {
        private val parts = texts.map(::telling)
        val words: Set<String> = parts.flatten().toSet()
        val pairs: Set<Set<String>> = parts.flatMap { it.zipWithNext(::setOf) }.toSet()
    }

    private val sources = ArrayList<Source>()

    /** A picture of an app was shown to it, and nobody here can read the words in it. */
    private var pictured = false

    /** Words that can go anywhere: the person's, Autobahn's own, and those of public pages. */
    private val free = HashSet<String>()

    /** The person's words of this request ask for these to be looked up. */
    private val asked: Set<OutsideText>

    /** The kinds of text by strangers in it. While there are any, somebody else may be behind what the model does. */
    val strangers: Set<OutsideText>

    init {
        val present = LinkedHashSet<OutsideText>()
        var latest: OutsideText? = null
        /** What "that" can mean: the last thing read before the person spoke, or else what was read for it since. */
        var pointed: OutsideText? = null
        var said = ""
        // A reply can repeat what was read for it, also after that result itself is out of date and gone.
        val since = LinkedHashSet<OutsideText>()
        fun read(kind: OutsideText, texts: List<String>) {
            if (kind.byStrangers && texts.isNotEmpty()) {
                present += kind
                latest = kind
            }
            if (kind.isPrivate) sources += Source(kind.from, kind, texts) else free += texts.flatMap(::telling)
        }
        for (m in request.messages) when (m) {
            is ModelMessage.User -> {
                free += telling(m.text)
                said = m.text
                pointed = latest
                since.clear()
            }

            is ModelMessage.Assistant -> since.forEach { sources += Source(it.from, it, listOf(m.text)) }
            is ModelMessage.ToolOutput -> {
                val kind = Disclosure.textFrom(m.content) ?: registry[m.name]?.outsideText ?: OutsideText.OTHER
                val texts = Disclosure.outsideTexts(m.content)
                read(kind, texts)
                if (Disclosure.pictured(m.content)) {
                    pictured = true
                    if (kind.byStrangers) present += kind
                }
                (m.content["message"] as? JsonPrimitive)?.let { free += telling(it.content) }
                if (kind.isPrivate && (texts.isNotEmpty() || SUPERSEDED in m.content)) since += kind
            }
        }
        // The list "the second one" counts in stays there when the result it came with is gone from the history.
        (request.context["active_results"] as? JsonObject)?.let { list ->
            val tool = (list["tool"] as? JsonPrimitive)?.content
            // Without items it is a list that stays on the phone, which the model hasn't read.
            list["items"]?.let { read(tool?.let { registry[it] }?.outsideText ?: OutsideText.OTHER, Disclosure.outsideTexts(it, inData = true)) }
        }
        request.context["now"]?.let { free += Disclosure.outsideTexts(it, inData = true).flatMap(::telling) }
        request.preferences?.let { sources += Source("what it was asked to remember", null, values(it)) }
        strangers = present
        asked = LookupIntent.about(said, pointed ?: latest)
    }

    /**
     * The question about [words] that [out] would send off the phone; null when there is none.
     *
     * After a stranger's text was read, private text must not leave in a search the person didn't ask for. A word counts as
     * private when it comes from such a text and from nowhere else: the person didn't use it in this conversation, no public
     * page has it, and they didn't ask to look up that kind of text. One word alone happens by chance ("weather" is on many
     * screens). So the question comes up for two that also stand together there, for a number such as a code or an address,
     * and for a search in which nothing is the person's.
     *
     * [agreed] has the words of earlier questions like this that the person said yes to.
     */
    fun question(out: WordsOut, words: String, agreed: Set<String>): Consequence? {
        if (strangers.isEmpty()) return null
        val (theirs, others) = sources.partition { it.kind in asked }
        val mine = free + agreed + theirs.flatMap { it.words }
        val search = telling(words)
        val from = others.filter { source ->
            val taken = search.filter { it in source.words && it !in mine }
            taken.any(::isNumber) || taken.isNotEmpty() && search.none { it in mine } ||
                    search.zipWithNext().any { (a, b) -> a in taken && b in taken && setOf(a, b) in source.pairs }
        }.map { it.from }.distinct().ifEmpty { if (pictured && search.isNotEmpty() && search.none { it in mine }) listOf(OutsideText.APP_SCREEN.from) else emptyList() }
        if (from.isEmpty()) return null
        return Consequence(
            ConsequenceKind.SEARCH_FOR_READ_WORDS,
            "${out.doing} \"$words\"? Some of these words are from ${from.joinToString(" and ")}, not from you.",
        )
    }

    companion object {
        /** The words of [text] that can tell something, as they are compared here: without accents, and without everyday ones. */
        internal fun telling(text: String): List<String> =
            PersonWords.of(ACCENTS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), ""))
                .map { it.removeSuffix("'s").trim('\'') }
                .filter { it !in EVERYDAY && (it.length > 2 || it.any(Char::isDigit)) }

        /** A code, a telephone or a house number. A year is none. */
        private fun isNumber(word: String) = word.count(Char::isDigit) >= 3 && !YEAR.matches(word)

        private fun values(preferences: JsonObject): List<String> =
            Disclosure.outsideTexts(JsonObject(preferences.filterValues { it != JsonPrimitive(PREFERENCES_NOTICE) }), inData = true)

        private val ACCENTS = Regex("\\p{M}+")
        private val YEAR = Regex("(19|20)\\d\\d")

        /** Said of anything: English, with the short words of German, French, Spanish, Italian, Portuguese and Dutch. */
        private val EVERYDAY: Set<String> = (
            "the and for with without from near nearby around about into onto over under between this that these those there here what when " +
                "where which who whom whose why how are was were been will would can could should does did has have had not but you your " +
                "yours our their his her him its they them all any some more most best good new now next last first today tonight tomorrow " +
                "yesterday morning evening week weekend month year day days time times hour hours open opening closed closing news latest " +
                "info information search find show list weather forecast temperature price prices cheap review reviews address phone number " +
                "map maps directions official website online " +
                "der die das den dem des ein eine einen einer und oder fur mit von vom zum zur bei nach auf aus ist sind wie was wer wann " +
                "heute morgen wetter les des une pour avec dans sur est sont aux par qui que quoi demain meteo los las del una uno para " +
                "con por son hoy manana cerca tiempo gli delle della dei per che sono oggi domani vicino dos uma com hoje amanha perto " +
                "het een van voor met naar bij zijn vandaag weer"
        ).split(' ').toSet()
    }
}
