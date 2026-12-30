// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import java.text.Normalizer

/**
 * Tools that are wanted together. A model is told of those in [CORE] with every request, and of another group's once the
 * person's words, what was just found, or the model itself ask for it (`session/ToolScope`).
 *
 * A tool names its group in one line. One that fits none of these brings its own, and tools with the same [id] are one group:
 * `override val group = ToolGroup("timers", "timers and reminders", "timer*", "remind me", "wecker*")`.
 */
class ToolGroup(
    /** What the model asks for it by. `[a-z][a-z0-9_]*`. */
    val id: String,
    /** What its tools do, in a few words. The model chooses by them, in whatever language the person speaks. */
    val about: String,
    /**
     * Words and phrases of a person who wants this, in every language you can. `*` stands for the rest of a word, and accents and
     * capitals don't matter. Leave out what is said about everything ("open", "when"): a miss costs one request, a wrong match
     * costs its tools' room for the rest of the conversation.
     */
    vararg words: String,
    /** The kinds of results ([ResultItem.kind]) its tools go on with. While there are some to refer to, the group is there. */
    val results: Set<String> = emptySet(),
) {
    init {
        require(ID.matches(id)) { "group id must match ${ID.pattern}: $id" }
    }

    private val asked: Regex? = words.takeIf { it.isNotEmpty() }?.let(::phrases)

    /** The person's words ask for it. */
    fun askedBy(text: String): Boolean = asked?.containsMatchIn(plain(text)) == true

    companion object {
        private val ID = Regex("[a-z][a-z0-9_]{0,31}")
        private val MARKS = Regex("\\p{M}+")

        private fun plain(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace('\u2019', '\'')

        /** Any of [all] as whole words. */
        private fun phrases(all: Array<out String>) = all.joinToString("|", "(?<![\\p{L}\\p{N}])(?:", ")(?![\\p{L}\\p{N}])") { phrase ->
            plain(phrase).trim().split(Regex("\\s+")).joinToString("\\s+") { word ->
                word.split('*').joinToString("[\\p{L}\\p{N}]*") { Regex.escape(it) }
            }
        }.toRegex()

        /** Whether [text] has the name [name] in it. */
        internal fun names(text: String, name: String): Boolean =
            plain(name).trim().length >= SHORTEST_NAME && phrases(arrayOf(name.replace("*", ""))).containsMatchIn(plain(text))

        private const val SHORTEST_NAME = 3

        /** Part of every request. It is for what most turns need: each tool here costs every other turn its room. */
        val CORE = ToolGroup("core", "what most requests need")

        val PLACES = ToolGroup(
            "places", "opening hours of a place that was found, and which of several closes last",
            results = setOf("place"),
        )

        val LAYOUTS = ToolGroup(
            "layouts", "saved layouts: save, switch to, rename or delete one; close everything and start over",
            "layout*", "arrangement*", "save this", "save it", "save the screen", "saved", "start over", "reset*",
            "anordnung*", "speicher*", "zurucksetz*", "disposition*", "enregistre*", "reinitialis*", "disposicion*", "diseno*", "guarda*",
            "restablec*", "disposizion*", "salva*", "ripristin*", "disposic*", "redefin*", "indeling*", "opslaan", "bewaar*",
        )

        val WINDOWS = ToolGroup(
            "windows", "move a window along a whole edge, minimize it or bring it back, retry a window that didn't appear",
            "minimi*", "put away", "bring back", "hide", "restore*", "edge", "dock*", "try again", "retry", "didn't appear",
            "ausblenden", "wiederherstell*", "rand", "masque*", "reduis*", "bord", "reessay*", "oculta*", "borde", "reintent*",
            "nascond*", "bordo", "riprova*", "esconde*", "borda", "verberg*", "opnieuw",
        )

        val LOOK = ToolGroup(
            "look", "day or night theme, the edge Autobahn's own buttons are on, pinned apps",
            "theme*", "dark*", "light mode", "day mode", "night mode", "contrast*", "pin", "pins", "pinned", "unpin*", "buttons", "edge",
            "dunkel*", "helles", "tagmodus", "nachtmodus", "kontrast*", "anheft*", "anpinnen", "knopfe", "sombre", "clair", "epingl*",
            "boutons", "oscuro", "claro", "tema", "botones", "scuro", "chiaro", "pulsanti", "escuro", "botoes", "donker*", "thema", "knoppen",
        )

        val AUTOMATIONS = ToolGroup(
            "automations", "do something by itself whenever something happens: set up, list, explain, pause or delete",
            // "automat*" is also Polish, Czech, Swedish and more.
            "automat*", "whenever", "every time", "each time", "as soon as", "every day", "every morning", "every evening", "every night",
            "rule", "rules", "by itself", "on its own", "when i", "when i'm", "when we", "when my", "when it gets", "when the car",
            "when the fuel", "when the tank", "when the speed", "when the temperature", "if the fuel", "if the tank", "if the speed",
            "if the temperature", "drops below", "falls below", "gets below", "gets under", "goes above", "goes over",
            "immer wenn", "jedes mal", "sobald", "wenn ich", "wenn wir", "wenn das auto", "wenn der tank", "jeden tag", "jeden morgen",
            "jeden abend", "regel", "regeln", "von selbst",
            "chaque fois", "des que", "quand je", "quand on", "quand la voiture", "lorsque", "tous les jours", "chaque jour",
            "chaque matin", "chaque soir", "regle", "regles",
            "cada vez", "siempre que", "en cuanto", "cuando aparque", "cuando aparco", "cuando estacione", "cuando llegue",
            "cuando el coche", "todos los dias", "cada dia", "cada manana", "regla", "reglas",
            "ogni volta", "appena", "quando parcheggio", "quando arrivo", "quando la macchina", "ogni giorno", "ogni mattina", "regola",
            "regole",
            "sempre que", "assim que", "quando eu", "quando estacionar", "quando o carro", "todos os dias", "regra", "regras",
            "elke keer", "telkens", "zodra", "wanneer ik", "als ik", "als de auto", "elke dag", "elke ochtend", "elke avond", "regels",
            results = setOf("automation"),
        )

        val MEMORY = ToolGroup(
            "memory", "remember something for later conversations, or forget it",
            "remember*", "forget*", "keep in mind", "make a note", "note that", "the note", "from now on", "i prefer", "preference*",
            "merk dir", "merke dir", "vergiss", "vergessen", "ab jetzt", "souviens*", "retiens", "oublie*", "desormais", "recuerda*",
            "olvida*", "ricorda*", "dimentica*", "lembra*", "esquece*", "esqueca", "onthoud*", "vergeet*",
        )
    }
}
