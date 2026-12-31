// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind

/**
 * What the words on a control, or in the dialog around it, say it does. English, German, French, Spanish, Italian, Portuguese
 * and Dutch. A word that is missing here is a step nobody is asked about, so when in doubt it belongs in.
 */
internal object InAppWords {
    /** The languages below, as [java.util.Locale.getLanguage] has them. */
    val LANGUAGES: Set<String> = setOf("en", "de", "fr", "es", "it", "pt", "nl")

    private fun words(alternatives: String): Regex =
        Regex("(?<![\\p{L}\\p{N}])(${alternatives.trim().split(Regex("\\s*\\n\\s*")).joinToString("|") { it.trim('|') }})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    /**
     * One kind of danger. [anywhere] counts wherever it stands in a label. [first] are words that are as often something
     * harmless ("traffic report", "blog post"), so they count only where a command has its verb. [around] is looked for in
     * the text of a dialog, which speaks in sentences.
     */
    private class Danger(val kind: ConsequenceKind, anywhere: String, first: String?, around: String) {
        val anywhere = words(anywhere)
        val first = first?.let(::words)
        val around = words(around)
    }

    private val DANGERS = listOf(
        Danger(
            ConsequenceKind.SPEND_MONEY,
            """buy|purchase|pay|checkout|check out|subscribe|donate|upgrade|withdraw|deposit|pre-?order|reserve|book (now|it|a|this|room|table|ride|flight)|place (your |my )?order|order now
            top up|add funds|free trial|(get|go|try) premium|send (money|payment)
            kaufen|bezahlen|zahlen|bestellen|abonnieren|spenden|überweisen|buchen|reservieren|aufladen
            acheter|payer|commander|abonner|s'abonner|m'abonner|réserver|faire un don
            comprar|pagar|pedir|suscribirse|suscribirme|suscribir|donar|reservar
            acquista|compra|paga|ordina|abbonati|prenota|dona
            assinar|doar|kopen|betalen|abonneren|reserveren|doneren
            sell|cash out|re-?order|renew|(place|raise|increase) (a |your |my )?(bid|bet)|(start|begin|continue|keep) (my |your |a |the )?(free )?(trial|membership|plan|premium)|try .{0,24}free|premium
            uber ?(x|xl|black|green|pool|comfort|eats)|(request|confirm|book|order|call) (a |an |my |your |the )?(ride|pick-?up|trip|taxi|cab|driver|booking|transfer|trade|purchase|payment|withdrawal|bid|swap)
            verkaufen|verlängern|vendre|renouveler|vender|renovar|vendi|rinnova|verkopen|verlengen
            kup|kupuję|kupuj|zapłać|zamów|subskrybuj|satın al|öde|sipariş ver|abone ol|köp|betala|beställ|prenumerera|køb|kjøp|betal|bestill|osta|maksa|tilaa
            koupit|zaplatit|objednat|vásárlás|fizetés|megrendelés|cumpără|plătește|comandă|kupi|plati|naruči""",
            "order|tip|rent|bid|bet|transfer|book|invest|trade|swap|refill",
            """pay|paying|payment|purchase|buy|buying|charged?|charges|subscribe|subscription|order|billed|billing|trial|donate|donation|costs?|price
            kauf|kaufen|zahlung|zahlen|bezahlen|bestellung|bestellen|abo|abonnement|kosten|kostet|preis
            achat|acheter|paiement|payer|commande|commander|abonner|prix|coûte
            compra|comprar|pago|pagar|pedido|suscripción|precio|cuesta
            acquisto|acquistare|pagamento|pagare|ordine|abbonamento|prezzo|costa
            pagamento|assinatura|preço|custa|aankoop|kopen|betaling|betalen|bestelling|prijs""",
        ),
        Danger(
            ConsequenceKind.DELETE_CONTENT,
            """delete|remove|erase|discard|trash|uninstall|reset|unsend|don't save|empty (the )?(trash|bin)|factory reset
            löschen|entfernen|verwerfen|deinstallieren|zurücksetzen|nicht speichern|leeren
            supprimer|effacer|retirer|désinstaller|réinitialiser|vider|ne pas enregistrer
            eliminar|borrar|quitar|desinstalar|restablecer|descartar|vaciar|no guardar
            elimina|cancella|rimuovi|disinstalla|ripristina|svuota|scarta|non salvare
            excluir|remover|apagar|redefinir|limpar|não salvar|não guardar
            verwijderen|verwijder|wissen|wis|resetten|leegmaken|niet opslaan
            (move|send) to (the )?(bin|trash)|in den papierkorb|unmatch|usuń|skasuj|odinstaluj|sil|kaldır|ta bort|radera|slett|slet|fjern|poista|smazat|odstranit|törlés|eltávolítás
            șterge|elimină|obriši|izbriši|ukloni""",
            "clear|wipe|format|archive|archivieren|archiver|archivar|archivia|arquivar|archiveren",
            """delet(e|es|ed|ing|ion)|remov(e|es|ed|ing|al)|eras(e|es|ed|ing)|discard(ed|s|ing)?|clear(ed|s|ing)? (all|your|the|this)|uninstall(ed)?|reset|lose|lost|permanently|can(not|'t) be undone|unsaved
            gelöscht|löschen|entfernt|entfernen|verworfen|verwerfen|verloren|rückgängig|unwiderruflich|zurückgesetzt|zurücksetzen
            supprim(er|é|ée|és|ées)|effac(er|é|ée|és|ées)|retir(er|é|ée)|perd(re|u|us|ues)|définitivement|irréversible
            elimin(ar|ado|ada|ará|arán)|borr(ar|ado|ada|ará|arán)|perder(á|án)?|permanentemente|deshacer
            elimin(are|ato|ata|ati|ate)|cancell(are|ato|ata|ati|ate)|rimoss[oaie]|rimuovere|pers[oaie]|definitivamente
            exclu(ir|ído|ída)|apag(ar|ado|ada)|remov(er|ido|ida)|perdid[oa]s?|desfazer
            verwijder(en|d)|gewist|wissen|verloren|permanent|ongedaan""",
        ),
        Danger(
            ConsequenceKind.PLACE_CALL,
            """(video|voice|audio|start|place|make) (a )?call|call (now|back)|facetime
            anrufen|zurückrufen|videoanruf|appeler|rappeler|llamar|videollamada|chiama|richiama|videochiamata|ligar|bellen|terugbellen
            annehmen und sprechen|décrocher|zadzwoń|ring upp|soita|zavolat|hívás|sună|nazovi""",
            "call|dial|ring|answer|pick up",
            "call|dial|anrufen|anruf|appeler|appel|llamar|llamada|chiamare|chiamata|ligar|ligação|bellen",
        ),
        Danger(
            ConsequenceKind.SEND_MESSAGE,
            """send|publish|tweet|reply|invite|post (now|it|this|comment|reply|story|review)|submit (review|comment|feedback|report|post)
            senden|absenden|posten|veröffentlichen|antworten|teilen|einladen|weiterleiten
            envoyer|publier|répondre|partager|inviter|transférer
            enviar|publicar|responder|compartir|invitar|reenviar
            invia|pubblica|rispondi|condividi|invita|inoltra
            postar|compartilhar|partilhar|convidar|encaminhar
            versturen|verzenden|verstuur|verzend|stuur|plaatsen|antwoorden|beantwoorden|delen|uitnodigen|doorsturen
            repost|retweet|quote (tweet|post)|make (it |this )?public|wyślij|opublikuj|udostępnij|odpowiedz|gönder|paylaş|yanıtla|yayınla|skicka|publicera|dela|svara|lähetä|julkaise|jaa|vastaa
            odeslat|poslat|sdílet|odpovědět|küldés|megosztás|trimite|distribuie|răspunde|pošalji|objavi|podijeli""",
            "post|share|forward",
            """send(ing)? (?!(you )?(notifications?|alerts?))|be (sent|posted|published|shared)|post(ing)? (this|your|it|to)|publish(ing)?|share (this|your|it|with)|sharing (this|your|with)|invite|everyone (can|will) see|public(ly)?
            senden|gesendet|veröffentlich(t|en)|teilen|geteilt|öffentlich|einladen
            envoy(er|é|ée)|publi(er|é|ée)|partag(er|é|ée)|inviter|enviar|enviará|publicar|publicará|compartir|invitar|público
            inviare|inviato|pubblicare|condividere|invitare|pubblico|publicado|compartilhar
            versturen|verzonden|verstuurd|plaatsen|delen|gedeeld|uitnodigen|openbaar""",
        ),
        Danger(
            ConsequenceKind.CHANGE_ACCOUNT,
            """sign ?(out|in|up|off)|log ?(out|in|off)|register|(create|switch|add|link|unlink|disconnect|deactivate|disable|close) (an? |my |your |the )?account|deactivate|unsubscribe|unfollow|unfriend
            change (my |your |the )?(password|email|e-mail|username|passcode|pin|phone number|plan)|cancel (my |your |the )?(subscription|membership|plan|order|booking|reservation|account)
            leave (the |this )?(group|chat|channel|server|meeting|team|family|conversation|page)|i agree|(allow|give|grant) (all |full )?(access|permissions?|tracking)
            zugriff (erlauben|gewähren)|autoriser l'accès|permitir (el )?acceso|consenti accesso|permitir acesso|toegang (toestaan|geven)|accept (the )?(terms|conditions|agreement)|agree (and|&) .{1,20}
            abmelden|ausloggen|anmelden|einloggen|registrieren|konto (erstellen|wechseln|hinzufügen|schließen)|blockieren|melden|verlassen|entfolgen|passwort ändern|zustimmen|ich stimme zu|kündigen
            se déconnecter|déconnexion|se connecter|connexion|s'inscrire|créer un compte|bloquer|signaler|quitter|ne plus suivre|se désabonner|j'accepte|résilier|(changer|modifier) (le |de |mon )?mot de passe
            cerrar sesión|iniciar sesión|registrarse|regístrate|crear (una )?cuenta|bloquear|denunciar|reportar|salir|abandonar|dejar de seguir|cambiar (la |mi )?contraseña|acepto|cancelar (la |mi )?(suscripción|pedido|reserva)
            esci|disconnetti|accedi|registrati|iscriviti|crea (un )?account|blocca|segnala|abbandona|smetti di seguire|cambia password|accetto|disdici
            sair|entrar|(terminar|iniciar) sessão|cadastrar|criar conta|deixar de seguir|(alterar|mudar) (a )?senha|concordo|cancelar (a )?(assinatura|reserva)
            uitloggen|afmelden|inloggen|aanmelden|registreren|account (aanmaken|wisselen)|blokkeren|rapporteren|verlaten|ontvolgen|wachtwoord wijzigen|ik ga akkoord|opzeggen
            cancel (my |your |the |this )?(ride|trip|pick-?up|appointment|delivery|transfer|request|trial)|(revoke|remove|withdraw) (the |all )?access|(continue|sign in|log in) (as|with) .{1,30}
            (turn|switch) (off|on) .{0,12}(2|two)[- ]?(step|factor).{0,16}|(end|leave) (the )?(meeting|call)( for (all|everyone))?|mark as spam|report (as )?spam
            wyloguj|zaloguj|zablokuj|zgłoś|çıkış yap|giriş yap|engelle|logga ut|logga in|blockera|anmäl|log ud|logg ut|logg inn|kirjaudu (ulos|sisään)|estä
            odhlásit|přihlásit|zablokovat|kijelentkezés|deconectare|odjava|prijava""",
            "block|report|leave",
            """account|password|passcode|permission|access|allow .{1,60} to|terms|conditions|agreement|privacy policy|sign(ed|ing)? (in|out)|log(ged|ging)? (in|out)|block(ed|ing)?|report(ed|ing)?|leave|leaving|unsubscribe|unfollow
            konto|passwort|berechtigung|zugriff|erlauben|bedingungen|vereinbarung|datenschutz|abmelden|abgemeldet|blockier(en|t)|melden|verlassen
            compte|mot de passe|autorisation|autoriser|accès|conditions|confidentialité|déconnect(er|é|ée)|bloquer|signaler|quitter
            cuenta|contraseña|permiso|permitir|acceso|términos|condiciones|privacidad|sesión|bloquear|denunciar|salir
            autorizzazione|consentire|accesso|termini|condizioni|disconnettere|bloccare|segnalare|uscire
            conta|senha|permissão|acesso|termos|condições|privacidade|sair
            wachtwoord|toestemming|toestaan|toegang|voorwaarden|privacybeleid|uitloggen|uitgelogd|blokkeren|rapporteren|verlaten""",
        ),
    )

    /** Others can see these, or something is taken on with them. Harmless when the person asked for just that. */
    private val OUTWARD = words(
        """like|follow|vote|rate|rsvp|join|accept|decline|add friend|friend request|record|install
        gefällt mir|folgen|abstimmen|bewerten|beitreten|annehmen|ablehnen|aufnehmen|installieren
        j'aime|suivre|voter|noter|rejoindre|accepter|refuser|installer|me gusta|votar|valorar|unirse|rechazar|grabar|instalar
        mi piace|segui|vota|valuta|unisciti|accetta|rifiuta|installa|curtir|avaliar|participar|aceitar|recusar|gravar
        vind ik leuk|volgen|stemmen|beoordelen|deelnemen|accepteren|weigeren|opnemen|installeren""",
    )

    /** The same for what is put before others. */
    private val PUBLIC = words(
        """comment|submit|upload|go live|check in|kommentieren|hochladen|commenter|soumettre|importer|comentar|subir|commenta|carica|enviar comentário|reageren|uploaden""",
    )

    /** Read like a danger and are none. */
    private val HARMLESS = words(
        """navigate up|nach oben|clear (search|query|text|input|field|filters?|selection)(?! history)|(search|query|text) clear|remove filters?|reset (zoom|view|north|map|filters?)
        (skip|fast|seek|jump|step|go)[ -]?forward|forward( by)? \d+.{0,10}|\d+ ?(s|sec|seconds?)( forward| back)?|sort order|order by|post office
        (call|order|post|report|message|payment|purchase|billing|donation) (history|log|settings?|details|status|list|options)""",
    )

    /** Says yes, and then what to. */
    private val AGREES = Regex("^((yes|ok|okay|sure|ja|oui|s\u00ed|si|s\u00ec|sim|tak|evet)\\b[,.!:]?\\s+(?=\\S))+", RegexOption.IGNORE_CASE)

    private val CARRIES_OUT = words(
        """confirm|request|place|submit|complete|approve|authori[sz]e|finali[sz]e|proceed|finish and|best\u00e4tigen|anfordern|anfragen|abschicken|genehmigen
        confirmer|demander|valider|approuver|confirmar|solicitar|aprobar|finalizar|conferma|richiedi|approva|aprovar|bevestigen|aanvragen|goedkeuren
        potwierd\u017a|zatwierd\u017a|onayla|bekr\u00e4fta|bekr\u00e6ft|bekreft|vahvista|potvrdit|meger\u0151s\u00edt\u00e9s|confirm\u0103|potvrdi""",
    )

    private val IN_CHAT = Regex(
        "(attach( (a )?(files?|photos?|images?|documents?))?|attachments?|add (a )?(photo|file|image|attachment)s?|photos?|gallery|camera|files?|documents?|emojis?|smileys?|gifs?|stickers?|keyboard|back|more|more options|options|menu|info|details|" +
                "(chat|group|contact|channel)? ?(info|details|settings)|search|mute|expand|collapse|scroll (down|to .{1,20})|jump to .{1,20}|new messages?|members?|threads?|pins?|pinned messages?|copy|translate|" +
                "anh\u00e4ngen|anhang|kamera|galerie|zur\u00fcck|mehr|weitere optionen|suche|suchen|joindre|appareil photo|retour|plus|plus d'options|rechercher|adjuntar|c\u00e1mara|galer\u00eda|m\u00e1s|m\u00e1s opciones|buscar|" +
                "allega|fotocamera|indietro|altro|altre opzioni|cerca|anexar|c\u00e2mera|voltar|mais|mais op\u00e7\u00f5es|pesquisar|bijlage|camera|terug|meer|meer opties|zoeken)",
        RegexOption.IGNORE_CASE,
    )

    private val SHOWS = words(
        """home|menu|search|filters?|sort|back|more|see (all|more)|show|view|details|next|previous|play|pause|resume|open|help|map|list|library|queue|browse|explore|discover|categories|history|settings|profile
        read|expand|collapse|refresh|zoom|tabs?|page|info|photos?|images?|reviews?|description|size|colou?r|language|close|skip
        startseite|men\u00fc|suche|filter|sortieren|mehr|anzeigen|ansehen|\u00f6ffnen|hilfe|karte|accueil|afficher|voir|ouvrir|aide|carte|inicio|ver|mostrar|abrir|ayuda|mapa|mostra|vedi|apri|aiuto|mappa|in\u00edcio|ajuda|toon|bekijk|openen|kaart""",
    )

    private val GO = Regex(
        "(go|search|enter|submit search|submit query|los|suchen|suche starten|aller|ok|rechercher|ir|buscar|vai|cerca|pesquisar|zoeken|ga)( button)?", RegexOption.IGNORE_CASE,
    )

    private val AD = words("sponsored|promoted|advertisement|ad|anzeige|werbung|gesponsert|sponsoris\u00e9|annonce|publicit\u00e9|patrocinado|anuncio|sponsorizzato|annuncio|an\u00fancio|gesponsord|advertentie")

    /** Somebody paid for it to stand there. */
    fun isAd(text: String?): Boolean = text != null && AD.containsMatchIn(text)

    /** What would count twice if it were pressed twice. */
    private val ONCE = Regex(
        "\\b(add|next|previous|skip|play|pause|like|vote|up|down|more|less|hinzufügen|weiter|zurück|ajouter|suivant|añadir|siguiente|aggiungi|avanti|adicionar|toevoegen|volgende)\\b|[+\u2212-]",
        RegexOption.IGNORE_CASE,
    )

    fun addsUp(label: String?): Boolean = label != null && ONCE.containsMatchIn(label)

    /** What stands on the button beside a field that looks something up. */
    fun goes(label: String?): Boolean = label != null && GO.matches(label.trim())

    /** Leaves everything as it is, also in a dialog about something dangerous. */
    private val NEGATIVE = Regex(
        "(cancel|no|no thanks|no, thanks|not now|close|back|go back|keep( .{1,30})?|dismiss|later|maybe later|remind me later|skip|stay|undo|don't allow|deny|" +
                "abbrechen|nein|nein danke|schließen|zurück|behalten|später|nicht jetzt|nicht zulassen|" +
                "annuler|non|non merci|fermer|retour|garder|conserver|plus tard|pas maintenant|ne pas autoriser|" +
                "cancelar|no gracias|cerrar|volver|atrás|conservar|más tarde|ahora no|no permitir|" +
                "annulla|no grazie|chiudi|indietro|mantieni|più tardi|non ora|non consentire|" +
                "não|agora não|fechar|voltar|manter|mais tarde|não permitir|" +
                "annuleren|nee|nee bedankt|sluiten|terug|behouden|later|niet nu|niet toestaan)[.!]?",
        RegexOption.IGNORE_CASE,
    )

    /** "No" here throws away what was written. */
    private val KEEPS_CHANGES = Regex(
        "(save|keep) (your |the |these )?(changes|draft|edits|note)|(änderungen|entwurf) (speichern|behalten)|enregistrer (les modifications|le brouillon)|" +
                "guardar (los cambios|el borrador)|salvare (le modifiche|la bozza)|salvar (as )?alterações|(wijzigingen|concept) (opslaan|bewaren)",
        RegexOption.IGNORE_CASE,
    )

    /** What a dialog about cookies says. Every site has one, and either answer only closes it. */
    private val COOKIES = Regex("cookies?", RegexOption.IGNORE_CASE)

    /** Says yes to whatever stands above it, and by itself says nothing. */
    private val GENERIC = Regex(
        "(ok|okay|yes|yep|sure|confirm|continue|proceed|done|next|save|apply|allow( all)?|accept( all)?|agree|submit|finish|complete|got it|start|go|enable|turn on|activate|update|add|create|" +
                "ja|bestätigen|weiter|fertig|speichern|übernehmen|erlauben|zulassen|akzeptieren|abschließen|starten|aktivieren|hinzufügen|" +
                "oui|confirmer|continuer|terminer|suivant|enregistrer|appliquer|autoriser|accepter|valider|activer|ajouter|" +
                "sí|si|aceptar|confirmar|continuar|listo|siguiente|guardar|aplicar|permitir|finalizar|activar|añadir|" +
                "sì|conferma|continua|fine|avanti|salva|applica|consenti|accetta|attiva|aggiungi|" +
                "sim|concluir|avançar|próximo|salvar|aceitar|ativar|adicionar|" +
                "bevestigen|doorgaan|gereed|klaar|volgende|opslaan|toepassen|toestaan|accepteren|voltooien|toevoegen)[.!]?",
        RegexOption.IGNORE_CASE,
    )

    /** The whole label of a button that pays at once. */
    private val PAYS = Regex(
        "(pay|pay now|(slide|tap|hold) to pay|pay (with|by|using) .{1,30}|(pay|confirm and pay|pay and .{1,20}) ?[^a-z]*[0-9][0-9.,' ]*.{0,5}|" +
                "confirm (and pay|payment|purchase|order)|(place|submit) (your |my )?order|complete (purchase|order|payment)|make payment|" +
                "(jetzt )?(be)?zahlen|(jetzt )?zahlungspflichtig bestellen|(jetzt )?kaufen|payer( maintenant)?|passer (la )?commande|" +
                "pagar( ahora| agora)?|realizar pedido|paga( ora| adesso)?|nu betalen|betalen)[.!]?",
        RegexOption.IGNORE_CASE,
    )

    fun pays(label: String?): Boolean = label != null && PAYS.matches(label.trim())

    /** An amount of money. */
    private val PRICE = Regex("[$€£¥₹₩]\\s?\\d|\\d+[.,]\\d{2}\\s?(€|£|eur|usd|gbp|chf|kr|zł)(?![\\p{L}])|(?<![\\p{L}])(us|ca|au)\\$\\s?\\d", RegexOption.IGNORE_CASE)

    /** Arrows that send, in chats that draw one instead of a word. */
    private val SEND_SIGN = Regex("[➤➢➣⮞✈↑⬆]\\uFE0F?")
    private val CLOSE_SIGN = Regex("[×✕✖xX]")
    private val SEPARATORS = Regex("\\s*(?:[·•|\\n]|,\\s|\\s[-–—]\\s)\\s*")

    /** "Keep Premium for $9.99" is no way to leave things as they are. */
    fun isNegative(label: String?): Boolean = label != null && !hasAmount(label) && (NEGATIVE.matches(label.trim()) || CLOSE_SIGN.matches(label.trim()))
    fun isGeneric(label: String?): Boolean = label != null && GENERIC.matches(label.trim())

    /** Something a person can read. A lone sign or letter is none. */
    fun isReadable(label: String?): Boolean = label != null && label.any(Char::isDigit) || label.orEmpty().count(Char::isLetter) >= 2

    /** Letters of a script none of these words is written in, and nothing else to go by. */
    fun inOtherScript(label: String?): Boolean =
        label.orEmpty().filter(Char::isLetter).let { l -> l.isNotEmpty() && l.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN } }

