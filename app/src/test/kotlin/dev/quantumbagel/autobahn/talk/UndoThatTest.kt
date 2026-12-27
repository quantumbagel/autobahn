// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** "Undo that" on the app's own layouts: one for the phone and one for the car, which share the theme but not its light. */
class UndoThatTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A provider that calls these tools, one round per request, and then says "Ok.". */
    private class Calls(vararg requests: List<Pair<String, JsonObject>>) : HttpPort {
        private val rounds = ArrayDeque(requests.flatMap { listOf(it, emptyList()) })
        private var calls = 0
        var told = ""
            private set

        override suspend fun post(request: HttpRequest): HttpResponse = error("streamed")

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            told = request.body
            val now = rounds.removeFirst()
            if (now.isEmpty()) onLine("""data: {"choices":[{"delta":{"content":"Ok."}}]}""")
            now.forEachIndexed { i, (tool, args) ->
                val function = obj("name" to tool, "arguments" to args.toString())
                onLine("""data: {"choices":[{"delta":{"tool_calls":[${obj("index" to i, "id" to "c${++calls}", "type" to "function", "function" to function)}]}}]}""")
            }
            onLine("""data: {"choices":[{"delta":{},"finish_reason":"${if (now.isEmpty()) "stop" else "tool_calls"}"}]}""")
            onLine("data: [DONE]")
            return 200
        }
    }


    private val change = listOf(
        "theme_set" to obj("mode" to "night"), "layout_close" to obj("pane" to "p1"), "rail_position" to obj("edge" to "top"),
    )

    private fun TestScope.rig(model: Calls) = TalkRig(this, temp.root.toPath(), phone = RigPhone(model = model)).ready().apply {
        home.connectCar()
        projectRealCar()
        step()
    }

    private fun TalkRig.ask(on: TalkSurfaceKind, words: String) {
        host.openTalk(on)
        step()
        host.onTalkIntent(TalkIntent.Send(words))
        repeat(40) {
            testScheduler.advanceTimeBy(50)
            step()
        }
    }

    @Test
    fun whatWasAskedOnTheCarIsTakenBackThereAlsoFromThePhone() = runTest {
        val model = Calls(change)
        val rig = rig(model)
        val phone = rig.home.state.document!!
        val car = rig.home.onCar.document!!
        rig.ask(TalkSurfaceKind.CAR, "dark, close the first one, and the rail on top")
        val changed = rig.home.onCar.document!!
        assertEquals(ThemeMode.NIGHT, changed.theme.mode)
        assertNotEquals(car.layout, changed.layout)
        assertNotEquals(car.rail, changed.rail)
        assertEquals("the phone keeps its own light and layout", phone, rig.home.state.document)

        val beforeUndo = model.told
        rig.ask(TalkSurfaceKind.PHONE, "undo that")
        val back = rig.home.onCar.document!!
        assertEquals("undo is local", beforeUndo, model.told)
        val reply = rig.runtime.session!!.lastOutcome!!.reply
        assertTrue(reply, "Your layout is back as it was on your car display." in reply)
        assertEquals(car.layout, back.layout)
        assertEquals(car.rail, back.rail)
        assertEquals(car.theme, back.theme)
        assertEquals(phone, rig.home.state.document)

        rig.ask(TalkSurfaceKind.CAR, "undo that")
        assertEquals("a second one never brings it back", car.layout, rig.home.onCar.document!!.layout)
        assertEquals(car.theme, rig.home.onCar.document!!.theme)
    }

    @Test
    fun thePhonesNightComesBackWithoutTouchingTheCars() = runTest {
        val model = Calls(listOf("theme_set" to obj("mode" to "high_contrast")), change)
        val rig = rig(model)
        rig.ask(TalkSurfaceKind.CAR, "high contrast")
        val phone = rig.home.state.document!!
        rig.ask(TalkSurfaceKind.PHONE, "dark, close the first one, and the rail on top")
        assertEquals(ThemeMode.NIGHT, rig.home.state.document!!.theme.mode)
        assertEquals(ThemeMode.HIGH_CONTRAST, rig.home.onCar.document!!.theme.mode)
        rig.ask(TalkSurfaceKind.PHONE, "undo that")
        val back = rig.home.state.document!!
        assertEquals(phone.layout, back.layout)
        assertEquals(phone.rail, back.rail)
        assertEquals(phone.theme, back.theme)
        assertEquals("the car had its own", ThemeMode.HIGH_CONTRAST, rig.home.onCar.document!!.theme.mode)
    }

    @Test
    fun aCarThatLeftIsNamedInsteadOfThePhoneBeingUndone() = runTest {
        val model = Calls(change)
        val rig = rig(model)
        val phone = rig.home.state.document!!
        rig.ask(TalkSurfaceKind.CAR, "dark, close the first one, and the rail on top")
        rig.home.disconnectCar()
        rig.car.value = CarStatus()
        rig.host.onCarGone()
        rig.step()
        rig.ask(TalkSurfaceKind.PHONE, "undo that")
        val reply = rig.runtime.session!!.lastOutcome!!.reply
        assertTrue(reply, "What changed on your car display stays: it isn't connected." in reply)
        assertEquals(phone, rig.home.state.document)
    }
}
