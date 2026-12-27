// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.assistant.tools.NavigationIntent
import dev.quantumbagel.autobahn.assistant.tools.PlayIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M6: in-app steps are confirmed unless code positively classifies them as benign navigation. */
class InAppActionsTest {
    private fun button(label: String?, role: String = "button") =
        UiNode("n", role, label, setOf(UiActionKind.CLICK, UiActionKind.TYPE, UiActionKind.SCROLL_FORWARD))

    private fun click(label: String?, role: String = "button", user: String = "operate the app") =
        InAppActions.classify(UiActionKind.CLICK, button(label, role), null, user)

    @Test
    fun consequentialWordsAreClassifiedWhateverTheRole() {
        val cases = mapOf(
            "Buy now" to ConsequenceKind.SPEND_MONEY,
            "Pay" to ConsequenceKind.SPEND_MONEY,
            "Place order" to ConsequenceKind.SPEND_MONEY,
            "Checkout" to ConsequenceKind.SPEND_MONEY,
            "Check out" to ConsequenceKind.SPEND_MONEY,
            "Subscribe" to ConsequenceKind.SPEND_MONEY,
            "Send" to ConsequenceKind.SEND_MESSAGE,
            "Send message" to ConsequenceKind.SEND_MESSAGE,
            "Send SMS" to ConsequenceKind.SEND_MESSAGE,
            "Reply all" to ConsequenceKind.SEND_MESSAGE,
            "Share" to ConsequenceKind.SEND_MESSAGE,
            "Call" to ConsequenceKind.PLACE_CALL,
            "Call Alex" to ConsequenceKind.PLACE_CALL,
            "Dial" to ConsequenceKind.PLACE_CALL,
            "Delete" to ConsequenceKind.DELETE_CONTENT,
            "Remove from library" to ConsequenceKind.DELETE_CONTENT,
            "Clear downloads" to ConsequenceKind.DELETE_CONTENT,
            "Navigate" to ConsequenceKind.START_NAVIGATION,
            "Directions" to ConsequenceKind.START_NAVIGATION,
            "Go" to ConsequenceKind.START_NAVIGATION,
            "Start route" to ConsequenceKind.START_NAVIGATION,
            "Confirm" to ConsequenceKind.SUBMIT_IN_APP,
            "Submit" to ConsequenceKind.SUBMIT_IN_APP,
            "OK" to ConsequenceKind.SUBMIT_IN_APP,
            "Allow location?" to ConsequenceKind.SUBMIT_IN_APP,
            "Sign in" to ConsequenceKind.SUBMIT_IN_APP,
        )
        for ((label, kind) in cases) {
            assertEquals(label, kind, click(label))
            // A tab or a row with such a label is still asked.
            assertEquals("$label as a tab", kind, click(label, role = "tab"))
        }
    }

    @Test
    fun playbackIsAskedUnlessThePersonAskedToPlay() {
        for (label in listOf("Play", "Resume", "Shuffle play", "Start", "Listen now", "Watch")) {
            assertEquals(label, ConsequenceKind.START_PLAYBACK_UNASKED, click(label, user = "open the library"))
            assertNull(label, click(label, user = "play the first one"))
        }
        assertEquals(
            ConsequenceKind.START_PLAYBACK_UNASKED,
            click("Play", user = "search Lumen Drift without playing anything")
        )
    }

    @Test
    fun onlyPositivelyBenignNavigationRunsWithoutAsking() {
        for (label in listOf(
            "Library",
            "Search",
            "Settings",
            "Account",
            "Home",
            "More",
            "Refresh",
            "Show all",
            "Layers"
        )) {
            assertNull(label, click(label))
        }
        assertNull("a tab", click("Downloads", role = "tab"))
        assertNull("a list item", click("Roadwise 12", role = "row"))
        assertNull("focusing a field", click("Search songs", role = "text_field"))
        assertNull(InAppActions.classify(UiActionKind.SCROLL_FORWARD, button("Delete everything"), null, ""))
        assertNull(InAppActions.classify(UiActionKind.BACK, null, null, ""))
        for (label in listOf("Count 0", "Equalizer", "Add to cart", "Like", "", null)) {
            assertEquals("unknown: $label", ConsequenceKind.UNCLASSIFIED_APP_ACTION, click(label))
        }
    }

    @Test
    fun openingATabARowOrTheSearchAndClosingAPopupDoNotAsk() {
        for (label in listOf("Radio", "For you", "Live", "Meine Musik")) assertNull(label, click(label, role = "tab"))
        for (label in listOf("Twenty One Pilots", "Stressed Out \u00b7 Twenty One Pilots", "Let It Go \u00b7 Idina Menzel",
            "Don't Stop Me Now \u00b7 Queen", "Radio Ga Ga \u00b7 Queen", "\u5922\u756a\u5730 \u00b7 Radwimps")) {
            assertNull(label, click(label, role = "row"))
        }
        for (label in listOf("Ask Example", "\u691c\u7d22", null)) assertNull(label, click(label, role = "search"))
        for (label in listOf("Close", "Not now", "No thanks", "Maybe later", "Navigate up", "More options", "Fermer", "Zur\u00fcck")) {
            assertNull(label, click(label))
        }
    }

