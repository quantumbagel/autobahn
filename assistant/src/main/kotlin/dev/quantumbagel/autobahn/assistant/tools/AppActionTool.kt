// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.gate.SensitiveApps
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.toJson
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.ActOutcome
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.PaneBinding
import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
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
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.WINDOW_AWAY
import dev.quantumbagel.autobahn.assistant.tool.WayTaken
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.ways.SearchDoors
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.arrange.WindowSize
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.pane.InputPermit
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Hard bounds of one app-action run, as data. Cost: an inspect costs [inspectCost], an action (with its observation)
 * [actCost]; the run stops before it would exceed [costBudget].
 */
data class AppActionBounds(
    /** Of a run. A long job (a playlist of six songs) takes about forty; one that gets nowhere ends long before, see [maxIdleMs]. */
    val maxSteps: Int = 60,
    val maxWallMs: Long = 220_000,
    /** So long a request goes on in an app without getting anywhere new. What the person takes to answer doesn't count. */
    val maxIdleMs: Long = 25_000,
    val maxRetries: Int = 2,
    val maxIdenticalRepeats: Int = 2,
    val costBudget: Int = 130,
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

    /** The same screens came round again, also after another way was tried. */
    CIRCLE,

    /** Several steps in a row led nowhere new. */
    STUCK,
    REPLACED_BY_NEW_RUN,
}

/**
 * Operating an app's UI where a supported and permitted mechanism exists: inspect, choose (the model chooses from the
 * inspected nodes), act, observe. A run is bound to one pane, the pane's attach generation and the window token seen
 * at the start; all three, the control grant and the driving policy are re-checked before every step. The token stands for
 * the app in that place, so a new activity or a dialog of the same app is followed. After each action the port waits,
 * bounded, for the screen to stop changing before it is read. Manual touch in
 * the pane, a lost permission, disconnect, Stop, moving off, or the pane being replaced or minimized end the run (a
 * minimized pane stays attached, so its generation alone would not say so). Password and payment fields are never operated and
 * never read: touching one ends the run and hands over to the person, that one is on the screen stops nothing. A permission
 * dialog of Android's ends it at once, because it lies over everything.
 *
 * What a step would do is judged by [InAppActions]: harmless ones aren't asked about. [AppTrail] knows the way so far: the model is
 * told when it is back on a screen and what it tried there, a step that would go round in a circle isn't taken, and the second one,
 * or a few steps that led nowhere new, are the end. So is the time a request may take in an app.
 *
 * Results say which steps were observed to succeed, so partial success is reported as partial. Typing succeeded only if the
 * field now shows the text ([arrived]). That is checked here on the phone, also when the app's screen is not shared.
 */
