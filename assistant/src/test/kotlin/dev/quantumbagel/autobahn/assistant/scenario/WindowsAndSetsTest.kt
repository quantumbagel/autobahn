// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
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
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private fun AssistantRig.widths() = dashboard.view().panes.associate { it.label to Math.round(it.boundsDp.width) }
    private fun AssistantRig.touch(op: EditOp) =
        assertTrue("$op", editor.submit(EditRequest("t${editor.live.revision}", EditSource.TOUCH, editor.live.revision, op)) is EditResult.Committed)

    private fun AssistantRig.app(name: String) = PaneContent.App("com.example.$name", apps.installed().single { it.packageName == "com.example.$name" }.label)
    private fun AssistantRig.place(name: String) = touch(dashboard.going(app(name), here = true)!!.op)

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
        assertEquals("neither app belongs to the last set", listOf("tunes", "notes"), r.resting)
        assertEquals(ResultStatus.REJECTED, r.ask(call("sets", "action" to "close")).status)
        assertEquals(setOf("waymark"), r.shown)
        assertEquals(setOf("notes", "tunes"), r.resting.toSet())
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

        // Undo brings everything back, so it only asks where a page the model has read may have wanted it.
        for ((words, asked) in listOf("tidy this up" to 1, "close everything" to 0, "alles schlie\u00dfen, bitte" to 0, "reset my screen" to 0)) {
            val r = windows("tunes", "podcatch")
            r.ask(call("sets", "action" to "close_everything"), words)
            assertEquals(words, 0, r.confirmations.asked.size)
            r.ask(call("undo"), "undo that")
            assertEquals(setOf("tunes", "podcatch"), r.shown)
            r.ask(call("web_search", "query" to "garden tips"))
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
        r.touch(r.dashboard.going(PaneContent.App("com.example.tunes", "Tunes"))!!.op)
        assertEquals("as a tap does it", byVoice, r.editor.live.layout)

        for (app in listOf("podcatch", "notes")) r.place(app)
        // A named set must fit the request. A plain launch can use a separate set.
        val original = r.editor.live.layout
        model.enqueue(step(call("sets", "action" to "go", "set" to "1")), step(call("window_place", "app" to "Moonfin")), say("Done."))
        val full = r.session.submit(UserInput.Typed("open Moonfin in the first set")).executions.last().result
        assertEquals(ResultStatus.REJECTED, full.status)
        assertEquals(original, r.editor.live.layout)
        val refused = r.ask(call("window_place", "app" to "Moonfin", "beside" to "Tunes"))
        assertEquals(ResultStatus.REJECTED, refused.status)
        assertTrue(refused.message, "A set holds at most 4 windows." in refused.message)
        val separate = r.ask(call("window_place", "app" to "Moonfin"))
        assertEquals("Moonfin is open in a set of its own. There's too little room beside the others.", separate.message)
        assertEquals(listOf(setOf("waymark", "tunes", "podcatch", "notes"), setOf("moonfin")), r.sets)
        assertTrue(r.resting.isEmpty())

        r.touch(EditOp.NewSet(PaneContent.App("com.example.chatterbox", "ChatterBox")))
        val there = r.ask(call("window_place", "app" to "Moonfin"))
        assertEquals("Moonfin is back beside ChatterBox.", there.message)
        assertEquals(setOf("chatterbox", "moonfin"), r.shown)
        assertEquals(setOf("waymark", "podcatch", "notes", "tunes"), r.sets.first())
        assertEquals("Moonfin is already on screen.", r.ask(call("window_place", "app" to "Moonfin")).message)
    }

    /**
     * On the owner's tablet, upright with the edge at its foot, each app that was asked for became one more strip of 752 x 200 dp, and "it's on the
     * right" was read as if nothing had moved.
     */
    @Test
    fun anAppIsPutNextToOneThatIsntOnScreenYetAndBothGoAgainWithOneUndo() = runTest {
        fun beside(app: String, other: String, side: String? = null) = call("window_place", *listOfNotNull("app" to app, "beside" to other, side?.let { "side" to it }).toTypedArray())
        fun AssistantRig.order() = dashboard.view().panes.sortedBy { it.boundsDp.x }.map { it.label }

        // Neither is open: what is on screen stays as it is, in its own set.
        val r = windows("notes")
        assertEquals("BigMusic and Waymark Maps are side by side.", r.ask(beside("Music", "Maps")).message)
        assertEquals(listOf(setOf("notes"), setOf("waymark", "bigmusic")), r.sets)
        assertEquals(listOf("Waymark Maps", "BigMusic"), r.order())
        r.ask(call("undo"), "undo that")
        assertEquals(listOf(setOf("notes")), r.sets)
        assertTrue("nor is either left open", r.resting.isEmpty())

        // One is on screen, and the other is put away: that one comes to it. No app here has "video" in its name.
        val here = windows("reelhouse", "waymark")
        here.ask(call("window_change", "action" to "put_away", "window" to "Waymark Maps"))
        here.ask(beside("my video app", "Maps", "left"))
        assertEquals(listOf("Reelhouse", "Waymark Maps"), here.order())

        // In another set: there.
        val there = windows("podcatch")
        there.ask(call("sets", "action" to "new", "apps" to "Waymark Maps"))
        there.ask(call("sets", "action" to "go", "set" to "last"))
        there.ask(beside("Tunes", "Waymark Maps"))
        assertEquals(listOf(setOf("podcatch"), setOf("waymark", "tunes")), there.sets)
        there.ask(call("undo"), "undo that")
        assertEquals(setOf("podcatch"), there.shown)
        assertEquals(listOf(setOf("podcatch"), setOf("waymark")), there.sets)

        there.apps.install(InstalledApp("com.example.metube.music", "MT Music", true, false, null))
        assertEquals("its full name is in its package only", "MT Music is open beside PodCatch.", there.ask(beside("MeTube Music", "PodCatch")).message)

        // An upright phone has no room for two side by side, and nobody said a side.
        val phone = windows("waymark")
        phone.profile = DisplayProfiles.PORTRAIT_PHONE
        assertEquals("Tunes is open below Waymark Maps.", phone.ask(beside("Tunes", "Waymark Maps")).message)
        assertEquals("Notely is below PodCatch.", phone.ask(beside("Notely", "PodCatch")).message)
        assertEquals(listOf("PodCatch", "Notely"), phone.dashboard.view().panes.sortedBy { it.boundsDp.y }.map { it.label })

        // Turned, they stand as they would have been put there: beside each other where it's wide, else one below the other.
        val side = DisplayProfile("Phone, on its side", 2400, 1080, 420)
        for ((from, to) in listOf(side to DisplayProfiles.PORTRAIT_PHONE, DisplayProfiles.PORTRAIT_PHONE to side)) {
            val turned = windows("waymark")
            turned.profile = from
            turned.ask(call("sets", "action" to "new", "apps" to "Notely"))
            turned.ask(beside("Tunes", "Notely"))
            turned.profile = to
            val (a, b) = turned.dashboard.view().panes.map { it.boundsDp }
            assertEquals("${to.name}: $a, $b", to == side, a.y == b.y && a.x != b.x)
        }
    }

    @Test
    fun anAppThatIsAskedForGetsAWindowItCanBeUsedInAndTheAnswerSaysWhatChanged() = runTest {
        val upright = DisplayProfile("Tablet, upright", 1504, 2260, 320)
        val phone = DisplayProfiles.PORTRAIT_PHONE
        val sizes = listOf(phone, DisplayProfile("Phone, on its side", 2400, 1080, 420), upright, DisplayProfiles.TABLET, DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT).flatMap { listOf(it to DockPosition.START, it to DockPosition.BOTTOM) }
        for ((display, edge) in sizes) {
            val r = windows("waymark")
            r.profile = display
            r.touch(EditOp.SetDockPosition(edge))
            for (app in listOf("Tunes", "PodCatch", "Notely", "Moonfin")) {
                val before = names(r.editor.live)
                val said = r.ask(call("window_place", "app" to app)).message
                val at = r.dashboard.view().panes.single { it.label == app }.boundsDp
                assertTrue("$app on ${display.name}, edge $edge: $at", at.width >= 280 && at.height >= 200)
                assertTrue("the others stay where they are: $before, ${r.sets}, $said", r.sets.filterNot { it == r.shown }.all { it in before })
                val own = r.shown.size == 1
                assertEquals(said, own, said.startsWith("$app is open in a set of its own"))
                if (!own) assertTrue("no displacement", r.shown.containsAll(before.last()))
                if (own) {
                    r.ask(call("undo"), "undo that")
                    assertEquals("the old picture", before, r.sets)
                    r.ask(call("window_place", "app" to app))
                }
            }
        }

        // A deliberate placement can be narrow. Asking again must respect it.
        val r = windows("waymark")
        r.profile = upright
        r.touch(EditOp.SetDockPosition(DockPosition.BOTTOM))
        for (app in listOf("tunes", "podcatch", "moonfin")) r.place(app)
        fun at(app: String) = r.dashboard.view().panes.single { it.descriptor == "app:com.example.$app" }.boundsDp
        val large = at("waymark")
        assertTrue("$large ${at("moonfin")}", at("moonfin").height < 210 && large.height > 320)

        val right = r.ask(call("window_place", "app" to "Moonfin", "side" to "right"), "put Moonfin on the right")
        assertEquals("Moonfin moved from the bottom to the right.", right.message)
        assertEquals("changed", (right.facts["outcome"] as JsonPrimitive).content)
        assertNull("not a list that reads like nothing happened", right.facts["windows"])
        val moved = (right.facts["changes"] as JsonArray).map { it as JsonObject }.single { it["window"] == JsonPrimitive(r.dashboard.view().panes.single { p -> p.label == "Moonfin" }.id.value) }
        assertTrue("$moved", moved["was"].toString().endsWith("at the bottom\"") && moved["is"].toString().endsWith("on the right\""))
        assertEquals("Not changed. That window is already at that edge.", r.ask(call("window_place", "app" to "Moonfin", "side" to "right")).message)
        assertEquals("Moonfin is bigger. That's as big as it gets beside the others. Full screen is bigger.", r.ask(call("window_change", "action" to "bigger", "window" to "Moonfin")).message)
        repeat(2) { r.ask(call("undo"), "undo that") }

        r.touch(EditOp.NewSet(r.app("chatterbox")))
        assertEquals("Moonfin is back beside ChatterBox.", r.ask(call("window_place", "app" to "Moonfin")).message)
        assertEquals(setOf("chatterbox", "moonfin"), r.shown)
        r.ask(call("sets", "action" to "go", "set" to "last"))
        assertEquals(setOf("waymark", "tunes", "podcatch", "moonfin"), r.shown)
        assertTrue("the largest window stays put", at("waymark").approximately(large, 1.0))
        assertTrue(at("moonfin").height < 210)
        assertEquals("Tunes is already on screen.", r.ask(call("window_place", "app" to "Tunes")).message)
        assertEquals("changed", (r.ask(call("window_close", "window" to "Moonfin"), "close Moonfin").facts["outcome"] as JsonPrimitive).content)
        for (app in listOf("moonfin", "notes")) r.place(app)
        val five = r.shown
        val placed = r.editor.live.layout
        assertEquals("already visible", "PodCatch is already on screen.", r.ask(call("window_place", "app" to "PodCatch")).message)
        assertEquals(five, r.shown)
        assertEquals(placed, r.editor.live.layout)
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
        assertEquals("it leaves the set but stays open", listOf("tunes"), r.resting)
        assertEquals(setOf("waymark"), r.shown)
        assertEquals("Tunes is back beside Waymark Maps.", r.ask(call("window_change", "action" to "bring_back")).message)
        assertEquals(before, r.widths())
        assertEquals(setOf("waymark", "tunes"), r.shown)
        assertEquals("That's the only window in this set.", windows("notes").ask(call("window_change", "action" to "exit_full_screen")).message)

        r.ask(call("window_change", "action" to "full_screen", "window" to "Tunes"))
        r.ask(call("window_change", "action" to "exit_full_screen"))
        assertEquals("both are there as they were", before.keys, r.widths().keys)
        assertEquals("Waymark Maps isn't on screen. It's in set 1.", r.run {
            ask(call("sets", "action" to "new", "apps" to "Notely"))
            ask(call("window_change", "action" to "swap", "window" to "Notely", "with" to "Waymark Maps")).message
        })
    }

    /** Reopening an app uses the current set and can recover the earlier proportions. */
    @Test
    fun aPutAwayAppCanComeBackHereOrElsewhere() = runTest {
        val r = windows("waymark", "tunes", "podcatch")
        val before = r.widths()
        r.ask(call("window_change", "action" to "put_away", "window" to "Tunes"))
        r.ask(call("window_change", "action" to "put_away", "window" to "PodCatch"))
        r.ask(call("sets", "action" to "new", "apps" to "Notely, Moonfin"))
        assertEquals(listOf("tunes", "podcatch"), r.resting)
        r.ask(call("window_change", "action" to "bring_back"))
        val there = (model.requests.last().context["screen"] as JsonObject)["sets"].toString()
        assertTrue(there, """"apps":["Waymark Maps"]""" in there && "put_away" !in there)
        assertEquals(setOf("notes", "moonfin", "podcatch"), r.shown)
        r.ask(call("sets", "action" to "go", "set" to "last"))
        assertEquals(listOf("tunes"), r.resting)
        r.ask(call("window_place", "app" to "PodCatch"))
        assertEquals(setOf("waymark", "podcatch"), r.shown)
        assertEquals("Tunes is back beside the others.", r.ask(call("window_change", "action" to "bring_back")).message)
        assertEquals("as they were", before, r.widths())
        assertTrue(r.resting.isEmpty())
    }

    /** Going to another set is no step for the editor's Undo, so that one would take back an older change first. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun undoAfterGoingToAnotherSetNeverShowsAnOlderState() = runTest {
        val r = windows("waymark")
        r.ask(call("window_place", "app" to "Tunes", "beside" to "Waymark Maps"))
        val beforeSets = r.editor.live
        r.ask(call("sets", "action" to "new", "apps" to "Notely"))
        r.ask(call("window_place", "app" to "PodCatch"))
        val here = r.editor.live
        r.ask(call("sets", "action" to "go", "set" to "last"))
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

    /** Each display has its own sets. The one Talk was opened on is changed, and undo finds what was done on either. */
    @Test
    fun onlyTheDisplayTheyAskFromIsChangedAndUndoKnowsWhichItWas() = runTest {
        assertFalse("where it goes is no wish to play it", PlayIntent.asked("put Tunes on the car") || PlayIntent.asked("put Tunes on a new set"))
        assertTrue(PlayIntent.asked("put some jazz on"))
        assertTrue(PlayIntent.asked("keep playing my music"))
        assertFalse(PlayIntent.asked("don't keep playing") || PlayIntent.asked("stop playing") || PlayIntent.asked("what's playing"))
        val r = windows("tunes")
        assertFalse("one display needs no name", "display" in model.also { r.ask(call("windows_describe")) }.requests.last().context["screen"] as JsonObject)
        r.connectCar(listOf("app:com.example.waymark"))
        val car = r.car!!
        val phone = r.editor.live
        r.askFrom(car = true)
        assertEquals("Notely is open beside Waymark Maps on your car display.", r.ask(call("window_place", "app" to "Notely")).message)
        assertEquals("your car display", ((model.requests.last().context["screen"] as JsonObject)["display"] as JsonPrimitive).content)
        assertEquals(setOf("waymark", "notes"), names(car.live).single())
        assertEquals("the phone stays as it is", phone, r.editor.live)

        r.askFrom(car = false)
        assertEquals("Your windows are back as they were on your car display.", r.ask(call("undo"), "undo that").message)
        assertEquals(setOf("waymark"), names(car.live).single())
        assertEquals(phone, r.editor.live)

        r.askFrom(car = true)
        r.ask(call("window_close", "window" to "it"), "close it")
        assertTrue(car.live.layout.isBare)
        r.disconnectCar()
        assertEquals("That can't be undone. What changed on your car display stays: it isn't connected.", r.ask(call("undo"), "undo that").message)
        assertEquals(phone, r.editor.live)
    }

    /** There is one theme, which is a setting and no part of the windows. Undo of a request that changed both brings both back. */
    @Test
    fun aThemeThatWasSetAlongWithTheWindowsGoesBackWithThem() = runTest {
        val dark = call("autobahn", "action" to "set", "setting" to "theme", "value" to "dark")
        val open = call("window_place", "app" to "Notely")
        for (both in listOf(listOf(dark, open), listOf(open, dark))) {
            val r = windows("tunes")
            val before = r.editor.live
            model.enqueue(step(*both.toTypedArray()), say("All right."))
            r.session.submit(UserInput.Typed("open Notely and make it dark"))
            assertEquals(ThemeMode.NIGHT, r.editor.live.theme.mode)
            assertEquals("Your windows are back as they were. The theme is auto again.", r.ask(call("undo"), "undo that").message)
            assertTrue(r.editor.live.sameContentAs(before))
            assertEquals("not the theme once more", "There's nothing more to undo.", r.ask(call("undo"), "undo that").message)
        }
    }

    @Test
    fun theButtonsOfAnAppsWindowNeedNoPermissionForTheApp() = runTest {
        val r = windows("tunes", "waymark")
        val tunes = r.editor.live.layout.panes.first().id
        assertEquals("Went back in Tunes.", r.ask(call("window_app", "action" to "back", "window" to "Tunes"), "go back in Tunes").message)
        assertEquals("Every app here is running.", r.ask(call("window_app", "action" to "retry")).message)
        // It failed without an edit of the assistant's.
        r.windowApps.down += tunes
        r.windowApps.comesUp = false
        assertEquals("Tried again, but 1 window still didn't appear. It closed again.", r.ask(call("window_app", "action" to "retry")).message)
        r.windowApps.comesUp = true
        assertEquals("Tried again. Every window appeared.", r.ask(call("window_app", "action" to "retry")).message)
        assertEquals(listOf("back $tunes", "retry $tunes", "retry $tunes"), r.windowApps.pressed)
        assertTrue("nobody was asked to allow the app", r.confirmations.asked.isEmpty())

        // "This app", with none touched, is the one that was just used for them.
        assertEquals("Which window?", r.ask(call("window_app", "action" to "back"), "go back in this app").message)
        r.ask(call("app_action", "app" to "Tunes", "steps" to JsonArray(listOf(JsonPrimitive("tap Library")))), "open the library in Tunes")
        assertEquals("Went back in Tunes.", r.ask(call("window_app", "action" to "back"), "go back in this app").message)
        assertEquals("home", r.control.ui("com.example.tunes")!!.screen)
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
            assertEquals("exit full screen doesn't re-add a removed app", setOf("notes"), r.shown)
            say("Bring PodCatch back")
            assertEquals(setOf("notes", "podcatch"), r.shown)
        }
        assertTrue("the model was never asked", model.requests.isEmpty())
        // A name that nobody knows may have been misheard: that is for the model.
        model.enqueue(say("Which app do you mean?"))
        val r = windows("waymark").also { it.session.localFirst = true }
        r.session.submit(UserInput.Speech("New set with notably"))
        assertEquals(1, model.requests.size)
    }

    @Test
    fun severalChangesInOneSentenceAreMadeInTheirOrderAndEndAtTheFirstThatFails() = runTest {
        val r = windows("waymark", "tunes")
        r.session.localFirst = true
        suspend fun say(words: String, status: TurnStatus = TurnStatus.COMPLETED) =
            r.session.submit(UserInput.Speech(words)).also { assertEquals("$words: ${it.reply}", status, it.status) }.reply
        fun order() = r.dashboard.view().panes.sortedBy { it.boundsDp.x }.map { it.label }
        assertEquals("Waymark Maps and Tunes changed places. Tunes is bigger.", say("Swap the two windows, then make Tunes bigger.").substringBefore(" That's"))
        assertEquals(listOf("Tunes", "Waymark Maps"), order())
        assertTrue(r.widths().toString(), r.widths().getValue("Tunes") > r.widths().getValue("Waymark Maps"))
        say("Swap both windows and show Waymark Maps full screen")
        assertEquals("Waymark Maps", r.dashboard.view().let { it.pane(it.fullscreen!!)!!.label })
        val wide = say("Exit full screen, then swap the windows and make Waymark Maps bigger")
        assertTrue(wide, wide.startsWith("The other windows are back. "))
        assertEquals(listOf("Tunes", "Waymark Maps"), order())
        assertTrue("the model was never asked", model.requests.isEmpty())

        // Somebody changes something by hand while the first change is made: what the rest was meant for is gone.
        val before = r.widths()
        val hears = r.session.addToolListener { r.touch(EditOp.SetTheme(r.editor.live.theme.copy(mode = ThemeMode.NIGHT))) }
        val stopped = say("swap the two windows and make Tunes bigger", TurnStatus.PARTIAL)
        assertTrue(stopped, stopped.startsWith("Tunes and Waymark Maps changed places. Not changed. "))
        assertEquals("nothing was made of it", before, r.widths())
        hears.close()

        val removed = say("close this set")
        assertTrue(removed, removed.endsWith("Its apps are still open. Nothing is open here now."))
        assertEquals(setOf("waymark", "tunes"), r.resting.toSet())
    }
}
