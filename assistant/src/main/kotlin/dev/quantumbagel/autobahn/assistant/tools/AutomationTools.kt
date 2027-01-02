// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.saved
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.CarState
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer
import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import dev.quantumbagel.autobahn.vehicle.automation.code
import dev.quantumbagel.autobahn.vehicle.automation.decisionCode
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.signals.PersonUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

/** What the automation tools need from `:vehicle`: the live engine and the signal registry. */
interface AutomationHost {
    val engine: AutomationEngine
    val signals: SignalRegistry

    /** How the person reads speeds, distances and temperatures in a rule. The rule itself keeps the signals' units. */
    val units: Units get() = Units(UnitSystem.METRIC, Locale.ROOT)
}

class SimpleAutomationHost(
    private val engineRef: () -> AutomationEngine,
    override val signals: SignalRegistry,
    private val unitsNow: () -> Units = { Units(UnitSystem.METRIC, Locale.ROOT) },
) : AutomationHost {
    override val units: Units get() = unitsNow()

    override val engine: AutomationEngine get() = engineRef()
}

private sealed interface RuleRef {
    data class Found(val rule: AutomationRule) : RuleRef

    data class Ask(val candidates: List<Candidate>) : RuleRef

    data object Missing : RuleRef
}

private fun findRule(host: AutomationHost, text: String?, ctx: ToolContext): RuleRef {
    val rules = host.engine.rules()
    val t = text?.trim().orEmpty()
    rules.firstOrNull { it.id == t }?.let { return RuleRef.Found(it) }
    val byName = rules.filter { it.name.equals(t, ignoreCase = true) }
    if (byName.size == 1) return RuleRef.Found(byName.single())
    if (ReferenceResolver.normalize(t).removeSuffix(" automation") in setOf("that", "that one", "it", "this", "this one", "automation")) {
        val s = ctx.selection.selected as? Selection.Item
        val item = s?.let { ctx.selection.set(it.resultId)?.item(it.itemId) }
        if (item?.kind == "automation") rules.firstOrNull { it.id == item.id }?.let { return RuleRef.Found(it) }
        // With only one there is nothing else to point at.
        rules.singleOrNull()?.let { return RuleRef.Found(it) }
    }
    val partial = rules.filter { it.name.contains(t, ignoreCase = true) }
    return when {
        partial.size == 1 -> RuleRef.Found(partial.single())
        rules.isEmpty() -> RuleRef.Missing
        else -> RuleRef.Ask((partial.ifEmpty { rules }).map { Candidate(it.id, it.name) })
    }
}

private fun Tool.ruleOrAsk(host: AutomationHost, args: ToolArgs, ctx: ToolContext): Pair<AutomationRule?, ToolResult?> =
    when (val r = findRule(host, args.string("rule"), ctx)) {
        is RuleRef.Found -> r.rule to null
        RuleRef.Missing -> null to ctx.result(this, ResultStatus.REJECTED, "There are no automations.")
        is RuleRef.Ask -> null to ctx.result(
            this,
            ResultStatus.NEEDS_CLARIFICATION,
            "Which automation?",
            clarification = r.candidates
        )
    }

private val AUTOMATION_WORDS = PlainWords("The automation is taken care of.", "the automation")

private const val RULE = "The automation's id or name, or 'that one'."

/**
 * Sets up an automation, or changes one. It is on at once, and the result says what it does, in the words of the `:vehicle` preview. If the
 * person is asked, that preview is the question, and nothing is stored before their yes. "Undo that" deletes a new one again, and puts a
 * changed one back as it was.
 */
