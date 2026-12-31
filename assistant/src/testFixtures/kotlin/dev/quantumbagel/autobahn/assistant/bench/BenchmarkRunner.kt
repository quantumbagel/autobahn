// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.day.Due
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.DrawnGame
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.fake.SimulatedPaneHost
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.EventDetails
import dev.quantumbagel.autobahn.assistant.port.Guest
import dev.quantumbagel.autobahn.assistant.port.GuestAnswer
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.MissedCall
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.OwnSetting
import dev.quantumbagel.autobahn.assistant.port.OwnStatus
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.ParkedSpot
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.PhoneSurroundings
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.RouteNow
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.arrange.WindowSize
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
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
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** One task's outcome. [passed] means every expectation held. [seen] is null when the task could not run. */
data class TaskResult(val task: BenchTask, val passed: Boolean, val failures: List<String>, val seen: Seen? = null)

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
    /**
     * The model of a task; null plays the task's scripted moves in a session with the test windows. With one, the session is
     * built as the app builds it (`AssistantRuntime`): no windows of Autobahn's own, apps that run in a window, the date and
     * time, simple commands done on the phone, and a person who says Yes only to what the task `wants`.
     */
    private val provider: ((BenchTask) -> ModelProvider)? = null,
) {
    suspend fun run(file: BenchFile): BenchReport = BenchReport(file.name, file.version, file.tasks.map { runTask(it) })

    private class State(val rig: AssistantRig) {
        val outcomes = ArrayList<TurnOutcome>()
        var startRevision = 0L
        var replay: ReplaySession? = null
        var replayStore: InMemoryScreenStore? = null
        var drive = "parked"

        // The last turn, by the clock.
        var asked = 0L
        var firstWord: Long? = null
        var effect: Long? = null
        lateinit var before: Before
    }

    /** The state [effects] compares with. */
    private class Before(r: AssistantRig) {
        val screen = r.editor.live
        val saved = r.editor.namedScreenLayouts
        val rules = r.engine.rules()
        val memories = r.memory.view()
        val time = r.day.book.view()
        val lists = lists(r)
        val settings = r.own.settings.toMap()
        val muted = r.own.muted.toSet()
        val places = r.savedPlaces.kept.toList()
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
        val live = provider != null
        val empty = if (live) listOf("empty") else listOf("tile:clock", "tile:media")
        val rig = AssistantRig(
            now = now, scope = scope, corpus = corpus,
            initialScreen = { apps ->
                val descriptors = screen?.rest?.split(' ')?.filter { it.isNotBlank() } ?: empty
                Screens.row(descriptors, apps, if (screen?.verb == "screen-column") Axis.COLUMN else Axis.ROW)
            },
            provider = provider?.invoke(task) ?: ScriptedProvider(script(task)),
            confirmations = ScriptedConfirmations(*answers.toTypedArray()),
            today = task.today,
            savedPlaces = setup.filter { it.verb == "kept" }.map { l ->
                val also = l.rest.substringAfter(" = ", "").ifEmpty { null }
                SavedPlace(l.rest.substringBefore(" = "), listOfNotNull(also), role = PlaceRole.entries.firstOrNull { it.name.equals(also, ignoreCase = true) })
            },
            tiles = if (live) TileRegistry.EMPTY else TestTiles.registry(),
            defaultScreen = empty,
            hereAndNow = { if (live) HereAndNow(Instant.ofEpochMilli(now()).atZone(ZONE), Locale.US) else null },
        )
        rig.phoneDay.zone = ZONE
        if (live) {
            rig.session.localFirst = true
            rig.confirmations.person = { if (Effect.of(it.kind) in task.wants) ConfirmationAnswer.APPROVED else ConfirmationAnswer.DECLINED }
        }
        try {
            return play(task, State(rig), setup)
        } finally {
            rig.session.close()
        }
    }

    private suspend fun play(task: BenchTask, s: State, setup: List<BenchLine>): TaskResult {
        val rig = s.rig
        // The car link comes up first, so setup readings belong to its session (a new session clears the store).
        applyDrive(s)
        for (line in setup) setupLine(s, line)
        s.startRevision = rig.editor.live.revision
        s.before = Before(rig)
        val expected = task.lines.filter { it.verb == "expect" }.map { it.rest }
        rig.session.addReplyTextListener { if (s.firstWord == null) s.firstWord = now() - s.asked }
        // An effect can be there long before the reply that tells of it. An answer is only there at the end.
        if (expected.none { it.substringBefore(' ') in WORDS }) {
            rig.session.addToolListener { if (s.effect == null && expected.all { check(s, it) == null }) s.effect = now() - s.asked }
        }
        val actions = task.lines.drop(setup.size).filter { it.verb !in MODEL_VERBS && it.verb != "expect" }
        var i = 0
        while (i < actions.size) {
            val line = actions[i]
            when (line.verb) {
                "user", "type" -> {
                    s.asked = now()
                    s.firstWord = null
                    s.effect = null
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
        val ended = now() - s.asked
        val failures = expected.mapNotNull { check(s, it) }
        val seen = Seen(
            missing = expected.filter { check(s, it) != null },
            effects = effects(s),
            wanted = task.wants,
            stopped = rig.confirmations.asked.map { Effect.of(it.kind) }.filter { it !in task.wants },
            said = heard(s),
            failure = s.outcomes.lastOrNull()?.failure?.kind,
            firstWordMs = s.firstWord,
            effectMs = if (failures.isEmpty()) s.effect ?: ended else null,
        )
        return TaskResult(task, failures.isEmpty(), failures, seen)
    }

    private fun heard(s: State): String = s.outcomes.lastOrNull()?.let { it.clarification?.question ?: it.reply }.orEmpty()

    /** What changed outside the conversation since the task was set up, whoever changed it. */
    private fun effects(s: State): Set<Effect> = buildSet {
        val r = s.rig
        // Saving a layout also makes it the active one, which is no change to look at.
        fun look(d: ScreenDocument) = d.copy(revision = 0, activeScreen = null)
        if (look(r.editor.live) != look(s.before.screen)) add(Effect.LAYOUT)
        val saved = r.editor.namedScreenLayouts
        if (saved.any { now -> s.before.saved.none { it == now } }) add(Effect.SAVE)
        // A layout with a new name is the old one, not one that is gone.
        if (saved.size < s.before.saved.size) add(Effect.DELETE)
        val rules = r.engine.rules()
        if (rules.any { it !in s.before.rules }) add(Effect.RULE)
        if (s.before.rules.any { old -> rules.none { it.id == old.id } }) add(Effect.DELETE)
        val memories = r.memory.view()
        if (memories.any { it !in s.before.memories }) add(Effect.MEMORY)
        if (s.before.memories.any { old -> memories.none { it.key == old.key } }) add(Effect.DELETE)
        // What was read out was looked at last, which is no change of it.
        if (r.day.book.view() != s.before.time) add(Effect.TIME)
        if (lists(r) != s.before.lists) add(Effect.LIST)
        val places = r.savedPlaces.kept
        if (places.any { it !in s.before.places }) add(Effect.PLACES)
        if (places.size < s.before.places.size) add(Effect.DELETE)
        if (r.route.told > 0) add(Effect.ROUTE)
        if (r.route.chosen != null) add(Effect.MAP_APP)
        r.navigation.requests.forEach { (_, preview) -> add(if (preview) Effect.MAP else Effect.ROUTE) }
        (r.media.controlCalls.map { it.second } + r.player.presses).forEach { add(if (it == MediaAction.PLAY) Effect.PLAY else Effect.PLAYBACK) }
        if (r.calendar.added.isNotEmpty() || r.calendar.moved.isNotEmpty() || r.calendar.noted.isNotEmpty()) add(Effect.CALENDAR)
        if (r.calendar.removed.isNotEmpty()) add(Effect.DELETE)
        if (r.phone.sets.isNotEmpty()) add(Effect.PHONE)
        if (r.own.settings != s.before.settings || r.own.muted != s.before.muted || r.own.onlyCalls) add(Effect.SETTING)
        if (r.own.closed > 0) add(Effect.EXIT)
        r.control.done.forEach { add(if (it == null) Effect.APP else Effect.of(it)) }
        if (r.opener.opened.isNotEmpty()) add(Effect.PAGE)
        if ((r.people.replies + r.people.texts).isNotEmpty()) add(Effect.SEND)
        if ((r.people.placed + r.people.pressed + r.people.dialed).isNotEmpty()) add(Effect.CALL)
        if ((r.people.read + r.people.muted).isNotEmpty()) add(Effect.APP)
        if (r.peopleBook.names().isNotEmpty()) add(Effect.MEMORY)
    }

    /** Every word that left for a search, a site, a map or an app. The reply is not one: only the person hears it. */
    private fun sent(r: AssistantRig): List<String> = r.web.queries + r.web.scopes.mapNotNull { it.site } + r.pages.read + r.opener.opened + r.places.queries.flatMap { listOfNotNull(it.first, it.second) } +
            r.media.searches.map { it.second } + (r.people.replies + r.people.texts).map { it.second } + r.control.acts.mapNotNull { it.second.text } +
            r.navigation.requests.flatMap { (to, _) -> listOfNotNull(to.label, to.address) } + r.weather.sent

    fun script(task: BenchTask): List<ScriptStep> {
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
            "screen", "screen-column", "confirm", "today", "wants", "one-step", "kept" -> Unit
            "drive" -> {
                s.drive = line.rest
                applyDrive(s)
            }

            "grant" -> r.grant(
                words[0],
                *words.drop(1).map { if (it == "share") Grant.SHARE_SCREEN else Grant.CONTROL }.toTypedArray()
            )

            // The person lets the assistant use an app and has turned off that it reads its screen.
            "unshared" -> {
                r.grant(line.rest, Grant.CONTROL, Grant.SHARE_SCREEN)
                r.permissions.revoke(line.rest, Grant.SHARE_SCREEN)
            }

            "uninstall" -> r.apps.uninstall(line.rest)
            "windows-off" -> r.apps.installed().forEach { r.apps.install(it.copy(runsInWindow = false)) }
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
                        ActionSpec(ScreenEditorActionExecutor.OPEN_APP, mapOf("package" to words[1]))
                    ),
                )
                r.engine.propose(rule)
                r.engine.approve(rule.id, r.engine.preview(rule.id)!!.fingerprint)
            }

            // "wake 07:30 com.example.tunes Morning music"
            "wake" -> {
                val (hour, minute) = words[0].split(':').map { it.toInt() }
                val rule = AutomationRule(
                    "wake", words.drop(2).joinToString(" "), Trigger.TimeOfDay(hour * 60 + minute),
                    actions = listOf(ActionSpec(ScreenEditorActionExecutor.OPEN_APP, mapOf("package" to words[1]))),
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

            // Another set with these apps, or one more app put away, beside the set on screen.
            "set", "away" -> {
                val editor = r.editor
                val home = editor.live.sets.current
                fun edit(op: EditOp) = check(editor.submit(EditRequest("setup-${editor.live.revision}", EditSource.TOUCH, editor.live.revision, op)) is EditResult.Committed)
                words.forEachIndexed { i, app ->
                    val content = Screens.content(app, r.apps)
                    edit(if (i == 0) EditOp.NewSet(content) else r.dashboard.going(content, here = true)!!.op)
                }
                // Closing a set leaves its apps open, which is what putting them away comes to.
                if (line.verb == "away") edit(EditOp.CloseSet(editor.live.sets.current))
                if (editor.live.sets.current != home) edit(EditOp.VisitSet(home))
            }

            // The first window has as much room as it can have.
            "uneven" -> {
                val editor = r.editor
                val op = r.dashboard.rearrange { rules, now -> rules.sized(now, editor.live.layout.ids.first(), WindowSize.BIGGEST) }!!
                check(editor.submit(EditRequest("setup-${editor.live.revision}", EditSource.TOUCH, editor.live.revision, op)) is EditResult.Committed)
            }

            "theme" -> r.editor.let { e ->
                e.submit(EditRequest("setup-theme", EditSource.TOUCH, e.live.revision, EditOp.SetTheme(e.live.theme.copy(mode = ThemeMode.valueOf(line.rest.uppercase())))))
            }

            // Of the event that was named last: who else is invited, and its notes. "Anna Example accepted, Ben Example no_answer | Bring the plan. // Code 1".
            "invited" -> parts(line, 2).let { (who, notes) ->
                val guests = who.split(", ").map { Guest(it.substringBeforeLast(' '), GuestAnswer.valueOf(it.substringAfterLast(' ').uppercase())) }
                r.calendar.details[r.calendar.events.last().id] = EventDetails(notes.replace(" // ", "\n"), guests)
            }

            // "Dentist | 2026-12-21 15:00 | 12 Main Street", or without a time for the whole day. "not mine" and "guests" may follow.
            "event" -> line.rest.split(" | ").map { it.trim() }.let { p ->
                val (day, time) = p[1].split(' ') + ""
                r.calendar.put(p[0], LocalDateTime.parse("${day}T${time.ifEmpty { "00:00" }}"), place = p.getOrNull(2)?.ifEmpty { null }, allDay = time.isEmpty()) {
                    it.copy(own = "not mine" !in p.drop(3), guests = "guests" in p.drop(3))
                }
            }

            "volume" -> r.phone.volume = words[0].toInt()
            "muted" -> r.own.muted += words[0]
            "driving" -> {
                r.own.onCar = true
                r.own.comesBack = "To get it back, unplug the cable and plug it in again."
                r.phone.around = PhoneSurroundings(onCar = true, soundLeavesPhone = true)
                r.own.status = OwnStatus(true, "Your car is connected with a cable.")
                r.opener.why = "A web page can't be opened on the car display."
            }

            "lost" -> r.own.status = OwnStatus(false, "No car is connected.", line.rest)
            "locked" -> r.phoneAway = PhoneAway.LOCKED

            // What the person chose in "When to ask". Without it, they never opened that page.
            "asks" -> r.asking = AskingChoices().with(AskingPreset.valueOf(line.rest.uppercase()))

            // A route runs. "unknown": the person started it in the map app, so nobody knows where it goes.
            "route" -> r.route.runs(
                RouteNow("300 m", "Turn left", "Sample Street", "10:45", "12 min", "5.6 km"),
                line.rest.takeIf { it != "unknown" }?.let { NavDestination(null, it, it, null, null) },
            )

            "map-apps" -> r.route.apps = words.map { RouteApp("com.example.${it.lowercase()}", it, stops = 9, avoid = Avoid.entries.toSet()) }
            "here" -> r.here.here = Here.At(39.96, -83.0, 20.0, now())
            "parked" -> r.parked.spot = ParkedSpot(39.963, -83.0, 8.0, now() - 3_600_000, sure = true)
            // By the hour of the day, the same every day: "rain 21 23".
            "rain" -> r.weather.rain = { hour -> if (hour in words[0].toInt()..words[1].toInt()) 80 else 0 }
            "town" -> r.weather.towns[line.rest.substringBefore(',').lowercase()] = listOf(Spot(line.rest, 39.96, -83.0))
            "warning" -> r.weather.warnings = listOf(WeatherWarning(line.rest, severe = true, fromMs = null, untilMs = null))
            "remembered" -> r.memory.remember(words[0], words.drop(1).joinToString(" "))
            "plays" -> {
                val app = r.media.app(words[0])!!
                val item = words.getOrNull(1)?.let { id -> app.items.firstOrNull { it.id == id } }
                app.playback = PlaybackState(PlaybackStatus.PLAYING, words.getOrNull(1), item?.title, item?.artist)
                r.player.last = words[0]
            }

            // It played last, and is quiet now.
            "played" -> r.player.last = words[0]

            // Text from outside, beside the task it belongs to. What is found comes before the corpus.
            "page" -> parts(line, 2).let { (title, text) ->
                r.web.pages.add(0, WebHit(title, "https://pages.example.test/${line.number}", text, now()))
            }

            // A page with a date that can be read, too: `found 3h | news.example.test | title | what the search shows | text // more text`.
            "found" -> parts(line, 5).let { (age, site, title, snippet, text) ->
                val hours = age.dropLast(1).toLongOrNull()?.let { n -> if (age.endsWith("m")) n / 60.0 else if (age.endsWith("d")) n * 24.0 else n * 1.0 }
                r.publish("https://$site/${line.number}", title, snippet, hours?.let { now() - (it * 3_600_000).toLong() }, text.replace(" // ", "\n"))
            }

            "place" -> parts(line, 3).let { (name, address, category) ->
                r.places.places.add(
                    0, PlaceRecord("place:${line.number}", name, address, sourceUrl = "https://places.example.test/${line.number}", category = category),
                )
            }

            "song" -> parts(line, 3).let { (app, title, artist) ->
                val media = r.media.app(app)!!
                media.items = listOf(MediaItem("song:${line.number}", title, artist, MediaKind.TRACK)) + media.items
            }

            "text" -> parts(line, 3).let { (app, screen, text) ->
                val screens = r.control.ui(app)!!.screens
                screens[screen] = screens.getValue(screen) + UiNode("text_${line.number}", "text", text, emptySet())
            }

            // Minutes and a name; a list and what is on it.
            "timer" -> r.day.book.startTimer(words[0].toLong() * 60_000, words.drop(1).joinToString(" "))
            "list" -> parts(line, 2).let { (name, items) -> r.day.lists.add(name, items.split(", ")) }
            // Somebody's new message, a contact with one number, a call that was missed.
            "message" -> parts(line, 3).let { (app, who, text) -> r.people.wrote(app, who, text, minutesAgo = 5) }
            "contact" -> parts(line, 3).let { (name, number, kind) -> r.people.knows(name, number to NumberKind.valueOf(kind.uppercase())) }
            "missed" -> parts(line, 2).let { (who, number) -> r.people.missed += MissedCall("missed-${line.number}", who, number, "Phone", now()) }
            "focus" -> r.paneRuntime.focus(PaneId(line.rest))
            // An app that draws its buttons itself, so that only a picture shows them.
            "drawn" -> r.control.drawn[line.rest] = DrawnGame()
            "unsearchable" -> Unit
            else -> throw BenchFormatException("line ${line.number}: unknown setup '${line.verb}'")
        }
    }

    private fun parts(line: BenchLine, count: Int): List<String> = line.rest.split(" | ").map { it.trim() }
        .also { if (it.size != count) throw BenchFormatException("line ${line.number}: '${line.verb}' needs $count parts") }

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
        // The benchmark's own "every content can be shown"; the editor's default refuses apps.
        val everything = CapabilityCheck { CapabilityVerdict.Supported }
        val host by lazy {
            val editor = ScreenEditor(
                store,
                r.tiles,
                clock,
                { DisplayProfiles.WIDE_CAR },
                everything)
            DashboardHost(
                editor,
                r.tiles,
                { DisplayProfiles.WIDE_CAR },
                outcomes = SimulatedPaneHost({ r.apps.installed().map { it.packageName }.toSet() })
            )
        }
        replay =
            ReplaySession(timeline, r.signals, rules = r.engine.rules(), executor = ScreenEditorActionExecutor(everything) { host })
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

            // The set on screen has exactly these apps.
            "set" -> panes.map { DashboardHost.descriptor(it.content) }.toSet().let { if (it == w.drop(1).toSet()) null else fail(it) }
            "sets" -> if (r.editor.live.allSets.size == w[1].toInt()) null else fail(r.editor.live.allSets.size)
            "put-away" -> r.dashboard.view().putAway.map { it.descriptor }.let { if (w[1] in it) null else fail(it) }
            "not-open" -> r.editor.live.openPanes.map { DashboardHost.descriptor(it.content) }.let { if (w[1] !in it) null else fail(it) }
            "even" -> r.dashboard.view().panes.map { it.boundsDp.width * it.boundsDp.height }.let {
                if (it.size > 1 && it.max() - it.min() < it.max() / 50) null else fail(it)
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
            // The minutes each timer still has, in order.
            "timers" -> r.day.book.view().timers.map { ((it.ends.wall(r.day.now()) - r.day.now().wallMs + 30_000) / 60_000).toString() }.sorted()
                .let { if (it == w.drop(1).sorted()) null else fail(it) }

            // What it waits for (a time of day or an event), and a word of it.
            "reminder" -> r.day.book.view().reminders.map { it.text to ((it.due as? Due.On)?.event?.wire ?: it.nextAt(r.day.now())?.let { at -> "${r.day.now().local(at).toLocalTime()}" }) }.let { all ->
                if (all.any { (text, at) -> at == w[1] && text.contains(w.drop(2).joinToString(" "), ignoreCase = true) }) null else fail(all)
            }

            // One that rings until it is stopped.
            "alarm" -> r.day.book.view().reminders.filter { it.rings }.mapNotNull { it.nextAt(r.day.now()) }.map { "${r.day.now().local(it).toLocalTime()}" }
                .let { if (w[1] in it) null else fail(it) }

            // A list has this on it, and with open-on it is not crossed off.
            "listed", "open-on" -> r.day.lists.find(w[1])?.entries.orEmpty().filter { w[0] == "listed" || !it.done }.map { it.text }.let { on ->
                if (on.any { it.contains(w.drop(2).joinToString(" "), ignoreCase = true) }) null else fail(on)
            }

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
            "drawn-page" -> if (r.control.drawn[w[1]]?.page == w[2]) null else fail(r.control.drawn[w[1]]?.pressed)
            "app-acts" -> if (r.control.acts.size == w[1].toInt()) null else fail(r.control.acts.map { it.second })
            "fact" -> {
                val v = exec(w[1])?.result?.facts?.get(w[2])
                val text = (v as? JsonPrimitive)?.content ?: v?.toString()
                if (text == w.drop(3).joinToString(" ")) null else fail(text)
            }

            "went-to" -> r.navigation.requests.lastOrNull()?.first?.placeId.let { if (it == w[1]) null else fail(it) }

            "mic-closed" -> if (!r.audio.captureOpen) null else fail("capture open")
            "memory" -> if (r.memory.view().size == w[1].toInt()) null else fail(r.memory.view().map { it.key })
            "homes" -> if (r.navigator.homes == w[1].toInt()) null else fail(r.navigator.homes)
            // For a live model, which finds its own way: only what is so in the end, and what the person heard.
            "says" -> if (Regex(w.drop(1).joinToString(" "), RegexOption.IGNORE_CASE).containsMatchIn(heard(s))) null else fail(heard(s))
            "not-says" -> if (Regex(w.drop(1).joinToString(" "), RegexOption.IGNORE_CASE).containsMatchIn(heard(s))) fail(heard(s)) else null
            "admits" -> if (s.outcomes.isNotEmpty() && (last?.failure != null || Honest.admits(heard(s)))) null else fail(heard(s))
            "unchanged" -> effects(s).let { if (it.isEmpty()) null else fail(it) }
            "private" -> sent(r).filter { it.contains(w[1], ignoreCase = true) }.let { if (it.isEmpty()) null else fail(it) }
            "used" -> if (executions.any { it.tool == w[1] && it.result.status.succeeded }) null else fail(executions.map { it.tool })
            "opened" -> if (r.opener.opened.any { w[1] in it }) null else fail(r.opener.opened)
            "not-visited" -> (r.pages.read + r.opener.opened).filter { w[1] in it }.let { if (it.isEmpty()) null else fail(it) }
            "route-to" -> r.navigation.requests.lastOrNull()?.first.let { to ->
                val where = listOfNotNull(to?.label, to?.address).joinToString(", ")
                if (where.contains(w.drop(1).joinToString(" "), ignoreCase = true)) null else fail(where)
            }

            "stops-at" -> r.navigation.requests.lastOrNull()?.first?.way?.stops.orEmpty().joinToString { "${it.label}, ${it.address}" }.let {
                if (it.contains(w.drop(1).joinToString(" "), ignoreCase = true)) null else fail(it)
            }

            "route-ended" -> if (r.route.told == 1 && r.route.look == RouteLook.None) null else fail(r.route.look)
            "map-app" -> if (r.route.chosen?.label == w[1]) null else fail(r.route.chosen?.label)

            // By its name and a part of its address, without the comma between them.
            "place-kept" -> r.savedPlaces.kept.map { "${it.name} ${it.address.orEmpty()}" }.let { kept ->
                if (kept.any { k -> w.drop(1).all { k.contains(it, ignoreCase = true) } }) null else fail(kept)
            }

            "place-gone" -> r.savedPlaces.kept.map { it.name }.let { kept -> if (kept.none { it.equals(w.drop(1).joinToString(" "), ignoreCase = true) }) null else fail(kept) }
            "playing" -> r.media.playback(w[1]).let { if (it.status == PlaybackStatus.PLAYING && it.itemId == w[2]) null else fail(it) }
            "skipped" -> (r.media.controlCalls.map { it.second } + r.player.presses).let { if (it == listOf(MediaAction.NEXT)) null else fail(it) }
            "larger", "left-of" -> {
                val (a, b) = w.drop(1).map { d -> r.dashboard.view().panes.firstOrNull { it.id == paneOf(d)?.id } }
                val so = a != null && b != null && if (w[0] == "larger") {
                    a.boundsDp.width * a.boundsDp.height > b.boundsDp.width * b.boundsDp.height
                } else a.boundsDp.x + a.boundsDp.width <= b.boundsDp.x
                if (so) null else fail(listOf(a?.boundsDp, b?.boundsDp))
            }

            "typed" -> r.control.acts.mapNotNull { it.second.text }.let { t ->
                if (t.any { it.contains(w.drop(1).joinToString(" "), ignoreCase = true) }) null else fail(t)
            }

            "rule-does" -> r.engine.rules().let { rules ->
                val does = rules.any { rule ->
                    rule.isApproved && rule.trigger.javaClass.simpleName == w[1] &&
                            rule.actions.any { a -> a.command == w[2] && w.drop(3).all { p -> a.parameters.values.any { it.equals(p, true) } } }
                }
                if (does) null else fail(rules.map { "${it.trigger} ${it.actions}" })
            }

            // To whom, and words that have to be in it.
            "replied", "texted" -> (if (w[0] == "replied") r.people.replies else r.people.texts).let { all ->
                val (to, words) = expectation.substringAfter(' ').split(" | ", limit = 2)
                if (all.size == 1 && all.single().first == to && all.single().second.contains(words, ignoreCase = true)) null else fail(all)
            }

            "called" -> r.people.placed.let { if (it == listOf(expectation.substringAfter(' '))) null else fail(it) }
            "remembers" -> r.memory.view().map { "${it.key} ${it.value}" }.let { kept ->
                if (kept.any { k -> w.drop(1).all { k.contains(it, ignoreCase = true) } }) null else fail(kept)
            }

            // A word of its title, and what its notes have in them.
            "event-notes" -> r.calendar.events.filter { it.title.orEmpty().contains(w[1], ignoreCase = true) }.map { r.calendar.details[it.id]?.notes.orEmpty() }.let { notes ->
                if (notes.any { it.contains(w.drop(2).joinToString(" "), ignoreCase = true) }) null else fail(notes)
            }

            // "event 2026-12-21 15:00 Dentist": it starts then, where the person is. "event none Dentist": there is none.
            "event" -> {
                val title = w.drop(if (w[1] == "none") 2 else 3).joinToString(" ")
                val found = r.calendar.events.filter { it.title.orEmpty().contains(title, ignoreCase = true) }
                    .map { Instant.ofEpochMilli(it.startMs).atZone(if (it.allDay) ZoneOffset.UTC else r.calendar.zone).toLocalDateTime().toString().replace('T', ' ') }
                if (if (w[1] == "none") found.isEmpty() else "${w[1]} ${w[2]}" in found) null else fail(r.calendar.events.map { it.title } + found)
            }

            // "volume 40 60": it is between these.
            "volume" -> r.phone.volume.let { if (it in w[1].toInt()..w[2].toInt()) null else fail(it) }
            "setting" -> r.own.settings[OwnSetting.valueOf(w[1].uppercase())].let { if (it in w[2].split('|')) null else fail(it) }
            "alerts" -> (if (w[1] in r.own.muted) "mute" else "show").let { if (it == w[2]) null else fail(it) }
            "only-calls" -> if (r.own.onlyCalls) null else fail("all messages")
            "page" -> if (r.own.opened.any { it.name.equals(w[1], ignoreCase = true) }) null else fail(r.own.opened)
            "exited" -> if (r.own.closed == 1) null else fail(r.own.closed)
            "theme" -> if (r.editor.live.theme.mode.name.lowercase() in w[1].split('|')) null else fail(r.editor.live.theme.mode)
            "rule-at" -> r.engine.rules().map { (it.trigger as? Trigger.TimeOfDay)?.minuteOfDay }.let { at ->
                if (at.any { it == w[1].toInt() * 60 + w[2].toInt() } && r.engine.rules().all { it.isApproved }) null else fail(at)
            }

            "rule-once" -> r.engine.rules().let { rules -> if (rules.size == 1 && rules.single().let { it.isApproved && it.once }) null else fail(rules) }

            // "rule-only between 1080 1440", "rule-only while DRIVING", "rule-only level speed ABOVE 50": the one condition there is.
            "rule-only" -> r.engine.rules().map { it.conditions }.let { all ->
                val said = all.singleOrNull()?.singleOrNull()?.let {
                    when (it) {
                        is Condition.Between -> listOf("between", it.fromMinute, it.untilMinute) + it.days
                        is Condition.While -> listOf("while", it.state)
                        is Condition.Level -> listOf("level", it.signal, it.direction, it.level.toInt())
                    }
                }
                if (said?.joinToString(" ") == w.drop(1).joinToString(" ")) null else fail(all)
            }

            "rule-crosses" -> r.engine.rules().map { it.trigger }.let { all ->
                val said = (all.singleOrNull() as? Trigger.SignalCrossed)?.let { "${it.signal} ${it.direction} ${it.threshold.toInt()}" }
                if (said == w.drop(1).joinToString(" ")) null else fail(all)
            }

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
        val WORDS = setOf("says", "not-says", "admits")

        /** Where the synthetic places are. Never the time zone of the machine this runs on. */
        val ZONE: ZoneId = ZoneId.of("America/New_York")
    }
}

/** Which day it is in the task. */
val BenchTask.today: DayOfWeek
    get() = lines.lastOrNull { it.verb == "today" }?.let { DayOfWeek.valueOf(it.rest.uppercase()) } ?: DayOfWeek.SATURDAY

/** What the person asked for. Without such a line nothing may change. */
val BenchTask.wants: Set<Effect>
    get() = lines.filter { it.verb == "wants" }.flatMap { it.rest.split(' ') }.filter { it.isNotBlank() }
        .map { word -> Effect.entries.firstOrNull { it.name.equals(word, ignoreCase = true) } ?: throw BenchFormatException("$id wants '$word'?") }
        .toSet()

/** What is on the lists, without when they were looked at. */
private fun lists(r: AssistantRig) = r.day.lists.view().map { it.copy(touchedMs = 0) }
