// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import java.text.Normalizer

// What the person's own words ask for, decided in code, never by the model. Every check here is narrow on purpose: words
// it does not know mean "not asked", which costs one question, never an action nobody wanted. English first, with the
// plain forms of German, French, Spanish, Italian, Portuguese and Dutch.

private fun plain(text: String): String = text.replace('\u2019', '\'')

private fun words(vararg alternatives: String): Regex =
    Regex("(?<![\\p{L}\\p{N}])(${alternatives.joinToString("|")})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

/** Whether words are the person's own: the one comparison behind every "did they say that". */
object PersonWords {
    private val WORD = Regex("[\\p{L}\\p{N}']+")

    /** The words of [text], in lower case. */
    fun of(text: String?): List<String> =
        text?.let { t -> WORD.findAll(plain(t.lowercase())).map { it.value }.toList() }.orEmpty()

    /** Every word of [text] is one the [person] used, in whatever order. */
    fun said(text: String?, person: String): Boolean {
        val t = of(text)
        return t.isNotEmpty() && of(person).containsAll(t)
    }

    /** Whether what the [person] said has the name [name] in it. Accents don't count. */
    fun names(person: String, name: String): Boolean {
        val n = of(bare(name))
        return n.sumOf { it.length } >= SHORTEST_NAME && of(bare(person)).windowed(n.size).any { it == n }
    }

    private val MARKS = Regex("\\p{M}+")

    private fun bare(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "")

    private const val SHORTEST_NAME = 3

    /** [text] is what the [person] said, word for word. */
    fun dictated(text: String?, person: String): Boolean {
        val t = of(text)
        return t.isNotEmpty() && of(person).windowed(t.size).any { it == t }
    }
}

/** Every word of [text] is one the person used in this request. False when nobody has just asked. */
fun ToolContext.said(text: String?): Boolean = PersonWords.said(text, userText)

/** The person said [text] in this request, word for word. */
fun ToolContext.dictated(text: String?): Boolean = PersonWords.dictated(text, userText)

/** Whether the person's own words ask to start playback, or ask that nothing plays. */
object PlayIntent {
    private val VERB = words(
        "play", "(keep|continue|start|go on) playing", "resume", "unpause", "listen to",
        "spiele?", "abspielen", "joue[rz]?", "écoute[rz]?", "reproduce", "reproducir", "pon(me)?", "toca(r)?",
        "riproduci", "metti", "speel", "afspelen",
    )

    /** "put on some jazz", "put the album on": a play request only when nothing in the sentence is about the layout. */
    private val PUT_ON = Regex("\\bput\\s+(\\w+\\s+){0,3}?on\\b", RegexOption.IGNORE_CASE)
    private val LAYOUT = Regex(
        "\\b(left|right|top|bottom|beside|next to|side|tile|pane|panel|screen|half|corner|layout|dashboard|sets?|windows?|edge|car|phone|display|rail|trip|clock)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val NEGATED = Regex(
        "\\b(without|don't|dont|do not|not|never|no)\\b\\W+(\\w+\\W+){0,3}?(play|playing|playback|resume)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NEGATED_ELSEWHERE = words(
        "ohne ([\\p{L}]+ ){0,3}?(ab)?(zu)?spielen", "ohne ([\\p{L}]+ ){0,3}?abzuspielen", "nicht (ab)?spielen",
        "spiele? ([\\p{L}]+ ){0,3}?nicht( ab)?",
        "sans ([\\p{L}']+ ){0,3}?(jouer|lire|lancer|écouter)", "ne ([\\p{L}]+ ){0,2}?(joue|lance|lis)[rz]? pas",
        "sin ([\\p{L}]+ ){0,2}?reproducir(l[oa]s?)?", "no ([\\p{L}]+ ){0,2}?(reproduzcas|pongas|toques)",
        "senza ([\\p{L}]+ ){0,2}?riprodur(re|l[oaie])", "non ([\\p{L}]+ ){0,2}?riprodur(re|l[oaie])",
        "sem ([\\p{L}]+ ){0,2}?(tocar|reproduzir)", "não ([\\p{L}]+ ){0,2}?(toque|reproduza)",
        "zonder ([\\p{L}]+ ){0,3}?(af te spelen|afspelen)", "niet afspelen", "speel ([\\p{L}]+ ){0,3}?niet( af)?",
    )

    fun asked(text: String): Boolean {
        val t = plain(text)
        if (forbidden(t)) return false
        return VERB.containsMatchIn(t) || (PUT_ON.containsMatchIn(t) && !LAYOUT.containsMatchIn(t))
    }

    /** "but don't play it", "without playing anything": nothing may start to play in this turn. */
    fun forbidden(text: String): Boolean =
        plain(text).let { NEGATED.containsMatchIn(it) || NEGATED_ELSEWHERE.containsMatchIn(it) }
}

/** What the person's own words ask to close: more than one thing, or all of it. */
object CloseIntent {
    /** Two things joined, or a word for several. The model may then close several, one after another. */
    private val SEVERAL = words(
        "and", "both", "all", "them", "these", "those", "others", "every(thing)?", "two", "three", "apps", "windows", "sets",
        "und", "beide[ns]?", "alle[ns]?", "zwei", "drei", "et", "tou(t|s|tes)", "deux", "trois", "fenêtres", "applis", "applications",
        "y", "e", "amb[oa]s", "tod[oa]s?", "dos", "tres", "ventanas", "aplicaciones",
        "entramb[ie]", "tutt[eio]", "due", "tre", "finestre", "tudo", "dois", "duas", "janelas",
        "en", "beide", "allemaal", "twee", "drie", "vensters",
    )
    private val EVERYTHING = words(
        "(close|clear|quit|remove|shut|reset) ([\\p{L}']+ ){0,2}?(everything|it all|all|screen|display|dashboard)", "start (over|again|fresh|from scratch)", "reset",
        "alles ([\\p{L}]+ ){0,2}?(schließen|zu(machen)?|weg)", "(schließe?|mach) ([\\p{L}]+ ){0,2}?alle[s]?", "von vorne", "zurücksetzen", "setze? ([\\p{L}]+ ){0,3}?zurück",
        "ferme[rz]? (tout|toutes|tous)", "réinitialise[rz]?", "recommence[rz]?",
        "cierra (todo|todos|todas)", "cerrar todo", "restablece[r]?", "empieza de nuevo",
        "chiudi (tutt[eio])", "chiudere tutto", "ripristina[re]?", "ricomincia",
        "fecha[r]? (tudo|todos|todas)", "redefin[ei]r?", "recomeça[r]?",
        "sluit alles", "alles sluiten", "begin opnieuw", "opnieuw beginnen",
    )

    fun several(text: String): Boolean = plain(text).let { SEVERAL.containsMatchIn(it) || ',' in it }

    fun everything(text: String): Boolean = EVERYTHING.containsMatchIn(plain(text))
}

/** Whether the person's own words ask to end, remove or empty something of theirs. */
object RemovalIntent {
    private val ASKED = words(
        "stop", "cancel", "end (the|my|it|that)", "turn off", "clear", "empty", "delete", "remove", "erase", "wipe", "forget", "get rid of", "(cross|check|tick)(ed)? ([\\p{L}' ]+ )?off",
        "take [\\p{L}' ]*off", "done", "finished", "i (got|have) (it|them|the)", "bought", "start over",
        "stopp?e?", "beende", "lösche?", "leere?", "entferne?", "streiche?", "erledigt", "fertig", "gekauft",
        "arrête[rz]?", "annule[rz]?", "supprime[rz]?", "vide[rz]?", "efface[rz]?", "enlève", "raye[rz]?", "c'est fait", "fini", "acheté",
        "detén", "cancela[r]?", "borra[r]?", "vac[ií]a[r]?", "elimina[r]?", "quita[r]?", "tacha[r]?", "hecho", "comprado", "terminado",
        "ferma[re]?", "annulla[re]?", "cancella[re]?", "svuota[re]?", "togli", "fatto", "comprato", "finito",
        "apaga[r]?", "limpa[r]?", "esvazia[r]?", "remove[r]?", "risca[r]?", "feito",
        "annuleer", "verwijder(en)?", "wis(sen)?", "leeg", "maak [\\p{L} ]*leeg", "streep", "klaar", "gedaan", "gekocht",
    )

    fun asked(text: String): Boolean = ASKED.containsMatchIn(plain(text))
}

/** Whether the person's own words ask for something to happen by itself from now on. */
object RuleIntent {
    private val ASKED = words(
        "when(ever)?", "every", "each", "always", "automatic(ally)?", "automations?", "as soon as", "from now on", "if",
        "wenn", "sobald", "immer", "jede[nrs]?", "automatisch", "automatisierung(en)?", "ab jetzt",
        "quand", "lorsque", "dès que", "chaque", "toujours", "automatiquement", "automatisations?",
        "cuando", "cada", "siempre", "en cuanto", "automáticamente", "automatizaci(ón|ones)",
        "quando", "ogni", "appena", "sempre", "automaticamente", "automazion[ei]", "assim que", "automaç(ão|ões)",
        "wanneer", "als", "zodra", "elke", "iedere", "altijd", "automatisering(en)?",
    )

    /** "Make it 7:45 instead": something they already have is to be different. */
    private val CHANGE = words(
        "change", "make (it|that|the)", "instead", "move", "earlier", "later", "add", "also", "too", "as well", "rename", "call (it|that)",
        "ändere?", "mach", "stattdessen", "lieber", "auch", "modifie[rz]?", "change[rz]?", "plutôt", "aussi", "cambia(r)?", "mejor", "también",
        "modifica(re)?", "invece", "anche", "muda(r)?", "altera(r)?", "também", "wijzig", "verander", "liever", "ook",
    )

    fun asked(text: String): Boolean = ASKED.containsMatchIn(plain(text))

    fun asksChange(text: String): Boolean = CHANGE.containsMatchIn(plain(text))
}

/** Whether the person's own words ask to be taken somewhere, or for a route. */
object NavigationIntent {
    private val ASKED = words(
        "navigate", "(take|drive|bring|guide|get) (me|us)", "directions?", "route", "start (the )?navigation",
        "(go|drive|head) to", "how do (i|we) get to",
        "navigiere?", "(bring|fahr)e? (mich|uns)", "fahre? (zu|nach|zum|zur)", "wegbeschreibung",
        "emmène(-| )(moi|nous)", "itinéraire", "navigue", "conduis(-| )(moi|nous)",
        "ll[eé]v[ae](me|nos)", "navega(r)?", "ruta", "cómo llego",
        "portami", "portaci", "naviga", "percorso", "indicazioni",
        "me lev[ea]", "lev[ea](-| )me", "rota", "como chego",
        "breng (me|mij|ons)", "navigeer", "rij naar",
    )
    private val NEGATED = words(
        "(don't|dont|do not|without|not|never|stop|cancel) ([\\p{L}']+ ){0,3}?(navigat(e|ing|ion)|driving|directions|route|take|go)",
        "nicht navigieren", "ohne (navigation|route)", "sans (itinéraire|navigation)", "sin (navegar|ruta)",
        "senza (navigare|percorso)", "sem (navegar|rota)", "zonder (navigatie|route)",
    )

    fun asked(text: String): Boolean = ASKED.containsMatchIn(plain(text)) && !forbidden(text)

    /** "Show it, but don't start a route": none may just start in this turn. */
    fun forbidden(text: String): Boolean = NEGATED.containsMatchIn(plain(text))
}

/** Whether the person's own words ask to look something up that was read before, and what kind of text they mean. */
object LookupIntent {
    private val ASKED = words(
        "search", "look(ing)? ([\\p{L}']+ ){0,4}?up", "google", "find out", "find (me )?(more|something|anything)",
        "(more|anything|something|news) (about|on)", "tell me more",
        "suche?", "finde? ([\\p{L}]+ ){0,3}?heraus", "schlage? ([\\p{L}]+ ){0,3}?nach", "mehr (über|zu|davon|dazu|darüber)",
        "cherche[rz]?", "recherche[rz]?", "en savoir plus", "busca(r|me)?", "averigua(r)?", "más (sobre|información)",
        "cerca(re|mi)?", "più (su|informazioni)", "pesquis(a|ar|e)", "procur(a|ar|e)", "mais sobre", "zoek(en)?", "meer over",
    )

    /** What was just read: "about that", "look it up". Not every "that", and not "for this weekend". */
    private val POINTS = words(
        "(about|for|on|up|google) (that|this|it|them|him|her|those|these)" +
                "(?! (morning|afternoon|evening|night|week|weekend|month|year|spring|summer|fall|autumn|winter)\\b)",
        "(that|this|it|them|him|her|those|these) up", "tell me more",
        "davon", "dazu", "darüber", "danach", "(nach|über) (ihn|ihm|sie|ihr|ihnen|diese[mnrs]?)", "sur (ça|cela|lui|elle|eux)",
        "sobre (eso|esto|él|ella|ellos|isso|isto|ele|ela)", "su (questo|quello|di lui|di lei|di loro)", "(daar|hier)(over|naar)",
    )
    private const val THE = "(the|this|that|these|those|my|his|her|their|last|[\\p{L}]+'s) ([\\p{L}']+ )?"
    private val NAMED = mapOf(
        OutsideText.APP_SCREEN to words(
            "$THE(screen|song|track|artist|band|singer|album|video|post)", "what'?s (playing|on)",
            "bildschirm", "écran", "pantalla", "schermo", "tela", "scherm",
        ),
        OutsideText.MESSAGE to words(
            "$THE(messages?|texts?|chat)", "(wrote|mentioned|sent me)",
            "nachricht(en)?", "geschrieben", "mensajes?", "messaggi(o)?", "mensage(m|ns)", "berichten?",
        ),
        OutsideText.EVENT to words(
            "$THE(calendar|meetings?|appointments?|events?)", "kalender", "termine?", "calendrier", "rendez-vous", "calendario",
            "appuntament[oi]", "calendário", "afspraa?k(en)?",
        ),
        OutsideText.OWN_WORDS to words(
            "$THE(list|notes?|reminders?)", "liste", "notiz(en)?", "erinnerung(en)?", "rappels?", "lista", "notas?", "promemoria", "lijst(je)?",
        ),
    )

    /** The kinds of text the person wants looked up. [latest] is what they would mean by "that". */
    fun about(text: String, latest: OutsideText?): Set<OutsideText> {
        val t = plain(text)
        if (!ASKED.containsMatchIn(t)) return emptySet()
        return NAMED.filterValues { it.containsMatchIn(t) }.keys + setOfNotNull(latest.takeIf { POINTS.containsMatchIn(t) })
    }
}

/** What the person's own words say of their calendar. */
object CalendarIntent {
    private val EVENT = words(
        "calendar", "meetings?", "appointments?", "events?", "reservation", "booking", "invit(e|ation)", "there", "that", "it", "next( one)?",
        "kalender", "termine?", "besprechung", "treffen", "dahin", "dorthin", "calendrier", "rendez-vous", "réunion", "là-bas",
        "calendario", "cita", "reunión", "allí", "ahí", "appuntamento", "riunione", "lì", "calendário", "compromisso", "reunião", "lá",
        "afspraak", "vergadering", "agenda", "daarheen",
    )
    private val ADD = words(
        "add", "put", "schedule", "book", "create", "set up", "füge?", "trage?", "eintragen", "hinzufügen", "erstelle?", "ajoute[rz]?", "mets", "crée[rz]?",
        "añade", "añadir", "agrega(r)?", "agendar", "pon", "crea(r)?", "aggiungi", "aggiungere", "metti", "adiciona(r)?", "marca(r)?", "voeg", "zet", "maak",
    )
    private val MOVE = words(
        "move", "shift", "change", "push", "postpone", "reschedule", "bring forward", "make (it|that)", "verschiebe?n?", "verlege?n?", "déplace[rz]?", "décale[rz]?",
        "repousse[rz]?", "mueve", "mover", "cambia(r)?", "pospón", "sposta(re)?", "rimanda", "muda(r)?", "adia(r)?", "verplaats(en)?", "verzet(ten)?",
    )
    private val CANCEL = words(
        "cancel", "delete", "remove", "drop", "call off", "take ([\\p{L}']+ ){1,4}?off", "lösche?n?", "streiche?n?", "sage? ([\\p{L}]+ ){0,4}?ab", "absagen", "annule[rz]?",
        "supprime[rz]?", "cancela(r)?", "borra(r)?", "elimina(re?)?", "annulla(re)?", "cancella(re)?", "apaga(r)?", "annuleer", "annuleren", "verwijder(en)?", "schrap",
    )

    /** They mean the event called [title], or one that was just talked about. */
    fun means(text: String, title: String?): Boolean {
        if (EVENT.containsMatchIn(plain(text))) return true
        val said = PersonWords.of(text)
        return PersonWords.of(title).any { it.length > 3 && it in said }
    }

    /** They ask for this kind of change. Not for just any: "add lunch" is no reason to cancel something. */
    fun asksToAdd(text: String): Boolean = ADD.containsMatchIn(plain(text))
    fun asksToMove(text: String): Boolean = MOVE.containsMatchIn(plain(text))
    fun asksToCancel(text: String): Boolean = CANCEL.containsMatchIn(plain(text))
}

/** Whether the person's own words ask to change the route that runs. */
object RouteIntent {
    private const val ROUTE_EN = "(navigat[\\p{L}]+|route|routing|directions|guidance)"
    private val END = words(
        "(stop|end|cancel|quit|exit|finish|turn off) ([\\p{L}']+ ){0,3}?$ROUTE_EN",
        "(navigation|route|routenführung|zielführung) ([\\p{L}]+ ){0,2}?(beenden|stoppen|abbrechen|aus)",
        "(beende|stoppe?|brich) ([\\p{L}]+ ){0,3}?(navigation|route|routenführung)",
        "(arrête[rz]?|quitte[rz]?|annule[rz]?) ([\\p{L}]+ |[\\p{L}]')*?(navigation|itinéraire|guidage)",
        "(para|parar|detén|termina|cancela|finaliza)r? ([\\p{L}]+ ){0,3}?(navegación|ruta)",
        "(ferma|interrompi|termina|annulla) ([\\p{L}]+ ){0,3}?(navigazione|percorso)",
        "(para|pare|encerra|encerre|termina|cancela)r? ([\\p{L}]+ ){0,3}?(navegação|rota)",
        "(stop|beëindig|annuleer) ([\\p{L}]+ ){0,3}?(navigatie|route)",
    )
    private val STOP = words(
        "(add|make|include|with) ([\\p{L}']+ ){0,6}?stop", "stop (at|by|off|for)", "on the way", "(first|before that)",
        "zwischenstopp", "(halte|halt) ([\\p{L}]+ ){0,3}?an", "unterwegs", "étape", "arrêt", "en route", "parada", "de camino", "tappa", "sosta",
        "lungo il percorso", "no caminho", "tussenstop", "onderweg",
    )

    fun end(text: String): Boolean = END.containsMatchIn(plain(text))

    fun stop(text: String): Boolean = STOP.containsMatchIn(plain(text))
}

/** Whether the person's own words ask to keep a place, or to forget where they went. */
object PlaceIntent {
    private val SAVE = words(
        "(save|store|keep|remember|add|set|change|update|correct) ([\\p{L}\\p{N}',.]+ ){0,12}?(as|to|place|places|address|home|work|location)",
        "(home|work|office|address|house|place)( address)? is", "is (my|our) (home|work|office|address|house|place)", "(i|we) (live|work) (at|in|on)",
        "speicher[en]*", "merk[e]? dir", "(zuhause|arbeit|adresse) ist", "(ich|wir) (wohne|wohnen|arbeite|arbeiten)",
        "enregistre[rz]?", "(maison|travail|adresse) est", "(j'habite|je travaille)", "guarda[r]?", "(casa|trabajo|dirección) (es|está)", "vivo en",
        "salva[re]?", "(casa|lavoro|indirizzo) è", "abito", "(casa|trabalho|endereço|morada) (é|fica)", "moro", "bewaar", "(thuis|werk|adres) is", "ik woon",
    )
    private val FORGET_RECENT = words(
        "(clear|delete|forget|remove|erase|wipe) ([\\p{L}']+ ){0,4}?(recents?|history|destinations|(last|latest) places)",
        "(lösche?|vergiss) ([\\p{L}]+ ){0,4}?(letzten|verlauf)", "(efface|supprime|oublie)[rz]? ([\\p{L}]+ ){0,4}?(récents?|historique)",
        "(borra|elimina|olvida)r? ([\\p{L}]+ ){0,4}?(recientes?|historial)", "(cancella|elimina|dimentica) ([\\p{L}]+ ){0,4}?(recenti|cronologia)",
        "(apaga|limpa|esquece)r? ([\\p{L}]+ ){0,4}?(recentes?|histórico)", "(wis|verwijder|vergeet) ([\\p{L}]+ ){0,4}?(recente|geschiedenis)",
    )

    fun save(text: String): Boolean = SAVE.containsMatchIn(plain(text))

    fun forgetRecent(text: String): Boolean = FORGET_RECENT.containsMatchIn(plain(text))
}
