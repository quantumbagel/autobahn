// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind

/**
 * Which steps inside another app need the person's confirmation, decided in code. **The default is to confirm**: a
 * step runs without asking only when it is positively benign navigation within the app.
 *
 * Benign: scrolling, Back, opening a tab or a row of a list, opening the app's search, closing a popup, focusing a text
 * field, a button whose every word is navigation vocabulary (Library, Settings, Search, Refresh...), typing text the
 * person dictated in this turn, and Enter in a search field. The port says from platform facts what is a tab, a row or a
 * search; the entries of a menu or a dialog are no rows, because they do things.
 * Anything with a consequential word in its label is classified by that word first (pay, send, call, delete, navigate,
 * confirm...), whatever its role. In the long label of a row, a song's title for example, only its first word counts.
 * Playback starts ("Play", "Resume", "Shuffle"...) are confirmed unless the person's own words asked to play
 * ([PlayIntent]). Everything else, including an unlabelled control, is [ConsequenceKind.UNCLASSIFIED_APP_ACTION]: confirm.
 *
 * The words are English and the plain forms of German, French, Spanish, Italian, Portuguese and Dutch. A row whose label is
 * in another script is benign only when it reads like content (a title with something under it).
 */
object InAppActions {
    private val WORD = Regex("[\\p{L}\\p{N}']+")

    private val MONEY = setOf(
        "buy", "pay", "purchase", "checkout", "order", "subscribe", "donate", "tip", "rent", "bid", "bet", "upgrade", "premium",
        "transfer", "withdraw", "deposit",
        "kaufen", "bezahlen", "zahlen", "bestellen", "abonnieren", "spenden", "überweisen",
        "acheter", "payer", "commander", "abonner", "s'abonner", "comprar", "pagar", "pedir", "suscribirse", "suscribir",
        "acquista", "compra", "paga", "ordina", "abbonati", "assinar", "kopen", "betalen", "abonneren",
    )
    private val MESSAGE = setOf(
        "send", "post", "reply", "share", "publish", "tweet", "comment", "message", "forward", "invite",
        "senden", "antworten", "teilen", "einladen", "weiterleiten", "envoyer", "répondre", "partager", "publier", "inviter",
        "enviar", "responder", "compartir", "publicar", "invitar", "invia", "rispondi", "condividi", "pubblica", "invita",
        "compartilhar", "convidar", "versturen", "verzenden", "stuur", "antwoorden", "delen", "uitnodigen",
    )
    /** Those of [MESSAGE] that send, whatever the app. */
    private val SEND = setOf(
        "send", "post", "publish", "tweet", "senden", "envoyer", "publier", "enviar", "publicar", "invia", "pubblica", "versturen",
        "verzenden", "stuur",
    )
    private val CALL = setOf(
        "call", "dial", "ring", "facetime", "anrufen", "appeler", "llamar", "chiama", "ligar", "bellen",
    )
    private val DELETE = setOf(
        "delete", "remove", "clear", "erase", "discard", "trash", "uninstall", "unsubscribe", "unfollow", "block", "reset",
        "löschen", "entfernen", "verwerfen", "deinstallieren", "blockieren", "zurücksetzen", "supprimer", "effacer", "retirer",
        "désinstaller", "bloquer", "réinitialiser", "eliminar", "borrar", "quitar", "desinstalar", "bloquear", "restablecer",
        "elimina", "cancella", "rimuovi", "disinstalla", "blocca", "ripristina", "excluir", "remover", "apagar", "redefinir",
        "verwijderen", "wissen", "blokkeren",
    )
    private val NAVIGATE = setOf(
        "navigate", "navigation", "directions", "route", "go", "drive", "navigieren", "itinéraire", "naviguer", "navegar",
        "naviga", "indicazioni", "navigeren",
    )
    private val PLAY = setOf(
        "play", "resume", "listen", "shuffle", "watch", "radio", "start", "abspielen", "wiedergeben", "fortsetzen", "lire",
        "écouter", "lecture", "reproducir", "escuchar", "reanudar", "riproduci", "ascolta", "tocar", "ouvir", "reproduzir",
        "afspelen", "luisteren",
    )
    private val SUBMIT = setOf(
        "confirm", "submit", "ok", "okay", "yes", "accept", "agree", "allow", "continue", "done", "save", "apply",
        "finish", "sign", "log", "login", "logout", "register", "join", "enable", "disable", "turn", "change", "switch",
        "deactivate", "link", "unlink", "connect", "disconnect", "verify", "approve", "reject",
        "bestätigen", "akzeptieren", "zustimmen", "erlauben", "speichern", "anmelden", "abmelden", "registrieren", "ändern",
        "confirmer", "accepter", "autoriser", "enregistrer", "connexion", "déconnexion", "connecter", "déconnecter", "modifier",
        "confirmar", "aceptar", "permitir", "guardar", "acceder", "salir", "cambiar", "conferma", "accetta", "consenti", "salva",
        "accedi", "esci", "cambia", "aceitar", "salvar", "entrar", "sair", "alterar", "bevestigen", "accepteren", "toestaan",
        "opslaan", "inloggen", "uitloggen", "wijzigen",
    )

