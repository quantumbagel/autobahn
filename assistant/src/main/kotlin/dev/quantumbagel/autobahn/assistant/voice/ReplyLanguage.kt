// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.voice

import java.util.Locale

/**
 * Which language a reply is written in, so it is read aloud by a voice of that language. Decided on the phone, from the
 * script and the small words of the text. A text that does not say ("OK.") is taken to be in the phone's own language.
 */
object ReplyLanguage {
    private val WORD = Regex("[\\p{L}']+")

    private val SCRIPTS = mapOf(
        Character.UnicodeScript.HANGUL to "ko",
        Character.UnicodeScript.GREEK to "el",
        Character.UnicodeScript.HEBREW to "he",
        Character.UnicodeScript.ARABIC to "ar",
        Character.UnicodeScript.THAI to "th",
        Character.UnicodeScript.DEVANAGARI to "hi",
        Character.UnicodeScript.CYRILLIC to "ru",
    )

    private val SMALL_WORDS = mapOf(
        "en" to "the is are was were to of and in on it its it's not no you your i i'm can't didn't isn't that this with for at has have be done didn an my what which from by will there",
        "de" to "der die das den dem ist sind war und nicht kein keine ich du dein deine sie auf im in ein eine einen mit für zu zum zur von wurde kann es hat jetzt noch bei",
        "fr" to "le la les un une des du de est sont était et ne pas je tu vous votre ton ta dans sur avec pour au aux n'est c'est il elle a été qui que j'ai",
        "es" to "el la los las un una es está son y no en de del que tu su con para por se ha al lo he ya",
        "it" to "il lo la i gli le un una è sono e non di del della che nel con per si ho hai tuo tua al alla",
        "pt" to "o a os as um uma é está são e não em de do da que seu sua com para por foi no na ao já",
        "nl" to "de het een is zijn was en niet geen ik je jouw op in van met voor naar er dat dit kan nu aan te",
        "sv" to "och är inte att det en ett på jag du din med för som har till av den i nu kan",
        "da" to "og er ikke at det en et på jeg du din med for som har til af den i nu kan",
        "pl" to "i jest są nie w na się do to z że jak o po dla twój ten jestem można już",
        "tr" to "ve bir bu için değil var yok ile de da mi ne ben sen şimdi çok olarak",
    ).mapValues { it.value.split(' ').toSet() }

    /** Letters only one of the languages above uses, worth as much as a small word. */
    private val LETTERS = mapOf("de" to "ß", "es" to "ñ¿¡", "pt" to "ãõ", "pl" to "łąężźść", "tr" to "ığş", "da" to "æø")

    /** The language of [text], in the form the phone uses it where [phone] has that language. */
    fun of(text: String, phone: List<Locale>): Locale {
        val own = phone.firstOrNull() ?: Locale.ENGLISH
        val language = detect(text) ?: return own
        return phone.firstOrNull { it.language == language } ?: Locale.forLanguageTag(language)
    }

    /** The two-letter language of [text], or null when it does not say clearly. */
    fun detect(text: String): String? {
        val scripts = text.filter { it.isLetter() }.groupingBy { Character.UnicodeScript.of(it.code) }.eachCount()
        if (scripts.isEmpty()) return null
        // Japanese mixes Chinese characters with its own; one of its own tells.
        if (Character.UnicodeScript.HIRAGANA in scripts || Character.UnicodeScript.KATAKANA in scripts) return "ja"
        val main = scripts.maxBy { it.value }.key
        if (main == Character.UnicodeScript.HAN) return "zh"
        SCRIPTS[main]?.let { return it }
        if (main != Character.UnicodeScript.LATIN) return null
        val words = WORD.findAll(text.lowercase().replace('\u2019', '\'')).map { it.value }.toList()
        val scores = SMALL_WORDS.map { (language, small) ->
            language to words.count { it in small } + (LETTERS[language]?.count { it in text.lowercase() } ?: 0)
        }.sortedByDescending { it.second }
        val (best, second) = scores
        return best.first.takeIf { best.second > second.second && best.second >= if (words.size <= SHORT) 1 else 2 }
    }

    private const val SHORT = 4
}

/** One voice of the speech engine, by what matters for choosing it. [offline]: installed, and nothing is sent to use it. */
data class VoiceOption(val name: String, val language: Locale, val offline: Boolean = false)

/** Which voice reads a reply: the person's own choice wherever it speaks the reply's language. */
object VoiceChoice {
    /** The name of the voice to use, or null to let the engine take its own for [reply]. */
    fun pick(chosen: String?, reply: Locale, voices: List<VoiceOption>): String? =
        voices.firstOrNull { it.name == chosen && it.language.language == reply.language }?.name

    /**
     * For a text that must not leave the phone: only offline voices count. The person's own for the language, else any for
     * it, the same country first; else [chosen], which reads it as well as it can. Null: none, so it is not read.
     */
    fun offline(chosen: String?, text: Locale, voices: List<VoiceOption>): String? {
        val own = voices.filter { it.offline }
        return pick(chosen, text, own)
            ?: own.filter { it.language.language == text.language }.maxByOrNull { it.language.country == text.country }?.name
            ?: own.firstOrNull { it.name == chosen }?.name
    }
}