class AutomationProposeTool(
    private val host: AutomationHost,
    private val apps: AppCatalogPort?,
    /** Readings that no car sends, so they are not offered. */
    private val unreadable: Set<SignalId> = emptySet(),
) : Tool, TakesBack {
    override val name = "automation_propose"
    override val group = ToolGroup.AUTOMATIONS
    override val sayings = Sayings(Topic.AUTOMATIONS, "Open Music whenever I park")
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    // Editing just a time can read back the saved destination, even if the person never named it in this conversation.
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val description =
        "Set up an automation, for example to open an app whenever the person parks, or change one they have. Only when they ask for that. " +
                "The only_ parameters say what must be so as well; all of them count. Then tell them what it does."
    override val params = listOf(
        Param("rule", ParamType.STRING, "Only to change one: its id or name, or 'that one'. Then give just what is different.", required = false),
        Param("name", ParamType.STRING, "A short name. A new one needs it.", required = false),
        Param("trigger", ParamType.STRING, "When it runs. A new one needs it.", required = false, allowed = TRIGGERS),
        Param("time", ParamType.STRING, "For time_of_day, such as 07:30.", required = false),
        Param(
            "signal", ParamType.STRING,
            "For signal_crossed: ${readings(ValueKind.NUMBER)}. For signal_on and signal_off: ${readings(ValueKind.FLAG)}.", required = false,
        ),
        Param("above", ParamType.STRING, "For signal_crossed upwards: $LEVEL", required = false),
        Param("below", ParamType.STRING, "For signal_crossed downwards: the level.", required = false),
        Param("action", ParamType.STRING, "A new rule needs it. On an edit, replace just the first action unless action_at says which.", required = false, allowed = ACTIONS),
        Param("action_at", ParamType.INTEGER, "With action on an edit, which action to replace, counting from 1.", required = false),
        Param("remove_action", ParamType.INTEGER, "Instead of action, remove this numbered action, counting from 1.", required = false),
        Param("app", ParamType.STRING, "For open_app.", required = false, ref = RefKind.APP),
        Param("place", ParamType.STRING, "For navigate: a place the person saved, as they call it.", required = false),
        Param(
            "then", ParamType.STRING,
            "Append actions at the end, up to five in all, in order: such as 'navigate: Work; open_app: Maps; pause_music'. To add to an automation, give rule and then without action.",
            required = false,
        ),
        Param("days", ParamType.STRING, "Only on these days: weekdays, weekends or days such as mon,wed. Default: every_day.", required = false),
        Param("only_from", ParamType.STRING, "Only from this time of day on, such as 18:00 for 'only after six'. none takes the times away.", required = false),
        Param("only_until", ParamType.STRING, "Only until this time of day. Default: midnight.", required = false),
        Param("only_while", ParamType.STRING, "Only while the car is parked, or driving. none takes it away.", required = false, allowed = listOf("parked", "driving", NONE)),
        Param("only_signal", ParamType.STRING, "Only while this reading is above or below a level: one of those for signal_crossed. none takes it away.", required = false),
        Param("only_above", ParamType.STRING, "The level for only_signal.", required = false),
        Param("only_below", ParamType.STRING, "The level for only_signal.", required = false),
        Param("once", ParamType.BOOLEAN, "Only the next time, as in 'when I park next' or 'at five today'. Then it pauses itself.", required = false),
    )
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("rule_id", "state", "fingerprint", "trigger", "conditions", "once")
    override val ownMessages = true

    /** [old]: the rule as it is, where this changes one. */
    private class Draft(val rule: AutomationRule, val preview: RulePreview, val old: AutomationRule?, val removed: List<String>) {
        val onlyRenamed: Boolean get() = old != null && old.fingerprint == rule.fingerprint
        val same: Boolean get() = onlyRenamed && old!!.name == rule.name
    }

    private val drafts = LinkedHashMap<String, Draft?>()

    private fun draft(args: ToolArgs, ctx: ToolContext): Draft? = drafts.getOrPut(ctx.requestId) {
        while (drafts.size > 16) drafts.remove(drafts.keys.first())
        val old = args.string("rule")?.let { (findRule(host, it, ctx) as? RuleRef.Found)?.rule ?: return@getOrPut null }
        val name = args.string("name")?.take(48) ?: old?.name ?: return@getOrPut null
        val trigger = trigger(args, old?.trigger) ?: return@getOrPut null
        val prior = old?.let { RuleDraft.of(it).triggered(trigger) }
        val keepDays = trigger is Trigger.TimeOfDay && "days" !in args.raw
        val whenToRun = if (keepDays) prior?.trigger ?: trigger else trigger
        val rule = AutomationRule(
            id = old?.id ?: uniqueId(name),
            name = name,
            trigger = whenToRun,
            conditions = conditions(args, whenToRun, prior?.conditions.orEmpty()) ?: return@getOrPut null,
            actions = actions(args, old?.actions) ?: return@getOrPut null,
            once = args.bool("once") ?: old?.once ?: false,
        )
        val removed = old?.let { host.units.say(host.engine.preview(it)).removedBy(it, rule) }.orEmpty()
        Draft(rule, host.units.say(host.engine.preview(rule)), old, removed)
    }

    /** What isn't given is as it was in [old], as far as that is the same kind. Null where something is missing or can't be read. */
    private fun trigger(args: ToolArgs, old: Trigger?): Trigger? {
        val kind = args.string("trigger") ?: when (old) {
            is Trigger.TimeOfDay -> "time_of_day"
            is Trigger.SignalCrossed -> "signal_crossed"
            is Trigger.SignalSwitched -> if (old.on) "signal_on" else "signal_off"
            else -> null
        }
        if (misplaced(args, kind) != null) return null
        // The others have nothing more to say in a call.
        kind ?: return old
        val signal = args.string("signal") ?: (old as? Trigger.SignalCrossed)?.signal ?: (old as? Trigger.SignalSwitched)?.signal
        return when (kind) {
            "became_parked" -> Trigger.BecameParked()
            "started_driving" -> Trigger.StartedDriving()
            "car_connected" -> Trigger.CarConnected
            "car_disconnected" -> Trigger.CarDisconnected
            "signal_on" -> Trigger.SignalSwitched(signal ?: return null, on = true)
            "signal_off" -> Trigger.SignalSwitched(signal ?: return null, on = false)
            "time_of_day" -> (old as? Trigger.TimeOfDay).let { was ->
                Trigger.TimeOfDay(
                    if ("time" in args.raw) minuteOfDay(args.string("time")) ?: return null else was?.minuteOfDay ?: return null,
                    if ("days" in args.raw) weekdays(args.string("days")) ?: return null else was?.days.orEmpty(),
                )
            }

            else -> levels(args, signal ?: return null, "above", "below")?.singleOrNull()?.let { Trigger.SignalCrossed(it.signal, it.direction, it.level) }
                // Only the name of the reading, or nothing about the level, is no other level.
                ?: (old as? Trigger.SignalCrossed)?.takeIf { it.signal == signal && "above" !in args.raw && "below" !in args.raw }
        }
    }

    /** What [args] say about the trigger that one of this [kind] has no use for, as a hint: left out, the rule would do more than was asked. */
    private fun misplaced(args: ToolArgs, kind: String?): String? = when {
        kind != "signal_crossed" && listOf("above", "below").any { args.string(it) != null } || kind?.startsWith("signal_") != true && args.string("signal") != null ->
            "signal, above and below are for the signal triggers. For what must be so as well, use only_signal with only_above or only_below."

        kind != "time_of_day" && args.string("time") != null -> "time is for time_of_day. For what must be so as well, use only_from and only_until."
        else -> null
    }

    /** What isn't given is as it was in [old]. Null where something can't be read. */
    private fun conditions(args: ToolArgs, trigger: Trigger, old: List<Condition>): List<Condition>? {
        // One that runs at a time of day has its days there, and no other times.
        val atATime = trigger is Trigger.TimeOfDay
        val spanGiven = listOf("only_from", "only_until").any { it in args.raw } || !atATime && "days" in args.raw
        val was = old.filterIsInstance<Condition.Between>().singleOrNull()
        val span = when {
            spanGiven -> span(args, was, days = !atATime) ?: return null
            atATime -> null
            else -> was
        }
        val state = when (args.string("only_while")) {
            null -> old.filterIsInstance<Condition.While>().firstOrNull()
            "parked" -> Condition.While(CarState.PARKED)
            "driving" -> Condition.While(CarState.DRIVING)
            else -> null
        }
        val kept = old.filterIsInstance<Condition.Level>()
        val signal = args.string("only_signal")
        val levels = when {
            signal == NONE -> emptyList()
            signal == null && "only_above" !in args.raw && "only_below" !in args.raw -> kept
            else -> {
                val about = signal ?: kept.map { it.signal }.distinct().singleOrNull() ?: return null
                kept.filter { it.signal != about } + (levels(args, about, "only_above", "only_below")?.ifEmpty { null } ?: return null)
            }
        }
        val now = listOfNotNull(state, span?.takeUnless { it.allDay && it.days.isEmpty() }) + levels
        return if (now.toSet() == old.toSet()) old else now
    }

    private fun span(args: ToolArgs, old: Condition.Between?, days: Boolean): Condition.Between? {
        val from = args.string("only_from")
        if (from == NONE) return Condition.Between(days = if (days) given(args, old) ?: return null else emptyList())
        val until = when (val said = args.string("only_until")) {
            null -> old?.untilMinute ?: Condition.Between.MIDNIGHT
            NONE, "midnight", "24:00" -> Condition.Between.MIDNIGHT
            else -> minuteOfDay(said)?.let { if (it == 0) Condition.Between.MIDNIGHT else it } ?: return null
        }
        return Condition.Between(
            if (from != null) minuteOfDay(from) ?: return null else old?.fromMinute ?: 0, until,
            if (days) given(args, old) ?: return null else emptyList(),
        )
    }

    private fun given(args: ToolArgs, old: Condition.Between?): List<Int>? = if ("days" in args.raw) weekdays(args.string("days")) else old?.days.orEmpty()

    /** The levels given for [signal], in its own unit. Null where one can't be read, or is in a unit of something else. */
    private fun levels(args: ToolArgs, signal: String, above: String, below: String): List<Condition.Level>? =
        listOf(above to Trigger.Direction.ABOVE, below to Trigger.Direction.BELOW).mapNotNull { (name, direction) ->
            args.string(name)?.let { Condition.Level(signal, direction, level(it, signal) ?: return null) }
        }

    /** "50 mph" in what [signal] is measured in. A bare number is in the person's own units. */
    private fun level(said: String, signal: String): Double? {
        val (number, unit) = LEVEL_SAID.matchEntire(said.trim())?.destructured ?: return null
        val amount = number.replace(',', '.').replace('\u2212', '-').toDoubleOrNull() ?: return null
        val measured = host.signals[signal]?.unit ?: return amount.takeIf { unit.isEmpty() }
        val word = unit.lowercase().trim('.', ' ')
        val own = host.units.system.reads(measured)
        val given = if (word.isEmpty()) own else if (word in setOf("\u00b0", "degrees")) {
            // Nobody counts how cooked it is in degrees.
            if (own == PersonUnit.COOKED) PersonUnit.FAHRENHEIT else own
        } else UNIT_WORDS.entries.firstOrNull { word in it.value }?.key
        return given?.takeIf { it.of == measured }?.toSignal(amount)
    }

    private fun readings(kind: ValueKind) = host.signals.all.filter { it.kind == kind && it.id !in unreadable }.joinToString(", ") { it.id.value }

    private fun actions(args: ToolArgs, old: List<ActionSpec>?): List<ActionSpec>? {
        val command = args.string("action")
        val first = old.orEmpty().toMutableList()
        val remove = args.long("remove_action")
        val at = args.long("action_at")
        if (remove != null && (at != null || command != null) || at != null && command == null) return null
        if (old == null && (remove != null || at != null || command == null)) return null
        val index = (remove ?: at ?: 1L).takeIf { it in 1L..maxOf(1, first.size).toLong() }?.toInt()?.minus(1) ?: return null
        if (remove != null) {
            if (index !in first.indices) return null
            first.removeAt(index)
        }
        if (command != null) {
            val chosen = action(command, args.app("app"), args.string("place")) ?: return null
            if (first.isEmpty()) first += chosen else first[index] = chosen
        }
        val more = args.string("then")?.split(';', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty().map { step ->
            val what = step.substringBefore(':').trim().lowercase().replace(' ', '_')
            val value = step.substringAfter(':', "").trim().ifEmpty { null }
            if (what !in ACTIONS) return null
            action(what, value?.let(::appCalled), value) ?: return null
        }
        return first + more
    }

    /** [app] or [value] is what [command] needs. Null without it. */
    private fun action(command: String, app: Resolved.App?, value: String?): ActionSpec? = when (command) {
        ScreenEditorActionExecutor.OPEN_APP -> app?.let { ActionSpec(command, mapOf("package" to app.packageName, "label" to app.label)) }
        "navigate" -> value?.let { host.engine.bind(ActionSpec(command, mapOf("place" to it))) }
        else -> ActionSpec(command)
    }

    /** The one installed app of that whole name, or that package. */
    private fun appCalled(name: String): Resolved.App? {
        val wanted = ReferenceResolver.normalize(name)
        return apps?.installed().orEmpty().filter { it.packageName == name || ReferenceResolver.normalize(it.label) == wanted }.singleOrNull()
            ?.let { Resolved.App(it.packageName, it.label) }
    }

    private fun minuteOfDay(time: String?): Int? =
        time?.let { runCatching { LocalTime.parse(it.trim().padStart(5, '0')) }.getOrNull() }?.let { it.hour * 60 + it.minute }

    private fun weekdays(days: String?): List<Int>? = when (val text = days?.trim()?.lowercase().orEmpty()) {
        "", "every_day", "every day", "daily" -> emptyList()
        "weekdays" -> (1..5).toList()
        "weekends" -> listOf(6, 7)
        else -> text.split(',', ' ').filter { it.isNotBlank() }.map { day ->
            DayOfWeek.entries.firstOrNull { day.length >= 3 && it.name.lowercase().startsWith(day) }?.value ?: return null
        }.distinct().sorted()
    }

    private fun uniqueId(name: String): String = RuleDraft.newId(name, host.engine.rules().map { it.id }.toSet())

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val d = draft(args, ctx)
        return Assessment(
            // A rule that can't be approved is not shown for approval; execution reports the reasons instead.
            consequence = d?.takeIf { it.preview.problems.isEmpty() && !it.onlyRenamed }?.let {
                Consequence(
                    ConsequenceKind.APPROVE_AUTOMATION,
                    buildString {
                        if (it.removed.isNotEmpty()) {
                            appendLine("These parts will change or go away.")
                            it.removed.forEach { part -> appendLine(part) }
                        }
                        appendLine(if (it.old == null) "Approve this automation:" else "Change this automation. From then on:")
                        append(it.preview.text())
                    },
                    askedFor = theirs(it, ctx),
                    always = it.removed.isNotEmpty(),
                )
            },
            noConsequenceBecause = when {
                d == null || d.preview.problems.isNotEmpty() -> "It can't be saved, so there is nothing to approve."
                d.onlyRenamed -> "It does what it did."
                else -> null
            },
        )
    }

    /** Their words ask for a rule, or for a change of this one, and name what it is now about. */
    private fun theirs(d: Draft, ctx: ToolContext): Boolean {
        if (!RuleIntent.asked(ctx.userText) && (d.old == null || !RuleIntent.asksChange(ctx.userText))) return false
        return (d.rule.actions - d.old?.actions.orEmpty().toSet()).all { action ->
            when (action.command) {
                ScreenEditorActionExecutor.OPEN_APP -> ctx.said(action.parameters["label"])
                "navigate" -> ctx.said(action.parameters["place"])
                "play_music" -> PlayIntent.asked(ctx.userText)
                else -> false
            }
        }
    }

    /** What it does, for whoever wasn't asked: "When you park: Open Tunes. Only if the fuel level is below 20 %." */
    private fun Draft.says(): String = preview.says()

    private fun RulePreview.says(): String {
        val notesToRead = listOfNotNull(RulePreviewer.AWAY.takeIf { it in notes }, RulePreview.ONCE.takeIf { once })
        return (listOf("$trigger: ${actions.joinToString(", ")}") + conditions + notesToRead).joinToString(" ") { sentenceOf(it) }
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.string("rule") != null) ruleOrAsk(host, args, ctx).second?.let { return it }
        val d = draft(args, ctx) ?: return ctx.result(
            this,
            ResultStatus.REJECTED,
            args.string("trigger")?.let { misplaced(args, it) } ?: "That automation is missing something: a name, or what its trigger or one of its actions needs, such as an app, " +
                    "a place, a time, or a reading and a level in a unit of its own.",
        )
        if (d.same) return ctx.result(this, ResultStatus.EMPTY, "The automation is like that already.")
        if (d.preview.problems.isNotEmpty()) return cantBeSaved(ctx, d.preview.problems)
        return if (d.old == null) add(d, ctx) else change(d, d.old, ctx)
    }

    private fun cantBeSaved(ctx: ToolContext, problems: List<String>) = ctx.result(
        this, ResultStatus.REJECTED, "That automation can't be saved. ${problems.joinToString(" ") { sentenceOf(it) }}", outsideWords = true,
    )

    private fun add(d: Draft, ctx: ToolContext): ToolResult {
        val engine = host.engine
        when (val c = engine.propose(d.rule)) {
            is RuleChange.Changed -> Unit
            is RuleChange.Invalid -> return cantBeSaved(ctx, c.problems.map { it.message })
            else -> return ctx.result(this, ResultStatus.REJECTED, "That automation couldn't be saved.")
        }
        val approved = engine.approve(d.rule.id, d.preview.fingerprint, "user")
        if (approved is RuleChange.Changed) return on(d, ctx, "The automation is on. ${d.says()}", remember(null, approved.rule))
        engine.delete(d.rule.id)
        return ctx.result(this, ResultStatus.REJECTED, "It wasn't approved, so I removed the draft.")
    }

    private fun change(d: Draft, old: AutomationRule, ctx: ToolContext): ToolResult {
        val engine = host.engine
        val now = engine.rule(old.id)
        if (now !== old) {
            return ctx.result(this, ResultStatus.REJECTED, "That automation has changed in the meantime, so I left it alone. Ask again to change it.")
        }
        when (val c = edit(d.rule)) {
            is RuleChange.Changed -> Unit
            is RuleChange.Invalid -> return cantBeSaved(ctx, c.problems.map { it.message })
            is RuleChange.NotSaved -> return ctx.result(
                this, ResultStatus.REJECTED,
                if (c.inEffect) "The change couldn't be saved because ${storeWords(c.failure)}, and the automation is off until that works. Look at it on the Automations page."
                else "Nothing changed because ${storeWords(c.failure)}.",
            )

            else -> return ctx.result(this, ResultStatus.REJECTED, "That automation couldn't be changed.")
        }
        val paused = if (old.paused) " It's still paused." else ""
        if (!d.onlyRenamed && engine.approve(old.id, d.preview.fingerprint, "user") !is RuleChange.Changed) return ctx.result(
            this, ResultStatus.REJECTED,
            if (restore(old)) "The change wasn't approved, so the automation is as it was."
            else "The change wasn't approved, and the automation is off now. Look at it on the Automations page.",
        )
        val token = remember(old, checkNotNull(engine.rule(old.id)))
        return on(d, ctx, if (d.onlyRenamed) "The automation has its new name.$paused" else "The automation is changed. ${d.says()}$paused", token)
    }

    private fun on(d: Draft, ctx: ToolContext, words: String, undo: String) = ctx.result(
        this, ResultStatus.OK, words,
        facts = mapOf(
            "rule_id" to JsonPrimitive(d.rule.id),
            "state" to JsonPrimitive("approved"),
            "fingerprint" to JsonPrimitive(d.preview.fingerprint),
            "trigger" to JsonPrimitive(d.preview.trigger),
            "conditions" to JsonArray(d.preview.conditions.map { JsonPrimitive(it) }),
            "once" to JsonPrimitive(d.preview.once),
        ),
        outsideWords = true,
    ).copy(undo = undo).let { done ->
        // As the engine has it now.
        val stored = host.engine.rule(d.rule.id) ?: return@let done
        val preview = host.units.say(host.engine.preview(stored))
        val state = when (preview.state) {
            ApprovalState.APPROVED -> "on"
            ApprovalState.PAUSED -> "paused"
            ApprovalState.UNAPPROVED -> "off"
        }
        done.saved(stored.name, preview.says(), "Automation, $state", about = "automation:${stored.id}")
    }

    private fun edit(to: AutomationRule) = host.engine.edit(to.id, RuleEdit(to.name, to.trigger, to.conditions, to.actions, to.once))

    /** Undo belongs to exactly one saved version. The question and these cards live only in this process. */
    private class SavedChange(val before: AutomationRule?, var after: AutomationRule)

    private val replaced = object : LinkedHashMap<String, SavedChange>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SavedChange>?) = size > 20
    }

    private fun remember(before: AutomationRule?, after: AutomationRule): String =
        UUID.randomUUID().toString().also { replaced[it] = SavedChange(before, after) }

    /** [old] again, with the approval it had. Only an actual Undo can re-enable the preceding Undo card. */
    private fun restore(old: AutomationRule): Boolean {
        if (edit(old) !is RuleChange.Changed) return false
        val engine = host.engine
        if (old.isApproved && engine.rule(old.id)?.isApproved != true && engine.approve(old.id, old.fingerprint, "user") !is RuleChange.Changed) return false
        val restored = engine.rule(old.id) ?: return false
        replaced.values.filter { it.after === old }.forEach { it.after = restored }
        return true
    }

    override suspend fun takeBack(token: String): TakenBack {
        val since = TakenBack(false, "The automation was changed or deleted since then.")
        val saved = replaced.remove(token) ?: return since
        if (host.engine.rule(saved.after.id) !== saved.after) return since
        val old = saved.before
        if (old != null) {
            return if (restore(old)) TakenBack(true, "The automation is as it was before.")
            else TakenBack(false, "The automation couldn't be put back. Look at it on the Automations page.")
        }
        val change = host.engine.delete(saved.after.id)
        return when {
            change is RuleChange.Changed -> TakenBack(true, "The automation is deleted again.")
            change is RuleChange.NotSaved && change.inEffect ->
                TakenBack(true, "The automation is off, but that couldn't be saved. It comes back when the app restarts.")

            else -> TakenBack(false, "The automation couldn't be deleted.")
        }
    }

    private companion object {
        const val NONE = "none"
        const val LEVEL = "the level as they said it, with its unit if they named one, such as '15 %' or '50 mph'."
        val LEVEL_SAID = Regex("""([-\u2212]?\d+(?:[.,]\d+)?)\s*(\D*)""")
        val UNIT_WORDS = mapOf(
            PersonUnit.PERCENT to setOf("%", "percent"),
            PersonUnit.KMH to setOf("km/h", "kmh", "kph"),
            PersonUnit.MPH to setOf("mph"),
            PersonUnit.KM to setOf("km", "kilometers", "kilometres"),
            PersonUnit.MI to setOf("mi", "mile", "miles"),
            PersonUnit.CELSIUS to setOf("\u00b0c", "c", "celsius", "degrees celsius"),
            PersonUnit.FAHRENHEIT to setOf("\u00b0f", "f", "fahrenheit", "degrees fahrenheit"),
            PersonUnit.EAGLES_PER_CHEESEBURGER to setOf("eagles per cheeseburger"),
            PersonUnit.EAGLES to setOf("eagle", "eagles"),
            PersonUnit.COOKED to setOf("% cooked", "percent cooked"),
        )
        val TRIGGERS = listOf(
            "became_parked", "started_driving", "car_connected", "car_disconnected", "time_of_day", "signal_crossed", "signal_on", "signal_off",
        )
        val ACTIONS = listOf(
            ScreenEditorActionExecutor.OPEN_APP, "play_music", "pause_music", "navigate",
        )
    }
}

