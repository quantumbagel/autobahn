// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.journal.Entry
import dev.quantumbagel.autobahn.assistant.journal.JournalLines
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A recording is made to be handed to somebody, so what gets into it is out. Everything here goes through [JournalLines], the only way
 * to a file. All keys, codes and numbers are made up.
 */
class UnkeptTest {
    private val lines = JournalLines()

    private fun line(what: Noted, vararg fields: Pair<String, Any?>, turn: Long? = 1) =
        lines.line(Entry(what, 1_767_100_000_000, 5_000, "test-c1", turn, null, null, mapOf(*fields)))
            .also { assertFalse("one line", '\n' in it); AssistantJson.parseToJsonElement(it) }

    private fun assertGone(line: String, vararg secrets: String) = secrets.forEach { assertFalse("$it in $line", it in line) }

    // Put together here, so that no scanner takes this file for one that has a key in it.
    private val keys = listOf("sk-" + "proj-abcdEFGH1234ijkl", "tvly" + "-dev-aB3dE5fG7hI9", "AI" + "zaSyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p", "gh" + "p_a1B2c3D4e5F6g7H8i9J0k1L2")

    @Test
    fun keysAndTokensGoWhereverTheyStand() {
        for (key in keys) {
            assertGone(line(Noted.YOU, "text" to "my key is $key and that is it"), key)
            assertGone(line(Noted.CALL, "args" to """{"q":"$key","headers":{"Authorization":"Bearer $key"}}"""), key)
            assertGone(line(Noted.CALL, "args" to """{"q":"broken $key"""), key)
            assertGone(line(Noted.RESULT, "facts" to obj("url" to "https://api.example.test/v1?key=$key&q=trams")), key)
            assertGone(line(Noted.ERROR, "stack" to "java.io.IOException: 401 for $key\n\tat a.b.C(C.kt:1)"), key)
            assertGone(line(Noted.RESULT, "id" to key), key)
        }
        val opaque = "tr4mStopAtTheLightsAndT0kenOfNobodyKnownHere"
        for (name in listOf("Authorization", "api_key", "X-Api-Key", "accessToken", "refresh_token", "client-secret", "Set-Cookie", "password", "PIN", "otp")) {
            assertGone(line(Noted.RESULT, "facts" to obj(name to "swordfish 12")), "swordfish")
            assertGone(line(Noted.CALL, "args" to """{"deep":[{"$name":{"value":"swordfish"}}]}"""), "swordfish")
        }
        assertGone(line(Noted.RESULT, "message" to "It answered with $opaque."), opaque)
        assertGone(line(Noted.RESULT, "message" to "See https://sam:swordfish@files.example.test/a"), "swordfish")
        assertGone(line(Noted.RESULT, "message" to "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl"), "eyJzdWIiOiIxIn0", "c2lnbmF0dXJl")
        assertGone(line(Noted.RESULT, "message" to "-----BEGIN " + "PRIVATE KEY-----\nMIIabc\nDEF\n-----END " + "PRIVATE KEY-----"), "MIIabc", "DEF")
        assertGone(line(Noted.RESULT, "message" to "Paid with 4111 1111 1111 1111, from DE89 3704 0044 0532 0130 00"), "4111", "3704")
    }

    @Test
    fun aLoginCodeGoesWithWhateverSaysThatItIsOne() {
        // The sender or the title says what the number under it is, or a field's name does.
        assertGone(line(Noted.RESULT, "items" to listOf(obj("title" to "Your login code"), obj("text" to "482 913"))), "482")
        assertGone(line(Noted.RESULT, "facts" to obj("verification_code" to 591_204)), "591204")
        assertGone(line(Noted.RESULT, "facts" to obj("note" to "Dein Anmeldecode", "n" to listOf("7K2Q9"))), "7K2Q9")
        // It is known from then on, however it is written, and also where nothing says so.
        assertGone(line(Noted.ANSWER, "text" to "I typed 482913, then 48 29 13."), "482913", "48 29 13")
        assertGone(line(Noted.CALL, "args" to """{"op":"act","text":"482-913"}"""), "482-913")
        assertGone(line(Noted.RESULT, "message" to "Your code is ٤٨٢٩١٣"), "٤٨٢٩١٣")
        // An id that somebody else chose is no id of ours.
        assertGone(line(Noted.RESULT, "items" to listOf(obj("id" to "771903", "label" to "one-time code"))), "771903")
    }