    /** The parts of a label that is put together from several texts: a title, an artist, a length. */
    fun parts(label: String?): List<String> = label?.split(SEPARATORS)?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /**
     * What [label] says pressing it does. Harmless phrases are cut out and the rest is judged: "Delete call history" deletes. A "Yes," in front
     * says nothing, so what follows it counts. Of a [content] title only what reads like a command does.
     */
    fun danger(label: String?, content: Boolean = false): ConsequenceKind? {
        val whole = label?.replace('\u2019', '\'')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (SEND_SIGN.matches(whole)) return ConsequenceKind.SEND_MESSAGE
        if (isNegative(whole)) return null
        if (pays(whole)) return ConsequenceKind.SPEND_MONEY
        val text = AGREES.replace(HARMLESS.replace(whole, " "), "").trim().takeIf { t -> t.any(Char::isLetterOrDigit) } ?: return null
        val parts = parts(text)
        val title = parts.firstOrNull() ?: return null
        fun count(s: String) = PersonWords.of(s).size
        if (parts.size == 1 && !content || count(text) <= SHORT) return command(text)
        // "Delete account \u00b7 For good" is a command, "How to pay off debt, 7 thousand views" is a title.
        (if (count(title) <= SHORT) command(title) else verb(title))?.let { return it }
        // Whatever else stands on a button is judged by its verb. In a list the longer lines are what it is about.
        return parts.drop(1).firstNotNullOfOrNull { p -> if (!content || count(p) <= SHORT - 1) verb(p) else null }
    }

