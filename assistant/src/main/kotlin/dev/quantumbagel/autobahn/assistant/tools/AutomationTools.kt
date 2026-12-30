// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleDraft
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer

import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import dev.quantumbagel.autobahn.vehicle.automation.code
import dev.quantumbagel.autobahn.vehicle.automation.decisionCode
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.replay.DryRun
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale

/** What the automation tools need from `:vehicle`: the live engine, the signal registry, the executor, timelines. */
interface AutomationHost {
    val engine: AutomationEngine
    val signals: SignalRegistry
    val executor: ActionExecutor

    /** A named synthetic timeline for dry runs, or null. */
    fun timeline(name: String): Timeline?

    val timelineNames: List<String>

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
    private val timelines: Map<String, Timeline> = emptyMap(),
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

    override fun timeline(name: String): Timeline? =
        timelines[name] ?: timelines.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override val timelineNames: List<String> get() = timelines.keys.sorted()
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

private fun times(n: Int): String = if (n == 1) "once" else "$n times"

private val AUTOMATION_WORDS = PlainWords("The automation is taken care of.", "the automation")

private val ruleParam = Param("rule", ParamType.STRING, "The automation's id or name, or 'that one'.")

/**
 * Proposes an automation. Where the person has the automation editor in front of them ([AutomationHost.editorOpen]) the
 * proposal opens there, to change and turn on like one they wrote. Elsewhere (the car display) the `:vehicle` preview of
 * exactly this rule is shown through the confirmation port; only if the person approves is the rule stored and approved
 * with that preview's fingerprint. Nothing runs before either.
 */
class AutomationProposeTool(private val host: AutomationHost, private val apps: AppCatalogPort?) : Tool {
    override val name = "automation_propose"
    override val plain = PlainWords(AUTOMATION_WORDS.done, AUTOMATION_WORDS.about) { r ->
        if (r.status != ResultStatus.OK || r.facts["state"] != JsonPrimitive("in_editor")) null
        else "The automation is on the screen, not turned on yet. The person has to turn it on there."
    }
    override val outsideText = OutsideText.NAMES
    override val description =
        "Propose a local automation (for example: open an app whenever I park). Autobahn shows the exact rule for approval; it runs only after the person approves it."
    override val params = listOf(
        Param("name", ParamType.STRING, "A short name for the rule."),
        Param(
            "trigger",
            ParamType.STRING,
            "When it fires. time_of_day, gets_dark and gets_light also run without a car.",
            allowed = listOf(
                "became_parked", "started_driving", "signal_crossed", "signal_on", "signal_off", "car_connected",
                "car_disconnected", "time_of_day", "gets_dark", "gets_light",
            ),
        ),
        Param(
            "action",
            ParamType.STRING,
            "What it does. previous_screen goes back to the layout before; navigate needs a place the person saved.",
            allowed = listOf(
                ScreenEditorActionExecutor.OPEN_APP, ScreenEditorActionExecutor.SWITCH_SCREEN,
                ScreenEditorActionExecutor.PREVIOUS_SCREEN, ScreenEditorActionExecutor.FULL_SCREEN,
                ScreenEditorActionExecutor.EXIT_FULL_SCREEN, ScreenEditorActionExecutor.SET_THEME,
                "play_music", "pause_music", "navigate", "show_notice",
            ),
        ),
        Param("app", ParamType.STRING, "For open_app and full_screen: the app.", required = false, ref = RefKind.APP),
        Param("screen", ParamType.STRING, "The saved screen to switch to.", required = false),
        Param("theme", ParamType.STRING, "For set_theme.", required = false, allowed = ThemeMode.entries.map { it.name.lowercase() }),
        Param("place", ParamType.STRING, "For navigate: the saved place, as the person calls it.", required = false),
        Param("text", ParamType.STRING, "For show_notice: what it says.", required = false),
        Param("time", ParamType.STRING, "For time_of_day: 24-hour local time, such as 07:30.", required = false),
        Param(
            "days", ParamType.STRING,
            "For time_of_day: every_day, weekdays, weekends, or days such as mon,wed (default every_day).", required = false,
        ),
        Param("signal", ParamType.STRING, "For signal_crossed, signal_on and signal_off: the signal id.", required = false),
        Param(
            "direction",
            ParamType.STRING,
            "For signal_crossed.",
            required = false,
            allowed = listOf("above", "below")
        ),
        Param(
            "threshold", ParamType.NUMBER,
            "For signal_crossed: the number as the person said it, in threshold_unit.", required = false,
        ),
        Param(
            "threshold_unit", ParamType.STRING,
            "The unit of threshold. Without it the signal's own is meant: km/h, km, °C or %.", required = false,
            allowed = ExprUnit.entries.filter { it != ExprUnit.MIN }.map { it.symbol },
        ),
        Param("condition", ParamType.STRING, "An optional condition such as 'fuel_level < 20 %'.", required = false),
        Param("cooldown_s", ParamType.INTEGER, "Least seconds between runs (default 60).", required = false),
        Param("once_per_trip", ParamType.BOOLEAN, "At most once per car session.", required = false),
    )
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("rule_id", "state", "fingerprint", "trigger", "limits")
    override val ownMessages = true

