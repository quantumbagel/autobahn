// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.port.AlertChoice
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.OwnSetting
import dev.quantumbagel.autobahn.assistant.port.PhoneControl
import dev.quantumbagel.autobahn.assistant.port.PhoneSurroundings
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.WhatToSay
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's own controls and Autobahn's settings by voice: what changed is read back, and what can't be is said. */
class PhoneAndSettingsTest {
    private val provider = ScriptedProvider()

    private suspend fun AssistantRig.use(tool: String, vararg args: Pair<String, Any?>): Pair<ResultStatus, String> {
        this@PhoneAndSettingsTest.provider.enqueue(step(call(tool, *args)), say("Done."))
        return session.submit(UserInput.Speech("go on")).exec(tool).result.let { it.status to it.message }
    }

    @Test
    fun theVolumeIsReadBackAndWhatDidNotChangeIsNeverSaidToHave() = runTest {
        val r = rig(provider = provider)
        r.session.localFirst = true
        assertEquals("The phone's volume is at 54 percent.", r.session.submit(UserInput.Speech("Louder!")).reply)
        r.session.submit(UserInput.Speech("Mute."))
        assertEquals(0, r.phone.now[PhoneControl.VOLUME])
        r.session.submit(UserInput.Speech("Unmute."))
        assertEquals("as loud as it was", 54, r.phone.now[PhoneControl.VOLUME])
        r.session.submit(UserInput.Speech("Undo."))
        assertEquals(0, r.phone.now[PhoneControl.VOLUME])
        assertTrue("none of it needs the model", provider.requests.isEmpty())

        r.phone.around = PhoneSurroundings(onCar = true, carIsWireless = true)
        assertTrue(r.use("phone_control", "what" to "volume", "to" to "50").second.endsWith("use the car's own volume."))
        r.phone.ignored += PhoneControl.entries
        assertEquals(
            ResultStatus.UNSUPPORTED to "Android didn't let me change the volume from here. Use your car's volume knob.",
            r.use("phone_control", "what" to "volume", "to" to "up"),
        )
        r.phone.now[PhoneControl.DO_NOT_DISTURB] = 100
        assertTrue(r.use("phone_control", "what" to "do_not_disturb", "to" to "off").second.startsWith("Do Not Disturb is still on."))
        r.use("phone_control", "what" to "wifi", "to" to "off").let { (status, words) ->
            assertEquals(ResultStatus.UNSUPPORTED, status)
            assertTrue(words, words.endsWith("turning it off would end that."))
        }
    }

    @Test
    fun aSettingAndAnAppsMessagesChangeWithTheirPresentValueSaidAndGoBackWithUndo() = runTest {
        val r = rig(provider = provider)
        assertEquals(ResultStatus.OK to "Changed the text size to large.", r.use("autobahn", "action" to "set", "setting" to "text_size", "value" to "bigger"))
        r.use("undo")
        assertEquals("standard", r.own.settings[OwnSetting.TEXT_SIZE])
        assertEquals(ResultStatus.EMPTY, r.use("autobahn", "action" to "set", "setting" to "units", "value" to "kilometers").first)
        r.use("autobahn", "action" to "set", "setting" to "theme", "value" to "dark")
        r.use("autobahn", "action" to "set", "setting" to "buttons_side", "value" to "right")
        assertEquals(ThemeMode.NIGHT, r.editor.live.theme.mode)
        assertTrue(r.use("autobahn", "action" to "settings").second.startsWith("The theme is night, the side Autobahn's edge is on is right,"))

        val chat = "com.example.chatterbox"
        r.use("autobahn", "action" to "alerts", "app" to "ChatterBox", "value" to "mute")
        assertEquals(AlertChoice.MUTE, r.own.alerts[chat])
        r.use("undo")
        assertEquals(AlertChoice.SHOW, r.own.alerts[chat])
        r.own.messagesOff = "Messages are off."
        assertEquals("not \"they come up\" where they don't", "Messages are off.", r.use("autobahn", "action" to "alerts", "value" to "show").second)
        r.use("autobahn", "action" to "alerts", "app" to "all", "value" to "only_calls")
        assertTrue(r.own.onlyCalls)
    }