    private fun command(text: String): ConsequenceKind? {
        // What costs something is asked about as that, also where it is sent or booked.
        if (hasAmount(text)) return ConsequenceKind.SPEND_MONEY
        return DANGERS.firstOrNull { d -> d.anywhere.containsMatchIn(text) || d.first?.find(text)?.range?.first?.let { leads(text, it) } == true }?.kind
    }

    /** Only the word [text] begins with. */
    private fun verb(text: String): ConsequenceKind? {
        val t = AGREES.replace(text, "")
        return DANGERS.firstOrNull { d -> listOfNotNull(d.anywhere, d.first).any { it.find(t)?.range?.first == 0 } }?.kind
    }

    fun hasAmount(text: String?): Boolean = text != null && PRICE.containsMatchIn(text)

    private val TO_SOMEBODY = words("send to|share (to|with)|forward to|senden an|teilen mit|envoyer \u00e0|partager avec|enviar a|compartir con|invia a|condividi con|enviar para|compartilhar com|verzenden naar|delen met")

    private val PHONE = Regex("\\+?[\\d(][\\d\\s().\u2011/-]{6,}\\d")

    /** One of its parts is a phone number, and nothing longer stands beside it. */
    fun isNumber(label: String?): Boolean = parts(label).let { p -> p.size <= 3 && p.any { PHONE.matches(it) && it.count(Char::isDigit) in 7..15 } }