    private class Draft(val rule: AutomationRule, val preview: RulePreview)

    private val drafts = LinkedHashMap<String, Draft?>()

    private fun draft(args: ToolArgs, ctx: ToolContext): Draft? = drafts.getOrPut(ctx.requestId) {
        while (drafts.size > 16) drafts.remove(drafts.keys.first())
        val trigger = when (args.string("trigger")) {
            "became_parked" -> Trigger.BecameParked()
            "started_driving" -> Trigger.StartedDriving()
            "car_connected" -> Trigger.CarConnected
            "car_disconnected" -> Trigger.CarDisconnected
            "gets_dark" -> Trigger.LightChanged(dark = true)
            "gets_light" -> Trigger.LightChanged(dark = false)
            "signal_on" -> Trigger.SignalSwitched(args.string("signal") ?: return@getOrPut null, on = true)
            "signal_off" -> Trigger.SignalSwitched(args.string("signal") ?: return@getOrPut null, on = false)
            "time_of_day" -> Trigger.TimeOfDay(
                minuteOfDay(args.string("time")) ?: return@getOrPut null,
                weekdays(args.string("days")) ?: return@getOrPut null,
            )

            else -> {
                val signal = args.string("signal") ?: return@getOrPut null
                Trigger.SignalCrossed(
                    signal,
                    if (args.string("direction") == "below") Trigger.Direction.BELOW else Trigger.Direction.ABOVE,
                    inSignalUnit(args.double("threshold") ?: return@getOrPut null, signal, args.string("threshold_unit"))
                        ?: return@getOrPut null,
                )
            }
        }
        val action = when (args.string("action")) {
            ScreenEditorActionExecutor.OPEN_APP -> {
                val app = args.app("app") ?: return@getOrPut null
                val installed = apps?.installed()?.firstOrNull { it.packageName == app.packageName }
                val mode = installed?.let { ReferenceResolver.bestMode(it) }?.name?.lowercase() ?: "shortcut"
                anytime(ScreenEditorActionExecutor.OPEN_APP, "package" to app.packageName, "label" to app.label, "mode" to mode)
            }

            ScreenEditorActionExecutor.FULL_SCREEN -> {
                val app = args.app("app") ?: return@getOrPut null
                anytime(ScreenEditorActionExecutor.FULL_SCREEN, "package" to app.packageName, "label" to app.label)
            }

            ScreenEditorActionExecutor.SWITCH_SCREEN ->
                anytime(ScreenEditorActionExecutor.SWITCH_SCREEN, "name" to (args.string("screen") ?: return@getOrPut null))

            ScreenEditorActionExecutor.SET_THEME ->
                anytime(ScreenEditorActionExecutor.SET_THEME, "mode" to (args.string("theme") ?: return@getOrPut null))

            "navigate" -> anytime("navigate", "place" to (args.string("place") ?: return@getOrPut null))
            "show_notice" -> anytime("show_notice", "text" to (args.string("text")?.take(120) ?: return@getOrPut null))
            else -> anytime(args.string("action") ?: return@getOrPut null)
        }
        val name = args.string("name")!!.take(48)
        val rule = AutomationRule(
            id = uniqueId(name),
            name = name,
            trigger = trigger,
            conditions = listOfNotNull(args.string("condition")?.let { Condition.Expr(it) }),
            actions = listOf(action),
            limits = Limits((args.long("cooldown_s") ?: 60) * 1000, args.bool("once_per_trip") ?: false),
        )
        Draft(rule, host.units.say(host.engine.preview(rule)))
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
    private fun inSignalUnit(amount: Double, signal: String, unit: String?): Double? {
        val given = ExprUnit.parse(unit ?: return amount) ?: return null
        val measured = runCatching { SignalId(signal) }.getOrNull()?.let { host.signals[it] }?.unit ?: return null
        val own = ExprNames.exprUnitOf(measured)
        return if (given.dimension == own.dimension) own.fromBase(given.toBase(amount)) else null
    }

    private fun uniqueId(name: String): String = RuleDraft.newId(name, host.engine.rules().map { it.id }.toSet())

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val d = draft(args, ctx)
        return Assessment(
            driving = Capability.AUTOMATION_EDITING,
            // A rule that can't be approved is not shown for approval; execution reports the reasons instead.
            consequence = d?.takeIf { it.preview.problems.isEmpty() && !host.editorOpen }?.let {
                Consequence(
                    ConsequenceKind.APPROVE_AUTOMATION,
                    "Approve this automation:\n" + it.preview.text()
                )
            },
            noConsequenceBecause = when {
                d == null || d.preview.problems.isNotEmpty() -> "It can't be saved, so there is nothing to approve."
                host.editorOpen -> "It only opens in the editor, where the person turns it on."
                else -> null
            },
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val d = draft(args, ctx) ?: return ctx.result(
            this,
            ResultStatus.REJECTED,
            "That automation is missing something: what its trigger or its action needs, such as an app, a saved layout, " +
                    "a place, a time, or a reading and a level.",
        )
        if (host.editorOpen) {
            host.openInEditor(d.rule)
            return ctx.result(
                this, ResultStatus.OK, "I've written it down for you. Check it on this screen and turn it on there.",
                facts = mapOf("state" to JsonPrimitive("in_editor"), "trigger" to JsonPrimitive(d.preview.trigger)),
                dataFacts = mapOf("preview" to JsonPrimitive(d.preview.text())),
            )
        }
        if (d.preview.problems.isNotEmpty()) {
            return ctx.result(
                this, ResultStatus.REJECTED,
                "That automation can't be saved. ${d.preview.problems.joinToString(" ") { sentenceOf(it) }}",
                outsideWords = true,
            )
        }
        val engine = host.engine
        when (val c = engine.propose(d.rule)) {
            is RuleChange.Changed -> Unit
            is RuleChange.Invalid -> return ctx.result(
                this,
                ResultStatus.REJECTED,
                "That automation can't be saved. ${c.problems.joinToString(" ") { sentenceOf(it.message) }}",
                outsideWords = true,
            )

            else -> return ctx.result(this, ResultStatus.REJECTED, "That automation couldn't be saved.")
        }
        return when (engine.approve(d.rule.id, d.preview.fingerprint, "user")) {
            is RuleChange.Changed -> ctx.result(
                this, ResultStatus.OK, "The automation is on.",
                facts = mapOf(
                    "rule_id" to JsonPrimitive(d.rule.id),
                    "state" to JsonPrimitive("approved"),
                    "fingerprint" to JsonPrimitive(d.preview.fingerprint),
                    "trigger" to JsonPrimitive(d.preview.trigger),
                    "limits" to JsonPrimitive(d.preview.limits),
                ),
                dataFacts = mapOf("preview" to JsonPrimitive(d.preview.text())),
            )

            else -> {
                engine.delete(d.rule.id)
                ctx.result(this, ResultStatus.REJECTED, "It wasn't approved, so I removed the draft.")
            }
        }
    }
}

class AutomationListTool(private val host: AutomationHost) : Tool {
    override val name = "automation_list"
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    override val description = "List the automations with their state (approved, paused, unapproved) and trigger."
    override val params = emptyList<Param>()
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("state", "trigger")
    override val outsideFields = setOf("name", "actions")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val items = host.engine.rules().map { r ->
            val p = host.units.say(RulePreviewer.preview(r, host.signals, host.executor))
            ResultItem(
                id = r.id, kind = "automation",
                fields = mapOf(
                    "name" to JsonPrimitive(r.name),
                    "state" to JsonPrimitive(p.state.name.lowercase()),
                    "trigger" to JsonPrimitive(p.trigger),
                    "actions" to JsonArray(p.actions.map { JsonPrimitive(it) }),
                ),
            )
        }
        return ctx.result(
            this,
            if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            "${items.size} automations.",
            items = items,
            selectable = true
        )
    }
}

class AutomationExplainTool(private val host: AutomationHost) : Tool {
    override val name = "automation_explain"
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    override val description =
        "Explain why an automation ran or why it is idle right now, from the engine's own records."
    override val params = listOf(ruleParam)
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("rule_id", "outcome", "reasons", "decision_codes", "last_run_status")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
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

class AutomationPauseTool(private val host: AutomationHost) : Tool {
    override val name = "automation_pause"
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    override val description = "Pause or resume an automation."
    override val params = listOf(ruleParam, Param("paused", ParamType.BOOLEAN, "True to pause, false to resume."))
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.CHANGE
    override val ownFields = setOf("rule_id", "paused", "saved", "failure")
    override val ownMessages = true