    @Test
    fun whatDecidesWhoMayDoWhatIsLeftToThePersonsHandAndPagesOpenOnlyWhereThePhoneIs() = runTest {
        val r = rig(provider = provider)
        for (setting in listOf("apps_while_phone_locked", "app_windows", "when_to_ask", "private_data", "app_permissions", "provider_and_key")) {
            r.use("autobahn", "action" to "set", "setting" to setting, "value" to "on").let { (status, words) ->
                assertEquals(setting, ResultStatus.UNSUPPORTED, status)
                assertTrue(words, words.startsWith("That is only changed by hand. You find it on your phone, in Settings, "))
            }
        }
        assertEquals("It's open: Settings, Dashboard, Layouts.", r.use("autobahn", "action" to "open_page", "page" to "layouts").second)
        val page = r.registry["autobahn"]!!.params.single { it.name == "page" }.description
        for ((old, now) in mapOf("record what happens" to "recordings", "media access" to "ready_for_the_car", "assisted control" to "ready_for_the_car")) {
            assertTrue("$old is found by its old name: $page", Regex("$now is also: [^.]*$old").containsMatchIn(page))
        }
        r.own.onCar = true
        assertEquals(ResultStatus.UNSUPPORTED, r.use("autobahn", "action" to "open_page", "page" to "layouts").first)
        assertEquals(listOf(OwnPage.LAYOUTS), r.own.opened)
    }

    @Test
    fun whatCanBeSaidComesFromTheToolsFitsTheMomentAndIsShownWhereThePersonIs() = runTest {
        val r = rig(provider = provider)
        r.session.localFirst = true
        suspend fun now() = WhatToSay.now(r.registry.all, 4)
        assertEquals("a new tool says what people say for it", emptyList<String>(), r.registry.all.filter { it.sayings == null }.map { it.name })
        assertEquals(listOf("Open Autobahn Probe", "Find a gas station near me", "Read my messages", "Set a timer for ten minutes"), now())
        r.route.runs(null)
        r.people.messagesOff = "Autobahn may not read your messages yet."
        assertEquals("what goes on comes first, and what isn't set up isn't offered", "How long until we arrive?", now().first())
        assertFalse(now().toString(), "Read my messages" in now())
        val read = WhatToSay.byTopic(r.registry.all).flatMap { it.sayings }.single { it.words == "Read my messages" }
        assertEquals("it is on the page all the same, with the way to it", OwnPage.READY_FOR_THE_CAR, read.missing?.where)

        val onPhone = r.session.submit(UserInput.Speech("What can you do?"))
        assertEquals("I can arrange your apps, play music, find places and set timers and reminders. You can see all of it on the screen now, in words to say.", onPhone.reply)
        assertEquals(listOf(OwnPage.WHAT_CAN_I_SAY), r.own.opened)
        r.own.onCar = true
        val inCar = r.session.submit(UserInput.Typed("what can i say", aloud = true))
        assertTrue(inCar.reply, inCar.reply.endsWith("Try this: How long until we arrive?"))
        assertEquals("nothing to scroll", 3, (inCar.exec("autobahn").result.card!!.shape as Card.Rows).rows.size)
        assertEquals("the phone is away", 1, r.own.opened.size)
        assertTrue("none of it needs the model", provider.requests.isEmpty())
    }

    @Test
    fun exitClosesTheCarDisplayOnlyAfterAYesThatKnowsWhatItTakesToComeBack() = runTest {
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)
        val r = rig(provider = provider, confirmations = confirmations)
        r.session.localFirst = true
        suspend fun exit() = r.session.submit(UserInput.Speech("Exit.")).exec("autobahn").result.message
        assertEquals("There is no car display to close.", exit())
        r.own.comesBack = "To get it back, unplug the cable and plug it in again."
        exit()
        assertEquals(0, r.own.closed)
        assertEquals("Closing the car display.", exit())
        assertEquals(1, r.own.closed)
        assertEquals(listOf(ConsequenceKind.CLOSE_CAR_DISPLAY, ConsequenceKind.CLOSE_CAR_DISPLAY), confirmations.asked.map { it.kind })
        assertTrue(confirmations.asked.first().whatWillHappen.endsWith("plug it in again."))
        assertFalse(r.own.comesBack != null)
    }
}
