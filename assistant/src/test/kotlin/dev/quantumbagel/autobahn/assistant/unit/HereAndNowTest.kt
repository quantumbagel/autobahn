// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.FakeAudio
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.prompt.PromptBuilder
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.voice.ReplyLanguage
import dev.quantumbagel.autobahn.assistant.voice.VoiceChoice
import dev.quantumbagel.autobahn.assistant.voice.VoiceOption
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime
import java.util.Locale

/** The model knows the person's date, time and language, and a reply is read by a voice of the language it is in. */
class HereAndNowTest {
    private val now = HereAndNow(ZonedDateTime.parse("2026-12-24T23:05:30-05:00[America/New_York]"), Locale.US)

    @Test
    fun everyRequestCarriesTheMomentItIsMadeAt() = runTest {
        val provider = ScriptedProvider(listOf(say("Thursday."), say("Friday.")))
        val r: AssistantRig = rig(provider = provider)
        var time = now
        val session = AssistantSession(
            provider, r.registry, r.monitor, r.confirmations, r.clock, backgroundScope, audio = FakeAudio(), now = { time },
        )
        session.submit(UserInput.Typed("what day is it?"))
        time = now.copy(time = now.time.plusHours(1))
        session.submit(UserInput.Typed("and now?"))
        assertEquals(
            obj(
                "date" to "2026-12-24", "weekday" to "Thursday", "time" to "23:05", "time_zone" to "America/New_York",
                "utc_offset" to "-05:00", "phone_language" to "en-US",
            ),
            provider.requests[0].context["now"],
        )
        val second = provider.requests[1].context["now"].toString()
        assertTrue(second, second.contains("2026-12-25") && second.contains("Friday"))
        assertFalse("the instructions stay the same from turn to turn", provider.requests[0].system.contains("2026"))
        assertEquals(provider.requests[0].system, provider.requests[1].system)
    }

    @Test
    fun replyLengthIsThePersonsSettingAlone() {
        val prompts = Verbosity.entries.map { PromptBuilder.system(rigless, ReplySettings(verbosity = it)) }
        assertEquals(3, prompts.toSet().size)
        prompts.forEachIndexed { i, p -> assertTrue(p.contains(PromptBuilder.length(Verbosity.entries[i]))) }
        assertFalse(prompts.any { it.contains("driv", ignoreCase = true) || it.contains("glance") })
        assertTrue(prompts.all { it.contains("language the person uses") })
    }

    private val rigless = dev.quantumbagel.autobahn.assistant.tool.ToolRegistry.EMPTY

    @Test
    fun aReplysLanguageIsRecognizedByItsScriptAndSmallWords() {
        val cases = mapOf(
            "The window is on the layout." to "en",
            "Couldn't reach the assistant. Check your connection." to "en",
            "Die Karte ist jetzt neben der Musik." to "de",
            "La carte est à côté de la musique." to "fr",
            "El mapa está al lado de la música." to "es",
            "La mappa è accanto alla musica, non ho avviato nulla." to "it",
            "O mapa está ao lado da música e não toquei nada." to "pt",
            "De kaart staat naast de muziek en het is niet gestart." to "nl",
            "Mapa jest obok muzyki i nic nie gra." to "pl",
            "地図を音楽の横に置きました。" to "ja",
            "지도를 음악 옆에 두었습니다." to "ko",
            "地图在音乐旁边。" to "zh",
            "Карта рядом с музыкой." to "ru",
        )
        for ((text, language) in cases) assertEquals(text, language, ReplyLanguage.detect(text))
        for (unclear in listOf("", "OK.", "12:30", "Twenty One Pilots")) assertNull(unclear, ReplyLanguage.detect(unclear))
    }

    @Test
    fun anUnclearReplyIsInThePhonesLanguageAndAKnownOneInThePhonesFormOfIt() {
        val phone = listOf(Locale.GERMANY, Locale.UK)
        assertEquals(Locale.GERMANY, ReplyLanguage.of("OK.", phone))
        assertEquals(Locale.UK, ReplyLanguage.of("The window is on the layout.", phone))
        assertEquals(Locale.forLanguageTag("fr"), ReplyLanguage.of("La carte est dans la fenêtre.", phone))
    }

    @Test
    fun theChosenVoiceReadsOnlyItsOwnLanguage() {
        val voices = listOf(VoiceOption("anna", Locale.GERMANY), VoiceOption("sam", Locale.US))
        assertEquals("anna", VoiceChoice.pick("anna", Locale.forLanguageTag("de"), voices))
        assertNull(VoiceChoice.pick("anna", Locale.US, voices))
        assertNull(VoiceChoice.pick(null, Locale.US, voices))
        assertNull("gone", VoiceChoice.pick("removed", Locale.US, voices))
    }

    @Test
    fun aTextThatMustNotLeaveThePhoneIsNeverReadByANetworkVoice() {
        val voices = listOf(
            VoiceOption("sam", Locale.US, offline = true), VoiceOption("louise-online", Locale.FRANCE),
            VoiceOption("anna", Locale.GERMANY, offline = true), VoiceOption("vreni", Locale.forLanguageTag("de-CH"), offline = true),
        )
        assertEquals("sam", VoiceChoice.offline("sam", Locale.US, voices))
        assertEquals("the message is German", "anna", VoiceChoice.offline("sam", Locale.GERMANY, voices))
        assertEquals("vreni", VoiceChoice.offline(null, Locale.forLanguageTag("de-CH"), voices))
        assertEquals("French has only a network voice", "sam", VoiceChoice.offline("sam", Locale.FRANCE, voices))
        assertNull(VoiceChoice.offline(null, Locale.FRANCE, voices))
        assertNull(VoiceChoice.offline("louise-online", Locale.FRANCE, voices))
    }
}
