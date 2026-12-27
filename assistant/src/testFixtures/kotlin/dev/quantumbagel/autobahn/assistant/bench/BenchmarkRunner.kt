// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.fake.SimulatedPaneHost
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.RunOutcome
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.DayOfWeek

/** One task's outcome. [passed] means every expectation held. */
data class TaskResult(val task: BenchTask, val passed: Boolean, val failures: List<String>)

data class BenchReport(val name: String, val version: String, val results: List<TaskResult>) {
    fun supported(category: String) = results.filter { it.task.category == category && it.task.supported }
    fun unsupported() = results.filter { !it.task.supported }

    fun text(): String = buildString {
        appendLine("$name, task list version $version")
        appendLine("A benchmark written for Autobahn, not comparable with scores from other task lists.")
        appendLine("Model moves are scripted, so these numbers measure Autobahn's execution layer (resolution, gate, tools,")
        appendLine(":core, :vehicle), not a live model's understanding. Report live-model scores separately.")
        appendLine()
        appendLine(
            String.format(
                "%-12s %-18s %-8s %s",
                "category",
                "supported passed",
                "failed",
                "unsupported (not scored)"
            )
        )
        for (c in BenchmarkFormat.CATEGORIES) {
            val s = supported(c)
            appendLine(
                String.format(
                    "%-12s %-18s %-8d %d",
                    c,
                    "${s.count { it.passed }}/${s.size}",
                    s.count { !it.passed },
                    results.count { it.task.category == c && !it.task.supported })
            )
        }
        val all = results.filter { it.task.supported }
        appendLine(
            String.format(
                "%-12s %-18s %-8d %d",
                "total",
                "${all.count { it.passed }}/${all.size}",
                all.count { !it.passed },
                unsupported().size
            )
        )
        appendLine()
        appendLine("Unsupported on stock Android (never counted as passes):")
        unsupported().forEach {
            appendLine("  ${it.task.id} [${it.task.category}] ${it.task.unsupportedReason}; honest typed outcome observed: ${if (it.passed) "yes" else "NO"}")
        }
        val failed = results.filter { !it.passed && it.task.supported }
        if (failed.isNotEmpty()) {
            appendLine()
            appendLine("Failed supported tasks:")
            failed.forEach { appendLine("  ${it.task.id} [${it.task.category}]: ${it.failures.joinToString("; ")}") }
        }
    }.trimEnd()
}

/**
 * Runs benchmark tasks through the real [dev.quantumbagel.autobahn.assistant.session.AssistantSession] over a fresh
 * [AssistantRig] per task. The caller supplies time: [now] for the clocks and [settle] to let started work run (a test
 * passes its virtual scheduler, so nothing sleeps).
 */
