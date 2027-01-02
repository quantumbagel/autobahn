// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

/**
 * What the person said to a waiting question. Matched here, by whole utterance: the model never hears the answer and
 * cannot give one. Only words that mean yes, with nothing else but politeness, are a yes. Anything that begins with a no
 * is a no. Everything else is neither, and the question stays.
 */
object SpokenAnswer {
    private val WORD = Regex("[\\p{L}\\p{N}']+")

    private val YES = setOf(
        "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "correct", "confirm", "confirmed", "absolutely", "definitely",
        "ja", "jawohl", "klar", "oui", "ouais", "sí", "si", "claro", "vale", "sì", "certo", "sim", "はい", "네", "да", "是", "是的", "好",
    )

    /** More than one word that is a yes only together. */
    private val YES_PHRASES = setOf(
        "do it", "go ahead", "go for it", "allow it", "allow", "that's right", "that's fine", "mach es", "mach das", "vas y",
        "d'accord", "hazlo", "de acuerdo", "fallo", "va bene", "pode ser", "doe maar",
    )
    private val POLITE = setOf("please", "thanks", "thank", "you", "bitte", "danke", "s'il", "te", "vous", "plaît", "plait", "merci", "por", "favor", "gracias", "per", "favore", "grazie", "obrigado", "obrigada", "alsjeblieft", "graag")
    private val NO = setOf(
        "no", "nope", "nah", "don't", "dont", "cancel", "stop", "never", "wait", "not",
        "nein", "nicht", "abbrechen", "non", "annule", "annuler", "cancela", "cancelar", "annulla", "não", "nao", "nee", "niet", "annuleer",
        "いいえ", "아니요", "нет", "不", "不是", "不要",
    )

    /** All that somebody says who doesn't want to answer after all, with nothing in it that could be an answer. */
    private val LEAVING = setOf(
        "never mind", "nevermind", "forget it", "forget about it", "leave it", "nothing", "that's all", "that's it", "no that's all", "no never mind", "no nothing",
        "egal", "schon gut", "vergiss es", "nichts", "nein nichts", "das war's", "das wars", "laisse tomber", "rien", "non rien", "c'est tout", "oublie",
        "nada", "no nada", "déjalo", "olvídalo", "eso es todo", "niente", "no niente", "lascia stare", "lascia perdere", "basta", "è tutto",
        "não nada", "nao nada", "deixa", "deixa pra lá", "esquece", "é tudo", "laat maar", "niets", "nee niets", "dat is alles",
    )

    /** Cancels the request itself. A plain "no" answers just the current question. */
    fun cancels(text: String): Boolean {
        val words = WORD.findAll(text.lowercase().replace('’', '\'')).map { it.value }.filter { it !in POLITE }.toList()
        return words.joinToString(" ") in LEAVING || words.firstOrNull() in CANCEL
    }

    private val CANCEL = setOf("stop", "cancel", "wait", "abbrechen", "annule", "annuler", "cancela", "cancelar", "annulla", "annuleer")

    /** The person doesn't go on: "no", "stop", "never mind". "No, the other one" does. */
    fun leaves(text: String): Boolean {
        val words = WORD.findAll(text.lowercase().replace('\u2019', '\'')).map { it.value }.toList()
        val said = words.filter { it !in POLITE }
        return said.isNotEmpty() && (said.all { it in NO } || said.joinToString(" ") in LEAVING)
    }

    /** True for yes, false for no, null when it was neither. */
    fun of(text: String): Boolean? {
        val words = WORD.findAll(text.lowercase().replace('\u2019', '\'')).map { it.value }.toList()
        val said = words.filter { it !in POLITE }
        if (said.isEmpty()) return null
        if (said.first() in NO) return false
        if (said.any { it in NO }) return null
        val rest = said.filter { it !in YES }
        return if (rest.isEmpty() || rest.joinToString(" ") in YES_PHRASES) true else null
    }
}
