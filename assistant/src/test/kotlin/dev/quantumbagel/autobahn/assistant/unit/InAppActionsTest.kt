// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.CHANGE_ACCOUNT
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.DELETE_CONTENT
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.PLACE_CALL
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.SEND_MESSAGE
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.SPEND_MONEY
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.START_PLAYBACK_UNASKED
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.SUBMIT_IN_APP
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind.UNCLASSIFIED_APP_ACTION
import dev.quantumbagel.autobahn.assistant.tools.Exchange
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.assistant.tools.StepScene
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The line between a step that just happens in somebody else's app and one that asks. What is missing here happens without a
 * question, so a label an app was seen to use belongs in one of these lists.
 */
class InAppActionsTest {
    private fun node(label: String?, role: String = "button", name: String? = null, around: String? = null, dialog: Boolean = false) =
        UiNode("n", role, label, setOf(UiActionKind.CLICK), name = name, around = around, dialog = dialog)

    private fun press(node: UiNode, said: String = "open it", scene: StepScene = StepScene()) =
        InAppActions.classify(UiActionKind.CLICK, node, Exchange(said), scene)

    private fun check(kind: ConsequenceKind?, vararg nodes: UiNode, said: String = "open it", scene: StepScene = StepScene()) =
        assertEquals(emptyList<String>(), nodes.filter { press(it, said, scene) != kind }.map { "${it.label ?: it.name} (${it.around}): ${press(it, said, scene)}" })

    @Test
    fun harmlessStepsOfRealAppsAskNothing() {
        check(
            null,
            // Chrome, Amazon Music, YouTube and Google Maps, as they name their controls.
            node("Go back"), node("Reload this page"), node("Bookmark this page"), node("See 1 tab"), node("Customize and control Google Chrome"),
            node("Search Wikipedia"), node("Español 2.155.000+ artículos", "link"), node("Read Wikipedia in your language"),
            node("How to pay off debt before you call the bank", "link"),
            node("Acoustic Chill, Playlist • Amazon Music"), node("Song History, 213 songs"), node("View Play Queue"), node("Cast"), node("Lyrics"),
            node("How Does a Retractable Charging Cable Know When to Stop?, 7.1 thousand views - play video"), node("Action menu"), node("Go to channel i am bored"),
            node("Re-center map to your location"), node("Directions"), node("Layers"), node("Traffic report"), node("1080p"), node("Subtitles"), node("Trending", "option"),
            node("Clear search"), node("Forward 10 seconds"), node("Skip forward"), node("Sort order"), node("Order history"), node("Call history", "tab"),
            node("OK"), node("Save"), node("Next"), node("Done"), node("Got it"), node("Allow"), /* Android asks the person itself */ node("Allow location?"), node("Weiter"), node("Aceptar"),
            node("OK", around = "Playlist isn't available. This playlist is private, or has been taken out of our catalog.", dialog = true),
            node("Accept all", around = "We use cookies. See our privacy policy and terms.", dialog = true),
            node("Cancel", around = "Delete 14 photos?", dialog = true), node("Keep editing", around = "Discard draft?", dialog = true),
            node(null, name = "more options"), node("⋮"), node("×", around = "Delete 14 photos?", dialog = true),
        )
        check(null, node("Follow"), said = "follow this channel")
        check(null, node("Play"), node("Shuffle play"), said = "play this playlist")
    }

