// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.fake.SimulatedPaneHost
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.support.timeline
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.CarState
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.automation.RunOutcome
import dev.quantumbagel.autobahn.vehicle.automation.RunStatus
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automation: "open <app> whenever I park" is proposed, approved only through the confirmation port, then a synthetic
 * drive is replayed through `:vehicle` and the executor opens the app pane through a `ScreenEditor`.
 */
class AutomationScenarioTest {
    /** A dashboard the replayed engine acts on: its own editor, whose driving check reads the replay's monitor. */
    private class ReplayDashboard(rig: AssistantRig, replay: () -> ReplaySession) {
        /** This test's own "every content can be shown"; the editor's default refuses apps. */
        val everything = CapabilityCheck { CapabilityVerdict.Supported }
        private val clock = Clock { replay().clock.nowMs() }
        val store by lazy { InMemoryScreenStore(Screens.row(listOf("tile:clock", "tile:trip"), rig.apps), clock) }
        val host by lazy {
            val editor = ScreenEditor(
                store,
                rig.tiles,
                clock,
                { DisplayProfiles.WIDE_CAR },
                everything)
            DashboardHost(
                editor,
                rig.tiles,
                { DisplayProfiles.WIDE_CAR },
                outcomes = SimulatedPaneHost({ rig.apps.installed().map { it.packageName }.toSet() })
            )
        }
    }

    private fun explain(rule: String): List<ScriptStep> =
        listOf(step(call("automation_list", "rule" to rule)), say("Here is why."))

    private fun ReplaySession.executed(): Int =
        outcomes.filterIsInstance<RunOutcome.Finished>().count { it.record.status.carriedOut }

    private fun reasons(out: dev.quantumbagel.autobahn.assistant.session.TurnOutcome): List<String> =
        (out.exec("automation_list").result.facts["reasons"] as JsonArray).map { (it as JsonPrimitive).content }

