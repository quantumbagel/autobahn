// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.workflow

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

/** Neither the recording nor its command is part of the task model's history. */
internal data class WorkflowReply(val status: TurnStatus, val message: String)

/** A recording holds semantic actions only. A skipped or unsupported turn invalidates the entire take. */
internal class WorkflowConversation(
    private val book: WorkflowBook,
    private val dashboard: DashboardHost?,
    private val apps: AppCatalogPort?,
    private val runner: WorkflowRunner?,
    private val knownContent: (String) -> Boolean,
) {
    /** The screen of one display. Another display's can have the same revision. */
    private data class Spot(val editor: ScreenEditor, val revision: Long)

    /** A whole command. [text] is what follows "with", as it was typed; empty when nothing does. */
    private class Command(val verb: String, val arg: String = "", val text: String? = null)

    private val stepCount = MutableStateFlow<Int?>(null)

    /** Steps in the recording under way, 0 before the first. Null without one, so also while saving it is confirmed. */
    val recordedSteps: StateFlow<Int?> = stepCount.asStateFlow()

    private var last: List<WorkflowStep>? = null
    private var recording: Workflow? = null
        set(value) {
            field = value
            stepCount.value = value?.steps?.size
        }
    private var recordedAt: Spot? = null
    private var clearedAt: Spot? = null
    private var clears = 0

    /** Drops what could still be saved, including a workflow whose question is on screen now. */
    fun clear() {
        last = null
        recording = null
        recordedAt = null
        clearedAt = spot()
        clears++
    }

    fun observed(steps: List<WorkflowStep>?, startingRevision: Long?): String? {
        val here = spot()
        val current = recording
        if (current == null) {
            // A turn that was already changing the screen when everything was cleared must not bring its steps back.
            val cleared = clearedAt
            val stale = cleared != null && here?.editor === cleared.editor &&
                    startingRevision != null && startingRevision < cleared.revision
            last = steps.takeUnless { stale }
            return null
        }
        val next = steps?.let { current.copy(steps = current.steps + it) }
        val moved = here?.editor !== recordedAt?.editor || startingRevision != recordedAt?.revision
        if (next == null || moved || runCatching { WorkflowBook.validate(next) }.isFailure) {
            clear()
            return "Recording stopped. I couldn't keep every step, so nothing was saved."
        }
        recording = next
        recordedAt = here
        val count = next.steps.size
        return "Recording: ${if (count == 1) "1 step" else "$count steps"} so far. Say “Finish recording” to review."
    }

    /** Routing hint only. The caller must never treat a positive answer as approval to run a step. */
    fun concerns(input: String): Boolean {
        val line = input.trim()
        if (!POSSIBLE.containsMatchIn(line)) return false
        return runCatching { concernsWorkflows(line) }.getOrDefault(true)
    }

    /** Whether [input], which may go on, could still become a command for the local workflow library. More often true than [concerns]. */
    fun mayConcern(input: String): Boolean = recording != null || BEGINS.containsMatchIn(input) || concerns(input)

    /** Null means this is not a command for the local workflow library. Never interpret provider or app output here. */
    suspend fun handle(
        input: String,
        blocked: Boolean,
        confirm: suspend (Consequence) -> Boolean,
        execute: suspend (String, JsonObject) -> ToolExecution,
        running: (Workflow) -> Unit,
    ): WorkflowReply? {
        val line = input.trim()
        val command = (if (BREAK.containsMatchIn(line)) null else read(line))
            ?: return if (concerns(line)) no(NOT_ONE_COMMAND) else null
        val arg = command.arg
        if (command.verb == "cancel recording") {
            clear()
            return done("Recording cancelled. Nothing was saved.")
        }
        // After a question "Open Workbench" may be the answer. With text it can only be the workflow.
        if (blocked && command.verb == "open" && command.text == null) return null
        if (blocked) return no("Finish the current question or request first.")
        return try {
            when (command.verb) {
                "start recording workflow", "start recording a workflow" -> {
                    if (recording != null) return no("Finish or cancel the recording first.")
                    checkName(arg)?.let { return it }
                    last = null
                    recording = Workflow(arg, emptyList())
                    recordedAt = spot()
                    done("Recording assistant actions, not audio. Say “Finish recording” to save it or “Cancel recording” to discard it.")
                }
                "finish recording", "stop recording" -> {
                    val pending = recording ?: return no("There is no workflow being recorded.")
                    val unchanged = recordedAt == spot()
                    clear()
                    if (!unchanged) no("The layout or display changed after the last step. Nothing was saved.")
                    else save(pending, confirm)
                }
                "remember that as", "remember this as", "remember this workflow as", "remember that workflow as",
                "save this workflow as", "save that as a workflow called", "save workflow as" -> {
                    if (recording != null) return no("A recording is in progress. Say “Finish recording” to save it.")
                    val steps = last ?: return no("The last request can't be saved as a workflow.")
                    save(Workflow(arg, steps), confirm)
                }
                "remember app", "remember layout" -> {
                    // No name contains "as", so the last one ends the app or layout: "Dress as You" can have a nickname.
                    val cut = AS.findAll(arg).lastOrNull()
                        ?: return no("Give the exact name, then “as” and a nickname.")
                    val target = arg.substring(0, cut.range.first)
                    val step = alias(command.verb, target)
                        ?: return no(if (command.verb == "remember app") "Name one installed app." else "Name one saved layout.")
                    save(Workflow(arg.substring(cut.range.last + 1), listOf(step)), confirm) { alias(command.verb, target) == step }
                }
                "list workflows", "show workflows", "list my workflows", "show my workflows" -> {
                    val saved = book.view()
                    done(if (saved.isEmpty()) "You have no saved workflows." else saved.joinToString("\n") { it.name })
                }
                "forget workflow", "delete workflow" -> {
                    val saved = book.find(arg) ?: return missing()
                    if (!confirm(Consequence(ConsequenceKind.FORGET_PREFERENCE, "Forget the workflow “${saved.name}”?"))) return no("Nothing was forgotten.")
                    if (book.find(arg) !== saved) return no("That workflow changed. Nothing was forgotten.")
                    book.forget(arg)
                    done("Workflow forgotten.")
                }
                "run", "open", "run workflow", "run shortcut" -> {
                    val saved = book.find(arg) ?: return missing()
                    if (recording != null) return no("Finish or cancel the recording first.")

                    if (saved.needsText && command.text.isNullOrBlank()) return no("Say “Run”, the workflow name, “with” and the new text.")
                    if (!saved.needsText && command.text != null) return no("This workflow takes no text.")
                    val engine = runner ?: return no("The dashboard isn't ready.")
                    last = null
                    running(saved)
                    val result = engine.run(saved, command.text, execute) { app, question ->
                        // The question says that what is in the field goes.
                        val covers = setOf(ConsequenceKind.REPLACE_CONTENT)
                        confirm(Consequence(ConsequenceKind.UNCLASSIFIED_APP_ACTION, question, app, covers = covers)) &&
                                book.find(saved.name) === saved
                    }
                    if (result.completed) done(result.message) else no(result.message)
                }
                else -> no(NOT_ONE_COMMAND)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            no("Couldn't complete the workflow request. Go to Settings, then Assistant, then Memory.")
        }
    }

    // ------------------------------------------------------------------ what was said

    /** The one command that [line] is, whole and alone. Null for everything else, also for a request that only looks like one. */
    private fun read(line: String): Command? {
        val said = COMMAND.matchEntire(line.replace(SPACES, " ").replace(END, "")) ?: return null
        val verb = said.groupValues[1].lowercase()
        val arg = said.groupValues[2].trim()
        return when (verb) {
            in NO_ARGUMENTS -> if (arg.isEmpty()) Command(verb) else null
            "remember that as", "remember this as" -> if (SENTENCE.containsMatchIn(arg)) null else Command(verb, arg)
            // "Remember app updates are off" is something to remember, not a nickname.
            "remember app", "remember layout" ->
                if (AS_OR_END.containsMatchIn(arg) || alias(verb, arg) != null) Command(verb, arg) else null

            "run", "open", "run workflow", "run shortcut" -> readRun(verb, arg, line)
            else -> Command(verb, arg)
        }
    }

    private fun readRun(verb: String, arg: String, line: String): Command? {
        val cut = WITH.find(arg)
        val name = if (cut == null) arg else arg.substring(0, cut.range.first)
        // Keep punctuation in a literal input, even a final period normally stripped from a spoken name.
        val text = cut?.let { WITH.find(line)?.let { line.substring(it.range.last + 1) }.orEmpty() }
        val command = Command(verb, name, text)
        if (verb != "run" && verb != "open") return command
        val saved = runCatching { book.find(name) }
        // Ordinary opens must still resolve against apps and layouts, even after a storage failure.
        if (verb == "open") return command.takeIf { saved.getOrNull() != null && !collision(name) && !collision(arg) }
        if (saved.getOrNull() != null) return command
        // "Run a marathon" and "run Maps with Music" are ordinary requests. Otherwise "run NAME with TEXT" is for a workflow,
        // and stays here though the name was misheard.
        if (name.length > WorkflowBook.MAX_NAME || NO_NAME.containsMatchIn(name) || collision(name)) return null
        return command.takeIf { text != null || saved.isFailure }
    }

    /**
     * Whether [line], which is not one command, still asks for something about workflows: broken over lines, unfinished,
     * negated, politely put or joined to another request. It is refused here, because its names and text are not the
     * provider's. This only ever refuses, so it may match more loosely than [read].
     */
    private fun concernsWorkflows(line: String): Boolean {
        val whole = tidy(line)
        if (read(whole) != null) return true
        val saved = runCatching { book.view() }.getOrDefault(emptyList())
        return (line.split(CLAUSE_END).map(::tidy) + whole).any { concernsWorkflows(it, saved) }
    }

    private fun concernsWorkflows(clause: String, saved: List<Workflow>): Boolean {
        val lead = LEAD.find(clause)?.value.orEmpty()
        val said = clause.removePrefix(lead)
        if (EXPLICIT.containsMatchIn(said) || recording != null && RECORDING.containsMatchIn(said)) return true
        val arg = RUN.matchEntire(said)?.groupValues?.get(1) ?: return false
        val name = arg.split(WITH, limit = 2).first()
        if (saved.none { WorkflowBook.key(it.name) == WorkflowBook.key(name) } && collision(name)) return false
        val words = WorkflowBook.spoken(arg)
        return saved.any {
            val own = WorkflowBook.spoken(it.name)
            // "Run Library lookup for ..." can hold the text as well as "with" does.
            if (words == own) true
            else words.startsWith("$own ") && (it.needsText || AFTER_NAME.containsMatchIn(words.removePrefix("$own ")))
        }
    }

    private fun tidy(text: String) = text.replace(INVISIBLE, "").replace(GAP, " ").replace('\u2019', '\'').trim()

    // ------------------------------------------------------------------ names

    /** [name] can already be an app or a saved layout, perhaps only in part. */
    private fun collision(name: String): Boolean = runCatching {
        knownContent(name) || dashboard?.editor?.namedScreens.orEmpty().any { ScreenNames.same(it, name) }
    }.getOrDefault(true)

    /** An app or a saved layout has the whole [name]. */
    private fun inUse(name: String): Boolean {
        val wanted = WorkflowBook.spoken(name)
        val others = apps?.installed().orEmpty().map { it.label } +
                dashboard?.editor?.namedScreens.orEmpty()
        return others.any { WorkflowBook.spoken(it) == wanted }
    }

    private fun checkName(name: String): WorkflowReply? = when {
        !WorkflowBook.validNewName(name) -> no("Choose a short, distinct name that isn't a command.")
        book.view().any { WorkflowBook.spoken(it.name) == WorkflowBook.spoken(name) } ->
            no("Another workflow has that name. Choose a different one.")
        inUse(name) -> no("An app or saved layout has that name. Choose a different one.")
        else -> null
    }

    private fun alias(verb: String, target: String): WorkflowStep? = if (verb == "remember app") {
        apps?.installed()?.singleOrNull { it.label.equals(target, true) || it.packageName == target }
            ?.let { WorkflowStep(WorkflowOp.PLACE, "app:${it.packageName}") }
    } else {
        dashboard?.editor?.namedScreens?.singleOrNull { ScreenNames.same(it, target) }
            ?.let { WorkflowStep(WorkflowOp.SCREEN, it) }
    }

    // ------------------------------------------------------------------ saving

    /** [current]: whether [workflow] is still what the question was about when the answer comes. */
    private suspend fun save(
        workflow: Workflow,
        confirm: suspend (Consequence) -> Boolean,
        current: () -> Boolean = { true },
    ): WorkflowReply {
        checkName(workflow.name)?.let { return it }
        if (workflow.steps.isEmpty()) return no("No steps were recorded.")
        val question = "Save workflow “${workflow.name}”?\n${workflow.preview()}"
        val asked = clears
        if (!confirm(Consequence(ConsequenceKind.REMEMBER_PREFERENCE, question))) return no("Workflow not saved.")
        if (clears != asked || !current()) return no("Something changed before you answered. Nothing was saved.")
        checkName(workflow.name)?.let { return it }
        book.add(workflow)
        last = null
        val steps = workflow.steps.size.takeIf { it > 1 }?.let { " with $it steps" }.orEmpty()
        return done("Saved$steps. To use it, say “Run ${workflow.name}" + if (workflow.needsText) " with” and the new text." else "”.")
    }

    private fun spot(): Spot? = dashboard?.editor?.let { Spot(it, it.live.revision) }

    private fun missing() = no("No saved workflow matches that name.")
    private fun no(message: String) = WorkflowReply(TurnStatus.NOT_DONE, message)
    private fun done(message: String) = WorkflowReply(TurnStatus.COMPLETED, message)

    private companion object {
        const val NOT_ONE_COMMAND = "Give one complete workflow command at a time, on one line. Nothing was done."

        // Most requests need no workflow lookup or scan of the stored names.
        val POSSIBLE = regex("workflow|shortcut|recording|remember|run|open|[\\p{Cf}\\p{Cc}]")
        val BEGINS = regex("workflow|shortcut|recording|\\b(?:remember|save|run)\\b")
        val NO_ARGUMENTS = setOf("finish recording", "stop recording", "cancel recording", "list workflows",
            "show workflows", "list my workflows", "show my workflows")
        val COMMAND = regex("(start recording (?:a )?workflow|finish recording|stop recording|cancel recording|" +
                "remember (?:that|this)(?: workflow)? as|save that as a workflow called|save (?:this )?workflow as|remember app|remember layout|" +
                "(?:list|show) (?:my )?workflows|forget workflow|delete workflow|run workflow|run shortcut|run|open)(?: (.+))?")
        val AS = regex(" as ")
        val AS_OR_END = regex(" as(?: |$)")
        val WITH = regex("\\p{Zs}+with(?:\\p{Zs}+|$)")
        val SPACES = regex("\\p{Zs}+")

        /** One mark ends a command. More of them, or a question mark, leave it open. */
        val END = regex(" ?[.!]$")
        val BREAK = regex("[\\p{Cc}\\u2028\\u2029]")
        val GAP = regex("[\\p{Z}\\p{Cc}]+")
        val INVISIBLE = regex("\\p{Cf}+")

        /** Not a colon: what follows one is usually content. */
        val CLAUSE_END = regex("[\\p{Cc}\\u2028\\u2029.,;!?\\u2026]+|\\b(?:and|then)\\b")

        /** How "Remember that as ..." goes on when it is not followed by a name. */
        const val SENTENCE_START = "(?!an? (?:new )?(?:workflow|shortcut)\\b)" +
                "(?:a|an|of|if|when|though|i|i['\\u2019]m|i['\\u2019]ve|we|you|he|she|they|(?:long|soon|far|much|many) as)\\b"
        val SENTENCE = regex("^$SENTENCE_START")

        /** What follows "run" in ordinary speech, and is not how a workflow's name begins. */
        val NO_NAME = regex("^(?:a|an|some|another|it|this|that|these|those|me|us|through|over|by|to|into|down|out|up|off|away|for|from)\\b")

        val LEAD = regex("^(?:(?:please|hey|hi|ok|okay|now|just|so|well|no|actually|also|can you|could you|would you|will you|" +
                "i want to|i want you to|i'd like to|i'd like you to|i don't want to|i don't want you to|let's|don't|dont|do not|never) ){0,6}")

        val EXPLICIT = regex("^(?:(?:start|begin) recording (?:(?:a|the|my|new) ){0,3}workflow\\b|" +
                "record (?:(?:a|the|my|new) ){0,3}workflow(?: called\\b| named\\b|$)|" +
                "remember (?:that|this) workflow as\\b|remember (?:that|this) as(?:$| (?!$SENTENCE_START))|" +
                "save (?:(?:that|this) )?workflow as\\b|save (?:that|this) as a workflow\\b|remember (?:app|layout) .+ as\\b|" +
                "(?:run|forget|delete) (?:(?:a|the|my) )?workflow\\b|run (?:(?:a|the|my) )?shortcut\\b|" +
                "(?:list|show)(?: me)?(?: all)?(?: my| the)? workflows$)")
        val RECORDING = regex("^(?:finish|stop|cancel|end) recording\\b")
        val RUN = regex("run (.+)")
        val AFTER_NAME = regex("^(?:with|workflow|shortcut|please|now|thanks|thank you|for me)\\b")

        fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
    }
}
