// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.kept
import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.car.input.MediaKey
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.carlink.MediaKeyResult
import dev.quantumbagel.autobahn.carlink.awaitOpened
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.RanLine
import dev.quantumbagel.autobahn.home.RanPress
import dev.quantumbagel.autobahn.home.RanState
import dev.quantumbagel.autobahn.home.UndoOffer
import dev.quantumbagel.autobahn.media.ConnectMusic
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.PendingRun
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Tells the person what an automation did, in one line on the display where it happened ([RanLine]): why it ran, and, once
 * that is really there, what came of it. The engine doesn't wait for a window to fill or for music to sound, so this does.
 *
 * A run that changed nothing that could be seen has no line. Two at once come one after the other. Everything here but
 * [press] runs on the editor's worker, as the engine does.
 */
internal class RunLines(
    private val scope: CoroutineScope,
    private val controller: HomeController,
    private val car: StateFlow<CarStatus>,
    /** Automations run on the car's display now. */
    private val onCar: () -> Boolean,
    private val ports: AutomationPorts,
    private val text: (Int, List<Any>) -> String,
    private val units: () -> Units,
    /** Starts the app in a window again and waits for it. */
    private val retry: suspend (onCar: Boolean, PaneId) -> PaneObservation?,
    /** How long a line stays once all is said, as the person has Android set for that. */
    private val staysMs: () -> Long,
    /** Refresh the page if it is already open when an observation or a Retry changes the result. */
    private val changed: () -> Unit = {},
) {
    /** Capture ownership when the playback command finishes. Later steps can take several seconds. */
    private class Sound(val failure: ConnectMusic?, val token: Any?)

    private fun sound(failure: ConnectMusic?) = Sound(failure, if (failure == null) ports.playingSession() else null)

    private class Step(
        val action: ActionSpec, val result: ActionResult, val requestId: String, val editor: ScreenEditor?,
        /** The windows before and after it, if it moved any. */
        val offer: UndoOffer?,
        val wasPlaying: Boolean, val sound: CompletableDeferred<Sound>, val context: ActionContext,
    )

    private class Run(val rule: AutomationRule, val why: String, val onCar: Boolean) {
        val steps = ArrayList<Step>()
        val over = CompletableDeferred<Unit>()
        var context: ActionContext? = null

        fun current() = context?.current?.invoke() == true

        fun record(outcomes: List<Pair<ActionSpec, Went>>) {
            context?.observed?.invoke(steps.zip(outcomes) { step, (_, outcome) ->
                when (outcome) {
                    Went.Unnoticed -> step.result
                    is Went.Done -> if (outcome.there) ActionResult.Done(outcome.said) else ActionResult.Partial(outcome.said)
                    is Went.Failed -> {
                        val what = outcome.what.replaceFirstChar { it.uppercase() } + "."
                        ActionResult.Failed(listOfNotNull(what, outcome.advice).joinToString(" "))
                    }
                }
            })
        }
    }

    /** What an action came to for somebody who looks. */
    private sealed interface Went {
        /** Nothing that can be seen. */
        data object Unnoticed : Went

        /** [there] false: it was done, and isn't all that was asked for, such as a place on the map without its route. */
        data class Done(val said: String, val undo: Undo? = null, val there: Boolean = true) : Went

        /** [what] stands after "but". [advice] is a sentence. [again] has one more try. */
        class Failed(val what: String, val advice: String? = null, val again: (suspend () -> Went)? = null) : Went
    }

    private sealed interface Undo {
        data class Windows(val offer: UndoOffer) : Undo
        class Music(val token: Any) : Undo
    }

    private var current: Run? = null
    private var ids = 0L
    private val turns = mapOf(true to Mutex(), false to Mutex())

    private sealed interface Event {
        class Press(val what: RanPress) : Event
        class Visible(val shown: Boolean) : Event
    }

    private val presses = ConcurrentHashMap<Long, Channel<Event>>()

    /** A button of line [id] was pressed. From any thread. */
    fun press(id: Long, what: RanPress) {
        presses[id]?.trySend(Event.Press(what))
    }

    /** The card is on a resumed display and no other panel covers it. From any thread. */
    fun visible(id: Long, visible: Boolean) {
        presses[id]?.trySend(Event.Visible(visible))
    }

    /** Has the engine [execute] [run] and tells it. Returns as soon as the engine is done. */
    suspend fun tell(run: PendingRun, rule: AutomationRule?, execute: suspend () -> Unit) {
        val now = rule?.let { Run(it, run.why, it.trigger != Trigger.CarDisconnected && car.value.phase != CarLinkPhase.NONE) }
        current = now
        try {
            execute()
        } finally {
            current = null
            now?.over?.complete(Unit)
        }
    }

    /** [actions], and what each of them did during [tell] is noticed. */
    fun watching(actions: AutomationActions): ActionExecutor = object : ActionExecutor by actions {
        override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult {
            val run = current
            val here = run?.onCar ?: (car.value.phase != CarLinkPhase.NONE)
            val bound = context.copy(onCar = here)
            if (run != null && run.context == null) {
                run.context = bound
                scope.launch { kept { show(run) } }
            }
            val display = action.command == ScreenEditorActionExecutor.OPEN_APP || action.command == AutomationActions.NAVIGATE
            if (here && display) car.awaitOpened()
            val status = car.value
            val unavailable = here && display && (!context.current() || status.opening || !status.projecting || !onCar())
            val failed = if (unavailable) ActionResult.Failed(say(R.string.automation_car_unavailable)) else null
            if (run == null) return failed ?: actions.execute(action, bound, position)
            val editor = if (here) controller.carEditor else controller.editor
            val before = editor?.live?.takeIf { action.command == ScreenEditorActionExecutor.OPEN_APP }
            val wasPlaying = action.command in MUSIC && ports.playing()
            val coming = CompletableDeferred<Sound>()
            fun noticed(result: ActionResult) {
                if (action.command == AutomationActions.PLAY_MUSIC && result is ActionResult.Done && !wasPlaying) coming.complete(sound(null))
                val now = editor?.live
                val offer = if (before == null || now == null || before.revision == now.revision) null else UndoOffer(before.revision, now.revision)
                // An Undo the edge still had would put back more than it says.
                if (editor != null && before != null && offer != null) controller.edited(editor, before, undoable = false)
                run.steps += Step(action, result, position.requestId, editor, offer, wasPlaying, coming, bound)
            }
            try {
                return (failed ?: actions.execute(action, bound, position) { coming.complete(sound(it)) }).also(::noticed)
            } catch (e: Exception) {
                noticed(ActionResult.Failed(""))
                throw e
            }
        }
    }

    private fun say(@StringRes id: Int, vararg args: Any) = text(id, args.toList())

    // ------------------------------------------------------------------ on the screen

    private suspend fun show(run: Run) {
        val known = CompletableDeferred<List<Pair<ActionSpec, Went>>>()
        scope.launch {
            kept {
                run.over.await()
                known.complete(run.steps.map { it.action to went(it) }.also(run::record))
                changed()
            }
            known.complete(emptyList())
        }
        val here = run.onCar
        if (here) {
            car.awaitOpened()
            if (car.value.opening || !onCar() || !run.current()) return
        }
        val line = RanLine(++ids, because(run) + ".", run.rule.trigger, run.rule.actions.first(), RanState.WAITS)
        // Nothing flashes up for what is there at once, or was before.
        withTimeoutOrNull(GLANCE_MS) { known.await() }
        if (!known.isCompleted) turns.getValue(here).withLock {
            if (!known.isCompleted) {
                put(here, line)
                withTimeoutOrNull(PATIENCE_MS) { known.await() }
            }
            if (known.isCompleted) return finish(run, here, line, known.await())
            put(here, null)
        }
        val went = known.await()
        turns.getValue(here).withLock { finish(run, here, line, went) }
    }

    /** Says what came of it until its time is up, and does what is pressed. */
    private suspend fun finish(run: Run, here: Boolean, line: RanLine, first: List<Pair<ActionSpec, Went>>) {
        var went = first
        val events = Channel<Event>(Channel.UNLIMITED)
        presses[line.id] = events
        var visible = false
        try {
            while (run.current()) {
                val now = told(run, line, went) ?: return
                put(here, now)
                val token = if (now.press == RanPress.UNDO) musicToken(went) else null
                val event = withTimeoutOrNull(if (visible) staysMs() else MAX_HIDDEN_MS) {
                    if (token == null || !visible) events.receive() else {
                        var received: Event? = null
                        while (received == null && run.current() && ports.playingSession() == token) {
                            received = withTimeoutOrNull(HEAR_MS) { events.receive() }
                        }
                        received
                    }
                } ?: return
                if (event is Event.Visible) {
                    visible = event.shown
                    continue
                }
                if (!run.current()) return
                when ((event as Event.Press).what) {
                    RanPress.HOLD -> Unit
                    RanPress.UNDO -> if (now.press == RanPress.UNDO) {
                        val editor = if (here) controller.carEditor else controller.editor
                        if (now.pressAt(editor?.live?.revision) != RanPress.UNDO) return
                        if (run.steps.any { it.offer != null && it.editor !== editor }) return
                        return undo(here, now, went)
                    }
                    RanPress.AGAIN -> {
                        if (now.press != RanPress.AGAIN) return
                        val failed = went.indexOfFirst { (it.second as? Went.Failed)?.again != null }
                        put(here, line)
                        val result = (went.getOrNull(failed)?.second as? Went.Failed)?.again?.invoke() ?: return
                        went = went.toMutableList().apply { set(failed, went[failed].first to result) }
                        run.record(went)
                        changed()
                    }
                }
            }
        } finally {
            presses.remove(line.id)
            put(here, null)
        }
    }

    private fun put(here: Boolean, line: RanLine?) = controller.ran(line, onCar = here)

    private fun told(run: Run, line: RanLine, went: List<Pair<ActionSpec, Went>>): RanLine? {
        val because = because(run)
        val done = went.mapNotNull { it.second as? Went.Done }
        val (action, failed) = went.firstNotNullOfOrNull { (action, w) -> (w as? Went.Failed)?.let { action to it } } ?: (null to null)
        if (failed != null) {
            val text = if (done.isEmpty()) say(R.string.ran_but, because, failed.what)
            else (listOf("$because.") + done.map { it.said } + (failed.what.capital() + ".")).joinToString(" ")
            return line.copy(
                text = listOfNotNull(text, failed.advice).joinToString(" "), action = action!!, state = RanState.FAILED,
                press = RanPress.AGAIN.takeIf { failed.again != null },
            )
        }
        if (done.isEmpty()) return null
        // All of it or nothing: half an Undo would be a surprise.
        val undo = done.map { it.undo }.takeIf { null !in it }
        val moved = undo.orEmpty().filterIsInstance<Undo.Windows>().map { it.offer }
        // A manual edit between two steps belongs to the person. Restoring the first revision would erase it.
        val together = undo != null && moved.zipWithNext().all { (first, next) -> first.at == next.before }
        return line.copy(
            text = (listOf("$because.") + done.map { it.said }).joinToString(" "), action = went.first { it.second is Went.Done }.first,
            state = if (done.all { it.there }) RanState.DONE else RanState.WAITS, press = RanPress.UNDO.takeIf { together },
            offer = if (!together || moved.isEmpty()) null else UndoOffer(moved.first().before, moved.last().at),
        )
    }

    private fun musicToken(went: List<Pair<ActionSpec, Went>>): Any? =
        went.firstNotNullOfOrNull { ((it.second as? Went.Done)?.undo as? Undo.Music)?.token }

    private suspend fun undo(here: Boolean, line: RanLine, went: List<Pair<ActionSpec, Went>>) {
        val music = musicToken(went)
        if (music != null && ports.playingSession() != music) return
        line.offer?.let {
            val back = EditIntent.TakeBack(it)
            controller.onIntent(if (here) OnDisplay(controller.carState.value.profile, back) else back)
        }
        if (music != null) ports.pauseSession(music)
    }

    /** "You parked", "Your car connected", "It's 07:30": what the run's record says it ran for. */
    private fun because(run: Run): String = when (val t = run.rule.trigger) {
        is Trigger.TimeOfDay -> say(R.string.ran_time, units().time(t.minuteOfDay))
        else -> units().say(run.why.removePrefix("when ")).capital()
    }

    private fun String.capital() = replaceFirstChar { it.uppercase() }

    // ------------------------------------------------------------------ what came of it

    private suspend fun went(step: Step): Went = when (step.action.command) {
        ScreenEditorActionExecutor.OPEN_APP -> opened(step)
        AutomationActions.PLAY_MUSIC -> sounded(step, MediaKey.PLAY)
        AutomationActions.PAUSE_MUSIC -> sounded(step, MediaKey.PAUSE)
        else -> when (val result = step.result) {
            is ActionResult.Done -> Went.Done(result.detail).takeIf { result.detail.isNotBlank() } ?: Went.Unnoticed
            is ActionResult.Partial -> Went.Done(result.detail, there = false)
            is ActionResult.Failed -> Went.Failed(
                step.action.parameters["place"]?.let { say(R.string.ran_no_route, it) } ?: say(R.string.ran_no_action), result.reason.ifBlank { null },
            )
        }
    }

    private suspend fun opened(step: Step): Went {
        val app = step.action.parameters["label"] ?: step.action.parameters["package"].orEmpty()
        val didnt = say(R.string.ran_not_opened, app)
        val offer = step.offer
        // It changed nothing: the app was there already, or couldn't be.
        if (offer == null || step.editor == null) return when (val result = step.result) {
            is ActionResult.Failed -> Went.Failed(didnt, result.reason.ifBlank { null })
            else -> Went.Unnoticed
        }
        val done = Went.Done(say(R.string.ran_opened, app), Undo.Windows(offer))
        fun there() = step.editor.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == step.action.parameters["package"] }
        return when (val outcome = step.editor.awaitOutcome(step.requestId)) {
            is EditOutcome.PaneFailed -> {
                // Somebody closed its window meanwhile.
                if (!there()) return Went.Unnoticed
                val here = step.editor === controller.carEditor
                fun failed(pane: PaneId): Went = Went.Failed(didnt) {
                    if (!there() || step.editor !== (if (here) controller.carEditor else controller.editor)) Went.Unnoticed
                    else if (retry(here, pane) == PaneObservation.Appeared) done else failed(pane)
                }
                failed(outcome.failures.first().pane)
            }

            else -> if (there()) done else Went.Unnoticed
        }
    }

    private suspend fun sounded(step: Step, key: MediaKey): Went = when (step.result) {
        is ActionResult.Partial -> came(step.sound, key, step.context)
        is ActionResult.Done -> when {
            step.wasPlaying == (key == MediaKey.PLAY) -> Went.Unnoticed
            key == MediaKey.PLAY -> heard(key, step.context, step.sound.await().token)
            else -> heard(key, step.context, null)
        }
        is ActionResult.Failed ->
            if (ports.musicAllowed() == false) Went.Failed(
                // In the car the phone is away.
                say(still(key)), say(if (step.editor === controller.carEditor) R.string.ran_music_access_later else R.string.action_music_access),
            ) else silent(key, step.context)
    }

    /** Music that waited for the car's sound. Something else can have taken its place, and then nobody hears of it. */
    private suspend fun came(late: CompletableDeferred<Sound>, key: MediaKey, context: ActionContext): Went {
        val report = withTimeoutOrNull(SOUND_MS) { late.await() } ?: return Went.Failed(say(still(key)))
        if (!context.current()) return Went.Failed(say(still(key)), say(R.string.automation_stopped))
        return when (report.failure) {
            null -> heard(key, context, report.token)
            ConnectMusic.SILENT -> silent(key, context)
            ConnectMusic.NO_SPEAKER -> Went.Failed(say(still(key)), say(R.string.music_no_speaker))
        }
    }

    /** A player that took the key may still need a moment. */
    private suspend fun heard(key: MediaKey, context: ActionContext, token: Any?): Went {
        val play = key == MediaKey.PLAY
        repeat(HEAR_TIMES) {
            if (ports.playing() == play) return if (play) {
                val undo = token?.takeIf { ports.playingSession() == it }?.let { Undo.Music(it) }
                Went.Done(say(R.string.ran_played), undo)
            } else Went.Done(say(R.string.ran_paused))
            delay(HEAR_MS)
        }
        return silent(key, context)
    }

    private fun silent(key: MediaKey, context: ActionContext): Went = Went.Failed(say(still(key))) {
        val late = CompletableDeferred<Sound>()
        when (ports.music(key, context.current) { late.complete(sound(it)) }) {
            null -> came(late, key, context)
            MediaKeyResult.Sent -> heard(key, context, if (key == MediaKey.PLAY) ports.playingSession() else null)
            else -> silent(key, context)
        }
    }

    @StringRes
    private fun still(key: MediaKey): Int = if (key == MediaKey.PLAY) R.string.ran_not_played else R.string.ran_not_paused

    companion object {
        /** As long as the edge offers Undo. */
        const val STAYS_MS = 8_000L
        // Don't block later lines forever if the display goes away.
        private const val MAX_HIDDEN_MS = 120_000L
        private val MUSIC = setOf(AutomationActions.PLAY_MUSIC, AutomationActions.PAUSE_MUSIC)
        private const val GLANCE_MS = 150L

        /** A little more than a window has to fill. */
        private const val PATIENCE_MS = ScreenEditor.OUTCOME_TIMEOUT_MILLIS + 1_000

        /** A car's sound has a minute to come, and a player some seconds after that. */
        private const val SOUND_MS = 90_000L
        private const val HEAR_MS = 500L
        private const val HEAR_TIMES = 12
    }
}