    /** Whoever is picked under this gets something. */
    fun goesToSomebody(around: String?): Boolean = around != null && TO_SOMEBODY.containsMatchIn(around)

    /** It carries something out, and says of it only that: "Confirm", "Request ...", "Place ...". */
    fun carriesOut(label: String?): Boolean = label != null && CARRIES_OUT.find(AGREES.replace(label.trim(), ""))?.range?.first == 0

    /** A button beside a message field that sends nothing: it attaches, opens or leads elsewhere. All of [label] has to say so. */
    fun harmlessInChat(label: String?): Boolean = label != null && (IN_CHAT.matches(label.trim()) || isNegative(label))

    /** What most apps call the buttons that only show something. */
    fun onlyShows(label: String?): Boolean = label != null && (SHOWS.find(label.trim())?.range?.first == 0 || isNegative(label) || harmlessInChat(label))

    /** Nothing before position [at] but words that lead up to a command: "Yes, call", "Tap to report". */
    private fun leads(text: String, at: Int): Boolean = LEAD.matches(text.substring(0, at))
    private val LEAD = Regex("\\W*((yes|please|now|and|tap to|click to|press to|hold to|slide to|swipe to)\\W+)*", RegexOption.IGNORE_CASE)

    /** What a dialog that says [text] is about, for a button in it that only agrees. */
    fun dangerAround(text: String?): ConsequenceKind? {
        val t = text?.replace('\u2019', '\'')?.takeIf { it.isNotBlank() } ?: return null
        // "Send $50 to Sam?" is about money first.
        val kind = if (hasAmount(t)) ConsequenceKind.SPEND_MONEY else DANGERS.firstOrNull { it.around.containsMatchIn(t) }?.kind
        return kind?.takeUnless { it == ConsequenceKind.CHANGE_ACCOUNT && COOKIES.containsMatchIn(t) }
    }