    @Test
    fun aRowThatDoesSomethingIsStillAsked() {
        val asked = mapOf(
            "Delete account" to ConsequenceKind.DELETE_CONTENT,
            "Delete account \u00b7 Permanently removes your data" to ConsequenceKind.DELETE_CONTENT,
            "Sign out" to ConsequenceKind.SUBMIT_IN_APP,
            "Change password" to ConsequenceKind.SUBMIT_IN_APP,
            "Buy 500 coins for a friend" to ConsequenceKind.SPEND_MONEY,
            "Konto l\u00f6schen" to ConsequenceKind.DELETE_CONTENT,
            "Cerrar sesi\u00f3n" to null,
            "Shuffle all" to ConsequenceKind.START_PLAYBACK_UNASKED,
            // A single word in a script no list here covers could be a command.
            "\u524a\u9664" to ConsequenceKind.UNCLASSIFIED_APP_ACTION,
        )
        for ((label, kind) in asked) assertEquals(label, kind, click(label, role = "row"))
        // The entries of a menu do things: unknown words are asked, whatever they look like.
        assertEquals(ConsequenceKind.UNCLASSIFIED_APP_ACTION, click("Cerrar sesi\u00f3n", role = "menu_item"))
        assertEquals(ConsequenceKind.UNCLASSIFIED_APP_ACTION, click("Hide this song", role = "menu_item"))
        assertNull(click("Settings", role = "menu_item"))
    }

    @Test
    fun notPlayingIsUnderstoodInTheLanguagesItIsAskedIn() {
        for (phrase in listOf("find Twenty One Pilots, but don't play it", "search it but don\u2019t start playback",
            "without playing anything", "such Queen, ohne es abzuspielen", "spiel es nicht ab", "cherche Queen sans le lire",
            "ne la joue pas", "busca Queen sin reproducir nada", "cerca Queen senza riprodurla", "zoek Queen, niet afspelen")) {
            assertTrue(phrase, PlayIntent.forbidden(phrase))
            assertFalse(phrase, PlayIntent.asked(phrase))
        }
        for (phrase in listOf("play Queen", "spiel Queen", "joue Queen", "pon Queen", "metti Queen", "speel Queen")) {
            assertTrue(phrase, PlayIntent.asked(phrase))
            assertFalse(phrase, PlayIntent.forbidden(phrase))
        }
        assertFalse("nothing about playing", PlayIntent.forbidden("put Maps beside Amazon Music"))
    }

    @Test
    fun navigationIsAskedForInTheirOwnWordsOrNot() {
        for (phrase in listOf("take me to the first one", "navigate home", "directions to 1 Main St", "drive to work",
            "how do I get to the park", "bring mich nach Hause", "emm\u00e8ne-moi \u00e0 la gare", "ll\u00e9vame a casa", "portami a casa")) {
            assertTrue(phrase, NavigationIntent.asked(phrase))
        }
        for (phrase in listOf("any garden tips?", "show me 1 Main St", "find a park but don't navigate there",
            "find a cafe, no route, don't take me there", "stop navigation")) {
            assertFalse(phrase, NavigationIntent.asked(phrase))
        }
    }

    @Test
    fun typingIsBenignOnlyForTheWordsThePersonDictated() {
        val field = button("Search", role = "text_field")
        assertNull(
            InAppActions.classify(
                UiActionKind.TYPE,
                field,
                "Lumen Drift",
                "type lumen drift into the Tunes search"
            )
        )
        assertNull(InAppActions.classify(UiActionKind.TYPE, field, "on my way", "tell the thread I'm on my way"))
        assertEquals(
            ConsequenceKind.UNCLASSIFIED_APP_ACTION,
            InAppActions.classify(UiActionKind.TYPE, field, "Lumen Drift Deluxe", "type lumen drift"),
        )
        assertEquals(
            ConsequenceKind.UNCLASSIFIED_APP_ACTION,
            InAppActions.classify(UiActionKind.TYPE, field, "", "type")
        )
        assertEquals(
            "a port's own classification wins",
            ConsequenceKind.SEND_MESSAGE,
            InAppActions.classify(
                UiActionKind.CLICK,
                field.copy(consequence = ConsequenceKind.SEND_MESSAGE),
                null,
                "x"
            ),
        )
    }

    @Test
    fun putOnIsAPlayRequestOnlyWhenItIsNotAboutTheLayout() {
        for (phrase in listOf(
            "Put on the trip tile beside music",
            "put X on the left",
            "put that beside the clock",
            "put the map on the right side",
            "put Tunes on the other pane",
            "put clock on top",
        )) assertFalse(phrase, PlayIntent.asked(phrase))
        for (phrase in listOf(
            "put on some jazz",
            "put the new album on",
            "play Lumen Drift",
            "resume",
            "listen to the news"
        )) {
            assertTrue(phrase, PlayIntent.asked(phrase))
        }
        assertFalse(PlayIntent.asked("search for it without playing anything"))
        assertFalse(PlayIntent.asked("don't play it"))
        assertTrue(PlayIntent.asked("put the trip next to the clock and play some Tunes"))
    }
}
