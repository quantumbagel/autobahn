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
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RuleEdit
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer

import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import dev.quantumbagel.autobahn.vehicle.automation.code
import dev.quantumbagel.autobahn.vehicle.automation.decisionCode
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale

/** What the automation tools need from `:vehicle`: the live engine, the signal registry, the executor. */
interface AutomationHost {
    val engine: AutomationEngine
    val signals: SignalRegistry
    val executor: ActionExecutor

    /** What a new rule's layout and theme actions also say: the display they are for. Part of what the person approves. */
    val actionPlace: Map<String, String> get() = emptyMap()

    /** How the person reads speeds, distances and temperatures in a rule. The rule itself keeps the signals' units. */
    val units: Units get() = Units(UnitSystem.METRIC, Locale.ROOT)

    /** The person can check and change a proposal in the automation editor right now, on the screen they talk from. */
    val editorOpen: Boolean get() = false

    /** Shows [rule] in the editor, neither stored nor approved: that is the person's to do there. */
    fun openInEditor(rule: AutomationRule) = Unit
}

class SimpleAutomationHost(
    private val engineRef: () -> AutomationEngine,
    override val signals: SignalRegistry,
    override val executor: ActionExecutor,
    private val place: () -> Map<String, String> = { emptyMap() },
    private val editorOpenNow: () -> Boolean = { false },
    private val showInEditor: (AutomationRule) -> Unit = {},
    private val unitsNow: () -> Units = { Units(UnitSystem.METRIC, Locale.ROOT) },
) : AutomationHost {
    override val actionPlace: Map<String, String> get() = place()

    override val units: Units get() = unitsNow()

    override val editorOpen: Boolean get() = editorOpenNow()

    override fun openInEditor(rule: AutomationRule) = showInEditor(rule)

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
    if (ReferenceResolver.normalize(t) in setOf("that", "that one", "it", "this", "this one")) {
        val s = ctx.selection.selected as? Selection.Item
        val item = s?.let { ctx.selection.set(it.resultId)?.item(it.itemId) }
        if (item?.kind == "automation") rules.firstOrNull { it.id == item.id }?.let { return RuleRef.Found(it) }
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
 * Proposes an automation, or a change of one. Where the person has the automation editor in front of them ([AutomationHost.editorOpen])
 * it opens there, to change and turn on like one they wrote. Elsewhere (the car display) the rule is turned on as the `:vehicle`
 * preview says it, and the result says what it does. If the person is asked, that preview is the question, and nothing is stored
 * before their yes. "Undo that" deletes a new one again, and puts a changed one back as it was.
 */
class AutomationProposeTool(private val host: AutomationHost, private val apps: AppCatalogPort?) : Tool, TakesBack {
    override val name = "automation_propose"
    override val group = ToolGroup.AUTOMATIONS
    override val plain = PlainWords(AUTOMATION_WORDS.done, AUTOMATION_WORDS.about) { r ->
        if (r.status != ResultStatus.OK || r.facts["state"] != JsonPrimitive("in_editor")) null
        else "The automation is on the screen, not turned on yet. The person has to turn it on there."
    }
    override val outsideText = OutsideText.NAMES
    override val description =
        "Set up an automation, for example to open an app whenever the person parks, or change one they have. Only when they ask for that. Then tell them what it does."
    override val params = listOf(
        Param("rule", ParamType.STRING, "Only to change one: its id or name, or 'that one'. Then give just what is different.", required = false),
        Param("name", ParamType.STRING, "A short name. A new one needs it.", required = false),
        Param("trigger", ParamType.STRING, "When it runs. A new one needs it.", required = false, allowed = TRIGGERS),
        Param("action", ParamType.STRING, "What it does. A new one needs it.", required = false, allowed = ACTIONS),
        Param("app", ParamType.STRING, "For open_app and full_screen.", required = false, ref = RefKind.APP),
        Param("screen", ParamType.STRING, "For switch_screen: the saved layout.", required = false),
        Param("theme", ParamType.STRING, "For set_theme.", required = false, allowed = ThemeMode.entries.map { it.name.lowercase() }),
        Param("place", ParamType.STRING, "For navigate: a place the person saved, as they call it.", required = false),
        Param("text", ParamType.STRING, "For show_notice: what it says.", required = false),
        Param(
            "then", ParamType.STRING,
            "More actions after that one, up to four, in order: such as 'navigate: Work; open_app: Maps; pause_music'. To add to an automation, give rule and then without action.",
            required = false,
        ),
        Param("time", ParamType.STRING, "For time_of_day, such as 07:30.", required = false),
        Param(
            "days", ParamType.STRING,
            "For time_of_day: weekdays, weekends or days such as mon,wed. Default: every day.", required = false,
        ),
        Param("signal", ParamType.STRING, "For the signal triggers, such as fuel_level or speed.", required = false),
        Param(
            "direction",
            ParamType.STRING,
            "For signal_crossed.",
            required = false,
            allowed = listOf("above", "below")
        ),
        Param(
            "threshold", ParamType.NUMBER,
            "For signal_crossed: the number the person said.", required = false,
        ),
        Param(
            "threshold_unit", ParamType.STRING,
            "Its unit. Default: km/h, km, °C or %.", required = false,
            allowed = ExprUnit.entries.filter { it != ExprUnit.MIN }.map { it.symbol },
        ),
        Param("condition", ParamType.STRING, "What must be so as well, such as 'fuel_level < 20 %'. none takes it away.", required = false),
        Param("cooldown_s", ParamType.INTEGER, "Least seconds between runs, default 60.", required = false),
        Param("once_per_trip", ParamType.BOOLEAN, "At most once per drive.", required = false),
        Param("once", ParamType.BOOLEAN, "Only the next time, as in 'when I park next' or 'at five today'. Then it pauses itself.", required = false),
    )
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("rule_id", "state", "fingerprint", "trigger", "limits")
    override val ownMessages = true

    /** [old]: the rule as it is, where this changes one. */
    private class Draft(val rule: AutomationRule, val preview: RulePreview, val old: AutomationRule?) {
        val onlyRenamed: Boolean get() = old != null && old.fingerprint == rule.fingerprint
        val same: Boolean get() = onlyRenamed && old!!.name == rule.name
    }

    private val drafts = LinkedHashMap<String, Draft?>()

    private fun draft(args: ToolArgs, ctx: ToolContext): Draft? = drafts.getOrPut(ctx.requestId) {
        while (drafts.size > 16) drafts.remove(drafts.keys.first())
        val old = args.string("rule")?.let { (findRule(host, it, ctx) as? RuleRef.Found)?.rule ?: return@getOrPut null }
        val name = args.string("name")?.take(48) ?: old?.name ?: return@getOrPut null
        val condition = args.string("condition")
        val rule = AutomationRule(
            id = old?.id ?: uniqueId(name),
            name = name,
            trigger = trigger(args, old?.trigger) ?: return@getOrPut null,
            conditions = when (condition?.lowercase()) {
                null -> old?.conditions.orEmpty()
                "none" -> emptyList()
                else -> listOf(Condition.Expr(condition))
            },
            actions = actions(args, old?.actions) ?: return@getOrPut null,
            limits = (old?.limits ?: Limits()).let { was ->
                Limits(
                    args.long("cooldown_s")?.let { it * 1000 } ?: was.cooldownMs, args.bool("once_per_trip") ?: was.oncePerTrip, args.bool("once") ?: was.once,
                )
            },
        )
        Draft(rule, host.units.say(host.engine.preview(rule)), old)
    }

    /** What isn't given is as it was in [old], as far as that is the same kind. Null where something is missing or can't be read. */
    private fun trigger(args: ToolArgs, old: Trigger?): Trigger? {
        val kind = args.string("trigger") ?: when (old) {
            is Trigger.TimeOfDay -> "time_of_day"
            is Trigger.SignalCrossed -> "signal_crossed"
            is Trigger.SignalSwitched -> if (old.on) "signal_on" else "signal_off"
            // The others have nothing to say in a call.
            else -> return old
        }
        val signal = args.string("signal") ?: (old as? Trigger.SignalCrossed)?.signal ?: (old as? Trigger.SignalSwitched)?.signal
        return when (kind) {
            "became_parked" -> Trigger.BecameParked()
            "started_driving" -> Trigger.StartedDriving()
            "car_connected" -> Trigger.CarConnected
            "car_disconnected" -> Trigger.CarDisconnected
            "gets_dark" -> Trigger.LightChanged(dark = true)
            "gets_light" -> Trigger.LightChanged(dark = false)
            "signal_on" -> Trigger.SignalSwitched(signal ?: return null, on = true)
            "signal_off" -> Trigger.SignalSwitched(signal ?: return null, on = false)
            "time_of_day" -> (old as? Trigger.TimeOfDay).let { was ->
                Trigger.TimeOfDay(
                    if ("time" in args.raw) minuteOfDay(args.string("time")) ?: return null else was?.minuteOfDay ?: return null,
                    if ("days" in args.raw) weekdays(args.string("days")) ?: return null else was?.days.orEmpty(),
                )
            }

            else -> (old as? Trigger.SignalCrossed)?.takeIf { it.signal == signal }.let { was ->
                Trigger.SignalCrossed(
                    signal ?: return null,
                    when (args.string("direction")) {
                        "below" -> Trigger.Direction.BELOW
                        "above" -> Trigger.Direction.ABOVE
                        else -> was?.direction ?: Trigger.Direction.ABOVE
                    },
                    args.double("threshold")?.let { inSignalUnit(it, signal, args.string("threshold_unit")) ?: return null } ?: was?.threshold ?: return null,
                )
            }
        }
    }

    private fun actions(args: ToolArgs, old: List<ActionSpec>?): List<ActionSpec>? {
        val command = args.string("action")
        val first = if (command == null) old ?: return null else listOf(
            action(
                command, args.app("app"),
                when (command) {
                    ScreenEditorActionExecutor.SWITCH_SCREEN -> args.string("screen")
                    ScreenEditorActionExecutor.SET_THEME -> args.string("theme")
                    "navigate" -> args.string("place")
                    "show_notice" -> args.string("text")
                    else -> null
                },
            ) ?: return null,
        )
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
        ScreenEditorActionExecutor.OPEN_APP -> app?.let {
            val installed = apps?.installed()?.firstOrNull { it.packageName == app.packageName }
            val mode = installed?.let { ReferenceResolver.bestMode(it) }?.name?.lowercase() ?: "shortcut"
            anytime(command, "package" to app.packageName, "label" to app.label, "mode" to mode)
        }

        ScreenEditorActionExecutor.FULL_SCREEN -> app?.let { anytime(command, "package" to it.packageName, "label" to it.label) }
        ScreenEditorActionExecutor.SWITCH_SCREEN -> value?.let { anytime(command, "name" to it) }
        ScreenEditorActionExecutor.SET_THEME ->
            value?.lowercase()?.replace(' ', '_')?.takeIf { v -> ThemeMode.entries.any { it.name.lowercase() == v } }?.let { anytime(command, "mode" to it) }
        "navigate" -> value?.let { anytime(command, "place" to it) }
        "show_notice" -> value?.let { anytime(command, "text" to it.take(120)) }
        else -> anytime(command)
    }

    /** The one installed app of that whole name, or that package. */
    private fun appCalled(name: String): Resolved.App? {
        val wanted = ReferenceResolver.normalize(name)
        return apps?.installed().orEmpty().filter { it.packageName == name || ReferenceResolver.normalize(it.label) == wanted }.singleOrNull()
            ?.let { Resolved.App(it.packageName, it.label) }
    }

    /** Whatever the car does, and for what is on one display, that display. */
    private fun anytime(command: String, vararg parameters: Pair<String, String>): ActionSpec {
        val place = if (ScreenEditorActionExecutor.onOneDisplay(command)) host.actionPlace else emptyMap()
        return ActionSpec(command, mapOf(*parameters) + place, Allowance.ANY_STATE)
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

    /** [amount] in what [signal] is measured in; null when [unit] does not measure that at all (a speed in miles). */
    private fun inSignalUnit(amount: Double, signal: String?, unit: String?): Double? {
        val given = ExprUnit.parse(unit ?: return amount) ?: return null
        val measured = signal?.let { runCatching { SignalId(it) }.getOrNull() }?.let { host.signals[it] }?.unit ?: return null
        val own = ExprNames.exprUnitOf(measured)
        return if (given.dimension == own.dimension) own.fromBase(given.toBase(amount)) else null
    }

    private fun uniqueId(name: String): String = RuleDraft.newId(name, host.engine.rules().map { it.id }.toSet())

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val d = draft(args, ctx)
        return Assessment(
            driving = Capability.AUTOMATION_EDITING,
            // A rule that can't be approved is not shown for approval; execution reports the reasons instead.
            consequence = d?.takeIf { it.preview.problems.isEmpty() && !host.editorOpen && !it.onlyRenamed }?.let {
                Consequence(
                    ConsequenceKind.APPROVE_AUTOMATION,
                    (if (it.old == null) "Approve this automation:\n" else "Change this automation. From then on:\n") + it.preview.text(),
                    askedFor = theirs(it, ctx),
                )
            },
            noConsequenceBecause = when {
                d == null || d.preview.problems.isNotEmpty() -> "It can't be saved, so there is nothing to approve."
                host.editorOpen -> "It only opens in the editor, where the person turns it on."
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
                ScreenEditorActionExecutor.OPEN_APP, ScreenEditorActionExecutor.FULL_SCREEN -> ctx.said(action.parameters["label"])
                ScreenEditorActionExecutor.SWITCH_SCREEN -> ctx.said(action.parameters["name"])
                ScreenEditorActionExecutor.SET_THEME -> ctx.said(action.parameters["mode"])
                "navigate" -> ctx.said(action.parameters["place"])
                "show_notice" -> ctx.said(action.parameters["text"])
                "play_music" -> PlayIntent.asked(ctx.userText)
                else -> false
            }
        }
    }

    /** What it does, for whoever wasn't asked: "When you park: Open Tunes. Only if fuel level is below 20 %." */
    private fun Draft.says(): String =
        (listOf("${preview.trigger}: ${preview.actions.joinToString(", ")}") + preview.conditions + if (rule.limits.once) listOf(preview.limits) else emptyList())
            .joinToString(" ") { sentenceOf(it) }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.string("rule") != null) ruleOrAsk(host, args, ctx).second?.let { return it }
        val d = draft(args, ctx) ?: return ctx.result(
            this,
            ResultStatus.REJECTED,
            "That automation is missing something: a name, or what its trigger or one of its actions needs, such as an app, a saved layout, " +
                    "a place, a time, or a reading and a level.",
        )
        if (d.same) return ctx.result(this, ResultStatus.EMPTY, "The automation is like that already.")
        if (host.editorOpen) {
            host.openInEditor(d.rule)
            return ctx.result(
                this, ResultStatus.OK,
                if (d.old == null) "I've written it down for you. Check it on this screen and turn it on there."
                else "I've written the change down for you. Check it on this screen and approve it there. Until then it goes on as before.",
                facts = mapOf("state" to JsonPrimitive("in_editor"), "trigger" to JsonPrimitive(d.preview.trigger)),
                dataFacts = mapOf("preview" to JsonPrimitive(d.preview.text())),
            )
        }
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
        if (engine.approve(d.rule.id, d.preview.fingerprint, "user") is RuleChange.Changed) return on(d, ctx, "The automation is on. ${d.says()}", undo = "${d.rule.fingerprint} ${d.rule.id}")
        engine.delete(d.rule.id)
        return ctx.result(this, ResultStatus.REJECTED, "It wasn't approved, so I removed the draft.")
    }

    private fun change(d: Draft, old: AutomationRule, ctx: ToolContext): ToolResult {
        val engine = host.engine
        val now = engine.rule(old.id)
        if (now == null || now.fingerprint != old.fingerprint || now.name != old.name) {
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
        val token = "$CHANGE${++changes}"
        replaced[token] = old to d.rule
        return on(d, ctx, if (d.onlyRenamed) "The automation has its new name.$paused" else "The automation is changed. ${d.says()}$paused", token)
    }

    private fun on(d: Draft, ctx: ToolContext, words: String, undo: String) = ctx.result(
        this, ResultStatus.OK, words,
        facts = mapOf(
            "rule_id" to JsonPrimitive(d.rule.id),
            "state" to JsonPrimitive("approved"),
            "fingerprint" to JsonPrimitive(d.preview.fingerprint),
            "trigger" to JsonPrimitive(d.preview.trigger),
            "limits" to JsonPrimitive(d.preview.limits),
        ),
        dataFacts = mapOf("preview" to JsonPrimitive(d.preview.text())),
        outsideWords = true,
    ).copy(undo = undo)

    private fun edit(to: AutomationRule) = host.engine.edit(to.id, RuleEdit(to.name, to.trigger, to.conditions, to.actions, to.limits))

    /** By the change that ended it: each rule as it was, and what it became. Changing one is as good as deleting it otherwise. */
    private val replaced = object : LinkedHashMap<String, Pair<AutomationRule, AutomationRule>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<AutomationRule, AutomationRule>>?) = size > 20
    }
    private var changes = 0

    /** [old] again, with the approval it had. */
    private fun restore(old: AutomationRule): Boolean {
        if (edit(old) !is RuleChange.Changed) return false
        return !old.isApproved || host.engine.rule(old.id)?.isApproved == true || host.engine.approve(old.id, old.fingerprint, "user") is RuleChange.Changed
    }

    override suspend fun takeBack(token: String): TakenBack {
        val since = TakenBack(false, "The automation was changed or deleted since then.")
        if (token.startsWith(CHANGE)) {
            val (old, new) = replaced.remove(token) ?: return since
            val now = host.engine.rule(old.id)
            if (now == null || now.fingerprint != new.fingerprint || now.name != new.name) return since
            return if (restore(old)) TakenBack(true, "The automation is as it was before.")
            else TakenBack(false, "The automation couldn't be put back. Look at it on the Automations page.")
        }
        val (fingerprint, id) = token.split(' ', limit = 2)
        val rule = host.engine.rules().firstOrNull { it.id == id && it.fingerprint == fingerprint } ?: return since
        val change = host.engine.delete(rule.id)
        return when {
            change is RuleChange.Changed -> TakenBack(true, "The automation is deleted again.")
            change is RuleChange.NotSaved && change.inEffect ->
                TakenBack(true, "The automation is off, but that couldn't be saved. It comes back when the app restarts.")

            else -> TakenBack(false, "The automation couldn't be deleted.")
        }
    }

    private companion object {
        const val CHANGE = "change "
        val TRIGGERS = listOf(
            "became_parked", "started_driving", "signal_crossed", "signal_on", "signal_off", "car_connected",
            "car_disconnected", "time_of_day", "gets_dark", "gets_light",
        )
        val ACTIONS = listOf(
            ScreenEditorActionExecutor.OPEN_APP, ScreenEditorActionExecutor.SWITCH_SCREEN,
            ScreenEditorActionExecutor.PREVIOUS_SCREEN, ScreenEditorActionExecutor.FULL_SCREEN,
            ScreenEditorActionExecutor.EXIT_FULL_SCREEN, ScreenEditorActionExecutor.SET_THEME,
            "play_music", "pause_music", "navigate", "show_notice",
        )
    }
}