/** The automations there are, or how one of them is doing and why, from the engine's own records. */
class AutomationListTool(private val host: AutomationHost) : Tool {
    override val name = "automation_list"
    override val group = ToolGroup.AUTOMATIONS
    override val sayings = Sayings(Topic.AUTOMATIONS, "What automations do I have?")
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES

    /** One that starts a route says where to. */
    override val holds get() = if (host.engine.rules().any { r -> r.actions.any { it.command == "navigate" } }) setOf(PrivateData.PLACES_AND_ROUTE) else emptySet()
    override val description = "List the automations. With one of them, tell why it ran or why it doesn't."
    override val params = listOf(Param("rule", ParamType.STRING, RULE, required = false))
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("state", "trigger", "conditions", "once", "rule_id", "outcome", "reasons", "decision_codes", "last_run_status")
    override val outsideFields = setOf("name", "actions")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.string("rule") != null) return explain(args, ctx)
        val rows = ArrayList<Row>()
        val items = host.engine.rules().map { r ->
            val p = host.units.say(host.engine.preview(r))
            val waits = when (p.state) {
                ApprovalState.APPROVED -> null
                ApprovalState.PAUSED -> "Paused"
                ApprovalState.UNAPPROVED -> "Off"
            }
            rows += Row(r.name, listOfNotNull(waits, p.trigger).joinToString(" \u00b7 "), r.id)
            ResultItem(
                id = r.id, kind = "automation",
                fields = mapOf(
                    "name" to JsonPrimitive(r.name),
                    "state" to JsonPrimitive(p.state.name.lowercase()),
                    "trigger" to JsonPrimitive(p.trigger),
                    "conditions" to JsonArray(p.conditions.map { JsonPrimitive(it) }),
                    "once" to JsonPrimitive(p.once),
                    "actions" to JsonArray(p.actions.map { JsonPrimitive(it) }),
                ),
            )
        }
        return ctx.result(
            this,
            if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            "${items.size} automations.",
            items = items,
            selectable = true,
            card = Card("Automations", Card.Rows(rows)),
        )
    }

    private fun explain(args: ToolArgs, ctx: ToolContext): ToolResult {
        val (rule, ask) = ruleOrAsk(host, args, ctx)
        if (rule == null) return ask!!
        val e = host.engine.explain(rule.id) ?: return ctx.result(
            this,
            ResultStatus.REJECTED,
            "I can't find that automation."
        )
        return ctx.result(
            this,
            ResultStatus.OK,
            host.units.say(e.lines().joinToString(" ")).ifEmpty { "Nothing is in the way. It's waiting for its trigger." },
            facts = mapOf(
                "rule_id" to JsonPrimitive(rule.id),
                "outcome" to JsonPrimitive(e.outcome.name.lowercase()),
                // Stable codes (`armed`, `policy_restricted`, `cooldown_active`, ...): branch on these, not on the sentence.
                "reasons" to JsonArray(e.reasons.map { JsonPrimitive(it.code.wire) }),
                // When a reason is about the driving policy, the policy's own stable code (`driving_speed`, ...).
                "decision_codes" to JsonArray(
                    e.reasons.mapNotNull { it.decisionCode?.wire }.distinct().map { JsonPrimitive(it) }),
                "last_run_status" to (e.lastRun?.status?.name?.lowercase()?.let { JsonPrimitive(it) }
                    ?: JsonPrimitive("none")),
            ),
            // How a run went can name the app it was about.
            outsideWords = !e.lastRun?.detail.isNullOrBlank(),
        )
    }
}

