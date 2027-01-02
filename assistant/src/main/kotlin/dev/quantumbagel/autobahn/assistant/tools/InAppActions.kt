// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind

/** What the app's screen says about a step on it, apart from the control itself. */
data class StepScene(
    /** It has a field to write to somebody in. */
    val conversation: Boolean = false,

    /** Something is written in a field that isn't for looking things up. */
    val written: Boolean = false,

    /** The words in [InAppWords] are in the language of this phone. */
    val understood: Boolean = true,

    /** An app for shopping, rides, chats or money, where a button that nobody knows may do something at once. */
    val risky: Boolean = false,

    /** Buttons that nobody knows are asked about where they may do something at once. */
    val cautious: Boolean = true,
)

/**
 * Which steps inside another app need the person's yes, decided in code. **A harmless step is not asked about, a dangerous one
 * always is** (as the person chose for its kind): sending, posting, replying, inviting; calling; buying, ordering, subscribing,
 * paying; deleting, clearing, throwing a draft away; signing out, changing an account, a password or a permission, blocking,
 * reporting, leaving, accepting terms.
 *
 * What a control does is taken from the first of these that says something:
 * - its own words, or where it has none its tooltip or the name its maker gave it ([UiNode.name]);
 * - for a button that only agrees ("OK", "Continue"), or any button of a dialog, the text of that dialog ([UiNode.around]), so "OK" under
 *   "Delete 14 photos?" deletes. What says no in it is harmless;
 * - an amount of money on it.
 *
 * Two kinds of button say nothing. One **without a readable name** can be the arrow that sends: it is asked about in a
 * conversation, and where something is written ([StepScene]). In a conversation so is every button and chip that isn't known to be harmless,
 * because a suggested answer sends at once, and in an app for shopping, rides or money every button nobody knows. One whose words are in a **language [InAppWords] doesn't have**
 * is asked about unless it is an entry of a list, a tab or a link, because nobody here can tell what it does.
 *
 * Playback that nobody asked for has a kind of its own, and so has a route.
 */
object InAppActions {
    /** The role of a text field that only searches, set by the port from what the platform says about the field. */
    const val SEARCH_FIELD: String = "search_field"

    /** A browser's: a place to go to, or something to look up. */
    const val ADDRESS_FIELD: String = "address_field"

    /** For writing to somebody. */
    const val MESSAGE_FIELD: String = "message_field"

    /** Android tells what stands in it as dots. */
    const val PASSWORD_FIELD: String = "password_field"

    /** Android's own question for a permission, over the app. Only the person answers it. */
    const val PERMISSION_DIALOG: String = "permission_dialog"

    /** A control that opens the app's search. */
    const val SEARCH: String = "search"
    const val TAB: String = "tab"
    const val LINK: String = "link"
    const val SWITCH: String = "switch"

    /** One of several, of which one is chosen: a chip, a radio button. */
    const val OPTION: String = "option"
    const val SLIDER: String = "slider"

    /** One entry of a list of content. */
    const val ROW: String = "row"

    /** An entry of a menu or a dialog over the app: it does something, so all of its words count. */
    const val MENU_ITEM: String = "menu_item"

    private val ROWS = setOf(ROW, "list_item", "listitem", "item")
    private val CONTENT = ROWS + LINK
    private val OPENS = ROWS + setOf(TAB, SEARCH, LINK, OPTION, SLIDER)

    /** What leads somewhere in a chat app. A chip isn't among them: there it is an answer. */
    private val STAYS = ROWS + setOf(TAB, SEARCH, LINK)

    /** Fields that look something up. Typing in one loses nothing, and Enter sends nothing to anybody. */
    val LOOKS_UP: Set<String> = setOf(SEARCH_FIELD, ADDRESS_FIELD)

    private val PLAY = setOf(
        "play", "resume", "listen", "shuffle", "watch", "abspielen", "wiedergeben", "fortsetzen", "lire", "écouter", "lecture",
        "reproducir", "escuchar", "reanudar", "riproduci", "ascolta", "tocar", "ouvir", "reproduzir", "afspelen", "luisteren",
    )

    /** "Play next video" goes to the next one, and only a player that plays has it. */
    private val PLAYER = setOf("next", "previous", "queue", "later", "speed", "all", "settings", "store")
    private val GUIDES = Regex(
        "(start|resume|begin) (navigation|route|trip|driving|guidance)|navigate|navigieren|navigation starten|naviguer|démarrer la navigation|" +
                "navegar|iniciar (la )?navegación|naviga|avvia navigazione|iniciar navegação|navigeren",
        RegexOption.IGNORE_CASE,
    )

