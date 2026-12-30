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

        /** Comes with every search. The words are for a link somebody gives. */
        val WEB = ToolGroup(
            "web", "read a web page, open it in a browser window, show a score or a longer answer from pages",
            "http*", "www", "*.com", "*.org", "*.net", "*.gov", "*.edu", "*.de", "*.fr", "*.es", "*.it", "*.nl", "*.pt", "*.co.uk",
            "link*", "article*", "website*", "webpage*", "web page*", "sum up", "sum that up", "sum it up", "summar*",
            "artikel*", "webseite*", "zusammenfass*", "lien*", "page web", "enlace*", "articulo*", "pagina web", "articol*", "artigo*", "samenvat*",
            results = setOf("web_page"),
        )

        val LAYOUTS = ToolGroup(
            "layouts", "saved layouts: save what is on screen under a name, open, rename or delete one",
            "layout*", "arrangement*", "save this", "save it", "save the screen", "save these", "saved",
            "anordnung*", "speicher*", "disposition*", "enregistre*", "disposicion*", "diseno*", "guarda*",
            "disposizion*", "salva*", "disposic*", "indeling*", "opslaan", "bewaar*",
        )

        val WINDOWS = ToolGroup(
            "windows", "what is open and where; for the app in a window: go back in it, start it again after it failed",
            "have open*", "is open here", "what's open", "what is open", "apps are open", "windows are open", "apps open", "on my screen", "on the screen",
            "on screen", "try again", "retry", "didn't appear", "didn't open", "won't open", "go back in*", "go back one", "step back", "back one step",
            "ist offen", "sind offen", "geoffnet", "habe ich offen", "auf dem bildschirm", "nochmal", "noch mal", "erneut", "geh zuruck", "gehe zuruck",
            "est ouvert*", "sont ouvert*", "applis ouvertes", "a l'ecran", "sur l'ecran", "reessa*", "reviens en arriere", "retourne en arriere",
            "tengo abiert*", "esta abiert*", "estan abiert*", "en pantalla", "en la pantalla", "reintent*", "intentalo de nuevo", "vuelve atras",
            "ho aperto", "e aperto", "sono apert*", "sullo schermo", "riprova*", "torna indietro",
            "tenho abert*", "esta abert*", "estao abert*", "na tela", "no ecra", "tenta* de novo", "tente novamente", "volta* atras",
            "heb ik open", "staat er open", "staan er open", "op het scherm", "opnieuw", "ga terug in",
        )

        val AUTOBAHN = ToolGroup(
            "autobahn", "Autobahn itself: its settings such as theme, text size, units and the side of the edge; whose messages come up; the car connection " +
                    "and how warm the phone is; its settings pages; closing the car display",
            "theme*", "dark*", "light mode", "day mode", "night mode", "contrast*", "buttons", "edge",
            "the text", "text size", "bigger text", "larger text", "smaller text", "text bigger", "text larger", "text smaller", "font*", "icons", "units", "miles", "kilomet*",
            "fahrenheit", "celsius", "keep the screen", "screen on", "stay on", "setting*", "autobahn", "exit", "quit", "disconnect*", "connected",
            "connection", "reconnect*", "too warm", "too hot", "it warm", "phone warm", "phone hot", "overheat*", "mute", "unmute", "only calls", "notification*",
            "alert*", "messages from", "more messages", "messages again", "let calls", "calls through", "shorter answers", "longer answers", "phone is locked",
            "car display", "letters", "too small", "can't read",
            "dunkel*", "helles", "tagmodus", "nachtmodus", "kontrast*", "knopfe", "rand", "schrift*", "einheiten", "meilen", "einstellung*", "beenden",
            "getrennt", "verbunden", "verbindung", "stumm*", "benachrichtigung*", "nur anrufe", "zu heiß", "zu warm", "bildschirm an",
            "sombre", "clair", "boutons", "bord", "police", "taille du texte", "unites", "reglage*", "parametre*", "quitte*", "deconnect*", "connecte*",
            "connexion", "que les appels", "trop chaud",
            "oscuro", "claro", "tema", "botones", "borde", "tamano del texto", "unidades", "millas", "ajuste*", "configuracion", "salir", "desconect*",
            "conectado", "conexion", "silencia*", "notificacion*", "solo llamadas", "solo las llamadas",
            "scuro", "chiaro", "pulsanti", "bordo", "dimensione del testo", "miglia", "chilometri", "impostazion*", "esci", "disconness*", "connesso",
            "connessione", "notific*", "solo chiamate", "solo le chiamate",
            "escuro", "botoes", "borda", "tamanho do texto", "milhas", "quilometros", "configurac*", "definic*", "sair", "conexao", "ligacao", "so chamadas",
            "donker*", "thema", "knoppen", "tekst", "eenheden", "mijlen", "instelling*", "afsluiten", "verbonden", "verbinding", "melding*", "alleen oproepen",
        )

        val PHONE = ToolGroup(
            "phone", "the phone's volume, Do Not Disturb, flashlight and brightness, and why Bluetooth, Wi-Fi and the hotspot can't be switched",
            "volume", "louder", "loud", "quieter", "softer", "turn it up", "turn it down", "turn that up", "turn that down", "turn the music up", "turn the music down",
            "turn up", "turn down", "mute", "unmute", "can't hear", "disturb*", "dnd", "flashlight", "flash light", "torch", "bright*", "dim", "dimmer", "bluetooth", "wifi", "wi-fi",
            "wireless network", "hotspot", "airplane mode", "some light",
            "lauter", "leiser", "lautstarke", "stumm*", "nicht storen", "taschenlampe", "heller", "dunkler", "helligkeit", "wlan", "flugmodus",
            "plus fort", "moins fort", "deranger", "lampe torche", "lampe de poche", "luminosite", "mode avion",
            "mas alto", "mas bajo", "volumen", "sube el", "baja el", "no molestar", "linterna", "brillo", "modo avion",
            "piu forte", "piu alto", "piu basso", "non disturbare", "torcia", "luminosita", "modalita aereo",
            "mais alto", "mais baixo", "nao perturb*", "lanterna", "brilho", "harder", "zachter", "niet storen", "zaklamp", "helderheid", "vliegtuigmodus",
        )

        val CALENDAR = ToolGroup(
            "calendar", "the person's calendar: what comes next, a day's events, whether they are free, and adding, moving or cancelling an event",
            "calendar", "meeting*", "appointment*", "event", "events", "my schedule", "schedule a*", "schedule my", "what's next", "what is next", "next up",
            "am i free", "am i busy", "i'm free", "free at", "do i have on", "do i have today", "do i have tomorrow", "do i have this", "do i have next", "planned", "coming up",
            "when am i", "which day am i", "what day am i", "could i meet", "can i meet",
            "lunch with", "dinner with", "breakfast with", "coffee with", "drinks with", "call with", "reservation",
            "kalender", "termin*", "besprechung*", "verabredung*", "bin ich frei", "habe ich zeit", "steht an", "mittagessen mit", "abendessen mit",
            "calendrier", "agenda", "rendez-vous", "reunion*", "suis-je libre", "je suis libre", "dejeuner avec", "diner avec",
            "calendario", "cita", "citas", "estoy libre", "comida con", "cena con", "almuerzo con",
            "appuntament*", "riunion*", "sono libero", "sono libera", "impegni", "pranzo con",
            "compromisso*", "reuniao", "reunioes", "estou livre", "almoco com", "jantar com",
            "afspra*", "vergadering*", "ben ik vrij", "lunch met", "eten met",
            results = setOf("event"),
        )

        val AUTOMATIONS = ToolGroup(
            "automations", "do something by itself whenever something happens: set up, list, explain, pause or delete",
            // "automat*" is also Polish, Czech, Swedish and more.
            "automat*", "whenever", "every time", "each time", "as soon as", "every day", "every morning", "every evening", "every night", "next time i", "next time we",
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

        val TIME = ToolGroup(
            "time", "timers, reminders by time or by what the car does, and alarms to wake up",
            "timer*", "countdown*", "remind*", "alarm*", "wake me", "wake us", "wake up", "snooze*", "how long left", "how much time", "minutes more", "more minutes", "minutes are up", "minutes from now",
            "wecker*", "weck mich", "wecke mich", "erinner*", "kurzzeitmesser",
            "minuteur*", "minuterie*", "rappel*", "reveil*", "temporizador*", "recuerdame", "recordatorio*", "despierta*", "despertador*", "alarma*",
            "ricordami", "promemoria", "sveglia*", "svegliami", "lembra*", "lembrete*", "acorda*", "wekker*", "herinner*", "maak me wakker",
            results = setOf("timer", "reminder"),
        )

        val LISTS = ToolGroup(
            "lists", "the person's lists, such as shopping, and their notes: add, read, cross off, clear, share",
            "list", "lists", "shopping", "groceries", "grocery", "note", "notes", "to do", "todo", "to-do", "write down", "write this down", "jot*", "cross off", "tick off", "check off",
            "liste", "listen", "einkaufsliste*", "einkauf*", "notiz*", "notier*", "aufschreib*", "schreib auf", "courses", "listes", "notes", "note", "noter",
            "lista", "listas", "compra", "compras", "nota", "notas", "anota*", "apunta*", "spesa", "liste", "appunt*", "annota*", "lijst*", "boodschappen*", "notitie*",
            results = setOf("list_entry"),
        )

        val MESSAGES = ToolGroup(
            "messages", "read new messages from any app, reply to them, write to somebody",
            "message*", "text", "texts", "texted", "texting", "sms", "wrote", "write to", "write back", "reply", "respond", "tell her", "tell him", "tell them", "tell * that", "tell * i'm", "tell * i'll", "let * know",
            "did * say", "anything new from", "heard from", "whatsapp", "telegram", "signal",
            "nachricht*", "schreib*", "geschrieben", "antwort*", "sag ihr", "sag ihm", "sms an", "ecris*", "ecrit", "repond*", "reponse", "dis lui",
            "mensaje*", "escrib*", "escrito", "respond*", "contesta*", "dile", "messaggi*", "scriv*", "scritto", "rispond*", "digli", "dille",
            "mensage*", "escrev*", "escreveu", "diz a*", "bericht*", "schrijf*", "geschreven", "antwoord*", "zeg tegen",
            results = setOf("conversation"),
        )

        val CALLS = ToolGroup(
            "calls", "call somebody, answer, decline or end a call, remember who \"Mom\" is",
            "call", "calls", "who called", "called me", "calling", "dial", "ring", "answer", "decline", "hang up", "pick up", "missed", "contact*", "get * on the phone", "talk to",
            "mom", "mum", "mama", "dad", "papa", "wife", "husband", "ambulance", "police", "emergency",
            "anruf*", "ruf", "rufe", "telefonier*", "auflegen", "leg auf", "kontakt*", "notruf", "appel*", "rappelle*", "rappeler", "decroche*", "raccroche*", "telephone a",
            "llama*", "cuelga*", "chiam*", "riaggancia", "telefona*", "liga", "ligar", "ligue", "atende*", "desliga*", "bel", "bellen", "ophangen", "neem op",
            results = setOf("person"),
        )

        val MEMORY = ToolGroup(
            "memory", "remember something for later conversations, or forget it",
            "remember*", "forget*", "keep in mind", "make a note", "note that", "the note", "from now on", "i prefer", "preference*",
            "merk dir", "merke dir", "vergiss", "vergessen", "ab jetzt", "souviens*", "retiens", "oublie*", "desormais", "recuerda*",
            "olvida*", "ricorda*", "dimentica*", "lembra*", "esquece*", "esqueca", "onthoud*", "vergeet*",
        )
    }
}
