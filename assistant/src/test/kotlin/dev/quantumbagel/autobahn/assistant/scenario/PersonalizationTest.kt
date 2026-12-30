// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.SizeClass
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Personalization: "make the trip smaller", "save this as <name>"; the same by touch-style edit requests; reopen from
 * a file store; wide and compact; Undo; and recovery when a saved screen names an app that is not installed.
 */
class PersonalizationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val start = listOf("tile:trip", "tile:clock", "tile:media")

    private fun weights(r: AssistantRig): List<Double> =
        (r.editor.live.layout.wide as LayoutNode.Split).children.map { it.weight }

    private fun widths(r: AssistantRig): List<Double> = r.dashboard.view().panes.map { it.boundsDp.width }

    /** Where a hand lets go of the line at the window [index] to make it one place smaller. */
    private fun AssistantRig.pullTheLineIn(index: Int): EditOp = dashboard.rearrange { rules, now ->
        val line = rules.lines(now)[index]
        rules.rests(now, line).filter { it.brink == null && it.at < line.at - 1 }.maxBy { it.at }.next
    }!!

    private fun voiceScript(paneRef: String, name: String) = ScriptedProvider(
        listOf(
            step(call("window_change", "action" to "smaller", "window" to paneRef)), say("Smaller."),
            step(call("layout_manage", "action" to "save", "name" to name)), say("Saved."),
        ),
    )

    @Test
    fun voiceAndTouchMakeEqualScreensThatSurviveARestartAndBothSizesAndUndo() = runTest {
        val dir = folder.root.toPath().resolve("voice")
        val r = rig(screen = start, provider = voiceScript("my trip", "Weekend"), storeDir = dir)
        r.park()

        val smaller = r.session.submit(UserInput.Speech("Make the trip smaller."))
        assertEquals(TurnStatus.COMPLETED, smaller.status)
        val (trip, clock, media) = widths(r)
        assertTrue("$trip, $clock, $media", trip < media - 1 && clock > media + 1)
        assertEquals("Trip is smaller.", smaller.exec("window_change").result.message)
        val saved = r.session.submit(UserInput.Speech("Save this as Weekend."))
        assertEquals(ResultStatus.OK, saved.exec("layout_manage").result.status)
        assertEquals(listOf("Weekend"), r.editor.namedScreens)
        assertEquals("Weekend", r.editor.live.activeScreen)

        // The same edits as touch-style requests on a second, independent store.
        val touch = rig(screen = start, storeDir = folder.root.toPath().resolve("touch"))
        touch.park()
        val e = touch.editor
        assertTrue(
            e.submit(
                EditRequest(
                    "t1",
                    EditSource.TOUCH,
                    e.live.revision,
                    touch.pullTheLineIn(0)
                )
            ) is EditResult.Committed
        )
        assertTrue(
            e.submit(
                EditRequest(
                    "t2",
                    EditSource.TOUCH,
                    e.live.revision,
                    EditOp.SaveAs("Weekend")
                )
            ) is EditResult.Committed
        )
        assertEquals(e.live.layout, r.editor.live.layout)
        assertTrue(e.live.sameContentAs(r.editor.live))

        // Process death: a new rig over the same directory, no in-memory state.
        val reopened = rig(screen = listOf("tile:clock"), storeDir = dir)
        reopened.park()
        assertEquals(r.editor.live, reopened.editor.live)
        assertEquals(listOf("Weekend"), reopened.editor.namedScreens)

        // Wide and compact: the same document, solved for each display; compact names what no longer fits.
        reopened.profile = DisplayProfiles.COMPACT
        assertEquals(SizeClass.COMPACT, reopened.dashboard.view().sizeClass)
        val compactTooSmall = reopened.editor.liveProblems().mapNotNull { it.pane }.toSet()
        reopened.profile = DisplayProfiles.WIDE_CAR
        assertEquals(SizeClass.WIDE, reopened.dashboard.view().sizeClass)
        assertTrue(reopened.editor.liveProblems().isEmpty())
        assertTrue(
            "the trip pane is the narrowest on compact",
            compactTooSmall.isEmpty() || reopened.editor.live.layout.ids.first() in compactTooSmall
        )

        // Undo by voice after the restart, through the same tool and the same editor rules.
        val undo = ScriptedProvider(
            listOf(
                step(call("undo")),
                say("Undone."),
                step(call("undo")),
                say("Undone.")
            )
        )
        val u = rig(screen = listOf("tile:clock"), storeDir = dir, provider = undo)
        u.park()
        u.session.submit(UserInput.Speech("undo"))
        u.session.submit(UserInput.Speech("undo that too"))
        assertEquals(listOf(1.0, 1.0, 1.0), weights(u))
    }

    @Test
    fun variantAnotherScreenNameAndThePaneFoundByPosition() = runTest {
        val r = rig(screen = listOf("tile:clock", "tile:trip"), provider = voiceScript("right", "Commute"))
        r.park()
        r.session.submit(UserInput.Typed("make the right one smaller"))
        r.session.submit(UserInput.Typed("save as Commute"))
        widths(r).let { (clock, trip) -> assertTrue("$clock, $trip", trip < clock - 1) }
        assertEquals(listOf("Commute"), r.editor.namedScreens)
    }

    @Test
    fun aSavedLayoutIsReplacedOnlyAfterAYesToThatOneAndThisScreen() = runTest {
        val save = listOf(step(call("layout_manage", "action" to "save", "name" to "weekend")), say("All right."))
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED)
        val provider = ScriptedProvider(save + save + save + step(call("undo")) + say("All right."))
        val r = rig(screen = listOf("tile:clock", "tile:trip"), provider = provider, confirmations = confirmations)
        val e = r.editor
        fun touch(op: EditOp) = assertTrue(
            e.submit(EditRequest("t${e.live.revision}", EditSource.TOUCH, e.live.revision, op)) is EditResult.Committed,
        )
        touch(EditOp.SaveAs("Weekend"))
        touch(EditOp.SetWeights(emptyList(), listOf(1.0, 2.0)))
        val saved = e.namedScreenLayouts

        val no = r.session.submit(UserInput.Speech("Save this as weekend"))
        assertEquals(ResultStatus.DECLINED, no.exec("layout_manage").result.status)
        assertEquals(ConsequenceKind.REPLACE_NAMED_SCREEN, confirmations.asked.single().kind)
        assertTrue(confirmations.asked.single().whatWillHappen.startsWith("Replace the saved layout \"Weekend\" with what's on screen?"))
        assertEquals(saved, e.namedScreenLayouts)

        // The screen the question was about is another one by the time of the yes.
        confirmations.hold = true
        val late = async { r.session.submit(UserInput.Speech("Save this as weekend")) }
        settle(1_000)
        touch(EditOp.SetWeights(emptyList(), listOf(3.0, 1.0)))
        confirmations.release(ConfirmationAnswer.APPROVED)
        assertEquals(ResultStatus.REJECTED, late.await().exec("layout_manage").result.status)
        assertEquals(saved, e.namedScreenLayouts)

        confirmations.hold = false
        confirmations.answer(ConfirmationAnswer.APPROVED)
        val yes = r.session.submit(UserInput.Speech("Save this as weekend"))
        assertEquals(ResultStatus.OK, yes.exec("layout_manage").result.status)
        assertEquals(listOf(NamedScreen("Weekend", e.live.layout)), e.namedScreenLayouts)

        val undone = r.session.submit(UserInput.Speech("Undo what you did there, please")).exec("undo").result
        assertTrue(undone.message, "What \"Weekend\" was before can't come back." in undone.message)
    }

    @Test
    fun aResetSaysWhatItClosesWhereThatIsAskedAndUndoBringsEverySetBack() = runTest {
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)
        val reset = listOf(step(call("sets", "action" to "close_everything")), say("All right."))
        val provider = ScriptedProvider(reset + reset + step(call("undo")) + say("All right."))
        val r = rig(screen = start, provider = provider, confirmations = confirmations)
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        val e = r.editor
        assertTrue(e.submit(EditRequest("s", EditSource.TOUCH, e.live.revision, EditOp.NewSet(PaneContent.Tile("places")))) is EditResult.Committed)
        assertTrue(e.submit(EditRequest("p", EditSource.TOUCH, e.live.revision, EditOp.PinShortcut("com.example.tunes", "Tunes"))) is EditResult.Committed)
        val before = e.live
        assertEquals(1, before.sets.others.size)

        val no = r.session.submit(UserInput.Speech("Even out the windows"))
        assertEquals(ResultStatus.DECLINED, no.exec("sets").result.status)
        assertEquals(before, e.live)
        val asked = confirmations.asked.single()
        assertEquals(ConsequenceKind.RESET_LAYOUT, asked.kind)
        for (word in listOf("Every app and set", "Saved layouts stay", "undo")) assertTrue(word, word in asked.whatWillHappen)

        r.session.submit(UserInput.Speech("Start over with an empty layout"))
        assertTrue(e.live.sets.others.isEmpty() && e.live.rail.shortcuts.isEmpty())
        r.session.submit(UserInput.Speech("Undo what you did there, please"))
        assertTrue(e.live.sameContentAs(before))
    }

    @Test
    fun whileDrivingTheResizeIsAppliedAndSavedAsUsual() = runTest {
        val r = rig(screen = start, provider = voiceScript("trip", "Weekend"))
        r.drive()
        val out = r.session.submit(UserInput.Speech("make the trip smaller"))
        assertEquals(ResultStatus.OK, out.exec("window_change").result.status)
        widths(r).let { (trip, _, media) -> assertTrue("$trip, $media", trip < media - 1) }
        r.session.submit(UserInput.Speech("save it as Weekend"))
        assertEquals(listOf("Weekend"), r.editor.namedScreens)
        assertTrue(r.monitor.recheck().decision.restricted)
    }

    @Test
    fun aSavedScreenWithAMissingAppNamesTheFailedPaneAndOffersRetryAndRestore() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("layout_open", "name" to "Road")), say("Switched, but Moonfin did not open."),
                step(call("undo")), say("Put back."),
            ),
        )
        val r = rig(screen = listOf("tile:clock", "tile:media"), provider = provider)
        r.park()
        val e = r.editor
        val home = e.live
        // A screen saved earlier with Moonfin in it; then Moonfin is uninstalled.
        e.submit(
            EditRequest(
                "s1",
                EditSource.TOUCH,
                e.live.revision,
                EditOp.ReplaceScreen(
                    dev.quantumbagel.autobahn.assistant.fake.Screens.row(
                        listOf(
                            "app:com.example.moonfin",
                            "tile:clock"
                        ), r.apps
                    ).layout
                )
            )
        )
        e.submit(EditRequest("s2", EditSource.TOUCH, e.live.revision, EditOp.SaveAs("Road")))
        e.submit(EditRequest("s3", EditSource.TOUCH, e.live.revision, EditOp.ReplaceScreen(home.layout)))
        r.apps.uninstall("com.example.moonfin")
        val before = e.live

        val out = r.session.submit(UserInput.Speech("Switch to Road"))

        assertEquals(TurnStatus.PARTIAL, out.status)
        val switched = out.exec("layout_open").result
        assertEquals(ResultStatus.PARTIAL, switched.status)
        val failures = switched.facts["failures"] as JsonArray
        val failedPane = (failures.single() as JsonObject)["window"]
        // A saved layout opens as a set beside the others, so its windows have ids of their own here.
        val moonfins = e.live.layout.panes.single { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" }
        assertEquals(JsonPrimitive(moonfins.id.value), failedPane)
        assertTrue((failures.single() as JsonObject)["reason"].toString().contains("not installed"))
        val recovery = (switched.facts["recovery"] as JsonArray).map { (it as JsonObject)["action"] }
        assertEquals(listOf(JsonPrimitive("retry"), JsonPrimitive("undo")), recovery)
        assertNotEquals(before.layout, e.live.layout)

        val restored = r.session.submit(UserInput.Speech("Put it back the way it was"))
        assertEquals(ResultStatus.OK, restored.exec("undo").result.status)
        assertTrue(e.live.sameContentAs(before))
        assertTrue(e.live.layout.panes.none { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" })
    }

    @Test
    fun retryAfterReinstallingShowsThePane() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("layout_open", "name" to "Road")), say("Moonfin failed."),
                step(call("window_app", "action" to "retry")), say("It is there now."),
            ),
        )
        val r = rig(screen = listOf("tile:clock"), provider = provider)
        r.park()
        val e = r.editor
        e.submit(
            EditRequest(
                "s1",
                EditSource.TOUCH,
                e.live.revision,
                EditOp.ReplaceScreen(
                    dev.quantumbagel.autobahn.assistant.fake.Screens.row(
                        listOf(
                            "app:com.example.moonfin",
                            "tile:trip"
                        ), r.apps
                    ).layout
                )
            )
        )
        e.submit(EditRequest("s2", EditSource.TOUCH, e.live.revision, EditOp.SaveAs("Road")))
        e.submit(EditRequest("s3", EditSource.TOUCH, e.live.revision, EditOp.Reset))
        val moonfin = r.apps.installed().single { it.packageName == "com.example.moonfin" }
        r.apps.uninstall("com.example.moonfin")
        r.session.submit(UserInput.Speech("switch to Road"))
        r.apps.install(moonfin)

        val out = r.session.submit(UserInput.Speech("try again"))
        assertEquals(ResultStatus.OK, out.exec("window_app").result.status)
        assertEquals("Road", e.live.activeScreen)
    }
}