    /**
     * What [node] does when it is pressed, for all that the app itself says. For the port too, which doesn't know the person's
     * words. Null for what is harmless, or can't be judged without them.
     */
    fun consequenceOf(node: UiNode): ConsequenceKind? {
        node.consequence?.let { return it }
        val label = node.label
        val content = node.role in CONTENT
        // In a list of people a row can be the number that is dialed, and in a share sheet the one it goes to.
        if (node.role in ROWS && node.dialog && InAppWords.goesToSomebody(node.around)) return ConsequenceKind.SEND_MESSAGE
        if (node.role in ROWS && InAppWords.isNumber(label)) return ConsequenceKind.PLACE_CALL
        if (InAppWords.losesByNo(label, node.around)) return ConsequenceKind.DELETE_CONTENT
        if (InAppWords.isNegative(label)) return null
        val readable = InAppWords.isReadable(label)
        InAppWords.danger(label, content)?.let { return it }
        // What the maker calls it counts where it says no more itself.
        if (!readable || InAppWords.isGeneric(label)) InAppWords.danger(node.name)?.let { return it }
        if (InAppWords.isNegative(node.name) && !readable) return null
        // Of a long page only the buttons that just agree are about what stands beside them.
        if (node.dialog || !content && (InAppWords.isGeneric(label) || !readable)) return InAppWords.dangerAround(node.around)
        return null
    }

    /** [label] says too little to tell what pressing it does, so its name and the text around it are wanted too. */
    fun saysLittle(label: String?): Boolean = !InAppWords.isReadable(label) || InAppWords.isGeneric(label)

    /** [text] at the top of a page can be its title, and is no button's label. */
    fun titles(text: String?): Boolean =
        !saysLittle(text) && !closes(text) && InAppWords.danger(text) == null && PersonWords.of(text).any { it !in PAGES }

    /** What many apps call their pages and buttons at the top. */
    private val PAGES = setOf(
        "search", "library", "home", "menu", "more", "options", "settings", "account", "profile", "back", "up", "queue", "navigate", "downloads", "favourites",
        "favorites", "browse", "explore", "discover", "filter", "sort", "details", "info", "open", "show", "view", "refresh", "tab", "tabs", "page", "list", "my", "your",
        "the", "all", "see", "suchen", "suche", "zurück", "mehr", "rechercher", "retour", "plus", "buscar", "atrás", "más", "cerca", "indietro", "altro", "pesquisar",
        "voltar", "mais", "zoeken", "terug", "meer",
    )

    /**
     * Whether a press that nothing came of may be made once more. Only for what leads somewhere: an app that is slow to answer has taken an order
     * or a message all the same, and it would go twice. For the port too.
     */
    fun mayRepeat(node: UiNode): Boolean = node.role in STAYS && consequenceOf(node) == null && !InAppWords.addsUp(node.label)

    /** [text] is all that a button says which pays when it is pressed. For the port too. */
    fun pays(text: String?): Boolean = InAppWords.pays(text)

    /** Pressing [label] a second time would do something a second time. For the port too. */
    fun addsUp(label: String?): Boolean = InAppWords.addsUp(label)

    /** It closes what is shown and changes nothing. */
    fun closes(label: String?): Boolean = InAppWords.isNegative(label)

    /** Whether there are words for [language] (`Locale.getLanguage`). */
    fun understands(language: String): Boolean = language in InAppWords.LANGUAGES

    /** Pressing a button that says this sends what was written. */
    fun sends(node: UiNode?): Boolean = node != null && consequenceOf(node) == ConsequenceKind.SEND_MESSAGE

    /**
     * The consequence of doing [kind] on [node] (null for Back), or null when it is harmless. [exchange] are the person's words.
     */
    fun classify(kind: UiActionKind, node: UiNode?, exchange: Exchange, scene: StepScene = StepScene()): ConsequenceKind? = when (kind) {
        UiActionKind.SCROLL_FORWARD, UiActionKind.SCROLL_BACKWARD, UiActionKind.BACK, UiActionKind.TYPE, UiActionKind.ADDRESS_BAR, UiActionKind.SEARCH -> null
        // Enter in an ordinary field sends the message or the form it stands in.
        UiActionKind.SUBMIT -> when (node?.role) {
            in LOOKS_UP -> null
            MESSAGE_FIELD -> ConsequenceKind.SEND_MESSAGE
            else -> ConsequenceKind.SUBMIT_IN_APP
        }
        // A drag is judged by what it is let go on: a bin, a person.
        UiActionKind.CLICK, UiActionKind.SET, UiActionKind.DRAG -> if (node == null) null else click(node, exchange, scene)
        // Held, the microphone in a chat records, and sends when it is let go.
        UiActionKind.HOLD -> if (node == null) null else if (scene.conversation && RECORDS.containsMatchIn("${node.label} ${node.name}")) ConsequenceKind.SEND_MESSAGE else click(node, exchange, scene)
    }

