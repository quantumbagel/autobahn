// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.UiAction
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.session.LifecycleAware
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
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
import dev.quantumbagel.autobahn.assistant.tool.WINDOW_AWAY
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.pane.InputPermit
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Hard bounds of one app-action run, as data. Cost: an inspect costs [inspectCost], an action (with its observation)
 * [actCost]; the run stops before it would exceed [costBudget].
 */
data class AppActionBounds(
    val maxSteps: Int = 20,
    val maxWallMs: Long = 150_000,
    val maxRetries: Int = 2,
    val maxIdenticalRepeats: Int = 2,
    val costBudget: Int = 44,
    val inspectCost: Int = 1,
    val actCost: Int = 2,
)

/** Why a run ended. */
enum class RunEnd {
    FINISHED,
    MANUAL_TAKEOVER,
    PERMISSION_LOST,
    DISCONNECTED,
    STOPPED,
    STARTED_MOVING,
    PANE_REPLACED,
    PANE_MINIMIZED,
    HANDED_OVER_SENSITIVE,
    STEP_LIMIT,
    TIME_LIMIT,
    COST_LIMIT,
    RETRY_LIMIT,
    REPEAT_LIMIT,
    REPLACED_BY_NEW_RUN,
}


/**
 * Operating an app's UI where a supported and permitted mechanism exists: inspect, choose (the model chooses from the
 * inspected nodes), act, observe. A run is bound to one pane, the pane's attach generation and the window token seen
 * at the start; all three, the control grant and the driving policy are re-checked before every step. The token stands for
 * the app in that place, so a new activity or a dialog of the same app is followed. After each action the port waits,
 * bounded, for the screen to stop changing before it is read. Manual touch in
 * the pane, a lost permission, disconnect, Stop, moving off, or the pane being replaced or minimized end the run (a
 * minimized pane stays attached, so its generation alone would not say so). Password and payment fields and system
 * permission dialogs are never operated: the run stops and hands over to the person.
 * Results say which steps were observed to succeed, so partial success is reported as partial. Typing succeeded only if the
 * field now shows the text ([arrived]). That is checked here on the phone, also when the app's screen is not shared.
 */