/** The automations there are, or how one of them is doing and why, from the engine's own records. */
class AutomationListTool(private val host: AutomationHost) : Tool {
    override val name = "automation_list"
    override val group = ToolGroup.AUTOMATIONS
    override val named get() = host.engine.rules().map { it.name }
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES

    /** One that starts a route says where to. */
    override val holds get() = if (host.engine.rules().any { r -> r.actions.any { it.command == "navigate" } }) setOf(PrivateData.PLACES_AND_ROUTE) else emptySet()
    override val description = "List the automations. With one of them, tell why it ran or why it doesn't."
    override val params = listOf(Param("rule", ParamType.STRING, RULE, required = false))
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("state", "trigger", "limits", "rule_id", "outcome", "reasons", "decision_codes", "last_run_status")
    override val outsideFields = setOf("name", "actions")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.string("rule") != null) return explain(args, ctx)
        val rows = ArrayList<Row>()
        val items = host.engine.rules().map { r ->
            val p = host.units.say(RulePreviewer.preview(r, host.signals, host.executor))
            val waits = when (p.state) {
                ApprovalState.APPROVED -> null
                ApprovalState.PAUSED -> "Paused"
                ApprovalState.UNAPPROVED -> "Not approved"
            }
            rows += Row(r.name, listOfNotNull(waits, p.trigger).joinToString(" \u00b7 "), r.id)
            ResultItem(
                id = r.id, kind = "automation",
                fields = mapOf(
                    "name" to JsonPrimitive(r.name),
                    "state" to JsonPrimitive(p.state.name.lowercase()),
                    "trigger" to JsonPrimitive(p.trigger),
                    "limits" to JsonPrimitive(p.limits),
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

/** Pauses, resumes or deletes an automation. Only deleting asks: the other two take each other back. */
class AutomationChangeTool(private val host: AutomationHost) : Tool {
    override val name = "automation_change"
    override val group = ToolGroup.AUTOMATIONS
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

    /** The rule each question about deleting named. Only that one is deleted, whichever one the same words mean by then. */
    private val confirmed = Assessed<AutomationRule>()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        if (args.string("change") != DELETE) {
            return Assessment(driving = Capability.AUTOMATION_EDITING, noConsequenceBecause = "It can be paused and resumed again.")
        }
        val rule = (findRule(host, args.string("rule"), ctx) as? RuleRef.Found)?.rule
        confirmed.put(ctx, rule)
        return Assessment(
            driving = Capability.AUTOMATION_EDITING,
            consequence = rule?.let {
                Consequence(
                    ConsequenceKind.DELETE_AUTOMATION,
                    "Delete the automation \"${it.name}\"."
                )
            },
            noConsequenceBecause = if (rule == null) "It isn't clear which one yet, so nothing is deleted." else null,
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult =
        if (args.string("change") == DELETE) delete(args, ctx) else pause(args, ctx, args.string("change") == PAUSE)

    private fun pause(args: ToolArgs, ctx: ToolContext, pause: Boolean): ToolResult {
        val (rule, ask) = ruleOrAsk(host, args, ctx)
        if (rule == null) return ask!!
        val change = if (pause) host.engine.pause(rule.id) else host.engine.resume(rule.id)
        if (change is RuleChange.NotSaved) return notSaved(this, ctx, change)
        return if (change is RuleChange.Changed) {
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
        if (asked == null || asked.name != rule.name || asked.fingerprint != rule.fingerprint) {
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