class AppActionTool(
    private val control: AppControlPort,
    private val host: DashboardHost,
    private val clock: Clock,
    val bounds: AppActionBounds = AppActionBounds(),
    private val metrics: AssistantMetrics? = null,
    /** What an app's own player says. Null where that can't be seen. */
    private val playback: (packageName: String) -> PlaybackState? = { null },
    /** Asks about buttons nobody knows ([StepScene.cautious]). What says that it sends, calls, buys, deletes or changes an account asks either way. */
    private val cautious: Boolean = true,
    private val doors: SearchDoors = SearchDoors(WayBook()) { 0 },
) : Tool, LifecycleAware {
    override val name = "app_action"
    override val sayings = Sayings(Topic.WINDOWS, "Find tram videos in my video app")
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
        "Use an app in its window, for what no other tool does. Not for starting a route, pausing or skipping, or moving windows. If it isn't open, open its window first, in the same answer. " +
                "Give the whole way in steps at once, also through screens you haven't seen, as a person would say it: \"tap Search\", \"type Skylark\" (in a search or address bar Enter follows by itself), \"tap Season 2\", " +
                "\"scroll to Reviews\", \"wait for Results\", \"back\", \"enter\", \"hold Skylark\" for a long press, \"set Volume to 40%\" for a slider, \"drag Skylark to Queue\", \"tap the second result\" to count through a list, without its ads. \"play Skylark season 2 episode 2\" is a whole way in any media app: it searches, opens and starts it. " +
                "Code finds each control by its name as soon as it shows, and stops where none fits. Then plan the rest from the screen you get, again in one call. " +
                "Something without a name goes by its id: \"tap #0.2.1\". What you get back is the screen after the last step: answer from it, don't look again. Send something only when asked to. " +
                "If the app says that it can't, don't try again: tell the person what it says. " +
                "Of an app with hardly any names on it, such as a game, you get a picture. Then one step is a place in it, in percent from the left and from the top, with what is written or drawn there, any price too: " +
                "\"tap 50% 89% Claim\". One place in a call, then comes the next picture. \"wait 5 s\" while it loads."
    override val params = listOf(
        Param("app", ParamType.STRING, "The app.", required = false, ref = RefKind.APP),
        Param("steps", ParamType.STRINGS, "The whole way, in order. Without them you only look.", required = false),
        Param("then", ParamType.STRING, "What is so at the end: plays, sent, shows Season 2, Cancel is gone.", required = false),
        Param("find", ParamType.STRING, "For a look: only what has one of these words, also what didn't fit on the list.", required = false),
        // One step in a call, by a control's id: how a saved workflow works in an app.
        Param("pane", ParamType.STRING, "Instead of app: its window.", required = false, ref = RefKind.PANE, offered = false),
        Param("op", ParamType.STRING, "The step.", required = false, allowed = listOf("inspect", "act", "finish"), offered = false),
        Param("node", ParamType.STRING, "For act: the control's id.", required = false, offered = false),
        Param("action", ParamType.STRING, "For act.", required = false, allowed = (UiActionKind.entries - StepWalk.ONLY_AS_STEPS).map { it.name.lowercase() }, offered = false),
        Param("text", ParamType.STRING, "For type.", required = false, offered = false),
        Param("enter", ParamType.BOOLEAN, "For type: false leaves out the Enter that follows in a field that looks something up.", required = false, offered = false),
    )
    override val capability = ToolCapability.APP_CONTROL
    override val sensitivity = Sensitivity.CHANGE
    override val ownFields = setOf(
        "role", "actions", "needs_confirmation", "behind", "run_id", "pane", "pane_generation", "app", "steps",
        "observed_successes", "cost_used", "cost_budget", "screen_shared", "ended", "detail", "unsupported_reason",
        "on", "chosen", "open", "off_limits", "not_listed", "app_message", "sent", "done", "of", "step_ms", "stopped", "candidates", "then_holds",
    )
    override val outsideFields = setOf("label", "name", "value", "title", "tried", "playing", "not_done", "so_far", "picked")
    override val ownMessages = true

    /** Identical steps are legitimate (scroll twice); [AppActionBounds.maxIdenticalRepeats] bounds them. */
    override val repeatable = true

    /** Many steps, and an app that loads between them. [StepWalk] ends before. */
    override val mostMs: Long = 90_000

    /** Only the app's present screen is worth reading; an earlier one would be acted on by mistake. */
    override val latestOnly = true

    /** The end of a run lists nothing. What was on the screen last is what the answer is about. */
    override fun showsAnew(result: ToolResult): Boolean = result.items.isNotEmpty()

    /** How far it got and what is on the screen, in one sentence or two. A look alone is nothing to tell. */
    override fun told(result: ToolResult): String {
        fun fact(name: String) = (result.facts[name] as? JsonPrimitive)?.contentOrNull
        val app = fact("pane")?.let { host.editor.live.layout.content(PaneId(it)) }?.let { host.label(it) } ?: return result.message
        val steps = (result.facts["steps"] as? JsonArray).orEmpty()
        val title = (result.dataFacts["title"] as? JsonPrimitive)?.contentOrNull
        val shows = title?.takeIf { it != app }?.let { " It shows \"$it\" now." }.orEmpty()
        return when (val end = fact("ended")) {
            null -> when {
                steps.isEmpty() -> ""
                fact("done") == null || fact("done") != fact("of") || fact("then_holds") == "false" -> "I got partway in $app.$shows"
                result.dataFacts["playing"] != null -> "Playing \"${(result.dataFacts["playing"] as? JsonPrimitive)?.contentOrNull}\" in $app."
                fact("sent") == "true" -> title?.let { "Sent to $it in $app." } ?: "Sent in $app."
                fact("sent") == "false" -> "I pressed Send in $app, but I don't see the message there."
                result.dataFacts["searched"] != null -> (result.dataFacts["searched"] as? JsonPrimitive)?.contentOrNull.orEmpty().let { if (SpokenAddress.of(it) != null) "I went to $it in $app." else "Here is what $app has for \"$it\"." }
                else -> "I used $app.$shows"
            }
            RunEnd.FINISHED.name.lowercase() -> when {
                steps.isEmpty() -> ""
                fact("sent") == "true" -> title?.let { "Sent to $it in $app." } ?: "Sent in $app."
                fact("sent") == "false" -> "I pressed Send in $app, but I don't see the message there."
                else -> "I used $app.$shows"
            }
            RunEnd.MANUAL_TAKEOVER.name.lowercase() -> "You touched $app, so I stopped."
            RunEnd.HANDED_OVER_SENSITIVE.name.lowercase() -> "$app asks for something I never touch, so over to you."
            else -> if (end in NO_FURTHER) "I didn't get any further in $app.$shows" else "I stopped in $app.$shows"
        }
    }

    /** Looking at the app changes nothing in it. */
    override fun changed(result: ToolResult): Boolean = (result.facts["steps"] as? JsonArray)?.isNotEmpty() == true

    private class Step(val n: Int, val action: String, val node: String?, var observed: Boolean)

    private inner class Run(val id: String, val binding: PaneBinding, var startedAtMs: Long) {
        val steps = ArrayList<Step>()
        var cost = 0
        var retries = 0
        var lastKey: String? = null
        var repeats = 0
        var lastScreen: AppScreen? = null

        /** What the app's page calls itself, as last seen. */
        var title: String? = null

        /** A step of the present call was of a kind that can ask, or wrote something that isn't looked up. */
        var weighs = false

        /** The picture the model was shown last, and whether something in it was pressed since. */
        var picture: Picture? = null
        var touched = false

        /** What this run typed last. Typing over it loses nothing of the person's. */
        var typed: String? = null

        /** Whether the message this run sent last was then seen to stand on the page; null while it sent none. */
        var sent: Boolean? = null

        /** That is in a field that isn't for looking things up, and wasn't sent yet. */
        var waiting = false
        var stepCount = 0

        /** The request it was for is over. It goes on only if the next one goes on with it. */
        var resting = false

        /** Another request goes on with it. What it may do, and what it reports, are that one's own; what was typed and not sent yet stays. */
        fun goOn() {
            if (!resting) return
            resting = false
            startedAtMs = clock.nowMillis()
            steps.clear()
            stepCount = 0
            cost = 0
            retries = 0
        }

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
    private var trail: AppTrail? = null

    private fun trail(r: Run, ctx: ToolContext): AppTrail =
        trail?.takeIf { it.request == ctx.chosenIn && it.app == r.binding.packageName && ctx.chosenIn != null }
            ?: AppTrail(ctx.chosenIn, r.binding.packageName, r.startedAtMs).also { trail = it }

    /** The time that [question] takes is the person's. */
    private suspend fun asking(r: Run, ctx: ToolContext, question: suspend () -> Boolean): Boolean {
        val asked = clock.nowMillis()
        return question().also { trail(r, ctx).movedAtMs += clock.nowMillis() - asked }
    }

    /**
     * Apps in which something was typed that the person didn't say. It stays in the app when a run or a request is over, so
     * this does too, until it is sent.
     */
    private val unsaid = HashSet<String>()

    /** The active run's binding, for tests and the UI. */
    val activeBinding: PaneBinding? get() = run?.takeIf { it.ended == null && !it.resting }?.binding

    /** Where this tool worked last, also in an earlier request. */
    internal val lastWindow: PaneId? get() = run?.binding?.pane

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

    override fun availability(): Availability = control.off?.let { Availability.Unavailable(it, where = OwnPage.READY_FOR_THE_CAR) } ?: Availability.Available

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val pkg = run?.takeIf { it.ended == null && args.string("op") in setOf("act", "finish") }?.binding?.packageName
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
        null -> args.strings("steps").let { if (it.isEmpty()) inspect(args, ctx) else steps(it, args, ctx) }
        "inspect" -> inspect(args, ctx)
        "act" -> act(args, ctx)
        else -> finish(ctx, RunEnd.FINISHED)
    }

    /** Nobody has to end a run: with the request it was for, the app isn't followed any more. */
    override fun onTurnOver() {
        run?.takeIf { it.ended == null }?.let {
            it.resting = true
            it.picture = null
            control.release(it.binding)
        }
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
        val find = args.string("find")?.takeIf { it.isNotBlank() }
        val screen = control.inspect(current.binding, find) ?: return end(current, ctx, RunEnd.PANE_REPLACED)
        if (screen.windowToken != current.binding.windowToken) return end(current, ctx, RunEnd.PANE_REPLACED)
        handOverToDialog(current, screen, ctx)?.let { return it }
        current.lastScreen = screen
        val trail = trail(current, ctx)
        val picture = picture(current, screen, ctx)
        // What an app draws itself changes without any of its controls.
        if (picture != null && current.picture?.let { it.differs(picture) < CHANGED } != true) trail.drewAnew(clock.nowMillis())
        val again = trail.looked(screen, find)
        if (trail.staring) return end(current, ctx, RunEnd.CIRCLE)
        val more = when {
            trail.over != null -> " This request can't do more in this app. Tell the person what was reached and what is missing."
            again -> " It is the same as when you looked before. Do something else, or tell the person what is there."
            else -> ""
        }
        return observation(
            current, screen, ctx,
            (if (find == null) "I can see ${screen.nodes.size} controls." else "${screen.nodes.size} controls have one of those words.") + more,
            pictured = { picture },
        )
    }

    private suspend fun act(args: ToolArgs, ctx: ToolContext): ToolResult {
        val current = run ?: return ctx.result(this, ResultStatus.REJECTED, "Look at the app first.")
        // A run that ended (takeover, a limit, a handover...) keeps answering with its end report until a new inspect.
        if (current.ended != null) return ended(current, ctx)
        precheck(current, ctx, bounds.actCost)?.let { return it }
        val trail = trail(current, ctx)
        trail.over?.let { return end(current, ctx, it) }
        val screen = current.lastScreen ?: return ctx.result(this, ResultStatus.REJECTED, "Look at the app first.")
        val kind = args.string("action")
            ?.let { a -> UiActionKind.entries.firstOrNull { it.name.equals(a, ignoreCase = true) } }
            ?: return ctx.result(this, ResultStatus.REJECTED, "Which action?")
        val nodeId = args.string("node")
        val node = nodeId?.let { id -> screen.nodes.firstOrNull { it.id == id } }
        if (node?.sensitive != null) return end(current, ctx, RunEnd.HANDED_OVER_SENSITIVE, node.sensitive.name.lowercase())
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
        val text = args.string("text")
        // The bounds on repeating come first, so the person is never asked to confirm a step that will not run.
        val key = "${kind.name}|${node?.id}|$text"
        val repeats = if (key == current.lastKey) current.repeats + 1 else 0
        if (repeats >= bounds.maxIdenticalRepeats) {
            current.repeats = repeats
            return end(current, ctx, RunEnd.REPEAT_LIMIT)
        }
        val step = "${kind.name} ${node?.role} ${node?.label ?: node?.name ?: node?.id} ${text.orEmpty()}"
        if (repeats == 0 && trail.circling(screen, step)) {
            if (trail.circles > 1) return end(current, ctx, RunEnd.CIRCLE)
            return observation(
                current, screen, ctx,
                "Nothing was done: this step was taken from this screen before, and it led back here. Try one other way. " +
                        "If that fails too, finish, and tell the person what was reached and what is missing.",
                status = ResultStatus.REJECTED,
            )
        }
        // Asked now: the inspection after the step replaces the one that [screen] is from.
        val empty = control.emptyFields(current.binding)
        val looksUp = node?.role in InAppActions.LOOKS_UP
        judged(current, kind, node, text, screen, ctx)?.let { return it }
        current.repeats = repeats
        current.lastKey = key
        val outcome = carriedOut(current, UiAction(kind, node?.id, text), looksUp, ctx)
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
        val worked = if (typing) arrived(node, text, screen, empty, after) else after != screen
        current.steps += Step(current.steps.size + 1, kind.name.lowercase(), node?.id, observed = worked)
        if (worked && (kind == UiActionKind.SUBMIT || kind == UiActionKind.CLICK && InAppActions.sends(node))) {
            if (current.waiting) current.sent = stands(current.typed.orEmpty(), after) > stands(current.typed.orEmpty(), screen)
            unsaid -= current.binding.packageName
            current.waiting = false
        }
        current.lastScreen = after
        trail.took(screen, step, named = node?.label != null || node?.name != null || node == null, text.takeIf { typing }, after, clock.nowMillis())
        handOverToDialog(current, after, ctx)?.let { return it }
        if (typing && worked && looksUp && args.bool("enter") != false) {
            val go = StepWalk.goes(after, text.orEmpty(), node!!)
            if (go != null) return enter(current, go, after, ctx)
        }
        if (trail.stuck) return end(current, ctx, RunEnd.STUCK)
        return observation(
            current, after, ctx,
            when {
                typing && worked && looksUp && args.bool("enter") != false ->
                    "The field shows the text. It takes no Enter here: choose a suggestion or a button that searches, unless the results are on the screen already."
                typing && worked && looksUp -> "The field shows the text. It isn't submitted: do that to search, unless the results are on the screen already."
                typing && worked -> "The field shows the text. It isn't submitted."
                typing -> "I tried to type it, but didn't see exactly that text arrive in the field."
                current.sent == true && !current.waiting && kind != UiActionKind.BACK -> "Sent: the text stands on the page now. Say to whom, by the page's title."
                current.sent == false && !current.waiting && kind != UiActionKind.BACK ->
                    "It was pressed, but the text isn't to be seen on the page. Look once whether it was sent, and say so if you can't tell."
                else -> done(node, screen, after, worked)
            },
            status = if (worked) ResultStatus.OK else ResultStatus.PARTIAL,
        )
    }

    /** Asks what has to be asked before this step. Its end when it may not be taken, else null. */
    private suspend fun judged(r: Run, kind: UiActionKind, node: UiNode?, text: String?, screen: AppScreen, ctx: ToolContext): ToolResult? {
        val empty = control.emptyFields(r.binding)
        if ((kind == UiActionKind.SEARCH || kind == UiActionKind.TYPE && node?.role in InAppActions.LOOKS_UP) && !ctx.exchange.dictated(text) &&
            !asking(r, ctx) { ctx.mayCarry("Search ${appName(r)} for", text.orEmpty()) }
        ) return declined(r, ctx)
        // A web page hears of every letter, also without Enter.
        if (kind == UiActionKind.TYPE && node?.web == true && !ctx.exchange.dictated(text) &&
            !asking(r, ctx) { ctx.mayCarry("Type into a page in ${appName(r)}:", text.orEmpty()) }
        ) return declined(r, ctx)
        val consequence = consequence(r, kind, node, text, screen, empty, ctx) ?: return null
        r.weighs = true
        if (!asking(r, ctx) { ctx.confirm(consequence) }) return declined(r, ctx)
        precheck(r, ctx, bounds.actCost)?.let { return it }
        // The yes was for what stood there then. Meanwhile another chat or dialog can have come, with a button that looks the same.
        val now = control.inspect(r.binding) ?: return end(r, ctx, RunEnd.PANE_REPLACED)
        // A place in a picture is none of the app's controls, and stays what the person said yes to.
        val same = node?.let { n -> if (n.id == PLACE) n else now.nodes.firstOrNull { it.id == n.id && it.role == n.role && it.label == n.label } }
        val again = if (node != null && same == null) null else consequence(r, kind, same, text, now, control.emptyFields(r.binding), ctx)
        if (again?.kind != consequence.kind || again.whatWillHappen != consequence.whatWillHappen) return lookAgain(r, ctx)
        return null
    }

    private suspend fun carriedOut(r: Run, action: UiAction, looksUp: Boolean, ctx: ToolContext): ActOutcome {
        r.cost += bounds.actCost
        r.stepCount++
        metrics?.count(Counter.APP_ACTION_STEPS)
        val outcome = control.act(r.binding, action)
        // Also where the app was gone before it could show what it took.
        if (action.kind == UiActionKind.TYPE && outcome != ActOutcome.Stale && outcome !is ActOutcome.Refused) {
            r.typed = action.text
            r.waiting = !looksUp
            r.weighs = r.weighs || !looksUp
            if (!looksUp && !ctx.exchange.dictated(action.text)) unsaid += r.binding.packageName
        }
        return outcome
    }

    // ------------------------------------------------------------------ several steps in one call

    private suspend fun steps(said: List<String>, args: ToolArgs, ctx: ToolContext, again: Boolean = false): ToolResult {
        val steps = said.map(AppStep::of)
        val named = args.app("app")?.packageName
        val r = run?.takeIf { it.ended == null && args.pane("pane") == null && (named == null || named == it.binding.packageName) }
            ?: start(args, ctx).let { (r, failure) -> failure?.let { return it } ?: r!! }
        r.goOn()
        val had = r.steps.size
        // A window that was closed and opened again since the last request, or was only just brought here, is another one. Nothing was done yet then.
        fun moved() = r.ended == RunEnd.PANE_REPLACED && r.steps.size == had && !again && named != null && ctx.isCurrent()
        precheck(r, ctx, bounds.actCost)?.let { return if (moved()) steps(said, args, ctx, again = true) else it }
        val trail = trail(r, ctx)
        trail.over?.let { return end(r, ctx, it) }
        val grew = makeRoom(r, ctx)
        r.weighs = false
        val hands = Hands(r, ctx, trail)
        val goal = args.string("then")?.let(AppGoal::of)
        val walked = StepWalk(hands, clock).go(steps, goal)
        hands.arrived(walked.screen)
        trail.did += walked.done.map { it.said }
        val facts = mapOf(
            "done" to JsonPrimitive(walked.done.size), "of" to JsonPrimitive(steps.size), "step_ms" to toJson(walked.done.map { it.ms }),
            "stopped" to toJson(walked.stop), "candidates" to toJson(walked.candidates.ifEmpty { null }), "then_holds" to toJson(walked.goal),
        ).filterValues { it != JsonNull }
        val data = listOfNotNull(
            walked.playing?.let { "playing" to JsonPrimitive(it) }, steps.getOrNull(walked.done.size)?.let { "not_done" to JsonPrimitive(it.said) },
            walked.picked?.let { "picked" to JsonPrimitive(it) }, walked.searched?.let { "searched" to JsonPrimitive(it) },
            trail.did.takeIf { it.size > walked.done.size }?.let { "so_far" to toJson(it.takeLast(MOST_SO_FAR)) },
        ).toMap()
        if (walked.ended != null && moved()) return steps(said, args, ctx, again = true)
        walked.ended?.let { e -> return e.copy(facts = e.facts + facts, dataFacts = e.dataFacts + data) }
        val screen = walked.screen ?: return end(r, ctx, RunEnd.PANE_REPLACED)
        r.lastScreen = screen
        val all = walked.done.size == steps.size
        val words = buildList {
            add(if (walked.unseen) "The last press changed nothing on the screen, so it may not have worked. Say so, or try another way." else if (all) (if (steps.size == 1) "The step was done." else "All ${steps.size} steps were done.") else "${walked.done.size} of ${steps.size} steps were done. The next one wasn't: ${walked.stop!!.words}.")
            if (!all) add("Give the rest of the way from this screen in one call, or tell the person how far it came.")
            when (walked.goal) {
                true -> add(if (walked.playing != null) "It plays now, and \"playing\" says what. Tell the person." else "At the end it was as it should be. Tell the person.")
                false -> add("But at the end it wasn't as it should be: this is what is there.")
                null -> if (all && goal != null) add("Whether it is as it should be can't be checked by code: see on this screen.")
            }
            if (walked.picked != null) add("Several had that name, and the first was taken: \"picked\". Say which one it is.")
            if (grew) add("Its window was made bigger for this.")
        }
        val status = if (all && walked.goal != false && !walked.unseen) ResultStatus.OK else if (walked.done.isEmpty()) ResultStatus.REJECTED else ResultStatus.PARTIAL
        val way = WayTaken(r.binding.packageName, said, args.string("then")).takeIf { status == ResultStatus.OK && !r.weighs }
        return observation(r, screen, ctx, words.joinToString(" "), status).let { it.copy(facts = it.facts + facts, dataFacts = it.dataFacts + data, way = way) }
    }

    /**
     * In a strip an app shows next to nothing of itself. Its window gets as much room as it can have beside the others, and the whole screen
     * if that is still too little. It stays so: the person wants to see what they asked for.
     */
    private suspend fun makeRoom(r: Run, ctx: ToolContext): Boolean {
        val id = r.binding.pane
        fun small() = host.view().pane(id)?.takeIf { it.visible }?.boundsDp?.let { it.width < ENOUGH_DP || it.height < ENOUGH_DP } == true
        if (!small()) return false
        val editor = host.editor
        val before = editor.live
        fun edit(op: EditOp, n: Int) = editor.submit(EditRequest("${ctx.requestId}-room-$n", EditSource.VOICE, editor.live.revision, op)) is EditResult.Committed
        host.rearrange { rules, now -> rules.sized(now, id, WindowSize.BIGGEST) }?.let { edit(it, 1) }
        if (small() && host.view().fullscreen == null) edit(EditOp.Fullscreen(id), 2)
        if (editor.live.revision == before.revision) return false
        host.edited(editor, before, true)
        // The app lays itself out anew, and says so.
        control.inspect(r.binding)
        control.changed(r.binding, ROOM_MS)
        return true
    }

    /** One run, for [StepWalk]: each press goes through the same checks, questions and bounds as a single one. */
    private inner class Hands(private val r: Run, private val ctx: ToolContext, private val trail: AppTrail) : AppHands {
        private inner class Taken(val from: AppScreen, val step: String, val named: Boolean, val text: String?, val at: Int)

        private var end: ToolResult? = null
        private var taken: Taken? = null
        override var waitedMs = 0L
            private set
        override val sent: Boolean? get() = r.sent

        override fun playing(): PlaybackState? = playback(r.binding.packageName)

        override fun over(): ToolResult = end ?: end(r, ctx, RunEnd.PANE_REPLACED)

        override suspend fun changed(withinMs: Long): Boolean = control.changed(r.binding, withinMs)

        override suspend fun look(): AppScreen? {
            if (!ctx.isCurrent()) return null.also { end = ctx.result(this@AppActionTool, ResultStatus.CANCELLED, "Cancelled.", facts = report(r)) }
            if (r.ended != null) return null.also { end = ended(r, ctx) }
            var screen = control.inspect(r.binding)
            // Between two pages of an app there can be a moment without any window of it.
            var waited = 0L
            while (screen == null && waited < GONE_MS && r.ended == null) {
                delay(GONE_TICK_MS)
                waited += GONE_TICK_MS
                screen = control.inspect(r.binding)
            }
            if (screen == null || screen.windowToken != r.binding.windowToken) return null.also { end = end(r, ctx, RunEnd.PANE_REPLACED) }
            // While steps are carried out the app is read several times a second, mostly to find it as it was. That needs no recording.
            handOverToDialog(r, screen, ctx, known = screen == r.lastScreen)?.let { e -> return null.also { end = e } }
            taken?.let { t -> if (screen != t.from) r.steps[t.at].observed = true }
            r.lastScreen = screen
            r.title = screen.title
            return screen
        }

        override suspend fun pause(ms: Long) {
            delay(ms)
            // Asked for, and so no time in which nothing happened.
            trail.movedAtMs += ms
        }

        override fun searchLedNowhere() = doors.ledNowhere(r.binding.packageName)

        /** The step before this led to [screen]. */
        fun arrived(screen: AppScreen?) {
            val t = taken ?: return
            taken = null
            trail.took(t.from, t.step, t.named, t.text, screen ?: return, clock.nowMillis())
        }

        override suspend fun use(kind: UiActionKind, node: UiNode?, text: String?, screen: AppScreen, said: String, anyway: Boolean): AppHands.Used {
            arrived(screen)
            fun over(result: ToolResult) = AppHands.Used.OVER.also { end = result }
            if (kind == UiActionKind.SEARCH && !doors.worthTrying(r.binding.packageName)) return AppHands.Used.REFUSED
            precheck(r, ctx, bounds.actCost)?.let { return over(it) }
            if (node?.sensitive != null) return over(end(r, ctx, RunEnd.HANDED_OVER_SENSITIVE, node.sensitive.name.lowercase()))
            val step = "${kind.name} ${node?.role} ${node?.label ?: node?.name ?: node?.id} ${text.orEmpty()}"
            if ((kind == UiActionKind.CLICK || kind == UiActionKind.BACK) && trail.circling(screen, step)) {
                return if (trail.circles > 1) over(end(r, ctx, RunEnd.CIRCLE)) else AppHands.Used.CIRCLE
            }
            val asked = clock.nowMillis()
            judged(r, kind, node, text, screen, ctx)?.let { return over(it) }
            waitedMs += clock.nowMillis() - asked
            val outcome = carriedOut(r, UiAction(kind, node?.id, text, anyway), node?.role in InAppActions.LOOKS_UP, ctx)
            when (outcome) {
                ActOutcome.Gone -> return over(end(r, ctx, RunEnd.PANE_REPLACED))
                ActOutcome.Stale -> return AppHands.Used.STALE
                is ActOutcome.Refused -> return AppHands.Used.REFUSED
                ActOutcome.Done -> Unit
            }
            r.steps += Step(r.steps.size + 1, kind.name.lowercase(), node?.id, observed = false)
            taken = Taken(screen, step, node == null || node.label != null || node.name != null, text.takeIf { kind == UiActionKind.TYPE }, r.steps.lastIndex)
            if (r.waiting && (kind == UiActionKind.SUBMIT || kind == UiActionKind.CLICK && InAppActions.sends(node))) {
                r.sent = seenToStand(r.typed.orEmpty(), stands(r.typed.orEmpty(), screen))
                unsaid -= r.binding.packageName
                r.waiting = false
            }
            return AppHands.Used.DONE
        }

        override suspend fun touch(place: AppStep.Place, screen: AppScreen): AppHands.Used? {
            if (r.picture == null) return null
            arrived(screen)
            fun over(result: ToolResult) = AppHands.Used.OVER.also { end = result }
            precheck(r, ctx, bounds.actCost)?.let { return over(it) }
            val asked = clock.nowMillis()
            judged(r, UiActionKind.CLICK, UiNode(PLACE, "button", place.name, setOf(UiActionKind.CLICK)), null, screen, ctx)?.let { return over(it) }
            waitedMs += clock.nowMillis() - asked
            r.cost += bounds.actCost
            r.stepCount++
            metrics?.count(Counter.APP_ACTION_STEPS)
            when (control.touch(r.binding, place.x, place.y)) {
                ActOutcome.Gone -> return over(end(r, ctx, RunEnd.PANE_REPLACED))
                ActOutcome.Stale -> return AppHands.Used.STALE
                is ActOutcome.Refused -> return AppHands.Used.REFUSED
                ActOutcome.Done -> Unit
            }
            r.steps += Step(r.steps.size + 1, "touch", null, observed = false)
            r.touched = true
            trail.touched(place.name, clock.nowMillis())
            return AppHands.Used.DONE
        }

        private suspend fun seenToStand(text: String, before: Int): Boolean {
            val began = clock.nowMillis()
            while (clock.nowMillis() - began < SENT_MS) {
                if (stands(text, look() ?: return false) > before) return true
                changed(GONE_TICK_MS)
            }
            return false
        }
    }

    /** [go] sends off what was just typed: the second half of one step. */
    private suspend fun enter(r: Run, go: Pair<UiNode, UiActionKind>, screen: AppScreen, ctx: ToolContext): ToolResult {
        val (field, by) = go
        r.cost += bounds.actCost
        val outcome = control.act(r.binding, UiAction(by, field.id))
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled.", facts = report(r))
        control.settle(r.binding)
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled.", facts = report(r))
        if (r.ended != null) return ended(r, ctx)
        val after = control.inspect(r.binding) ?: return end(r, ctx, RunEnd.PANE_REPLACED)
        val worked = outcome == ActOutcome.Done && after != screen
        r.steps += Step(r.steps.size + 1, by.name.lowercase(), field.id, observed = worked)
        r.lastScreen = after
        handOverToDialog(r, after, ctx)?.let { return it }
        return observation(
            r, after, ctx,
            if (worked) "The text was typed and sent off. " + done(null, screen, after, true) else "The field shows the text, but sending it off changed nothing.",
            status = if (worked) ResultStatus.OK else ResultStatus.PARTIAL,
        )
    }

    /** How often [text] is to be read on [screen] outside a field, as a message is once it was sent. The same words may stand there from before. */
    private fun stands(text: String, screen: AppScreen): Int {
        val start = PersonWords.of(text).take(SENT_WORDS).ifEmpty { return 0 }
        return screen.nodes.count { n -> UiActionKind.TYPE !in n.actions && PersonWords.of(n.label).windowed(start.size).any { it == start } }
    }

    /** What is to be seen after a step on [node]. */
    private fun done(node: UiNode?, before: AppScreen, after: AppScreen, worked: Boolean): String {
        val now = node?.let { n -> after.nodes.firstOrNull { it.id == n.id && it.role == n.role } }
        return when {
            !worked -> "Done, but I saw no change."
            now?.on != null && now.on != node.on -> "Done. It is ${if (now.on) "on" else "off"} now."
            now?.open != null && now.open != node.open -> "Done. It is ${if (now.open) "open" else "closed"} now."
            now?.chosen == true && !node.chosen -> "Done. It is the chosen one now."
            else -> "Done. The app changed."
        }
    }

    private fun declined(r: Run, ctx: ToolContext): ToolResult =
        ctx.result(this, ResultStatus.DECLINED, if (r.steps.isEmpty()) "Not confirmed. Nothing was done in the app." else "Not confirmed, so that step wasn't done.", facts = report(r))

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
        handOverToDialog(r, screen, ctx)?.let { return it }
        return observation(
            r, screen, ctx, "The app's screen changed first, so nothing was done. This is how it looks now.",
            status = ResultStatus.REJECTED,
        )
    }

    /**
     * What the person has to agree to before this step; null where [InAppActions] finds nothing dangerous in it and nothing is lost
     * by it. [empty]: the fields that show no text of their own.
     *
     * The question is shown on this phone only and never sent to the provider, so it names the control by its own label even
     * when screen sharing is off: the person must know exactly what they approve.
     *
     * It is asked whatever the person chose for its kind where it may send something they didn't say, or where they asked for
     * nothing of the kind and the model has read somebody else's text: then that may be whose idea it is.
     */
    private fun consequence(
        r: Run, kind: UiActionKind, node: UiNode?, text: String?, screen: AppScreen, empty: Set<String>, ctx: ToolContext,
    ): Consequence? {
        val app = r.binding.packageName
        val draft = node?.takeIf { kind == UiActionKind.TYPE && it.role !in InAppActions.LOOKS_UP && it.id !in empty }
            ?.label?.trim()?.takeIf { it.isNotEmpty() && it != text && it != r.typed }
        if (draft != null) {
            return Consequence(ConsequenceKind.REPLACE_CONTENT, "Replace \"$draft\" with \"${text.orEmpty()}\" in ${appName(r)}. What's there now is lost.", app)
        }
        val front = screen.nodes.filter { !it.behind }
        val scene = StepScene(
            conversation = front.any { it.role == InAppActions.MESSAGE_FIELD },
            written = r.waiting || front.any { UiActionKind.TYPE in it.actions && it.role !in InAppActions.LOOKS_UP && it.id !in empty },
            understood = control.understood,
            risky = SensitiveApps.risky(r.binding.packageName, appName(r)),
            cautious = cautious,
        )
        val onto = if (kind == UiActionKind.DRAG) screen.nodes.firstOrNull { it.id == text } ?: return null else null
        // A drag also by what is dragged: "Slide to pay" pays wherever it is let go.
        val does = InAppActions.classify(kind, onto ?: node, ctx.exchange, scene) ?: onto?.let { node?.let(InAppActions::consequenceOf) } ?: return null
        val said = ctx.exchange.said.joinToString(" ")
        val unknown = does == ConsequenceKind.UNCLASSIFIED_APP_ACTION
        val maySend = unknown || does == ConsequenceKind.SEND_MESSAGE || does == ConsequenceKind.SUBMIT_IN_APP || does == ConsequenceKind.PLACE_CALL
        val going = if (maySend) Outgoing.of(screen, node, does, empty, r.typed) else null
        // A button without a name, and Enter in a form, may send. Only what says so does.
        val sure = does != ConsequenceKind.SEND_MESSAGE || kind == UiActionKind.SUBMIT || InAppActions.sends(node)
        val step = whatWillHappen(r, kind, node, text, onto)
        val wanted = ctx.exchange.wants(does) || ctx.exchange.names(node?.label) || maySend && r.waiting && ctx.exchange.dictated(r.typed)
        return Consequence(
            does, going?.words(if (sure) does else ConsequenceKind.SUBMIT_IN_APP, step, appName(r)) ?: step, app,
            also = when (does) {
                // A step like any other for whoever isn't cautious: it asks those who want to be asked about steps in apps.
                ConsequenceKind.UNCLASSIFIED_APP_ACTION -> if (!cautious) emptySet() else setOf(ConsequenceKind.SEND_MESSAGE, ConsequenceKind.DELETE_CONTENT, ConsequenceKind.CHANGE_ACCOUNT)
                ConsequenceKind.SUBMIT_IN_APP -> setOf(ConsequenceKind.SEND_MESSAGE)
                else -> emptySet()
            },
            // On an app's screen nearly everything is a stranger's text. That is no reason to ask before something plays there: "open
            // episode 2" means it, and a word ends it. Whoever wants to be asked about playing still is.
            askedFor = does == ConsequenceKind.START_NAVIGATION && ctx.exchange.asksToGo() ||
                    does == ConsequenceKind.START_PLAYBACK_UNASKED && !ctx.exchange.forbidsPlaying(),
            // Nobody is asked about a chat the person named. One that can't be seen, or is another, may be the wrong one.
            always = maySend && app in unsaid || !unknown && going?.knownBy(said) == false || does in STEERABLE && ctx.read.isNotEmpty() && !wanted ||
                    does == ConsequenceKind.START_PLAYBACK_UNASKED && ctx.exchange.forbidsPlaying(),
            // "Confirm" does something for sure, and every one of them something else.
            unknown = does == ConsequenceKind.UNCLASSIFIED_APP_ACTION && !InAppWords.carriesOut(node?.label),
        )
    }

    private fun appName(r: Run): String =
        host.editor.live.layout.content(r.binding.pane)?.let { host.label(it) } ?: r.binding.packageName

    /** Exactly the step that will be taken, in words: the verb, the control by its label, the app by its name, and what it is about. */
    private fun whatWillHappen(r: Run, kind: UiActionKind, node: UiNode?, text: String?, onto: UiNode?): String {
        val app = appName(r)
        val label = node?.label?.takeIf { it.any(Char::isLetterOrDigit) }
        val control = called(node)
        if (kind == UiActionKind.SUBMIT) return "Press Enter in $control in $app."
        if (kind == UiActionKind.SET) return "Set $control in $app to $text %."
        if (kind == UiActionKind.DRAG) return "Drag $control onto ${called(onto)} in $app."
        val about = node?.around?.takeIf { InAppActions.saysLittle(label) }?.let { " It says: \"${it.take(ABOUT_CHARS)}\"." }.orEmpty()
        return "${if (kind == UiActionKind.HOLD) "Hold" else "Tap"} $control in $app.$about"
    }

    private fun called(node: UiNode?): String = node?.label?.takeIf { it.any(Char::isLetterOrDigit) }?.let { "\"$it\"" }
        ?: node?.name?.let { "the \"$it\" ${node.role.replace('_', ' ')}" } ?: node?.let { "a ${it.role.replace('_', ' ')} without a name" } ?: "the app"

    /** An app that left its window, or never came up in it, is started there again: that is what using it takes. */
    private suspend fun startedAgain(pane: PaneId): Boolean = host.apps()?.takeIf { pane in it.failed() }?.retry(pane) != null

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
        val token = (if (startedAgain(pane)) null else control.windowToken(pane)) ?: control.awaitWindow(pane)
            ?: if (startedAgain(pane)) control.awaitWindow(pane) else null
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
            if (app.mode == HostingMode.EMBEDDED) "${host.label(app)} hasn't come up in its window, or something else is in front there. Try once more."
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
        r.goOn()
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
        if (clock.nowMillis() - trail(r, ctx).movedAtMs > bounds.maxIdleMs) return end(r, ctx, RunEnd.STUCK)
        if (r.cost + cost > bounds.costBudget) return end(r, ctx, RunEnd.COST_LIMIT)
        return null
    }

    /** Android's own question for a permission lies over the app, and is the person's to answer. */
    private suspend fun handOverToDialog(r: Run, screen: AppScreen, ctx: ToolContext, known: Boolean = false): ToolResult? {
        if (!known) metrics?.journal?.note(Noted.SCREEN, call = ctx.callId) { mapOf("run_id" to r.id, "screen" to screen) }
        val asks = screen.nodes.mapNotNull { it.sensitive }
        if (SensitiveKind.SYSTEM_PERMISSION_DIALOG !in asks) {
            // Nothing of this page has gone to the model yet.
            return if (asks.isEmpty() || asking(r, ctx) { ctx.mayStay(r.binding.packageName) }) null else end(r, ctx, RunEnd.HANDED_OVER_SENSITIVE, asks.first().name.lowercase())
        }
        return end(r, ctx, RunEnd.HANDED_OVER_SENSITIVE, SensitiveKind.SYSTEM_PERMISSION_DIALOG.name.lowercase())
    }

    /**
     * A picture of what the app shows, where its controls say too little: a game draws its buttons itself. Only of an app whose screen is shared,
     * and never of one that holds money or keys or asks for a password or a payment. What plays is no page to find a way on.
     */
    private suspend fun picture(r: Run, screen: AppScreen, ctx: ToolContext): Picture? {
        val app = r.binding.packageName
        if (!ctx.permissions.shareGranted(app) || SensitiveApps.matches(app, appName(r)) || screen.notice || screen.nodes.any { it.sensitive != null }) return null
        if (playback(app)?.status == PlaybackStatus.PLAYING) return null
        val named = screen.nodes.count { n -> !n.behind && (n.label ?: n.name) != null && (UiActionKind.CLICK in n.actions || UiActionKind.TYPE in n.actions) }
        return if (named >= ENOUGH_NAMED) null else control.picture(r.binding)
    }

    private suspend fun observation(
        r: Run,
        screen: AppScreen,
        ctx: ToolContext,
        message: String,
        status: ResultStatus = ResultStatus.OK,
        pictured: suspend () -> Picture? = { picture(r, screen, ctx) },
    ): ToolResult {
        val share = ctx.permissions.shareGranted(r.binding.packageName)
        r.title = screen.title
        val picture = pictured()
        // The app's controls don't change with what it draws, so whether a press did anything is seen in the pictures.
        val still = r.touched && picture != null && r.picture?.let { it.differs(picture) < CHANGED } == true
        if (r.touched && !still) {
            r.steps.lastOrNull()?.observed = true
            trail(r, ctx).drewAnew(clock.nowMillis())
        }
        r.touched = false
        r.picture = picture
        val tried = trail(r, ctx).tried(screen)
        val items = screen.nodes.map { n ->
            val fields = linkedMapOf<String, JsonElement>(
                "role" to JsonPrimitive(n.role),
                "actions" to JsonArray(n.actions.map { JsonPrimitive(it.name.lowercase()) }),
                "needs_confirmation" to JsonPrimitive(n.consequence != null),
            )
            if (n.sensitive != null) fields["off_limits"] = JsonPrimitive(true)
            if (n.behind) fields["behind"] = JsonPrimitive(true)
            n.on?.let { fields["on"] = JsonPrimitive(it) }
            n.open?.let { fields["open"] = JsonPrimitive(it) }
            if (n.chosen) fields["chosen"] = JsonPrimitive(true)
            if (share) {
                n.label?.let { fields["label"] = JsonPrimitive(it) }
                n.name?.let { fields["name"] = JsonPrimitive(it) }
                n.value?.let { fields["value"] = JsonPrimitive(it) }
            }
            ResultItem(n.id, "ui_node", fields, appContentOf = r.binding.packageName)
        }
        val said = buildList {
            add(message)
            if (screen.notice) add("The app shows only a message. If it answers the request, finish and tell the person what it says.")
            if (tried != null && share) add("You were on this screen before: \"tried\" says from here what.")
            if (screen.left > 0) add("${screen.left} more aren't listed: scroll, or inspect with find.")
            if (screen.loading) add("It is still loading.")
            if (!share) add("I can't read the app's text because screen sharing is off for it.")
            if (picture != null) add("Hardly anything here has a name, so there is a picture of it.")
            if (still) add("It looks as it did before the press, which may have done nothing.")
        }
        return ctx.result(
            this,
            status,
            said.joinToString(" "),
            items = items,
            facts = buildMap {
                putAll(report(r))
                put("screen_shared", JsonPrimitive(share))
                if (screen.left > 0) put("not_listed", JsonPrimitive(screen.left))
                if (screen.notice) put("app_message", JsonPrimitive(true))
            },
            dataFacts = if (!share) emptyMap() else listOfNotNull(screen.title?.let { "title" to JsonPrimitive(it) }, tried?.let { "tried" to JsonPrimitive(it) }).toMap(),
        ).copy(picture = picture)
    }

    private fun finish(ctx: ToolContext, end: RunEnd): ToolResult {
        val r = run ?: return ctx.result(this, ResultStatus.REJECTED, "There's nothing to finish.")
        return end(r, ctx, end)
    }

    private fun end(r: Run, ctx: ToolContext, why: RunEnd, detail: String? = null): ToolResult {
        if (r.ended == null) r.ended = why
        if (why in USED_UP) trail(r, ctx).over = why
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
            RunEnd.CIRCLE -> "Stopped. I kept coming back to the same screens."
            RunEnd.STUCK -> "Stopped. The last steps led nowhere new."
            RunEnd.REPLACED_BY_NEW_RUN -> "Stopped. A new task started."
            RunEnd.DISCONNECTED -> "Stopped. The connection ended."
            RunEnd.STOPPED -> "Stopped."
            RunEnd.STARTED_MOVING -> "Stopped. The car started moving."
        }
        val done = if (why == RunEnd.FINISHED && r.steps.isEmpty()) "Nothing was done in the app this time." else "I saw $observed of ${r.steps.size} actions work."
        return ctx.result(
            this, status,
            "$words $done" +
                    if (r.steps.lastOrNull()?.action == UiActionKind.TYPE.name.lowercase()) " The last text was typed and not submitted." else "",
            facts = report(r) + mapOf(
                "ended" to JsonPrimitive(why.name.lowercase()),
                "detail" to (detail?.let { JsonPrimitive(it) } ?: JsonNull)),
            dataFacts = r.title?.takeIf { ctx.permissions.shareGranted(r.binding.packageName) }?.let { mapOf("title" to JsonPrimitive(it)) }.orEmpty(),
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
        "sent" to JsonPrimitive(r.sent),
        "cost_used" to JsonPrimitive(r.cost),
        "cost_budget" to JsonPrimitive(bounds.costBudget),
    )

    private companion object {
        /** After these the same request may still look at the app, but do nothing more in it. */
        val USED_UP = setOf(
            RunEnd.STEP_LIMIT, RunEnd.TIME_LIMIT, RunEnd.COST_LIMIT, RunEnd.RETRY_LIMIT, RunEnd.REPEAT_LIMIT, RunEnd.CIRCLE, RunEnd.STUCK,
        )
        val NO_FURTHER = USED_UP.map { it.name.lowercase() }

        /** What somebody else could want done here. */
        val STEERABLE = setOf(
            ConsequenceKind.SEND_MESSAGE, ConsequenceKind.PLACE_CALL, ConsequenceKind.DELETE_CONTENT, ConsequenceKind.CHANGE_ACCOUNT,
        )
        const val ABOUT_CHARS = 140

        /** What a place in a picture has for an id. */
        const val PLACE = "place"

        /** With so many named controls the names are enough. */
        const val ENOUGH_NAMED = 3

        /** A game never stands quite still. Below this, of 255, only something small moved. */
        const val CHANGED = 3

        /** So many words tell a message from the others. A longer one is cut off on the page. */
        const val SENT_WORDS = 8

        /** A message that was sent stands in the chat by then, also over a slow line. */
        const val SENT_MS = 3_000L

        /** How long an app may be without a window between two pages, and how often it is looked for. No event tells that one came. */
        const val GONE_MS = 3_000L
        const val GONE_TICK_MS = 150L

        /** Less than this either way, and an app shows its bars and nothing else. */
        const val ENOUGH_DP = 320.0
        const val ROOM_MS = 1_000L

        /** So many of the last steps of a request are told again, because each result replaces the one before. */
        const val MOST_SO_FAR = 40
    }
}