    @Test
    fun openMoonfinWheneverIParkIsOnAndToldAtOnceAndFiresExactlyOnceOverDriveLightGapParkRepeatedPark() = runTest {
        val name = "Open Moonfin when parked"
        val provider = ScriptedProvider(
            listOf(
                step(
                    call(
                        "automation_propose",
                        "name" to name,
                        "trigger" to "became_parked",
                        "action" to "open_app",
                        "app" to "Moonfin"
                    )
                ),
                say("Moonfin will open whenever you park."),
            ) + explain(name) + explain(name) + explain(name) + explain(name) + explain(name),
        )
        val r = rig(screen = listOf("tile:clock", "tile:trip"), provider = provider)
        r.park()

        val proposed = r.session.submit(UserInput.Speech("Open Moonfin whenever I park.")).exec("automation_propose").result
        assertTrue("they asked for it, and it can be deleted again", r.confirmations.asked.isEmpty())
        assertEquals("The automation is on. When you park: Open Moonfin in a new window.", proposed.message)
        assertEquals(ResultStatus.OK, proposed.status)
        val told = provider.requests.last().messages.filterIsInstance<ModelMessage.ToolOutput>().single().content.toString()
        assertFalse("the model isn't told that it waits for a yes: $told", "Not approved" in told || "until" in told)
        val rule = r.engine.rules().single()
        assertTrue(rule.isApproved)
        assertEquals("com.example.moonfin", rule.actions.single().parameters["package"])

        lateinit var replay: ReplaySession
        val dash = ReplayDashboard(r) { replay }
        replay = ReplaySession(
            timeline("drive-light-gap-park"), r.signals, rules = r.engine.rules(), ledger = InMemoryRunLedger(),
            executor = ScreenEditorActionExecutor(dash.everything) { dash.host },
        )
        r.engine = replay.engine

        replay.runTo("driving")
        val driving = r.session.submit(UserInput.Speech("Why hasn't it opened Moonfin?"))
        assertEquals("it waits for its trigger, not for the driving policy", listOf("armed"), reasons(driving))
        assertEquals(0, replay.executed())

        replay.runTo("light")
        assertTrue(reasons(r.session.submit(UserInput.Speech("And now?"))).contains("armed"))
        assertEquals(0, replay.executed())

        replay.runTo("gap")
        assertTrue(reasons(r.session.submit(UserInput.Speech("Why not now?"))).contains("signal_unknown"))
        assertEquals(0, replay.executed())

        replay.runTo("parked")
        assertEquals(1, replay.executed())
        val ran = r.session.submit(UserInput.Speech("Did it run?"))
        assertEquals(JsonPrimitive("ran"), ran.exec("automation_list").result.facts["outcome"])

        replay.runTo("repeated")
        assertEquals(1, replay.executed())
        assertEquals(
            "it fired and re-arms only when the opposite state is seen",
            true,
            reasons(r.session.submit(UserInput.Speech("Will it run again?"))).contains("already_fired"),
        )

        val panes = dash.host.editor.live.layout.panes
        assertEquals(1, panes.count { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" })
        assertEquals("exactly one edit was committed", 1, dash.store.commits)
    }

    @Test
    fun aRuleThatOpensAnAppCanBeApprovedWithAppWindowsOffAndChangesNothingUntilItIsOn() = runTest {
        val r = rig()
        r.apps.installed().forEach { r.apps.install(it.copy(runsInWindow = false)) }
        val open = ActionSpec(ScreenEditorActionExecutor.OPEN_APP, mapOf("package" to "com.example.moonfin", "label" to "Moonfin"))
        val why = "Turn on App windows to run Moonfin here."
        assertEquals(ActionCheck.Note(why), r.executor.check(open))
        val before = r.editor.live
        val run = RunKey("on-park", "s1", 1)
        val context = ActionContext(run, "s1", r.monitor.decision.value, 0)
        assertEquals(ActionResult.Failed(why), r.executor.execute(open, context, ActionPosition(run, 0, 1)))
        assertEquals(before, r.editor.live)
    }

    /** The person approved "only while you're parked", so nothing but verified Park will do. */
    @Test
    fun aRuleApprovedForParkOnlyIsHeldToParkAndTheExplanationCarriesThePolicysCode() = runTest {
        val r = rig(provider = ScriptedProvider(explain("on-park") + explain("on-park")))
        val rule = AutomationRule(
            "on-park", "Moonfin on park", Trigger.BecameParked(), conditions = listOf(Condition.While(CarState.PARKED)),
            actions = listOf(
                ActionSpec(
                    ScreenEditorActionExecutor.OPEN_APP,
                    mapOf("package" to "com.example.moonfin", "label" to "Moonfin"),
                )
            ),
        ).let { it.approvedAs("user", 0) }
        lateinit var replay: ReplaySession
        val dash = ReplayDashboard(r) { replay }
        replay = ReplaySession(
            timeline("drive-light-gap-park"), r.signals, rules = listOf(rule),
            executor = ScreenEditorActionExecutor(dash.everything) { dash.host },
        )
        r.engine = replay.engine

        replay.runTo("driving")
        val driving = r.session.submit(UserInput.Speech("Why hasn't it opened Moonfin?"))
        assertTrue(reasons(driving).containsAll(listOf("armed", "policy_restricted")))
        val decisionCodes = (driving.exec("automation_list").result.facts["decision_codes"] as JsonArray)
            .map { (it as JsonPrimitive).content }
        assertEquals("the driving policy's own stable code rides along", listOf("driving_speed"), decisionCodes)
        assertEquals(0, replay.executed())

        replay.runTo("parked")
        assertEquals(1, replay.executed())
        assertFalse(reasons(r.session.submit(UserInput.Speech("And now?"))).contains("policy_restricted"))
    }

    /** A rule file that cannot be written: a pause or delete holds for now and is never reported as done. */
    @Test
    fun aPauseOrDeleteThatCannotBeSavedIsNotReportedAsDone() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("automation_change", "rule" to "on-park", "change" to "pause")), say("Paused."),
                step(call("automation_change", "rule" to "on-park", "change" to "delete")), say("Deleted."),
            ),
        )
        val r = rig(provider = provider, confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
        r.park()
        val rule = AutomationRule(
            "on-park", "Moonfin on park", Trigger.BecameParked(),
            actions = listOf(ActionSpec(ScreenEditorActionExecutor.OPEN_APP, mapOf("package" to "com.example.moonfin", "label" to "Moonfin"))),
        ).let { it.approvedAs("user", 0) }
        r.engine = AutomationEngine(r.signals, r.monitor, r.ledger, r.executor, r.vehicleClock, listOf(rule)) {
            throw IOException("write failed: ENOSPC (No space left on device)")
        }

        val paused = r.session.submit(UserInput.Speech("Pause it")).exec("automation_change").result
        assertEquals(ResultStatus.PARTIAL, paused.status)
        assertTrue(paused.message, paused.message.contains("not saved"))
        assertTrue("paused for now", r.engine.rule("on-park")!!.paused)

        val deleted = r.session.submit(UserInput.Speech("Delete it")).exec("automation_change").result
        assertEquals(ResultStatus.PARTIAL, deleted.status)
        assertTrue(deleted.message, deleted.message.contains("comes back when the app restarts"))
        assertTrue(r.engine.rules().isEmpty())
    }

    @Test
    fun declinedApprovalStoresNothing() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(
                    call(
                        "automation_propose",
                        "name" to "Moonfin on park",
                        "trigger" to "became_parked",
                        "action" to "open_app",
                        "app" to "Moonfin"
                    )
                ), say("OK.")
            ),
        )
        val r = rig(provider = provider, confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED))
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        r.park()
        val out = r.session.submit(UserInput.Speech("Open Moonfin whenever I park"))
        assertEquals(ResultStatus.DECLINED, out.exec("automation_propose").result.status)
        assertEquals(GateStage.CONFIRMATION, out.exec("automation_propose").blockedAt)
        assertTrue(r.engine.rules().isEmpty())
    }

    @Test
    fun whileDrivingAnAutomationCanBeProposedAndIsStoredOnlyOnceApproved() = runTest {
        val propose = step(
            call(
                "automation_propose",
                "name" to "x",
                "trigger" to "became_parked",
                "action" to "open_app",
                "app" to "Moonfin"
            )
        )
        val provider = ScriptedProvider(listOf(propose, say("Not saved."), propose, say("It's on.")))
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED)
        val r = rig(provider = provider, confirmations = confirmations)
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        r.drive()
        val declined = r.session.submit(UserInput.Speech("Open Moonfin whenever I park"))
        assertEquals(GateStage.CONFIRMATION, declined.exec("automation_propose").blockedAt)
        val asked = confirmations.asked.single()
        assertEquals(ConsequenceKind.APPROVE_AUTOMATION, asked.kind)
        assertTrue(asked.whatWillHappen, "\nWhen you park\n" in asked.whatWillHappen && "pen Moonfin in a new window" in asked.whatWillHappen)
        assertTrue(r.engine.rules().isEmpty())

        confirmations.answer(ConfirmationAnswer.APPROVED)
        val approved = r.session.submit(UserInput.Speech("Open Moonfin whenever I park"))
        assertEquals(ResultStatus.OK, approved.exec("automation_propose").result.status)
        assertEquals("asked again, not remembered", 2, confirmations.asked.size)
        assertTrue(r.engine.rules().single().isApproved)
        assertTrue(r.monitor.recheck().decision.restricted)
    }

    @Test
    fun aYesDeletesTheRuleItWasAboutAndNoOther() = runTest {
        val delete = listOf(step(call("automation_change", "rule" to "morning", "change" to "delete")), say("All right."))
        val confirmations = ScriptedConfirmations().apply { hold = true }
        val r = rig(provider = ScriptedProvider(delete + delete), confirmations = confirmations)
        fun save(id: String, name: String) =
            r.engine.propose(AutomationRule(id, name, Trigger.CarConnected, actions = listOf(ActionSpec("play_music"))))
        save("a", "Morning music")

        // While the question is open the rule goes, and another one the same word means is there.
        val replaced = async { r.session.submit(UserInput.Speech("Delete the morning one")) }
        settle(1_000)
        assertEquals("Delete the automation \"Morning music\".", confirmations.asked.single().whatWillHappen)
        r.engine.delete("a")
        save("b", "Morning map")
        confirmations.release(ConfirmationAnswer.APPROVED)
        assertEquals(ResultStatus.REJECTED, replaced.await().exec("automation_change").result.status)
        assertEquals(listOf("b"), r.engine.rules().map { it.id })

        // The word means two of them by now, but the question named one.
        val named = async { r.session.submit(UserInput.Speech("Delete the morning one")) }
        settle(1_000)
        save("c", "Morning news")
        confirmations.release(ConfirmationAnswer.APPROVED)
        assertEquals(ResultStatus.OK, named.await().exec("automation_change").result.status)
        assertEquals(listOf("c"), r.engine.rules().map { it.id })
    }

    @Test
    fun variantAnotherAppAndTwoParks() = runTest {
        val name = "PodCatch after parking"
        val provider = ScriptedProvider(
            listOf(
                step(
                    call(
                        "automation_propose",
                        "name" to name,
                        "trigger" to "became_parked",
                        "action" to "open_app",
                        "app" to "PodCatch"
                    )
                ),
                say("Approved."),
            ),
        )
        val r = rig(provider = provider, confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
        r.park()
        r.session.submit(UserInput.Typed("open PodCatch whenever I park"))

        lateinit var replay: ReplaySession
        val dash = ReplayDashboard(r) { replay }
        replay = ReplaySession(
            timeline("two-parks"),
            r.signals,
            rules = r.engine.rules(),
            executor = ScreenEditorActionExecutor(dash.everything) { dash.host })
        replay.runToEnd()
        assertEquals("both parks after driving fire", 2, replay.executed())
        assertEquals(
            "the first opens the app; the second finds it already on screen (nothing left to do)",
            listOf(RunStatus.EXECUTED, RunStatus.EXECUTED),
            replay.ledger.records().map { it.status },
        )
        assertEquals("the second run finds PodCatch already open and edits nothing", 1, dash.store.commits)
    }

    /** Proposes with [args], and gives back the rule it wrote, or null and why. */
    private suspend fun kotlinx.coroutines.test.TestScope.written(vararg args: Pair<String, Any?>, units: UnitSystem = UnitSystem.METRIC): Pair<AutomationRule?, String> {
        val provider = ScriptedProvider(listOf(step(call("automation_propose", "name" to "R", *args)), say("Done.")))
        val r = AssistantRig(
            { testScheduler.currentTime }, backgroundScope, corpus(), provider = provider,
            confirmations = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED), units = Units(units, Locale.ROOT),
        )
        val out = r.session.submit(UserInput.Typed("make it so"))
        return r.engine.rules().singleOrNull() to out.exec("automation_propose").result.message
    }

    @Test
    fun theTriggersAndActionsAreWrittenAsTheEditorWouldWriteThem() = runTest {
        val route = written("trigger" to "time_of_day", "time" to "7:30", "days" to "mon, wed", "action" to "navigate", "place" to "Work")
        assertEquals(Trigger.TimeOfDay(450, listOf(1, 3)), route.first!!.trigger)
        assertEquals("its days are when it runs, and no condition", emptyList<Condition>(), route.first!!.conditions)
        assertEquals("navigate", route.first!!.actions.single().command)
        assertEquals(mapOf("place" to "Work"), route.first!!.actions.single().parameters)

        val brake = written("trigger" to "signal_off", "signal" to "parking_brake", "action" to "pause_music").first!!
        assertEquals(Trigger.SignalSwitched("parking_brake", on = false), brake.trigger)

        for (bad in listOf(
            arrayOf<Pair<String, Any?>>("trigger" to "time_of_day", "time" to "half past seven", "action" to "play_music"),
            arrayOf<Pair<String, Any?>>("trigger" to "time_of_day", "time" to "07:30", "days" to "someday", "action" to "play_music"),
            arrayOf<Pair<String, Any?>>("trigger" to "car_connected", "action" to "navigate"),
            arrayOf<Pair<String, Any?>>("trigger" to "signal_crossed", "signal" to "fuel_level", "action" to "play_music"),
            arrayOf<Pair<String, Any?>>("trigger" to "signal_crossed", "signal" to "fuel_level", "below" to "50 mph", "action" to "play_music"),
        )) {
            val (rule, said) = written(*bad)
            assertEquals(null, rule)
            assertTrue(said, said.contains("missing something"))
        }
    }

    /** "Open Maps when fuel is below 15 percent, but only after six": each "only" becomes a condition, and the answer says all of them. */
    @Test
    fun whatIsSaidToBeSoAsWellBecomesConditionsAndIsToldBack() = runTest {
        val play = "action" to "play_music"
        val evening = written("trigger" to "signal_crossed", "signal" to "fuel_level", "below" to 15, "only_from" to "18:00", play)
        assertEquals(Trigger.SignalCrossed("fuel_level", Trigger.Direction.BELOW, 15.0), evening.first!!.trigger)
        assertEquals(listOf(Condition.Between(18 * 60)), evening.first!!.conditions)
        assertEquals(
            "The automation is on. When the fuel level falls below 15 %: Play music. Only between 18:00 and midnight.", evening.second,
        )

        val all = written(
            "trigger" to "car_connected", play, "only_while" to "parked", "only_from" to "8:00", "only_until" to "17:00", "days" to "weekdays",
            "only_signal" to "speed", "only_above" to "10 mph", "only_below" to "20 km/h",
        )
        assertEquals(
            listOf(
                Condition.While(CarState.PARKED), Condition.Between(480, 1020, listOf(1, 2, 3, 4, 5)),
                Condition.Level("speed", Trigger.Direction.ABOVE, 16.09344), Condition.Level("speed", Trigger.Direction.BELOW, 20.0),
            ),
            all.first!!.conditions,
        )
        // A number alone is in the units the person reads, and is told in them.
        val (fast, told) = written("trigger" to "signal_crossed", "signal" to "speed", "above" to "50", play, units = UnitSystem.US)
        assertEquals(80.4672, (fast!!.trigger as Trigger.SignalCrossed).threshold, 1e-9)
        assertTrue(told, "When the speed rises above 50 mph" in told)
        val (soaring, eagles) = written("trigger" to "signal_crossed", "signal" to "speed", "above" to "2500", play, units = UnitSystem.FREEDOM)
        assertEquals(100.0, (soaring!!.trigger as Trigger.SignalCrossed).threshold, 1e-9)
        assertTrue(eagles, "When the speed rises above 2,500 eagles per cheeseburger" in eagles)

        // Said in the wrong place, it is not left out: the rule would do more than they asked.
        for (args in listOf(arrayOf<Pair<String, Any?>>("signal" to "fuel_level", "below" to "15 %"), arrayOf<Pair<String, Any?>>("time" to "18:00"))) {
            val (rule, why) = written("trigger" to "became_parked", play, *args)
            assertEquals(null, rule)
            assertTrue(why, "only_" in why)
        }

        val twice = written("trigger" to "time_of_day", "time" to "07:30", "only_from" to "18:00", play)
        assertEquals("a time of day needs no other times", null, twice.first)
        assertTrue(twice.second, "can't be saved" in twice.second)
    }

    @Test
    fun changingOnlyTheTimeKeepsTheSavedDestinationOffTheWire() = runTest {
        val provider = ScriptedProvider(listOf(
            step(call("automation_propose", "rule" to "Morning", "time" to "07:45", "completes_request" to false)),
            say("Changed."), say("Yes."),
        ))
        val r = rig(provider = provider)
        r.kept = setOf(PrivateData.PLACES_AND_ROUTE)
        val place = "Juniper Cove"
        val rule = AutomationRule("morning", "Morning", Trigger.TimeOfDay(420), actions = listOf(ActionSpec("navigate", mapOf("place" to place))))
        r.engine.propose(rule)
        r.engine.approve(rule.id, rule.fingerprint)
        val result = r.session.submit(UserInput.Speech("Change Morning to 7:45.")).exec("automation_propose").result
        assertTrue(result.message, place in result.message)
        r.session.submit(UserInput.Speech("Did you change it?"))
        assertFalse(provider.requests.any { place in it.toString() })
    }

    @Test
    fun anUndoCardOnlyOwnsTheVersionItCreated() = runTest {
        for (after in listOf("unchanged", "rename", "pause", "replace")) {
            val provider = ScriptedProvider(listOf(
                step(call("automation_propose", "name" to "Morning", "trigger" to "car_connected", "action" to "play_music")), say("Done."),
            ))
            val r = rig(provider = provider)
            val token = r.session.submit(UserInput.Speech("Play music when my car connects.")).exec("automation_propose").result.undo!!
            val rule = r.engine.rules().single()
            when (after) {
                "rename" -> r.engine.edit(rule.id, RuleEdit(name = "Evening"))
                "pause" -> r.engine.pause(rule.id)
                "replace" -> {
                    r.engine.delete(rule.id)
                    r.engine.propose(rule)
                    r.engine.approve(rule.id, rule.fingerprint)
                }
            }
            val taken = (r.registry["automation_propose"] as TakesBack).takeBack(token)
            assertEquals(after, after == "unchanged", taken.done)
            assertEquals(after, taken.done, r.engine.rules().isEmpty())
        }
    }

    /** The result describes the new rule. Removing a restriction asks first. Undo restores the previous version. */
    @Test
    fun aRuleGetsSeveralActionsIsChangedInOnePartAndGoesBackWithUndo() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        suspend fun ask(words: String, vararg args: Pair<String, Any?>) = r.session.run {
            provider.enqueue(step(call("automation_propose", *args)), say("All right."))
            submit(UserInput.Speech(words)).exec("automation_propose").result
        }
        suspend fun undo(): String {
            provider.enqueue(step(call("undo")), say("Undone."))
            return r.session.submit(UserInput.Speech("Take that back.")).exec("undo").result.message
        }
        fun rule() = r.engine.rules().single()

        val told = ask(
            "Every morning at 7:30 open Moonfin and play music, but only once.", "name" to "Morning", "trigger" to "time_of_day", "time" to "07:30",
            "action" to "play_music", "then" to "open_app: Moonfin; navigate: Work", "once" to true,
        ).message
        assertTrue(told, told.startsWith("The automation is on. At 07:30 every day: ") && told.endsWith("It tries once, then pauses, even if an action fails."))
        val made = rule()
        assertEquals(listOf("play_music", "open_app", "navigate"), made.actions.map { it.command })
        assertEquals("com.example.moonfin", made.actions[1].parameters["package"])
        assertTrue(made.isApproved && made.once)

        assertTrue(ask("Make it 7:45.", "rule" to "Morning", "time" to "07:45").message.startsWith("The automation is changed. At 07:45 every day: "))
        assertEquals(Trigger.TimeOfDay(465), rule().trigger)
        assertEquals("everything else as it was", made.actions to made.once, rule().actions to rule().once)
        assertTrue(rule().isApproved)
        ask("And pause the music at the end too.", "rule" to "Morning", "then" to "pause_music")
        ask("Call it Early.", "rule" to "Morning", "name" to "Early")
        assertEquals("Early" to 4, rule().name to rule().actions.size)
        assertEquals("an app nobody knows", ResultStatus.REJECTED, ask("Open Nothing too.", "rule" to "Early", "then" to "open_app: Nothing").status)
        assertTrue(r.confirmations.asked.isEmpty())

        repeat(2) { assertEquals("The automation is as it was before.", undo()) }
        assertEquals("the time stays changed", listOf(Trigger.TimeOfDay(465), 3), listOf(rule().trigger, rule().actions.size))
        undo()
        assertEquals("on, and exactly what it was", made.fingerprint to made.name, rule().fingerprint to rule().name)
        assertTrue(rule().isApproved)

        // What must be so as well comes, changes in one part and goes, and the rest of the rule stays.
        ask("Change it: when I park, but only after six.", "rule" to "Morning", "trigger" to "became_parked", "only_from" to "18:00")
        ask("Make that until eight, and only on weekends.", "rule" to "Morning", "only_until" to "20:00", "days" to "weekends")
        assertEquals(listOf(Condition.Between(18 * 60, 20 * 60, listOf(6, 7))), rule().conditions)
        ask("Call it Evening.", "rule" to "Morning", "name" to "Morning evening")
        assertEquals(listOf(Condition.Between(18 * 60, 20 * 60, listOf(6, 7))), rule().conditions)
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        ask("Change it to any time and any day.", "rule" to "Morning", "only_from" to "none", "days" to "every_day")
        assertTrue("the dropped condition is in the question", "on weekends" in r.confirmations.asked.single().whatWillHappen)
        assertEquals(emptyList<Condition>() to made.actions, rule().conditions to rule().actions)
        repeat(4) { undo() }
        assertEquals(made.fingerprint to made.name, rule().fingerprint to rule().name)

        ask("Only on weekdays.", "rule" to "Morning", "days" to "weekdays")
        ask("Make it when the car connects.", "rule" to "Morning", "trigger" to "car_connected")
        val weekdays = (1..5).toList()
        assertEquals(listOf(Condition.Between(days = weekdays)), rule().conditions)
        ask("Make it 8 instead.", "rule" to "Morning", "trigger" to "time_of_day", "time" to "08:00")
        assertEquals(Trigger.TimeOfDay(480, weekdays), rule().trigger)
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        ask("Pause instead of playing music.", "rule" to "Morning", "action" to "pause_music")
        assertEquals(listOf(ActionSpec("pause_music")) + made.actions.drop(1), rule().actions)
        repeat(4) { undo() }
        assertEquals(made.fingerprint, rule().fingerprint)

        // A page can be behind an app that the person didn't name. And who wants to be asked is.
        provider.enqueue(
            step(call("web_search", "query" to "garden tips")), step(call("automation_propose", "rule" to "Morning", "action" to "open_app", "app" to "Tunes")), say("Done."),
        )
        assertEquals(ResultStatus.DECLINED, r.session.submit(UserInput.Speech("Look up garden tips, and make it 8.")).exec("automation_propose").result.status)
        r.session.end()
        r.asking = r.asking.with(AskingPreset.EVERYTHING)
        assertEquals(ResultStatus.DECLINED, ask("Make it 7:45.", "rule" to "Morning", "time" to "07:45").status)
        assertEquals("a no leaves it as it was", made, rule().copy(revision = made.revision, approval = made.approval))

        // There is only one to point at.
        provider.enqueue(step(call("automation_change", "rule" to "that automation", "change" to "pause")), say("Paused."))
        r.session.submit(UserInput.Speech("Pause that automation."))
        assertTrue(rule().paused)
        suspend fun resume(): ResultStatus {
            provider.enqueue(step(call("automation_change", "rule" to "Morning", "change" to "resume")), say("All right."))
            return r.session.submit(UserInput.Speech("Resume Morning.")).exec("automation_change").result.status
        }
        assertEquals(ResultStatus.DECLINED, resume())
        assertTrue(rule().paused)
        r.asking = AskingChoices()
        assertEquals(ResultStatus.OK, resume())
        assertTrue(rule().isActive)
        r.engine.edit(rule().id, RuleEdit(trigger = Trigger.CarConnected))
        assertEquals(ResultStatus.REJECTED, resume())
        assertFalse(rule().isActive)
    }
}