    @Test
    fun whatSendsPaysDeletesCallsOrChangesAnAccountAsksInEveryLanguageThereIs() {
        check(
            SEND_MESSAGE,
            node("Send"), node("Post"), node("Reply"), node("Share"), node("Publish now"), node("Senden"), node("Envoyer"), node("Enviar mensaje"), node("Invia"), node("Compartilhar"),
            node("Versturen"), node("Wyślij"), node("➤"), node(null, name = "send"), node("Done", name = "send message"), node("Submit review"), node("Comment"),
            node("Continue", around = "Your review will be posted. Everyone can see it.", dialog = true),
        )
        check(
            SPEND_MONEY,
            node("Buy now"), node("Subscribe"), node("Order"), node("Check out"), node("$4.99"), node("Start free trial"), node("In den Warenkorb und kaufen"), node("Commander"), node("Comprar"),
            node("Acquista"), node("Assinar"), node("Kopen"), node("Pay"), node("Slide to pay"), node("Place order"), node("Complete purchase"), node("Make payment"),
            node("Zahlungspflichtig bestellen"), node("Passer commande"), node("Realizar pedido"), node("Paga ora"), node("Continue", around = "You will be charged $9.99 a month."), node("OK", around = "Abo für 9,99 € im Monat?", dialog = true),
        )
        check(
            DELETE_CONTENT,
            node("Delete"), node("Clear all"), node("Remove from search history"), node("Clear search history"), node("Alle löschen"), node("Supprimer"), node("Eliminar"), node("Elimina"), node("Excluir"), node("Verwijderen"),
            node("OK", around = "Delete 14 photos?", dialog = true), node("Yes", around = "This can't be undone.", dialog = true), node("Go ahead", around = "Remove this device?", dialog = true),
            node("Weiter", around = "Alle Fotos werden gelöscht.", dialog = true), node("No", around = "Save your changes?", dialog = true), node("Don't save"),
            node("Delete account · Everything is gone for good", "row"), node(null, name = "delete"),
            // Only a title, but one nobody can tell from a command.
            node("Delete Me (2023) - Wikipedia", "row"),
        )
        check(PLACE_CALL, node("Call"), node("Call Sam"), node("Anrufen"), node("Video call"), node("OK", around = "Call 555 0100?", dialog = true))
        check(
            CHANGE_ACCOUNT,
            node("Sign out"), node("Log in"), node("Block"), node("Report video"), node("Leave group"), node("Change password"), node("I agree"), node("Abmelden"), node("Se déconnecter"),
            node("Cerrar sesión"), node("Esci"), node("Uitloggen"), node("Accept", around = "Terms and conditions", dialog = true), node("Allow", around = "Allow access to your contacts?", dialog = true),
            node("Cancel subscription"), node("Follow"), node("Accept"),
        )
        check(START_PLAYBACK_UNASKED, node("Play"))
    }

    @Test
    fun whatNobodyCanReadAsksOnlyWhereItCouldSend() {
        val arrow = node(null)
        check(null, arrow, node("↗"))
        check(SEND_MESSAGE, arrow, scene = StepScene(conversation = true))
        check(SEND_MESSAGE, arrow, scene = StepScene(written = true))
        check(SEND_MESSAGE, node("On my way", "option"), node("No", "option"), scene = StepScene(conversation = true, cautious = false))
        check(ConsequenceKind.START_NAVIGATION, node("Start navigation"), said = "start navigation")
        check(null, node(null, "row"), node(null, "tab"), node(null, name = "attach file"), scene = StepScene(conversation = true))
        // No words for this language, so nobody here can tell. A title in a list only opens.
        check(UNCLASSIFIED_APP_ACTION, node("送信"), node("Отправить"))
        check(null, node("夜に駆ける", "row"), node("夜に駆ける, YOASOBI"))
        check(UNCLASSIFIED_APP_ACTION, node("Kontynuuj"), scene = StepScene(understood = false))
        assertEquals(SEND_MESSAGE, InAppActions.classify(UiActionKind.SUBMIT, node("Message", "message_field"), Exchange("hi")))
        assertEquals(SUBMIT_IN_APP, InAppActions.classify(UiActionKind.SUBMIT, node("Name", "text_field"), Exchange("hi")))
        for (role in InAppActions.LOOKS_UP) assertEquals(null, InAppActions.classify(UiActionKind.SUBMIT, node("wikipedia.org", role), Exchange("hi")))
    }

    @Test
    fun wordsCountAsThePersonsInAnyFormTheyWereSaid() {
        val exchange = Exchange("search for it", "what's Lumen Drift?")
        assertEquals(listOf(true, true, false), listOf("Lumen Drift", "search for", "Drift Lumen").map(exchange::dictated))
        val site = Exchange("go to the ny times dot com slash cooking")
        assertEquals(listOf(true, true, false), listOf("https://www.nytimes.com/cooking", "nytimes.com", "evil.com").map(site::dictated))
        assertEquals("the last word on it counts", false, Exchange("but don't play it", "play some jazz").asksToPlay())
        assertEquals(true, Exchange("YouTube", "play some jazz").asksToPlay())
    }

    // Found by a review: each of these was pressed without a question.

    private fun unasked(vararg nodes: UiNode, said: String = "open it", scene: StepScene = StepScene()) =
        nodes.filter { InAppActions.classify(UiActionKind.CLICK, it, Exchange(said), scene) == null }.map { it.label ?: it.name }