/** Pausing can always stop it. Resuming and deleting follow the person's confirmation settings. */
class AutomationChangeTool(private val host: AutomationHost) : Tool {
    override val name = "automation_change"
    // Even after a deletion the saved rule's name or ID can include its destination.
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val group = ToolGroup.AUTOMATIONS
    override val sayings = Sayings(Topic.AUTOMATIONS, "Pause that automation")
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    override val description =
        "Pause, resume or delete an automation. To change when it runs or what it does, use automation_propose with rule. Autobahn asks the person before it deletes."
    override val params = listOf(
        Param("rule", ParamType.STRING, RULE),
        Param("change", ParamType.STRING, "What to do with it.", allowed = listOf(PAUSE, RESUME, DELETE)),
    )
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("rule_id", "paused", "saved", "failure")
    override val ownMessages = true

    /** The version the question named, whichever one the same words mean by the time the answer arrives. */
    private val confirmed = Assessed<AutomationRule>()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val change = args.string("change")
        if (change == PAUSE) return Assessment(noConsequenceBecause = "Pausing stops it.")
        val rule = (findRule(host, args.string("rule"), ctx) as? RuleRef.Found)?.rule
            ?: return Assessment(noConsequenceBecause = "It isn't clear which one yet.")
        confirmed.put(ctx, rule)
        return if (change == DELETE) {
            Assessment(consequence = Consequence(ConsequenceKind.DELETE_AUTOMATION, "Delete the automation \"${rule.name}\"."))
        } else if (!rule.isApproved) {
            Assessment(noConsequenceBecause = "It needs approval first.")
        } else {
            Assessment(consequence = Consequence(
                ConsequenceKind.APPROVE_AUTOMATION, "Resume the automation \"${rule.name}\".",
                askedFor = RuleIntent.asked(ctx.userText) || ctx.said(rule.name),
            ))
        }
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult =
        if (args.string("change") == DELETE) delete(args, ctx) else pause(args, ctx, args.string("change") == PAUSE)