class BenchmarkRunner(
    private val corpus: RigCorpus,
    private val timelines: Map<String, Timeline>,
    private val now: () -> Long,
    private val scope: CoroutineScope,
    private val settle: () -> Unit,
    /** The model of a task; null plays the task's scripted moves. */
    private val provider: ((BenchTask) -> ModelProvider)? = null,
) {
    suspend fun run(file: BenchFile): BenchReport = BenchReport(file.name, file.version, file.tasks.map { runTask(it) })

    private class State(val rig: AssistantRig) {
        val outcomes = ArrayList<TurnOutcome>()
        var startRevision = 0L
        var replay: ReplaySession? = null
        var replayStore: InMemoryScreenStore? = null
        var drive = "parked"
    }

    suspend fun runTask(task: BenchTask): TaskResult = try {
        execute(task)
    } catch (e: Exception) {
        TaskResult(task, false, listOf("the task could not run: ${e.javaClass.simpleName}: ${e.message}"))
    }

    private suspend fun execute(task: BenchTask): TaskResult {
        val setup = task.lines.takeWhile { it.verb != "user" && it.verb != "replay" }
        val screen = setup.lastOrNull { it.verb == "screen" || it.verb == "screen-column" }
        val answers = setup.filter { it.verb == "confirm" }
            .map { if (it.rest == "yes") ConfirmationAnswer.APPROVED else ConfirmationAnswer.DECLINED }
        val today = setup.lastOrNull { it.verb == "today" }?.let { DayOfWeek.valueOf(it.rest.uppercase()) }
            ?: DayOfWeek.SATURDAY
        val rig = AssistantRig(
            now = now, scope = scope, corpus = corpus,
            initialScreen = { apps ->
                val descriptors =
                    screen?.rest?.split(' ')?.filter { it.isNotBlank() } ?: listOf("tile:clock", "tile:media")
                Screens.row(descriptors, apps, if (screen?.verb == "screen-column") Axis.COLUMN else Axis.ROW)
            },
            provider = provider?.invoke(task) ?: ScriptedProvider(script(task)),
            confirmations = ScriptedConfirmations(*answers.toTypedArray()),
            today = today,
            timelines = timelines,
        )
        val s = State(rig)
        // The car link comes up first, so setup readings belong to its session (a new session clears the store).
        applyDrive(s)
        for (line in setup) setupLine(s, line)
        s.startRevision = rig.editor.live.revision
        val actions = task.lines.drop(setup.size).filter { it.verb !in MODEL_VERBS && it.verb != "expect" }
        var i = 0
        while (i < actions.size) {
            val line = actions[i]
            when (line.verb) {
                "user", "type" -> {
                    applyDrive(s)
                    val input = if (line.verb == "user") UserInput.Speech(line.rest) else UserInput.Typed(line.rest)
                    // `during <action>` lines happen while this turn is still running (Stop while hung, Home, ...).
                    val during = actions.drop(i + 1).takeWhile { it.verb == "during" }
                    if (during.isNotEmpty()) {
                        val turn = scope.async { rig.session.submit(input) }
                        settle()
                        for (d in during) {
                            action(
                                s,
                                BenchLine(d.number, d.rest.substringBefore(' '), d.rest.substringAfter(' ', "").trim())
                            )
                            settle()
                        }
                        s.outcomes += turn.await()
                        i += during.size
                    } else {
                        s.outcomes += rig.session.submit(input)
                    }
                }

                else -> action(s, line)
            }
            i++
        }
        val failures = task.lines.filter { it.verb == "expect" }.mapNotNull { check(s, it.rest) }
        return TaskResult(task, failures.isEmpty(), failures)
    }

    private fun script(task: BenchTask): List<ScriptStep> {
        val steps = ArrayList<MutableList<Move>>()
        for (line in task.lines) {
            when (line.verb) {
                "model", "model+" -> {
                    val tool = line.rest.substringBefore(' ')
                    val arg = line.rest.substringAfter(' ', "").trim()
                    val move: List<Move> = when (tool) {
                        "say" -> listOf(Move.Say(arg))
                        "hang" -> listOf(Move.Hang)
                        "die" -> listOf(Move.Say(arg), Move.Die)
                        "raw" -> listOf(Move.RawCall(arg.substringBefore(' '), arg.substringAfter(' ')))
                        else -> listOf(
                            Move.Call(
                                tool,
                                AssistantJson.parseToJsonElement(arg.ifEmpty { "{}" }) as JsonObject
                            )
                        )
                    }
                    if (line.verb == "model+" && steps.isNotEmpty()) steps.last() += move else steps += move.toMutableList()
                }
            }
        }
        return steps.map { ScriptStep.Moves(it) }
    }

    private fun applyDrive(s: State) = when (s.drive) {
        "moving" -> s.rig.drive()
        "off" -> Unit
        else -> s.rig.park()
    }

    private fun setupLine(s: State, line: BenchLine) {
        val r = s.rig
        val words = line.rest.split(' ').filter { it.isNotBlank() }
        when (line.verb) {
            "screen", "screen-column", "confirm", "today" -> Unit
            "drive" -> {
                s.drive = line.rest
                applyDrive(s)
            }

            "grant" -> r.grant(
                words[0],
                *words.drop(1).map { if (it == "share") Grant.SHARE_SCREEN else Grant.CONTROL }.toTypedArray()
            )

            "uninstall" -> r.apps.uninstall(line.rest)
            "profile" -> r.profile = if (line.rest == "compact") DisplayProfiles.COMPACT else DisplayProfiles.WIDE_CAR
            "saved" -> {
                val e = r.editor
                applyDrive(s)
                val home = e.live.layout
                val name = words[0]
                val doc = Screens.row(words.drop(1), r.apps)
                e.submit(
                    EditRequest(
                        "setup-$name-1",
                        EditSource.TOUCH,
                        e.live.revision,
                        EditOp.ReplaceScreen(doc.layout)
                    )
                )
                e.submit(EditRequest("setup-$name-2", EditSource.TOUCH, e.live.revision, EditOp.SaveAs(name)))
                e.submit(EditRequest("setup-$name-3", EditSource.TOUCH, e.live.revision, EditOp.ReplaceScreen(home)))
            }

            "rule" -> {
                val rule = AutomationRule(
                    words[0], words.drop(2).joinToString(" ").ifEmpty { words[0] }, Trigger.BecameParked(),
                    actions = listOf(
                        ActionSpec(
                            ScreenEditorActionExecutor.OPEN_APP,
                            mapOf("package" to words[1], "mode" to "system_split")
                        )
                    ),
                )
                r.engine.propose(rule)
                r.engine.approve(rule.id, r.engine.preview(rule.id)!!.fingerprint)
            }

            "reading" -> r.reading(
                SignalId(words[0]),
                SignalValue.Numeric(
                    words[1].toDouble(),
                    SignalUnit.entries.firstOrNull { it.symbol == words.getOrNull(2) })
            )

            "focus" -> r.paneRuntime.focus(PaneId(line.rest))
            "unsearchable" -> Unit
            else -> throw BenchFormatException("line ${line.number}: unknown setup '${line.verb}'")
        }
    }

    private suspend fun action(s: State, line: BenchLine) {
        val r = s.rig
        val words = line.rest.split(' ').filter { it.isNotBlank() }
        when (line.verb) {
            "stop" -> r.rail.stop()
            "end" -> r.session.end()
            "disconnect" -> r.session.onDisconnect()
            "home" -> r.rail.home()
            "drive" -> {
                s.drive = line.rest
                applyDrive(s)
            }

            "revoke" -> r.permissions.revoke(
                words[0],
                if (words.getOrNull(1) == "share") Grant.SHARE_SCREEN else Grant.CONTROL
            )

            "uninstall" -> r.apps.uninstall(line.rest)
            "tap" -> when (words[0]) {
                "result" -> {
                    val set = r.session.selection.activeSet ?: throw IllegalStateException("no result list to tap")
                    r.session.tapResult(set.resultId, set.items[words[1].toInt() - 1].id)
                }

                else -> r.session.tapPane(PaneId(words[1]))
            }

            "replay" -> replay(s, line.rest)
            else -> throw BenchFormatException("line ${line.number}: unknown action '${line.verb}'")
        }
    }

    private suspend fun replay(s: State, name: String) {
        val r = s.rig
        val timeline = timelines[name] ?: throw BenchFormatException("unknown timeline $name")
        lateinit var replay: ReplaySession
        val clock = Clock { replay.clock.nowMs() }
        val store by lazy { InMemoryScreenStore(r.editor.live.copy(revision = 1), clock).also { s.replayStore = it } }
        val host by lazy {
            val editor = ScreenEditor(
                store,
                r.tiles,
                clock,
                { DisplayProfiles.WIDE_CAR },
                VehicleBridge.parkGate { replay.monitor },
                // The benchmark's own "every content can be shown"; the editor's default refuses apps.
                CapabilityCheck { CapabilityVerdict.Supported })
            DashboardHost(
                editor,
                r.tiles,
                { DisplayProfiles.WIDE_CAR },
                outcomes = SimulatedPaneHost({ r.apps.installed().map { it.packageName }.toSet() })
            )
        }
        replay =
            ReplaySession(timeline, r.signals, rules = r.engine.rules(), executor = ScreenEditorActionExecutor { host })
        r.engine = replay.engine
        replay.runToEnd()
        s.replay = replay
    }

    // ------------------------------------------------------------------ expectations

    private fun check(s: State, expectation: String): String? {
        val r = s.rig
        val w = expectation.split(' ').filter { it.isNotBlank() }
        val last = s.outcomes.lastOrNull()
        val executions = s.outcomes.flatMap { it.executions }
        fun exec(tool: String) = executions.lastOrNull { it.tool == tool }
        fun fail(found: Any?) = "expected $expectation, found $found"
        val panes = r.editor.live.layout.panes
        fun paneOf(desc: String) = panes.firstOrNull { DashboardHost.descriptor(it.content) == desc }
        return when (w[0]) {
            "status" -> if (last?.status?.name?.lowercase() == w[1]) null else fail(last?.status)
            "tool" -> if (exec(w[1])?.result?.status?.name?.lowercase() == w[2]) null
            else fail(exec(w[1])?.result?.let { "${it.status}: ${it.message}" })

            "blocked" -> if (exec(w[1])?.blockedAt?.name?.lowercase() == w[2]) null else fail(exec(w[1])?.blockedAt)

            "not-called" -> if (exec(w[1]) == null) null else fail("a ${w[1]} call")
            "pane" -> if (paneOf(w[1]) != null) null else fail(panes.map { DashboardHost.descriptor(it.content) })
            "no-pane" -> if (paneOf(w[1]) == null) null else fail("a ${w[1]} pane")
            "panes" -> if (panes.size == w[1].toInt()) null else fail(panes.size)
            "beside" -> {
                val a = paneOf(w[1])?.id
                val b = paneOf(w[2])?.id
                if (a != null && b != null && adjacent(
                        r.editor.live.layout.arrangementFor(r.profile.shape),
                        a,
                        b
                    )
                ) null
                else fail(r.editor.live.layout.arrangementFor(r.profile.shape))
            }

            "order" -> {
                val root = r.editor.live.layout.arrangementFor(r.profile.shape)
                val order = (root as? LayoutNode.Split)?.children?.map { c ->
                    (c as? LayoutNode.Leaf)?.let { leaf ->
                        panes.firstOrNull { it.id == leaf.pane }?.let { DashboardHost.descriptor(it.content) }
                    } ?: "split"
                }
                if (order == w.drop(1)) null else fail(order)
            }

            "weight" -> {
                val id = paneOf(w[1])?.id
                val weight = r.dashboard.view().panes.firstOrNull { it.id == id }?.weight
                if (weight != null && Math.abs(weight - w[2].toDouble()) < 1e-9) null else fail(weight)
            }

            "named" -> if (r.editor.namedScreens.any { it == w[1] }) null else fail(r.editor.namedScreens)
            "active-screen" -> if (r.editor.live.activeScreen == w[1]) null else fail(r.editor.live.activeScreen)
            "fullscreen" -> {
                val fs = r.editor.live.fullscreen?.let { id -> panes.first { it.id == id }.content }
                    ?.let { DashboardHost.descriptor(it) } ?: "none"
                if (fs == w[1]) null else fail(fs)
            }

            "revision" -> {
                val changed = r.editor.live.revision != s.startRevision
                if ((w[1] == "changed") == changed) null else fail(if (changed) "changed" else "unchanged")
            }

            "items" -> {
                val ids = exec(w[1])?.result?.items?.map { it.id }
                if (ids == w[2].split(',')) null else fail(ids)
            }

            "item-count" -> if (exec(w[1])?.result?.items?.size == w[2].toInt()) null else fail(exec(w[1])?.result?.items?.size)

            "selected" -> {
                val sel = r.session.selection.selected
                val id = (sel as? dev.quantumbagel.autobahn.assistant.select.Selection.Item)?.itemId
                    ?: (sel as? dev.quantumbagel.autobahn.assistant.select.Selection.Pane)?.pane?.value
                if (id == w[1]) null else fail(id)
            }

            "playback" -> if (r.media.playback(w[1]).status.name.lowercase() == w[2]) null else fail(r.media.playback(w[1]))

            "transport" -> if (r.media.controlCalls.size == w[1].toInt()) null else fail(r.media.controlCalls)
            "confirmations" -> if (r.confirmations.asked.size == w[1].toInt()) null else fail(r.confirmations.asked.map { it.kind })
            "navigation" -> if (r.navigation.requests.size == w[1].toInt()) null else fail(r.navigation.requests.size)
            "rules" -> if (r.engine.rules().size == w[1].toInt()) null else fail(r.engine.rules().map { it.id })
            "rule-state" -> {
                val rule = r.engine.rules().firstOrNull { it.id == w[1] }
                val state = when {
                    rule == null -> "absent"
                    !rule.isApproved -> "unapproved"
                    rule.paused -> "paused"
                    else -> "approved"
                }
                if (state == w[2]) null else fail(state)
            }

            "executions" -> {
                val n = s.replay?.outcomes?.filterIsInstance<RunOutcome.Finished>()
                    ?.count { it.record.status.carriedOut }
                if (n == w[1].toInt()) null else fail(n)
            }

            "edits" -> if ((s.replayStore?.commits ?: 0) == w[1].toInt()) null else fail(s.replayStore?.commits)
            "app-screen" -> if (r.control.ui(w[1])?.screen == w[2]) null else fail(r.control.ui(w[1])?.screen)
            "app-acts" -> if (r.control.acts.size == w[1].toInt()) null else fail(r.control.acts.map { it.second })
            "fact" -> {
                val v = exec(w[1])?.result?.facts?.get(w[2])
                val text = (v as? JsonPrimitive)?.content ?: v?.toString()
                if (text == w.drop(3).joinToString(" ")) null else fail(text)
            }

            "config" -> {
                val c = paneOf(w[1])?.content as? PaneContent.Tile
                if (c?.config?.get(w[2]) == w[3]) null else fail(c?.config)
            }

            "mode" -> {
                val mode = (paneOf(w[1])?.content as? PaneContent.App)?.mode?.name?.lowercase()
                if (mode == w[2]) null else fail(mode)
            }

            "mic-closed" -> if (!r.audio.captureOpen) null else fail("capture open")
            "memory" -> if (r.memory.view().size == w[1].toInt()) null else fail(r.memory.view().map { it.key })
            "homes" -> if (r.navigator.homes == w[1].toInt()) null else fail(r.navigator.homes)
            "verified" -> if (exec(w[1])?.result?.verified?.toString() == w[2]) null else fail(exec(w[1])?.result?.verified)

            else -> "unknown expectation '${w[0]}'"
        }
    }

    private fun adjacent(node: LayoutNode, a: PaneId, b: PaneId): Boolean = node is LayoutNode.Split && (
            node.children.zipWithNext().any { (x, y) ->
                val pair = setOf((x as? LayoutNode.Leaf)?.pane, (y as? LayoutNode.Leaf)?.pane)
                pair == setOf(a, b)
            } || node.children.any { adjacent(it, a, b) })

    private companion object {
        val MODEL_VERBS = setOf("model", "model+")
    }
}