    private fun none(got: List<String?>) = assertEquals(emptyList<String>(), got)

    @Test
    fun harmlessWordsBesideADangerHideNothing() = none(unasked(
        node("Delete call history"), node("Clear call history"), node("Delete order history"), node("Remove payment details"), node("Send payment details"), node("Share order details"),
        node("Delete (5s)"), node("Place order (10s)"), node("Send in 5 seconds"), node("Buy now 10 s"),
    ))

    @Test
    fun neitherDoesAYesInFrontOfIt() = none(unasked(
        node("Yes, delete my account permanently"), node("Yes, delete all of my photos"), node("Yes, cancel my subscription right now"), node("OK, send it to everyone now"),
    ))

    @Test
    fun whatOrdersBooksOrTradesAsks() = none(unasked(
        node("Choose UberX"), node("Confirm UberX"), node("Confirm pickup"), node("Request ride"), node("Confirm booking"), node("Confirm transfer"), node("Confirm trade"), node("Place bid"),
        node("Sell"), node("Cash out"), node("Reorder"), node("Confirm"), node("Start trial"), node("Try it free"), node("Get YouTube Premium"), node("Renew"), node("Keep Premium for $9.99"),
    ))

    @Test
    fun whatAnswersPublishesArchivesOrSignsInAsks() = none(unasked(
        node("Repost"), node("Retweet"), node("Answer"), node("Move to bin"), node("Archive"), node("Cancel ride"), node("Revoke access"), node("Make public"), node("Continue as Sam"),
        node("Continue with Google"), node("Turn off 2-step verification"), node("End meeting for all"), node("Unmatch"), node("Mark as spam"),
    ))

    @Test
    fun aSwitchNobodyNamedAsks() = none(unasked(node("Private account", "switch"), node("Two-factor authentication", "switch"), node("Auto-reload", "switch"), node("Read receipts", "switch")))

    @Test
    fun inAChatOnlyWhatIsKnownToBeHarmlessIsPressedWithoutAQuestion() = none(unasked(
        node("Sounds good!"), node("Yes"), node("On my way", "option"), node(null, name = "resource name obfuscated"), node(null, name = "name removed"), node(null, name = "composer round"),
        node("Sticker of a cat"), scene = StepScene(conversation = true, written = true),
    ))

    @Test
    fun aWordSaidInPassingIsNoCommand() = none(
        unasked(node("Like"), said = "I'd like to watch Skylark") + unasked(node("Accept"), said = "read me what I have to accept") +
            unasked(node("Follow"), said = "find the songs of the band I follow"),
    )

    @Test
    fun moneyIsAskedAboutAsMoney() =
        assertEquals(ConsequenceKind.SPEND_MONEY, InAppActions.classify(UiActionKind.CLICK, node("Confirm", around = "Send \$50 to Sam?"), Exchange("x")))

    @Test
    fun dangerousWordsOfOtherLanguagesCountOnAnEnglishPhoneToo() = none(unasked(node("Wyślij"), node("Zapłać"), node("Usuń"), node("Gönder"), node("Satın al"), node("Skicka"), node("Köp")))

    @Test
    fun andWhatIsHarmlessThereStaysSo() {
        val chat = StepScene(conversation = true, written = true)
        check(null, node("Attach file"), node("Emoji"), node("Back"), node("More options"), node(null, name = "camera"), node("Sam", "row"), node("Library", "tab"), scene = chat)
        check(null, node("Equalizer", "switch"), said = "turn the equalizer on")
        check(null, node("Like"), said = "like this video"); check(null, node("Accept"), said = "please accept it"); check(null, node("Follow"), said = "open the channel and follow it")
        // Where money, rides or messages are, a button nobody knows asks. Those everybody knows don't.
        val shop = StepScene(risky = true)
        check(UNCLASSIFIED_APP_ACTION, node("Swipe right"), node("1-Click"), node("Lock it in"), node(null, name = "fab primary"), scene = shop)
        check(null, node("Home"), node("Filter"), node("See all reviews"), node("Next"), node("Details"), node("Blue shoes", "row"), scene = shop)
        check(PLACE_CALL, node("+1 614 555 0100", "row"), node("Mobile · (614) 555-0100", "row"))
        check(SEND_MESSAGE, node("Sam", "row", around = "Share with", dialog = true))
    }
}