    private fun pause(args: ToolArgs, ctx: ToolContext, pause: Boolean): ToolResult {
        val (rule, ask) = ruleOrAsk(host, args, ctx)
        if (rule == null) return ask!!
        if (!pause && confirmed.take(ctx) !== rule) return ctx.result(this, ResultStatus.REJECTED, "That automation changed. Ask again to resume it.")
        val change = if (pause) host.engine.pause(rule.id) else host.engine.resume(rule.id)
        if (change is RuleChange.NotSaved) return notSaved(this, ctx, change)
        if (change is RuleChange.Invalid) return ctx.result(this, ResultStatus.REJECTED, change.problems.joinToString(" ") { it.message }, outsideWords = true)
        return if (change is RuleChange.Changed && (pause || host.engine.rule(rule.id)?.isActive == true)) {
            ctx.result(
                this,
                ResultStatus.OK,
                "Automation ${if (pause) "paused" else "resumed"}.",
                facts = mapOf("rule_id" to JsonPrimitive(rule.id), "paused" to JsonPrimitive(pause))
            )
        } else {
            ctx.result(this, ResultStatus.REJECTED, "That didn't change anything.")
        }
    }

    private fun delete(args: ToolArgs, ctx: ToolContext): ToolResult {
        val asked = confirmed.take(ctx)
        val rule = if (asked != null) {
            host.engine.rules().firstOrNull { it.id == asked.id } ?: return ctx.result(this, ResultStatus.REJECTED, "It was already gone.")
        } else {
            val (found, ask) = ruleOrAsk(host, args, ctx)
            found ?: return ask!!
        }
        // Another rule can have been saved under the same id meanwhile, or this one changed.
        if (asked !== rule) {
            return ctx.result(
                this, ResultStatus.REJECTED,
                "Nothing was deleted. The automation \"${rule.name}\" isn't the one you confirmed. Ask again to delete it.",
                outsideWords = true,
            )
        }
        val change = host.engine.delete(rule.id)
        if (change is RuleChange.NotSaved) return notSaved(this, ctx, change)
        return if (change is RuleChange.Changed) {
            ctx.result(
                this,
                ResultStatus.OK,
                "Automation deleted.",
                facts = mapOf("rule_id" to JsonPrimitive(rule.id))
            )
        } else {
            ctx.result(this, ResultStatus.REJECTED, "It was already gone.")
        }
    }