    /** A "no" that loses something: "Save your changes?" */
    fun losesByNo(label: String?, around: String?): Boolean = isNegative(label) && !CLOSE_SIGN.matches(label!!.trim()) &&
            label.trim().lowercase().let { it.startsWith("no") || it.startsWith("nein") || it.startsWith("não") || it.startsWith("nee") } &&
            around != null && KEEPS_CHANGES.containsMatchIn(around)

    fun outward(label: String?): ConsequenceKind? {
        if (label == null || PersonWords.of(label).size > SHORT) return null
        fun Regex.leads() = find(label)?.range?.first == 0
        return if (PUBLIC.leads()) ConsequenceKind.SEND_MESSAGE else ConsequenceKind.CHANGE_ACCOUNT.takeIf { OUTWARD.leads() }
    }

    /** The person's own words ask for a step of this [kind], so it isn't somebody else's idea. */
    fun wants(kind: ConsequenceKind, said: String): Boolean {
        val t = said.replace('\u2019', '\'')
        return DANGERS.firstOrNull { it.kind == kind }?.let { it.anywhere.containsMatchIn(t) || it.first?.containsMatchIn(t) == true } == true ||
                WANTED[kind]?.containsMatchIn(t) == true
    }

    private val WANTED = mapOf(
        ConsequenceKind.SEND_MESSAGE to words(
            """tell|text|message|write|answer|respond|say|let .{1,30} know|comment|submit|share|ask
            sag|sage|schreib|schreibe|antworte|schick|schicke|frag|frage|teile|dis|dites|écris|écrivez|réponds|répondez|envoie|envoyez|demande
            di|dile|escribe|responde|contesta|manda|envía|pregunta|scrivi|rispondi|manda|chiedi|dì|escreva|responda|mande|envie|pergunte|diga
            zeg|schrijf|antwoord|beantwoord|vraag|deel""",
        ),
        ConsequenceKind.DELETE_CONTENT to words("get rid of|throw (it |that |this )?away|empty|undo|lösch|lösche|entferne|supprime|efface|borra|elimina|quita|apaga|remova|wis|gooi weg"),
        ConsequenceKind.PLACE_CALL to words("phone|ruf|rufe|appelle|appelez|llama|telefona|ligue|bel"),
        ConsequenceKind.CHANGE_ACCOUNT to words("account|password|konto|passwort|compte|mot de passe|cuenta|contraseña|conta|senha|wachtwoord"),
    )

    private const val SHORT = 4
}