    override fun assess(args: ToolArgs, ctx: ToolContext) = Assessment(driving = Capability.AUTOMATION_EDITING)

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val (rule, ask) = ruleOrAsk(host, args, ctx)
        if (rule == null) return ask!!
        val pause = args.bool("paused") ?: true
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
}

class AutomationDeleteTool(private val host: AutomationHost) : Tool {
    override val name = "automation_delete"
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    override val description = "Delete an automation (asks for confirmation)."
    override val params = listOf(ruleParam)
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("rule_id", "saved", "failure")
    override val ownMessages = true

    /** The rule each call's question named. Only that one is deleted, whichever one the same words mean by then. */
    private val confirmed = Assessed<AutomationRule>()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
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

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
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

class AutomationDryRunTool(private val host: AutomationHost) : Tool {
    override val name = "automation_dry_run"
    override val plain = AUTOMATION_WORDS
    override val outsideText = OutsideText.NAMES
    override val description =
        "Replay a named synthetic drive against an automation and report what would have fired and why. Nothing is executed."
    override val params = listOf(ruleParam, Param("timeline", ParamType.STRING, "The synthetic timeline's name."))
    override val capability = ToolCapability.AUTOMATION
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("rule_id", "would_run_count", "held_back_count", "entries")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val (rule, ask) = ruleOrAsk(host, args, ctx)
        if (rule == null) return ask!!
        val timeline = host.timeline(args.string("timeline")!!)
            ?: return ctx.result(
                this,
                ResultStatus.NEEDS_CLARIFICATION,
                "Which drive?",
                clarification = host.timelineNames.map { Candidate(it, it) })
        val report = DryRun.run(rule, timeline, host.signals)
        val entries: List<JsonElement> = report.entries.map {
            obj("at_ms" to it.atMs, "would_run" to it.wouldRun, "hold_reason" to it.holdReason?.name?.lowercase())
        }
        return ctx.result(
            this,
            ResultStatus.OK,
            "On that drive it would run ${times(report.wouldRunCount)} and be held back ${times(report.heldBackCount)}. Nothing really ran.",
            facts = mapOf(
                "rule_id" to JsonPrimitive(rule.id),
                "would_run_count" to JsonPrimitive(report.wouldRunCount),
                "held_back_count" to JsonPrimitive(report.heldBackCount),
                "entries" to JsonArray(entries),
            ),
        )
    }
}