    /** Words that only move around inside the app. A button is benign only when every word of its label is one. */
    private val NAVIGATION = setOf(
        "search", "library", "home", "menu", "more", "options", "settings", "account", "profile", "back", "up", "queue",
        "downloads", "downloaded", "favourites", "favorites", "playlists", "albums", "artists", "songs", "podcasts",
        "episodes", "browse", "explore", "discover", "filter", "sort", "layers", "details", "info", "information",
        "open", "show", "view", "refresh", "reload", "tab", "tabs", "page", "list", "my", "your", "the", "all", "see",
        "expand", "collapse", "close", "dismiss", "skip", "later", "cancel", "no", "not", "now", "thanks", "maybe",
        "suchen", "suche", "zurück", "schließen", "mehr", "abbrechen", "rechercher", "recherche", "retour", "fermer", "plus",
        "annuler", "buscar", "atrás", "cerrar", "más", "cancelar", "cerca", "indietro", "chiudi", "altro", "annulla",
        "pesquisar", "voltar", "fechar", "mais", "zoeken", "terug", "sluiten", "meer", "annuleren",
    )

    /** Android's own label for the arrow at the top of a screen, whose words alone would mean a route. */
    private val PHRASES = setOf("navigate up", "nach oben", "not now", "no thanks")

    /** The role of a text field that only searches, set by the port from what the platform says about the field. */
    const val SEARCH_FIELD: String = "search_field"

    /** A control that opens the app's search. */
    const val SEARCH: String = "search"
    const val TAB: String = "tab"

    /** One entry of a list of content. */
    const val ROW: String = "row"

    /** An entry of a menu or a dialog over the app: it does something, so it is judged by its words like a button. */
    const val MENU_ITEM: String = "menu_item"

    private val ROWS = setOf(ROW, "list_item", "listitem", "item")
    private val BENIGN_ROLES = ROWS + setOf(TAB, SEARCH, "text_field", SEARCH_FIELD)

    private fun words(text: String?): List<String> =
        text?.lowercase()?.replace('\u2019', '\'')?.let { t -> WORD.findAll(t).map { it.value }.toList() }.orEmpty()

    /**
     * What a control's label alone says it does, for the port (which does not know the person's words). Playback words
     * are left out here: whether a "Play" needs asking depends on what the person said, which [classify] knows. In a row's
     * label of more than three words only the first one counts, where a command would have its verb.
     */
    fun consequenceOfLabel(label: String?, role: String? = null): ConsequenceKind? {
        if (label?.trim()?.lowercase() in PHRASES) return null
        val all = words(label)
        val w = if (role in ROWS && all.size > 3) all.take(1) else all
        return when {
            w.any { it in MONEY } || ("check" in w && "out" in w) -> ConsequenceKind.SPEND_MONEY
            w.any { it in MESSAGE } -> ConsequenceKind.SEND_MESSAGE
            w.any { it in CALL } -> ConsequenceKind.PLACE_CALL
            w.any { it in DELETE } -> ConsequenceKind.DELETE_CONTENT
            w.any { it in NAVIGATE } || ("start" in w && ("route" in w || "trip" in w)) -> ConsequenceKind.START_NAVIGATION
            w.any { it in SUBMIT } -> ConsequenceKind.SUBMIT_IN_APP
            else -> null
        }
    }

    /** Pressing a button that says this sends what was written. Others with a word for messages may only open a place to write. */
    fun sends(label: String?): Boolean = words(label).any { it in SEND }

    /**
     * The consequence of doing [kind] on [node] (null for Back), or null when it is benign. [typed] is the text of a
     * TYPE step; [userText] the person's words this turn.
     */
    fun classify(kind: UiActionKind, node: UiNode?, typed: String?, userText: String): ConsequenceKind? {
        node?.consequence?.let { return it }
        return when (kind) {
            UiActionKind.SCROLL_FORWARD, UiActionKind.SCROLL_BACKWARD, UiActionKind.BACK -> null
            UiActionKind.TYPE -> if (dictated(typed, userText)) null else ConsequenceKind.UNCLASSIFIED_APP_ACTION
            // Enter in a search field looks something up. Anywhere else it may send a message or a form.
            UiActionKind.SUBMIT -> if (node?.role == SEARCH_FIELD) null else ConsequenceKind.SUBMIT_IN_APP
            UiActionKind.CLICK -> click(node, userText)
        }
    }

    private fun click(node: UiNode?, userText: String): ConsequenceKind? {
        val label = node?.label
        val role = node?.role?.lowercase().orEmpty()
        consequenceOfLabel(label, role)?.let { return it }
        if (label?.trim()?.lowercase() in PHRASES) return null
        val w = words(label)
        // A tab named Radio opens a page. In a row only the verb at its start would play something as a command.
        val plays = when (role) {
            TAB, SEARCH -> false
            in ROWS -> w.firstOrNull() in PLAY && w.size <= 3
            else -> w.any { it in PLAY }
        }
        if (plays) return if (PlayIntent.asked(userText)) null else ConsequenceKind.START_PLAYBACK_UNASKED
        return when {
            role in ROWS && unreadable(label) && ROW_PARTS !in label.orEmpty() -> ConsequenceKind.UNCLASSIFIED_APP_ACTION
            role in BENIGN_ROLES -> null
            w.isNotEmpty() && w.all { it in NAVIGATION } -> null
            else -> ConsequenceKind.UNCLASSIFIED_APP_ACTION
        }
    }

    /** Letters of a script none of the word lists is written in. */
    private fun unreadable(label: String?): Boolean =
        label.orEmpty().any { it.isLetter() && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }

    /** What the port puts between the texts of a row when it makes one label of them. */
    const val ROW_PARTS: String = " \u00b7 "

    /** Every word of [text] is one the person used this turn, in whatever order. */
    fun said(text: String?, userText: String): Boolean {
        val t = words(text)
        return t.isNotEmpty() && words(userText).containsAll(t)
    }

    /** The typed text is the person's own words from this turn (case and spacing ignored). */
    fun dictated(typed: String?, userText: String): Boolean {
        val t = words(typed)
        if (t.isEmpty()) return false
        val u = words(userText)
        return u.windowed(t.size).any { it == t }
    }
}
