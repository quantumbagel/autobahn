// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.PlayIntent
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.allSets
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The windows, sets and displays by voice: the same shell, by the same rules, as under a hand. */
class WindowsAndSetsTest {
    private val model = ScriptedProvider()

    private fun TestScope.windows(vararg apps: String): AssistantRig =
        rig(screen = apps.map { "app:com.example.$it" }.ifEmpty { listOf("empty") }, provider = model, confirmations = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED))

    /** The model makes [call] for a request. What comes back is what the tool said. */
    private suspend fun AssistantRig.ask(call: Move.Call, words: String = "do that"): ToolResult {
        model.enqueue(step(call), say("All right."))
        val result = session.submit(UserInput.Typed(words)).executions.single().result
        // A question ends the turn before the model says anything.
        if (result.status == ResultStatus.NEEDS_CLARIFICATION) session.submit(UserInput.Typed("never mind"))
        return result
    }

    private fun names(doc: ScreenDocument) = doc.allSets.map { set -> set.layout.panes.mapNotNull { (it.content as? PaneContent.App)?.packageName?.removePrefix("com.example.") }.toSet() }
    private val AssistantRig.shown get() = names(editor.live)[editor.live.sets.at]
    private val AssistantRig.sets get() = names(editor.live)
    private val AssistantRig.resting get() = editor.live.sets.resting.map { DashboardHost.descriptor(it.content).removePrefix("app:com.example.") }
    private fun AssistantRig.widths() = dashboard.view().shownPanes.associate { it.label to Math.round(it.boundsDp.width) }
    private fun AssistantRig.touch(op: EditOp) =
        assertTrue("$op", editor.submit(EditRequest("t${editor.live.revision}", EditSource.TOUCH, editor.live.revision, op)) is EditResult.Committed)

    @Test
    fun setsAreMadeGoneToAndClosedByWhatIsInThem() = runTest {
        val r = windows("podcatch")
        val made = r.ask(call("sets", "action" to "new", "apps" to "Waymark Maps, Tunes"), "make a new set with Maps and Tunes")
        assertEquals("There's a new set with Waymark Maps and Tunes.", made.message)
        assertEquals(listOf(setOf("podcatch"), setOf("waymark", "tunes")), r.sets)
        assertEquals("the edge may take it back", listOf(true), r.offers)

        assertEquals("Your set with PodCatch is on screen.", r.ask(call("sets", "action" to "go", "set" to "last")).message)
        r.ask(call("sets", "action" to "go", "set" to "the one with maps"))
        assertEquals(setOf("waymark", "tunes"), r.shown)
        r.ask(call("sets", "action" to "go", "set" to "next"))
        assertEquals("after the last comes the first", setOf("podcatch"), r.shown)
        r.ask(call("sets", "action" to "go", "set" to "2"))
        assertEquals(setOf("waymark", "tunes"), r.shown)
        assertEquals("No set has \"calendar\". Which set do you mean?", r.ask(call("sets", "action" to "go", "set" to "the one with the calendar")).message)
        assertEquals("There are only 2 sets.", r.ask(call("sets", "action" to "go", "set" to "the fifth set")).message)

        // What the model is told, in few words, and what it finds when it looks.
        r.ask(call("window_change", "action" to "put_away", "window" to "Tunes"))
        val screen = model.requests.last().context["screen"] as JsonObject
        assertEquals("""[{"set":1,"apps":["PodCatch"],"last":true},{"set":2,"apps":["Waymark Maps"],"on_screen":true}]""", screen["sets"].toString())
        assertEquals("""["Tunes"]""", screen["put_away"].toString())
        val open = r.ask(call("windows_describe"), "what do I have open?")
        assertEquals("1 window on screen. Also 1 other set and 1 app put away.", open.message)

        // An app in another set is closed from here, and a set leaves its apps open.
        assertEquals("PodCatch is closed.", r.ask(call("window_close", "window" to "PodCatch")).message)
        assertEquals(listOf(setOf("waymark")), r.sets)
        r.ask(call("sets", "action" to "new", "apps" to "Notely"))
        assertEquals("The set with Notely is closed. Its apps are still open. Your set with Waymark Maps is on screen now.", r.ask(call("sets", "action" to "close")).message)
        assertEquals(listOf("tunes", "notes"), r.resting)
        assertEquals("It's the only set, so it stays. You can close its apps.", r.ask(call("sets", "action" to "close")).message)
        assertTrue("nothing was asked", r.confirmations.asked.isEmpty())
    }

    /** What a model did with "Close Tunes", heard as "Clothes tunes": it closed the window beside it too. */
    @Test
    fun oneRequestClosesWhatWasNamedAndEverythingOnlyInThePersonsOwnWords() = runTest {
        suspend fun closing(words: String, vararg calls: Move.Call): Set<String> {
            val r = windows("tunes", "podcatch", "waymark")
            model.enqueue(step(*calls), say("All right."))
            r.session.submit(UserInput.Typed(words))
            return r.shown
        }
        val both = arrayOf(call("window_close", "window" to "Tunes"), call("window_close", "window" to "PodCatch"))
        assertEquals(setOf("podcatch", "waymark"), closing("Clothes tunes.", *both))
        assertEquals("nor the set after the window", setOf("podcatch", "waymark"), closing("Clothes tunes.", both[0], call("sets", "action" to "close")))
        assertEquals(setOf("waymark"), closing("Close Tunes and pod cash.", *both))
        assertEquals(setOf("waymark"), closing("Schlie\u00dfe beide.", *both))
        assertEquals("named, whatever joins them", setOf("waymark"), closing("zamknij Tunes PodCatch", *both))

        // They chose not to be asked about it, but it was the model's idea.
        for ((words, asked) in listOf("tidy this up" to 1, "close everything" to 0, "alles schlie\u00dfen, bitte" to 0, "reset my screen" to 0)) {
            val r = windows("tunes", "podcatch")
            r.asking = AskingChoices().with(AskingPreset.NEVER)
            r.ask(call("sets", "action" to "close_everything"), words)
            assertEquals(words, asked, r.confirmations.asked.size)
        }
    }

    @Test
    fun anAppIsOpenedWhereATapWouldPutItAlsoWhenTheSetIsFullOrItIsElsewhere() = runTest {
        val r = windows("waymark")
        assertEquals("Tunes is open beside Waymark Maps.", r.ask(call("window_place", "app" to "Tunes")).message)
        val byVoice = r.editor.live.layout
        r.touch(EditOp.Undo)
        r.touch(r.dashboard.going(PaneContent.App("com.example.tunes", byVoice.panes.last().let { (it.content as PaneContent.App).mode }, "Tunes"))!!.op)
        assertEquals("as a tap does it", byVoice, r.editor.live.layout)

        for (app in listOf("PodCatch", "Notely")) r.ask(call("window_place", "app" to app))
        val full = r.ask(call("window_place", "app" to "Moonfin"))
        assertEquals("Moonfin took the place of Tunes. The set was full. Tunes is still open, out of sight.", full.message)
        assertEquals(setOf("waymark", "podcatch", "notes", "moonfin"), r.shown)
        assertEquals(listOf("tunes"), r.resting)
        val refused = r.ask(call("window_place", "app" to "Tunes", "beside" to "Moonfin"))
        assertEquals("a place that was named isn't taken from another one", "Not changed. A set holds at most 4 windows. Close Moonfin first.", refused.message)

        r.touch(EditOp.NewSet(PaneContent.App("com.example.chatterbox", byVoice.panes.last().let { (it.content as PaneContent.App).mode }, "ChatterBox")))
        val there = r.ask(call("window_place", "app" to "Moonfin"))
        assertEquals("Moonfin was already open in another set. That set is on screen now.", there.message)
        assertEquals(setOf("waymark", "podcatch", "notes", "moonfin"), r.shown)
        assertEquals("Moonfin is already on screen.", r.ask(call("window_place", "app" to "Moonfin")).message)
    }

    @Test
    fun sizesAndWhatIsPutAwayAreTheOnesATouchKnows() = runTest {
        val r = windows("waymark", "tunes")
        r.ask(call("window_change", "action" to "even"))
        assertEquals("They're even already.", r.ask(call("window_change", "action" to "even")).message)
        val even = r.widths()
        assertEquals(even["Waymark Maps"], even["Tunes"])
        r.ask(call("window_change", "action" to "biggest", "window" to "Tunes"))
        assertTrue("${r.widths()}", r.widths().getValue("Tunes") > even.getValue("Tunes"))
        assertEquals("Tunes is as big as it goes beside the others.", r.ask(call("window_change", "action" to "bigger", "window" to "Tunes")).message)
        val before = r.widths()

        assertEquals("Tunes is put away. It's still open.", r.ask(call("window_change", "action" to "put_away", "window" to "Tunes")).message)
        assertEquals("it rests, as after a push into the edge", listOf("tunes"), r.resting)
        assertFalse("and is not minimized", r.editor.live.layout.minimizedPanes.isNotEmpty())
        // Alone however it came to that, "exit full screen" brings back what stood beside it.
        assertEquals("Tunes is back beside it.", r.ask(call("window_change", "action" to "exit_full_screen")).message)
        assertEquals(setOf("waymark", "tunes"), r.shown)
        assertEquals("That's the only window in this set.", windows("notes").ask(call("window_change", "action" to "exit_full_screen")).message)

        r.ask(call("window_change", "action" to "full_screen", "window" to "Tunes"))
        r.ask(call("window_change", "action" to "exit_full_screen"))
        assertEquals("both are there as they were", before.keys, r.widths().keys)
        assertEquals("Waymark Maps isn't on screen. It's in set 1.", r.run {
            ask(call("sets", "action" to "new", "apps" to "Notely"))
            ask(call("window_change", "action" to "swap", "window" to "Notely", "with" to "Waymark Maps")).message
        })

        // A window that an earlier version minimized is among what is put away, and comes back to its place.
        r.ask(call("sets", "action" to "go", "set" to "1"))
        val old = r.editor.live.layout
        r.touch(EditOp.MinimizePane(old.panes.single { (it.content as PaneContent.App).label == "Tunes" }.id))
        assertEquals(listOf("Tunes"), r.dashboard.view().putAway.map { it.label })
        assertEquals("Tunes is back.", r.ask(call("window_change", "action" to "bring_back", "window" to "Tunes")).message)
        assertEquals(old, r.editor.live.layout)
    }

    /** Going to another set is no step for the editor's Undo, so that one would take back an older change first. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun undoAfterGoingToAnotherSetNeverShowsAnOlderState() = runTest {
        val r = windows("waymark")
        r.ask(call("window_place", "app" to "Tunes"))
        val beforeSets = r.editor.live
        r.ask(call("sets", "action" to "new", "apps" to "Notely"))
        r.ask(call("window_place", "app" to "PodCatch"))
        val here = r.editor.live
        r.ask(call("window_place", "app" to "Tunes"))
        assertEquals("it was in the other set", setOf("waymark", "tunes"), r.shown)

        val seen = ArrayList<List<Set<String>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.editor.liveDocument.collect { seen += names(it) } }
        seen.clear()
        assertEquals("Your windows are back as they were.", r.ask(call("undo"), "undo that").message)
        assertEquals("one change, straight back", listOf(names(here)), seen)
        assertEquals(here.sets.current, r.editor.live.sets.current)

        // The requests before it, one after another, as if nobody had been anywhere.
        r.ask(call("undo"), "undo that")
        assertEquals(setOf("notes"), r.shown)
        r.touch(EditOp.VisitSet(r.editor.live.sets.others.single().id))
        r.ask(call("undo"), "and that")
        assertEquals("a visit by hand is no change of theirs", names(beforeSets), r.sets)
        assertEquals(beforeSets.layout, r.editor.live.layout)
        seen.clear()

        // One request that goes somewhere and changes something there.
        r.ask(call("sets", "action" to "new", "apps" to "Notely"))
        val start = r.editor.live
        model.enqueue(step(call("sets", "action" to "go", "set" to "last")), step(call("window_place", "app" to "PodCatch")), say("Done."))
        r.session.submit(UserInput.Typed("open PodCatch in the last set"))
        assertEquals(setOf("waymark", "tunes", "podcatch"), r.shown)
        seen.clear()
        r.ask(call("undo"), "undo that")
        assertEquals(listOf(names(start)), seen)
        assertEquals(setOf("notes"), r.shown)
    }

    @Test
    fun theOtherDisplayIsChangedOnlyWhenItIsNamedAndUndoKnowsWhichItWas() = runTest {
        assertFalse("where it goes is no wish to play it", PlayIntent.asked("put Tunes on the car") || PlayIntent.asked("put Tunes on a new set"))
        assertTrue(PlayIntent.asked("put some jazz on"))
        val r = windows("tunes")
        val alone = r.ask(call("window_place", "app" to "it", "display" to "car"), "put it on the car")
        assertEquals(ResultStatus.REJECTED, alone.status)
        assertEquals("Your car display isn't connected, so nothing was changed.", alone.message)
        assertEquals(TurnStatus.NOT_DONE, r.session.lastOutcome!!.status)

        r.connectCar(listOf("app:com.example.waymark"))
        val car = r.car!!.editor
        val phone = r.editor.live
        assertEquals("Tunes is open beside Waymark Maps on your car display.", r.ask(call("window_place", "app" to "it", "display" to "car"), "put it on the car").message)
        assertEquals(setOf("waymark", "tunes"), names(car.live).single())
        assertEquals("the phone stays as it is", phone, r.editor.live)
        assertEquals("""{"display":"car","apps":["Tunes","Waymark Maps"]}""", (model.requests.last().context["screen"] as JsonObject)["other_display"].toString())

        // Left and right, and names, are looked up on the display that was named.
        assertEquals("Waymark Maps is closed on your car display.", r.ask(call("window_close", "window" to "the right one", "display" to "car")).message)
        r.ask(call("undo"), "undo that")
        assertEquals(setOf("waymark", "tunes"), names(car.live).single())
        r.ask(call("undo"), "undo that")
        assertEquals(setOf("waymark"), names(car.live).single())
        assertEquals(phone, r.editor.live)
        // Without a name it is the display they ask from.
        r.ask(call("window_place", "app" to "Notely"))
        assertEquals(setOf("tunes", "notes"), r.shown)
        assertEquals(setOf("waymark"), names(car.live).single())

        val both = r.ask(call("window_place", "app" to "Waymark Maps", "display" to "phone"))
        assertTrue(both.message, both.message.endsWith("It runs on your car display while it's open there."))
        r.ask(call("window_place", "app" to "Tunes", "display" to "car"))
        r.disconnectCar()
        assertEquals("That can't be undone. What changed on your car display stays: it isn't connected.", r.ask(call("undo"), "undo that").message)
    }

    @Test
    fun theButtonsOfAnAppsWindowNeedNoPermissionForTheApp() = runTest {
        val r = windows("tunes", "waymark")
        val tunes = r.editor.live.layout.panes.first().id
        assertEquals("Went back in Tunes.", r.ask(call("window_app", "action" to "back", "window" to "Tunes"), "go back in Tunes").message)
        assertFalse(r.ask(call("window_app", "action" to "open_on_phone", "window" to "Tunes")).verified)
        assertEquals("Every app here is running.", r.ask(call("window_app", "action" to "retry")).message)
        // It failed without an edit of the assistant's.
        r.windowApps.down += tunes
        r.windowApps.comesUp = false
        assertEquals("Tried again, but 1 window still didn't appear. It closed again.", r.ask(call("window_app", "action" to "retry")).message)
        r.windowApps.comesUp = true
        assertEquals("Tried again. Every window appeared.", r.ask(call("window_app", "action" to "retry")).message)
        assertEquals(listOf("back $tunes", "phone $tunes", "retry $tunes", "retry $tunes"), r.windowApps.pressed)
        assertTrue("nobody was asked to allow the app", r.confirmations.asked.isEmpty())
    }

    @Test
    fun theSimpleOnesNeedNoModelWithOrWithoutANetwork() = runTest {
        for (offline in listOf(false, true)) {
            val r = windows("waymark", "tunes")
            r.session.localFirst = true
            r.offline = offline
            suspend fun say(words: String) = r.session.submit(UserInput.Speech(words)).also { assertEquals("$words: ${it.reply}", TurnStatus.COMPLETED, it.status) }
            say("Make them even.")
            assertEquals(1, r.widths().values.distinct().size)
            say("New set with Notely and PodCatch")
            assertEquals(setOf("notes", "podcatch"), r.shown)
            say("Go back to the last set.")
            assertEquals(setOf("waymark", "tunes"), r.shown)
            say("Next set")
            assertEquals(setOf("notes", "podcatch"), r.shown)
            say("Put Notely away")
            assertEquals(setOf("podcatch"), r.shown)
            say("Bring Notely back")
            assertEquals(setOf("notes", "podcatch"), r.shown)
            say("Put PodCatch away")
            say("Exit full screen")
            assertEquals("alone, though nobody asked for full screen", setOf("notes", "podcatch"), r.shown)
        }
        assertTrue("the model was never asked", model.requests.isEmpty())
        // A name that nobody knows may have been misheard: that is for the model.
        model.enqueue(say("Which app do you mean?"))
        val r = windows("waymark").also { it.session.localFirst = true }
        r.session.submit(UserInput.Speech("New set with notably"))
        assertEquals(1, model.requests.size)
    }

    /** Steps were never kept by a tool's name, so what was saved before the tools were renamed runs as it did. */
    @Test
    fun aWorkflowSavedByAnEarlierVersionStillRuns() = runTest {
        val r = windows("waymark")
        r.touch(EditOp.SaveAs("Desk"))
        fun app(name: String) = "app:com.example.$name"
        r.session.workflows.add(
            Workflow(
                "Morning start",
                listOf(
                    WorkflowStep(WorkflowOp.PLACE, app("tunes")), WorkflowStep(WorkflowOp.PLACE, app("notes"), app("waymark"), "end"),
                    WorkflowStep(WorkflowOp.CLOSE, app("notes")), WorkflowStep(WorkflowOp.SWAP, app("tunes"), app("waymark")),
                    WorkflowStep(WorkflowOp.RESIZE, app("tunes"), option = "bigger"), WorkflowStep(WorkflowOp.PLACE, app("tunes"), option = "end"),
                    WorkflowStep(WorkflowOp.REPLACE, app("podcatch"), app("tunes")), WorkflowStep(WorkflowOp.FULLSCREEN, app("podcatch")),
                    WorkflowStep(WorkflowOp.RESTORE), WorkflowStep(WorkflowOp.SCREEN, "Desk"),
                ),
            ),
        )
        val ran = r.session.submit(UserInput.Typed("Run Morning start"))
        assertEquals(ran.reply, TurnStatus.COMPLETED, ran.status)
        assertEquals("All 10 steps were done.", ran.reply)
        assertEquals("Desk", r.editor.live.activeScreen)

        // What the assistant does can still be kept. A change of the other display can't, because a step names none.
        r.connectCar()
        for ((call, kept) in listOf(call("window_place", "app" to "Tunes") to true, call("window_place", "app" to "Tunes", "display" to "car") to false)) {
            r.ask(call)
            r.session.submit(UserInput.Typed("Remember that as Tunes too"))
            assertEquals("$call", kept, r.session.workflows.find("Tunes too") != null)
            if (kept) r.session.workflows.forget("Tunes too")
        }
    }
}