    private companion object {
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val DELETE = "delete"
    }
}

/**
 * A pause, resume or delete whose rule file could not be written. Never reported as done: a pause or delete holds
 * until the app restarts (PARTIAL), anything else did not happen (REJECTED).
 */
private fun notSaved(tool: Tool, ctx: ToolContext, change: RuleChange.NotSaved): ToolResult = if (change.inEffect) {
    ctx.result(
        tool, ResultStatus.PARTIAL,
        "Done for now, but it's not saved because ${storeWords(change.failure)}. " +
                "It comes back when the app restarts unless you tap Retry on the Automations page.",
        facts = mapOf(
            "rule_id" to JsonPrimitive(change.rule.id),
            "saved" to JsonPrimitive(false),
            "failure" to JsonPrimitive(change.failure.detail),
        ),
    )
} else {
    ctx.result(
        tool, ResultStatus.REJECTED, "Nothing changed because ${storeWords(change.failure)}.",
        facts = mapOf("failure" to JsonPrimitive(change.failure.detail)),
    )
}

/** Why the automations file could not be written, in words a person can act on. */
private fun storeWords(failure: StoreFailure): String = when (failure.kind) {
    StoreFailure.Kind.NO_SPACE -> "this device's storage is full"
    StoreFailure.Kind.NOT_PERMITTED -> "Android refused access to the file"
    StoreFailure.Kind.UNREADABLE -> "the saved automations couldn't be read"
    StoreFailure.Kind.IO -> "the file couldn't be written"
}