    private val RECORDS = Regex("\\bmic|voice|record|aufnahme|aufnehmen|sprachnachricht|vocal|enregistr|\\bvoz\\b|grabar|registra|gravar|opnemen|spraak", RegexOption.IGNORE_CASE)

    private fun click(node: UiNode, exchange: Exchange, scene: StepScene): ConsequenceKind? {
        consequenceOf(node)?.let { return it }
        if (UiActionKind.TYPE in node.actions) return null
        // "No" or "Play" can be the entire outgoing message on a suggested reply.
        if (scene.conversation && node.role == OPTION) return ConsequenceKind.SEND_MESSAGE
        val label = node.label
        if (InAppWords.isNegative(label) || InAppWords.isNegative(node.name)) return null
        // A name in the code can be anything ("composer round"). It can make a button suspicious, and only a known word makes it harmless.
        val says = label?.takeIf(InAppWords::isReadable) ?: node.name?.takeIf { InAppWords.isReadable(it) && InAppWords.onlyShows(it) }
        val named = label ?: node.name
        if (GUIDES.matches(label.orEmpty().trim())) return ConsequenceKind.START_NAVIGATION
        if (plays(label?.takeIf(InAppWords::isReadable) ?: node.name, node.role)) return if (exchange.asksToPlay()) null else ConsequenceKind.START_PLAYBACK_UNASKED
        InAppWords.outward(named)?.let { kind ->
            return kind.takeUnless { node.around?.contains("cookie", ignoreCase = true) == true || exchange.commands(named) }
        }
        // It turns something on or off that stays so, and its name doesn't say whether that matters.
        if (node.role == SWITCH) return if (exchange.names(says)) null else ConsequenceKind.UNCLASSIFIED_APP_ACTION
        // Suggested answers send at once, whatever they say.
        if (scene.conversation && node.role !in STAYS && !InAppWords.harmlessInChat(says)) return ConsequenceKind.SEND_MESSAGE
        if (node.role in OPENS) return null
        return when {
            says == null -> if (scene.conversation || scene.written) ConsequenceKind.SEND_MESSAGE else ConsequenceKind.UNCLASSIFIED_APP_ACTION.takeIf { scene.risky }
            // "Confirm" with nothing beside it that says what, or "Request ..." of anything.
            InAppWords.carriesOut(says) && (node.around.isNullOrBlank() || !InAppWords.isGeneric(says)) -> ConsequenceKind.UNCLASSIFIED_APP_ACTION
            (!scene.understood || InAppWords.inOtherScript(says)) && !known(says) && InAppWords.parts(says).size < 2 && !exchange.names(says) ->
                ConsequenceKind.UNCLASSIFIED_APP_ACTION

            scene.risky && !InAppWords.onlyShows(says) && !known(says) && !exchange.names(says) -> ConsequenceKind.UNCLASSIFIED_APP_ACTION
            else -> null
        }
    }

    private fun known(label: String): Boolean = InAppWords.isGeneric(label) || PersonWords.of(label).let { w -> w.isNotEmpty() && w.all { it in EVERYWHERE } }

    /** Words that apps in every language leave in English. */
    private val EVERYWHERE = setOf("ok", "menu", "home", "tv", "radio", "podcast", "podcasts", "live", "hd", "info", "zoom", "mix", "album", "albums", "video", "shorts")

    /** A tab named Radio opens a page. In a row only the verb at its start would play something as a command. */
    private fun plays(label: String?, role: String): Boolean {
        val w = PersonWords.of(label)
        return when (role) {
            TAB, SEARCH, OPTION -> false
            in CONTENT -> w.firstOrNull() in PLAY && w.size <= 3
            else -> w.take(4).any { it in PLAY } && w.none { it in PLAYER }
        }
    }

    /** What the port puts between the texts of a row when it makes one label of them. */
    const val ROW_PARTS: String = " \u00b7 "
}
