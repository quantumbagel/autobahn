// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.session.FailureWords
import dev.quantumbagel.autobahn.assistant.session.LocalCommands
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What still works by voice while the model cannot be reached: recognised by Autobahn, done by the ordinary tools. */
class WithoutModelTest {
    /** A network that is there or not. */
    private class Signal(var there: Boolean = false, var kind: FailureKind = FailureKind.NETWORK) : ModelProvider {
        val requests = ArrayList<ModelRequest>()

        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            requests += request
            if (there) {
                sink.emit(ModelEvent.TextDelta("Hello."))
                sink.emit(ModelEvent.EndOfTurn)
            } else {
                sink.emit(ModelEvent.Failure(kind, "synthetic"))
            }
        }
    }

    private fun AssistantRig.shows() = editor.live.layout.shownPanes.map { dashboard.label(it.content) }

    private suspend fun AssistantRig.type(text: String) = session.submit(UserInput.Typed(text))

    private fun plan(text: String, screens: List<String> = emptyList(), places: List<SavedPlace> = emptyList()): String? {
        val here = object : LocalCommands.Here {
            override val screens = screens
            override val places = places
            override fun known(kind: RefKind, name: String) = name in setOf("maps", "amazon music", "spotify", "salt and pepper")
        }
        return when (val p = LocalCommands.parse(text, here)) {
            null -> null
            is LocalCommands.Plan.Say -> "say: ${p.text}"
            is LocalCommands.Plan.Steps -> p.steps.joinToString("; ") { s ->
                s.tool + s.args.entries.joinToString("") { " ${it.key}=${it.value.toString().trim('"')}" }
            } + if (p.more) " ..." else ""
        }
    }

    @Test
    fun simpleSentencesAreCommandsAndNothingElseIs() {
        val expected = mapOf(
            "Open Maps." to "layout_place content=maps",
            "Hey, can you please open Maps for me?" to "layout_place content=maps",
            "Put Maps beside Amazon Music" to "layout_place content=maps beside=amazon music side=end",
            "put maps to the left of amazon music" to "layout_place content=maps beside=amazon music side=start",
            "Show Maps on the right side" to "layout_place content=maps beside=right side=end",
            "place maps below spotify" to "layout_place content=maps beside=spotify side=bottom",
            "Swap the two windows" to "layout_swap first=first",
            "Swap Maps and Spotify" to "layout_swap first=maps second=spotify",
            "Close Spotify" to "layout_close pane=spotify",
            "Make Maps full screen" to "layout_fullscreen pane=maps",
            "Full screen" to "layout_fullscreen",
            "switch to full screen" to "layout_fullscreen",
            "Exit full screen" to "layout_fullscreen restore=true",
            "Switch to my driving layout" to "screen_switch name=Driving",
            "Open Driving" to "screen_switch name=Driving",
            "Pause the music" to "media_control action=pause",
            "Play" to "media_control action=play",
            "Next song" to "media_control action=next",
            "Previous track" to "media_control action=previous",
            "Pause Spotify" to "media_control app=spotify action=pause",
            "Go to work" to "navigate place=work",
            "Take me to 12 Elm Street" to "navigate place=12 elm street",
            "Drive to my home" to "navigate place=my home",
            "Open salt and pepper" to "layout_place content=salt and pepper",
            "Open Maps and pause the music" to "layout_place content=maps; media_control action=pause",
            "Put Maps beside Amazon Music and find Twenty One Pilots, but don\u2019t play it" to
                    "layout_place content=maps beside=amazon music side=end ...",
            "Open Spotify without playing" to "layout_place content=spotify",
            "Undo that" to "layout_undo",
        )
        val places = listOf(SavedPlace("Work, 12 Elm Street"), SavedPlace("Gym"), SavedPlace("9 Example Road", also = listOf("home")))
        for ((said, plan) in expected) assertEquals(said, plan, plan(said, screens = listOf("Driving"), places = places))
        for (said in listOf(
            "What's the weather", "Play Stressed Out", "Don't open Maps", "Tell Anna I'm late", "Delete my playlist", "", "open",
            "find Twenty One Pilots and open Maps",
        )) assertNull(said, plan(said))
    }

    @Test
    fun aPlaceThatIsNotSavedOrNotClearIsSaidNotGuessed() {
        fun named(vararg names: String) = names.map { SavedPlace(it) }
        assertEquals("say: I can only go to a saved place now, and none is saved.", plan("go to the airport"))
        assertEquals("say: I can only go to a saved place now: Work, Gym.", plan("go to the airport", places = named("Work", "Gym")))
        assertEquals(
            "say: Which one? Gym North, Gym South.", plan("navigate to gym", places = named("Gym North", "Gym South")),
        )
    }

    @Test
    fun aSimpleCommandIsDoneWithoutTheModelAndSaidToBeLimitedOnce() = runTest {
        val signal = Signal()
        val r = rig(provider = signal, screen = listOf("tile:clock", "tile:media"))
        val first = r.type("Swap the two windows")
        assertEquals(TurnStatus.COMPLETED, first.status)
        assertNull(first.failure)
        assertEquals("Layout changed. ${LocalCommands.UNREACHABLE}", first.reply)
        assertEquals("layout_swap", first.executions.single().tool)

        val again = r.type("Swap the two windows")
        assertEquals("a command a moment later does not wait for another failure", 1, signal.requests.size)
        assertEquals("Layout changed.", again.reply)
        assertEquals(TurnStatus.COMPLETED, again.status)

        signal.there = true
        assertEquals("Hello.", r.type("What is new?").reply)
        val told = signal.requests.last().messages.filterIsInstance<ModelMessage.Assistant>().joinToString(" ") { it.text }
        assertTrue(told, "The windows changed places." in told)
        signal.there = false
        assertTrue("said again in a new outage", LocalCommands.UNREACHABLE in r.type("swap").reply)
    }

    @Test
    fun aSentenceItDoesNotKnowFailsAsBeforeAndSaysWhatStillWorks() = runTest {
        val r = rig(provider = Signal())
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("find a garden"))
        settle()
        val out = r.session.lastOutcome!!
        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertTrue(out.executions.isEmpty())
        assertEquals(listOf(FailureWords.spoken(TurnFailure(FailureKind.NETWORK))), r.audio.spoken)
        assertTrue("open Maps" in r.audio.spoken.single())
    }

    @Test
    fun aRefusedKeyIsNotALostSignal() = runTest {
        val r = rig(provider = Signal(kind = FailureKind.AUTH))
        val out = r.type("Swap the two windows")
        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertTrue(out.executions.isEmpty())
    }

    @Test
    fun layoutsAndUnclearNamesWorkWithoutTheModel() = runTest {
        val r = rig(provider = Signal())
        r.editor.submit(EditRequest("save", EditSource.TOUCH, r.editor.live.revision, EditOp.SaveAs("Road trip")))
        r.type("close the clock")
        assertFalse("Clock" in r.shows())
        r.type("switch to the road trip layout")
        assertTrue("${r.shows()}", "Clock" in r.shows())

        val unclear = r.type("close the weather")
        assertEquals(TurnStatus.NOT_DONE, unclear.status)
        assertNull("nobody could take an answer", unclear.clarification)
        assertTrue(unclear.reply, "Say it again with the name: " in unclear.reply)
    }

    @Test
    fun pauseWithoutANameIsTheKeyOnTheWheelAndNeedsNoAppAllowed() = runTest {
        val r = rig(provider = Signal())
        val pkg = r.apps.installed().first { r.media.app(it.packageName) != null }.packageName
        r.media.app(pkg)!!.playback = PlaybackState(PlaybackStatus.PLAYING)
        val out = r.type("pause")
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals(out.reply, listOf(MediaAction.PAUSE), r.player.presses)
        assertTrue("no app is asked by name", r.media.controlCalls.isEmpty())
        assertTrue("and nothing is asked of the person", r.confirmations.asked.isEmpty())

        val named = r.type("pause ${r.apps.installed().first { it.packageName == pkg }.label}")
        assertEquals("an app that is named needs its leave, as ever", TurnStatus.NOT_DONE, named.status)
        r.grant(pkg, Grant.CONTROL)
        r.type("pause ${r.apps.installed().first { it.packageName == pkg }.label}")
        assertEquals(listOf(Triple(pkg, MediaAction.PAUSE, null as String?)), r.media.controlCalls)
    }

    @Test
    fun aKeptPlaceIsGoneToAndNeverToldToTheModel() = runTest {
        val signal = Signal()
        val r = rig(provider = signal, savedPlaces = listOf(SavedPlace("Work, 12 Elm Street")))
        val out = r.type("Take me to work")
        assertEquals(out.reply, "Work, 12 Elm Street", r.navigation.requests.single().first.label)
        signal.there = true
        settle(61_000)
        r.type("What is new?")
        assertFalse(signal.requests.last().toString().contains("Elm Street"))
    }

}