class AppActionTool(
    private val control: AppControlPort,
    private val host: DashboardHost,
    private val clock: Clock,
    val bounds: AppActionBounds = AppActionBounds(),
    private val metrics: AssistantMetrics? = null,
) : Tool, LifecycleAware {
    override val name = "app_action"
    override val plain = PlainWords("The app was used.", "using the app") { r ->
        val steps = (r.facts["steps"] as? JsonArray)?.size
        when {
            r.status == ResultStatus.EMPTY -> "No action was taken inside the app."
            steps == null -> null
            steps > 0 -> "${(r.facts["observed_successes"] as? JsonPrimitive)?.content ?: 0} of $steps steps in the app worked."
            r.status == ResultStatus.OK -> "I checked the app. No action was taken inside it."
            else -> null
        }
    }
    override val outsideText = OutsideText.APP_SCREEN
    override val laterStepsNeedIt = true
    override val description =
        "Operate an app in a window, for what no other tool does. Not for starting a route, playing, pausing or skipping, or moving windows. The app has to be on screen first: open its window if it isn't. inspect starts a run, act uses one control and returns the updated screen, finish ends the run. Use only actions listed on the latest node. To search, click search if needed, type into the editable field, then submit that field: typing alone searches nothing. Submit elsewhere only when requested. Verify the requested outcome before finishing; a changed screen alone is not proof."
    override val params = listOf(
        Param("op", ParamType.STRING, "The step.", allowed = listOf("inspect", "act", "finish")),
        Param(
            "app",
            ParamType.STRING,
            "For inspect: the app.",
            required = false,
            ref = RefKind.APP
        ),
        Param(
            "pane",
            ParamType.STRING,
            "For inspect, instead of app: its pane.",
            required = false,
            ref = RefKind.PANE
        ),
        Param("node", ParamType.STRING, "For act: the control's id.", required = false),
        Param(
            "action",
            ParamType.STRING,
            "For act.",
            required = false,
            allowed = UiActionKind.entries.map { it.name.lowercase() }),
        Param("text", ParamType.STRING, "For type.", required = false),
    )
    override val capability = ToolCapability.APP_CONTROL
    override val sensitivity = Sensitivity.CHANGE
    override val ownFields = setOf(
        "role", "actions", "needs_confirmation", "behind", "run_id", "pane", "pane_generation", "app", "steps",
        "observed_successes", "cost_used", "cost_budget", "screen_shared", "ended", "detail", "unsupported_reason",
    )
    override val outsideFields = setOf("label")
    override val ownMessages = true

    /** Identical steps are legitimate (scroll twice); [AppActionBounds.maxIdenticalRepeats] bounds them. */
    override val repeatable = true

    /** Only the app's present screen is worth reading; an earlier one would be acted on by mistake. */
    override val latestOnly = true

    /** Looking at the app changes nothing in it. */
    override fun changed(result: ToolResult): Boolean = (result.facts["steps"] as? JsonArray)?.isNotEmpty() == true

    private class Step(val n: Int, val action: String, val node: String?, val observed: Boolean)

    private inner class Run(val id: String, val binding: PaneBinding, val startedAtMs: Long) {
        val steps = ArrayList<Step>()
        var cost = 0
        var retries = 0
        var lastKey: String? = null
        var repeats = 0
        var lastScreen: AppScreen? = null

        /** What this run typed last. Typing over it loses nothing of the person's. */
        var typed: String? = null
        var stepCount = 0
        var ended: RunEnd? = null
            set(value) {
                if (field == null && value != null) {
                    // Keep the step counts for the report, not the inspected labels or previous typed text.
                    lastScreen = null
                    lastKey = null
                    typed = null
                    control.release(binding)
                    metrics?.journal?.note(Noted.RUN_ENDED) {
                        mapOf("run_id" to id, "why" to value, "package" to binding.packageName, "steps" to steps.size, "worked" to steps.count { it.observed })
                    }
                }
                field = value
            }
    }

    private var run: Run? = null
    private var runs = 0

    /**
     * Apps in which something was typed that the person didn't say. It stays in the app when a run or a request is over, so
     * this does too, until it is sent.
     */
    private val unsaid = HashSet<String>()

    /** The active run's binding, for tests and the UI. */
    val activeBinding: PaneBinding? get() = run?.takeIf { it.ended == null }?.binding

    override fun onCancelled(cause: CancelCause) {
        val end = when (cause) {
            CancelCause.STOP, CancelCause.END, CancelCause.TALK_BARGE_IN -> RunEnd.STOPPED
            CancelCause.DISCONNECT -> RunEnd.DISCONNECTED
            CancelCause.PERMISSION_LOST -> RunEnd.PERMISSION_LOST
            CancelCause.STARTED_MOVING -> RunEnd.STARTED_MOVING
            CancelCause.MANUAL_TAKEOVER -> RunEnd.MANUAL_TAKEOVER
            CancelCause.PANE_REPLACED -> RunEnd.PANE_REPLACED
            CancelCause.TIMEOUT -> RunEnd.TIME_LIMIT
            else -> return
        }
        run?.let { if (it.ended == null) it.ended = end }
    }

    override fun onUserTouch(pane: PaneId) {
        run?.let { if (it.ended == null && it.binding.pane == pane) it.ended = RunEnd.MANUAL_TAKEOVER }
    }

    override fun availability(): Availability = control.off?.let(Availability::Unavailable) ?: Availability.Available

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val pkg = run?.takeIf { it.ended == null && args.string("op") != "inspect" }?.binding?.packageName
            ?: args.app("app")?.packageName
            ?: args.pane("pane")?.let { (host.editor.live.layout.content(it) as? PaneContent.App)?.packageName }
            ?: run?.binding?.packageName
        // An app nothing here can operate is not worth a question: the call itself says why.
        val operable = pkg != null && host.lock.away() == null && control.availability(pkg) is ControlAvailability.Available && !outOfReach(args, pkg)
        return Assessment(
            app = pkg, needsControlGrant = operable, readsScreen = true, driving = Capability.ARBITRARY_APP_INTERACTION,
        )
    }

    /** Where [pkg] is shown it can't be operated, now or in a moment. */
    private fun outOfReach(args: ToolArgs, pkg: String): Boolean {
        val pane = args.pane("pane") ?: windowOf(pkg) ?: return false
        val app = host.editor.live.layout.content(pane) as? PaneContent.App ?: return false
        return (control.reach(pane, app) as? ControlAvailability.Unavailable)?.passing == false
    }

    private fun windowOf(pkg: String): PaneId? =
        host.view().panes.firstOrNull { (it.content as? PaneContent.App)?.packageName == pkg }?.id

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = when (args.string("op")) {
        "inspect" -> inspect(args, ctx)
        "act" -> act(args, ctx)
        else -> finish(ctx, RunEnd.FINISHED)
    }

    private suspend fun inspect(args: ToolArgs, ctx: ToolContext): ToolResult {
        val current = run?.takeIf { it.ended == null && args.app("app") == null && args.pane("pane") == null } ?: start(
            args,
            ctx
        ).let { (r, failure) ->
            failure?.let { return it }
            r!!
        }
        precheck(current, ctx, bounds.inspectCost)?.let { return it }
        current.cost += bounds.inspectCost
        current.stepCount++
        metrics?.count(Counter.APP_ACTION_STEPS)
        val screen = control.inspect(current.binding) ?: return end(current, ctx, RunEnd.PANE_REPLACED)
        if (screen.windowToken != current.binding.windowToken) return end(current, ctx, RunEnd.PANE_REPLACED)
        handOverIfSensitive(current, screen, ctx)?.let { return it }
        current.lastScreen = screen
        return observation(current, screen, ctx, "I can see ${screen.nodes.size} controls.")
    }

    private suspend fun act(args: ToolArgs, ctx: ToolContext): ToolResult {
        val current = run ?: return ctx.result(this, ResultStatus.REJECTED, "Look at the app first.")
        // A run that ended (takeover, a limit, a handover...) keeps answering with its end report until a new inspect.
        if (current.ended != null) return ended(current, ctx)
        precheck(current, ctx, bounds.actCost)?.let { return it }
        val screen = current.lastScreen ?: return ctx.result(this, ResultStatus.REJECTED, "Look at the app first.")
        val kind = args.string("action")
            ?.let { a -> UiActionKind.entries.firstOrNull { it.name.equals(a, ignoreCase = true) } }
            ?: return ctx.result(this, ResultStatus.REJECTED, "Which action?")
        val nodeId = args.string("node")
        val node = nodeId?.let { id -> screen.nodes.firstOrNull { it.id == id } }
        // Each app result supersedes the previous controls in model history. Keep them available to replan
        // when we reject a step locally, before anything has been sent to the app.
        if (kind != UiActionKind.BACK && node == null || node != null && kind !in node.actions) {
            val reason = if (node == null) "I can't find that control." else "That control doesn't support that."
            return observation(
                current, screen, ctx,
                "$reason Nothing was sent. Choose a control that supports ${kind.name.lowercase()} or inspect again if needed.",
                status = ResultStatus.REJECTED,
            )
        }
        if (node?.sensitive != null) return end(
            current,
            ctx,
            RunEnd.HANDED_OVER_SENSITIVE,
            node.sensitive.name.lowercase()
        )
        // The identical-repeat bound comes first, so the person is never asked to confirm a step that will not run.
        val key = "${kind.name}|${node?.id}|${args.string("text")}"
        val repeats = if (key == current.lastKey) current.repeats + 1 else 0
        if (repeats >= bounds.maxIdenticalRepeats) {
            current.repeats = repeats
            return end(current, ctx, RunEnd.REPEAT_LIMIT)
        }
        // Asked now: the inspection after the step replaces the one that [screen] is from.
        val empty = if (kind == UiActionKind.TYPE) control.emptyFields(current.binding) else emptySet()
        val text = args.string("text")
        val consequence = consequence(current, kind, node, text, empty, ctx.userText)
        if (consequence != null) {
            if (!ctx.confirm(consequence)) {
                return ctx.result(
                    this,
                    ResultStatus.DECLINED,
                    "Not confirmed. Nothing was done in the app.",
                    facts = report(current)
                )
            }
            precheck(current, ctx, bounds.actCost)?.let { return it }
        }
        current.repeats = repeats
        current.lastKey = key
        current.cost += bounds.actCost
        current.stepCount++
        metrics?.count(Counter.APP_ACTION_STEPS)
        val outcome = control.act(current.binding, UiAction(kind, node?.id, text))
        // Also where the app was gone before it could show what it took.
        if (kind == UiActionKind.TYPE && outcome != ActOutcome.Stale && outcome !is ActOutcome.Refused) {
            current.typed = text
            if (!ctx.dictated(text)) unsaid += current.binding.packageName
        }
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled.", facts = report(current))
        when (outcome) {
            ActOutcome.Gone -> return end(current, ctx, RunEnd.PANE_REPLACED)
            ActOutcome.Stale -> return lookAgain(current, ctx)
            is ActOutcome.Refused -> {
                current.steps += Step(current.steps.size + 1, kind.name.lowercase(), node?.id, observed = false)
                if (++current.retries > bounds.maxRetries) return end(current, ctx, RunEnd.RETRY_LIMIT)
                return ctx.result(
                    this,
                    ResultStatus.REJECTED,
                    "The app refused. ${sentenceOf(outcome.reason)}",
                    facts = report(current)
                )
            }

            ActOutcome.Done -> Unit
        }
        if (minimized(current)) {
            current.steps += Step(current.steps.size + 1, kind.name.lowercase(), node?.id, observed = false)
            return end(current, ctx, RunEnd.PANE_MINIMIZED)
        }
        control.settle(current.binding)
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled.", facts = report(current))
        if (current.ended != null) return ended(current, ctx)
        val after = control.inspect(current.binding)
        if (after == null || after.windowToken != current.binding.windowToken) {
            current.steps += Step(current.steps.size + 1, kind.name.lowercase(), node?.id, observed = false)
            return end(current, ctx, RunEnd.PANE_REPLACED)
        }
        val typing = kind == UiActionKind.TYPE
        val worked = if (typing) arrived(node, args.string("text"), screen, empty, after) else after != screen
        current.steps += Step(current.steps.size + 1, kind.name.lowercase(), node?.id, observed = worked)
        if (worked && kind == UiActionKind.CLICK && InAppActions.sends(node?.label)) unsaid -= current.binding.packageName
        current.lastScreen = after
        handOverIfSensitive(current, after, ctx)?.let { return it }
        return observation(
            current, after, ctx,
            when {
                typing && worked && node?.role == InAppActions.SEARCH_FIELD ->
                    "The field shows the text. It isn't submitted: do that to search, unless the results are on the screen already."
                typing && worked -> "The field shows the text. It isn't submitted."
                typing -> "I tried to type it, but didn't see exactly that text arrive in the field."
                worked -> "Done. The app changed."
                else -> "Done, but I saw no change."
            },
            status = if (worked) ResultStatus.OK else ResultStatus.PARTIAL,
        )
    }

    /**
     * Whether [text] was seen to arrive in [field]: one more text field shows exactly it than [before], and that is the
     * field itself. Where the field's id now names no text field (a list of suggestions opened over it), it is the only one
     * that shows the text, if it is of the same kind. A field that showed the text already proves nothing, unless it was one
     * of the [empty] ones, whose label is only a name.
     */
    private fun arrived(field: UiNode?, text: String?, before: AppScreen, empty: Set<String>, after: AppScreen): Boolean {
        if (field == null || text == null) return false
        fun AppScreen.showing() = nodes.filter { UiActionKind.TYPE in it.actions && it.label?.trim() == text }
        val showing = after.showing()
        val had = before.showing().filter { it.id !in empty }
        if (had.any { it.id == field.id } || showing.size <= had.size) return false
        val there = after.nodes.firstOrNull { it.id == field.id && UiActionKind.TYPE in it.actions }
        return if (there != null) there in showing else showing.singleOrNull()?.role == field.role
    }

    /** The control moved or changed between looking and acting. Nothing was done, and the model gets the new screen. */
    private suspend fun lookAgain(r: Run, ctx: ToolContext): ToolResult {
        val screen = control.inspect(r.binding) ?: return end(r, ctx, RunEnd.PANE_REPLACED)
        r.lastScreen = screen
        // The step did not happen, so asking for it again is not a repeat.
        r.lastKey = null
        handOverIfSensitive(r, screen, ctx)?.let { return it }
        return observation(
            r, screen, ctx, "The app's screen changed first, so nothing was done. This is how it looks now.",
            status = ResultStatus.REJECTED,
        )
    }

    /**
     * What the person has to agree to before this step; null when code positively classifies it as benign ([InAppActions]) and
     * nothing is lost by it. [empty]: the fields that show no text of their own.
     *
     * The question is shown on this phone only and never sent to the provider, so it names the control by its own label even
     * when screen sharing is off: the person must know exactly what they approve.
     */
    private fun consequence(r: Run, kind: UiActionKind, node: UiNode?, text: String?, empty: Set<String>, userText: String): Consequence? {
        val app = r.binding.packageName
        val does = InAppActions.classify(kind, node, text, userText)
        val draft = node?.takeIf { kind == UiActionKind.TYPE && it.role != InAppActions.SEARCH_FIELD && it.id !in empty }
            ?.label?.trim()?.takeIf { it.isNotEmpty() && it != text && it != r.typed }
        if (draft != null) {
            return Consequence(
                ConsequenceKind.REPLACE_CONTENT,
                "Replace \"$draft\" with \"${text.orEmpty()}\" in ${appName(r)}. What's there now is lost.",
                app, also = setOfNotNull(does),
            )
        }
        if (does == null) return null
        val enter = kind == UiActionKind.SUBMIT
        // Whatever sends or calls, and whatever code can't tell from it.
        val maySend = enter || does == ConsequenceKind.SEND_MESSAGE || does == ConsequenceKind.PLACE_CALL ||
                kind == UiActionKind.CLICK && does == ConsequenceKind.UNCLASSIFIED_APP_ACTION
        val going = if (maySend) r.lastScreen?.let { Outgoing.of(it, node, does, control.emptyFields(r.binding), r.typed) } else null
        return Consequence(
            does, going?.words(does, whatWillHappen(r, kind, node, text), appName(r)) ?: whatWillHappen(r, kind, node, text), app,
            also = if (enter) setOf(ConsequenceKind.SEND_MESSAGE) else emptySet(),
            // On an app's screen nearly everything is a stranger's text. That is no reason to ask before something plays there: "open
            // episode 2" means it, and a word ends it. Whoever wants to be asked about playing still is.
            askedFor = does == ConsequenceKind.START_NAVIGATION && NavigationIntent.asked(userText) ||
                    does == ConsequenceKind.START_PLAYBACK_UNASKED && !PlayIntent.forbidden(userText),
            // Nobody is asked about a chat the person named. One that can't be seen, or is another, may be the wrong one.
            // What a button without a known word does is a step like any other: that it may send too is said, and theirs to choose.
            always = maySend && app in unsaid || does != ConsequenceKind.UNCLASSIFIED_APP_ACTION && going?.knownBy(userText) == false ||
                    does == ConsequenceKind.START_PLAYBACK_UNASKED && PlayIntent.forbidden(userText),
        )
    }

    private fun appName(r: Run): String =
        host.editor.live.layout.content(r.binding.pane)?.let { host.label(it) } ?: r.binding.packageName

    /** Exactly the step that will be taken, in words: the verb, the control by its label, and the app by its name. */
    private fun whatWillHappen(r: Run, kind: UiActionKind, node: UiNode?, text: String?): String {
        val app = appName(r)
        val control =
            node?.label?.let { "\"$it\"" } ?: node?.let { "an unlabelled ${it.role}" } ?: "the app"
        return when (kind) {
            UiActionKind.CLICK -> "Tap $control in $app."
            UiActionKind.TYPE -> "Type \"${text.orEmpty()}\" into $control in $app."
            UiActionKind.SUBMIT -> "Press Enter in $control in $app."
            UiActionKind.SCROLL_FORWARD -> "Scroll $control forward in $app."
            UiActionKind.SCROLL_BACKWARD -> "Scroll $control back in $app."
            UiActionKind.BACK -> "Go back in $app."
        }
    }

    private suspend fun start(args: ToolArgs, ctx: ToolContext): Pair<Run?, ToolResult?> {
        run?.let { if (it.ended == null) it.ended = RunEnd.REPLACED_BY_NEW_RUN }
        val view = host.view()
        val pane = args.pane("pane") ?: args.app("app")?.let { windowOf(it.packageName) } ?: return null to ctx.result(this, ResultStatus.REJECTED, "That app isn't open in a window on your layout.")
        val app = view.pane(pane)?.content as? PaneContent.App
            ?: return null to ctx.result(this, ResultStatus.REJECTED, "That window doesn't show an app.")
        when (val a = control.availability(app.packageName)) {
            is ControlAvailability.Unavailable -> return null to ctx.result(
                this, ResultStatus.UNSUPPORTED, "I can't operate that app here. ${sentenceOf(a.reason)}",
                facts = mapOf("app" to JsonPrimitive(app.packageName), "unsupported_reason" to JsonPrimitive(a.reason)),
            )

            is ControlAvailability.Available -> Unit
        }
        behindLock(ctx)?.let { return null to it }
        if (view.pane(pane)?.minimized == true) {
            return null to ctx.result(this, ResultStatus.REJECTED, WINDOW_AWAY)
        }
        // An app that was just opened gets a moment to appear. One the mechanism cannot see is refused with the reason.
        val token = control.awaitWindow(pane)
        if (token == null) (control.reach(pane, app) as? ControlAvailability.Unavailable)?.let { u ->
            return null to ctx.result(
                this, ResultStatus.UNSUPPORTED, "I can't operate ${host.label(app)} here. ${sentenceOf(u.reason)}",
                facts = mapOf("app" to JsonPrimitive(app.packageName), "unsupported_reason" to JsonPrimitive(u.reason)),
                outsideWords = true,
            )
        }
        val runtime = host.panes
        val generation = if (runtime == null) control.generation(pane) ?: 0L else when (val permit = runtime.inputPermit(pane)) {
            is InputPermit.Granted -> permit.generation.value
            is InputPermit.Denied -> return null to ctx.result(
                this,
                ResultStatus.REJECTED,
                sentenceOf(permit.reason)
            )
        }
        if (token == null) return null to ctx.result(
            this,
            ResultStatus.REJECTED,
            if (app.mode == HostingMode.EMBEDDED) "${host.label(app)} isn't in front in its window."
            else "${host.label(app)} isn't open in front on your phone.",
            outsideWords = true,
        )
        val r = Run("run-${++runs}", PaneBinding(pane, generation, token, app.packageName), clock.nowMillis())
        run = r
        return r to null
    }

    /** No app shows, takes a touch or can be read behind the phone's lock. A run goes on after it. */
    private fun behindLock(ctx: ToolContext, facts: Map<String, JsonElement> = emptyMap()): ToolResult? = host.lock.away()?.let {
        ctx.result(this, ResultStatus.UNAVAILABLE, "${it.todo} first. Nothing was done in the app.", facts = facts + it.fact())
    }

    private fun minimized(r: Run): Boolean = host.editor.live.layout.isMinimized(r.binding.pane)

    /** Everything re-checked before a step. Returns a result when the run must not continue. */
    private fun precheck(r: Run, ctx: ToolContext, cost: Int): ToolResult? {
        r.ended?.let { return ended(r, ctx) }
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled.", facts = report(r))
        if (!ctx.permissions.controlGranted(r.binding.packageName)) return end(r, ctx, RunEnd.PERMISSION_LOST)
        val content = host.editor.live.layout.content(r.binding.pane) as? PaneContent.App
        if (content?.packageName != r.binding.packageName) return end(r, ctx, RunEnd.PANE_REPLACED)
        if (minimized(r)) return end(r, ctx, RunEnd.PANE_MINIMIZED)
        behindLock(ctx, report(r))?.let { return it }
        val runtime = host.panes
        val generation =
            if (runtime == null) control.generation(r.binding.pane) ?: 0L else runtime.status(r.binding.pane)?.generation?.value
        if (generation != r.binding.generation) return end(r, ctx, RunEnd.PANE_REPLACED)
        if (control.windowToken(r.binding.pane) != r.binding.windowToken) return end(r, ctx, RunEnd.PANE_REPLACED)
        if (r.stepCount >= bounds.maxSteps) return end(r, ctx, RunEnd.STEP_LIMIT)
        if (clock.nowMillis() - r.startedAtMs > bounds.maxWallMs) return end(r, ctx, RunEnd.TIME_LIMIT)
        if (r.cost + cost > bounds.costBudget) return end(r, ctx, RunEnd.COST_LIMIT)
        return null
    }

    private fun handOverIfSensitive(r: Run, screen: AppScreen, ctx: ToolContext): ToolResult? {
        metrics?.journal?.note(Noted.SCREEN, call = ctx.callId) { mapOf("run_id" to r.id, "screen" to screen) }
        val sensitive = screen.nodes.firstOrNull { it.sensitive != null } ?: return null
        return end(r, ctx, RunEnd.HANDED_OVER_SENSITIVE, sensitive.sensitive!!.name.lowercase())
    }

    private fun observation(
        r: Run,
        screen: AppScreen,
        ctx: ToolContext,
        message: String,
        status: ResultStatus = ResultStatus.OK
    ): ToolResult {
        val share = ctx.permissions.shareGranted(r.binding.packageName)
        val items = screen.nodes.map { n ->
            val fields = linkedMapOf<String, JsonElement>(
                "role" to JsonPrimitive(n.role),
                "actions" to JsonArray(n.actions.map { JsonPrimitive(it.name.lowercase()) }),
                "needs_confirmation" to JsonPrimitive(n.consequence != null),
            )
            if (n.behind) fields["behind"] = JsonPrimitive(true)
            if (share && n.label != null) fields["label"] = JsonPrimitive(n.label)
            ResultItem(n.id, "ui_node", fields, appContentOf = r.binding.packageName)
        }
        val withheld = if (share) "" else " I can't read the app's text because screen sharing is off for it."
        return ctx.result(
            this,
            status,
            message + withheld,
            items = items,
            facts = report(r) + ("screen_shared" to JsonPrimitive(share))
        )
    }

    private fun finish(ctx: ToolContext, end: RunEnd): ToolResult {
        val r = run ?: return ctx.result(this, ResultStatus.REJECTED, "There's nothing to finish.")
        return end(r, ctx, end)
    }

    private fun end(r: Run, ctx: ToolContext, why: RunEnd, detail: String? = null): ToolResult {
        if (r.ended == null) r.ended = why
        if (why == RunEnd.HANDED_OVER_SENSITIVE) metrics?.count(Counter.APP_ACTION_HANDOVERS)
        return ended(r, ctx, detail)
    }

    private fun ended(r: Run, ctx: ToolContext, detail: String? = null): ToolResult {
        val why = r.ended ?: RunEnd.FINISHED
        val observed = r.steps.count { it.observed }
        val status = when {
            why == RunEnd.FINISHED && r.steps.isNotEmpty() && observed == r.steps.size -> ResultStatus.OK
            why == RunEnd.FINISHED && r.steps.isEmpty() -> ResultStatus.EMPTY
            observed > 0 -> ResultStatus.PARTIAL
            why == RunEnd.FINISHED -> ResultStatus.PARTIAL
            else -> ResultStatus.CANCELLED
        }
        val words = when (why) {
            RunEnd.FINISHED -> "Finished."
            RunEnd.HANDED_OVER_SENSITIVE -> "Stopped. Over to you. The app is showing a ${detail ?: "sensitive"} control, and I never operate those."
            RunEnd.MANUAL_TAKEOVER -> "Stopped because you touched the app."
            RunEnd.PERMISSION_LOST -> "Stopped. Permission to control the app was turned off."
            RunEnd.PANE_REPLACED -> "Stopped. The app's window changed."
            RunEnd.PANE_MINIMIZED -> "Stopped. The app's window was minimized."
            RunEnd.STEP_LIMIT -> "Stopped. That took too many steps."
            RunEnd.TIME_LIMIT -> "Stopped. That took too long."
            RunEnd.COST_LIMIT -> "Stopped. That was getting too long."
            RunEnd.RETRY_LIMIT -> "Stopped. The app kept refusing."
            RunEnd.REPEAT_LIMIT -> "Stopped. I was repeating the same step."
            RunEnd.REPLACED_BY_NEW_RUN -> "Stopped. A new task started."
            RunEnd.DISCONNECTED -> "Stopped. The connection ended."
            RunEnd.STOPPED -> "Stopped."
            RunEnd.STARTED_MOVING -> "Stopped. The car started moving."
        }
        return ctx.result(
            this, status,
            "$words I saw $observed of ${r.steps.size} actions work." +
                    if (r.steps.lastOrNull()?.action == UiActionKind.TYPE.name.lowercase()) " The last text was typed and not submitted." else "",
            facts = report(r) + mapOf(
                "ended" to JsonPrimitive(why.name.lowercase()),
                "detail" to (detail?.let { JsonPrimitive(it) } ?: JsonNull)),
        )
    }

    private fun report(r: Run): Map<String, JsonElement> = mapOf(
        "run_id" to JsonPrimitive(r.id),
        "pane" to JsonPrimitive(r.binding.pane.value),
        "pane_generation" to JsonPrimitive(r.binding.generation),
        "app" to JsonPrimitive(r.binding.packageName),
        "steps" to JsonArray(r.steps.map {
            obj(
                "n" to it.n,
                "action" to it.action,
                "node" to it.node,
                "observed" to it.observed
            )
        }),
        "observed_successes" to JsonPrimitive(r.steps.count { it.observed }),
        "cost_used" to JsonPrimitive(r.cost),
        "cost_budget" to JsonPrimitive(bounds.costBudget),
    )
}