    @Test
    fun ofATurnAboutAPasswordOnlyWhatWasDoneIsKept() {
        assertGone(line(Noted.HEARD, "words" to "swordfish is my password", "partials" to listOf(mapOf("at_ms" to 200, "words" to "swordfish")), turn = null), "swordfish")
        assertGone(line(Noted.YOU, "text" to "swordfish is my password for Tunes"), "swordfish")
        val call = line(Noted.CALL, "tool" to "app_action", "args" to """{"op":"act","action":"type","node":"0.1.2","text":"swordfish"}""")
        assertGone(call, "swordfish")
        for (kept in listOf("app_action", "\"type\"", "0.1.2")) assertTrue("$kept in $call", kept in call)
        assertGone(line(Noted.SPEAKS, "text" to "I typed swordfish into Tunes.", turn = null), "swordfish")
        assertGone(line(Noted.TURN, "status" to "completed", "reply" to "I typed swordfish into Tunes."), "swordfish")
        val next = line(Noted.YOU, "text" to "now play Lumen Drift", turn = 2)
        assertTrue(next, "Lumen Drift" in next)

        // Asked for by the assistant, it comes without the word.
        line(Noted.TURN, "reply" to "What is your password?", turn = 2)
        assertGone(line(Noted.HEARD, "words" to "swordfish", turn = null), "swordfish")
        assertGone(line(Noted.YOU, "text" to "swordfish", turn = 3), "swordfish")
        // Said in words, no pattern finds it.
        assertGone(line(Noted.YOU, "text" to "my pin is four eight two one", turn = 4), "four eight")
        for ((i, said) in listOf(
            "das Passwort lautet fisch", "ПАРОЛЬ fisch", "MI CONTRASEÑA ES fisch", "HASŁO to fisch", "salasanani on fisch", "şifrem fisch", "密码是fisch", "我的密碼 fisch",
        ).withIndex()) assertGone(line(Noted.YOU, "text" to said, turn = 5L + i), "fisch")
    }

    @Test
    fun aRequestRepeatsNothingOfItLater() {
        fun sent(vararg messages: ModelMessage) = line(Noted.REQUEST, "sent" to ModelRequest("Rules.", messages.toList(), emptyList(), ReplySettings(), obj()), turn = 9)
        val told = arrayOf(
            ModelMessage.User("type swordfish as the password", InputMode.SPEECH),
            ModelMessage.Assistant("", listOf(ToolCallRequest("call-1", "app_action", """{"text":"swordfish"}"""))),
            ModelMessage.ToolOutput("call-1", "app_action", obj("message" to "The field shows swordfish.")),
        )
        // The turn itself was seen by nobody: the recorder was turned on after it.
        val request = sent(*told, ModelMessage.User("and play something", InputMode.SPEECH))
        assertGone(request, "swordfish")
        assertTrue(request, "and play something" in request)
    }

    @Test
    fun aScreenThatAsksForAPaymentOrAPasswordIsNotKeptAtAll() {
        for (kind in SensitiveKind.entries) {
            val screen = AppScreen(
                "w", "com.example.shopfast",
                listOf(UiNode("a", "text", "Sam Rivers, 12 Mill Lane", emptySet()), UiNode("b", "text_field", "Visa ending 4242", setOf(UiActionKind.TYPE), kind)), "Pay 84.20",
            )
            assertGone(line(Noted.SCREEN, "screen" to screen), "Mill Lane", "4242", "84.20")
        }
        // Whoever writes a screen down in another way: one such control is enough.
        assertGone(line(Noted.RESULT, "result" to obj("title" to "Pay 84.20", "nodes" to listOf(obj("label" to "Mill Lane"), obj("sensitive" to "payment")))), "Mill Lane", "84.20")
    }

    @Test
    fun whatTellsWhatHappenedStays() {
        val line = line(
            Noted.RESULT, "took_ms" to 482_913, "node" to "0.2.0.1.0.0.3", "look" to "a1b2c3d4e5f6",
            "message" to "Season 2, episode 3 at 19:30, 1400 Main Street, revision 20261230", "url" to "https://news.example.test/a/12345?page=2",
        )
        for (kept in listOf("482913", "0.2.0.1.0.0.3", "a1b2c3d4e5f6", "1400 Main Street", "19:30", "/a/12345?page=2")) assertTrue("$kept in $line", kept in line)
        assertEquals("ids stay also beside a code", true, "0.2.0.1" in line(Noted.CALL, "args" to """{"node":"0.2.0.1","text":"login code 482913"}"""))
    }
}
