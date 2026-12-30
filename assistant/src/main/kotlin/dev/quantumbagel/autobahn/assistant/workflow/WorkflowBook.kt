// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.workflow

import dev.quantumbagel.autobahn.assistant.session.SpokenAnswer
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import java.text.Normalizer
import java.util.Collections
import java.util.Locale

class InMemoryWorkflowStore(initial: List<Workflow> = emptyList()) : WorkflowStore {
    private var all = frozen(initial)

    @Synchronized
    override fun load(): List<Workflow> = all

    @Synchronized
    override fun save(entries: List<Workflow>) {
        all = frozen(entries)
    }
}

/**
 * The workflows the person kept, by name. The store is read once, on first use, and kept in memory: [find] may be called
 * for every utterance. One bad record makes the whole store unreadable; nothing is repaired, dropped or written over, and
 * only [forgetAll] starts again.
 *
 * Invalid input and conflicts throw [IllegalArgumentException], storage trouble [IllegalStateException]. The messages can
 * be shown to the person, and carry neither names, contents nor the store's own error.
 */
class WorkflowBook(private val store: WorkflowStore = InMemoryWorkflowStore()) {
    private var cached: List<Workflow>? = null
    private var unreadable = false

    @Synchronized
    fun view(): List<Workflow> = entries()

    /** The workflow called [name] as a whole, or null. Words that cannot be a name never reach the store. */
    @Synchronized
    fun find(name: String): Workflow? {
        if (!validName(name)) return null
        val wanted = key(name)
        return entries().firstOrNull { key(it.name) == wanted }
    }

    @Synchronized
    fun add(workflow: Workflow) {
        val added = frozen(workflow).let { it.copy(name = clean(it.name)) }
        validate(added)
        require(validNewName(added.name)) { BAD_NAME }
        val all = entries()
        require(all.none { spoken(it.name) == spoken(added.name) }) { NAME_TAKEN }
        require(all.size < MAX_WORKFLOWS) { "You can save up to $MAX_WORKFLOWS workflows." }
        save(all + added)
    }

    /** A change of only capitals or spacing is a rename too. */
    @Synchronized
    fun rename(name: String, newName: String) {
        require(validNewName(newName)) { BAD_NAME }
        val all = entries()
        val at = indexOf(name, all)
        require(all.withIndex().none { (i, w) -> i != at && spoken(w.name) == spoken(newName) }) { NAME_TAKEN }
        save(all.mapIndexed { i, w -> if (i == at) w.copy(name = clean(newName)) else w })
    }

    @Synchronized
    fun forget(name: String) {
        val all = entries()
        val at = indexOf(name, all)
        save(all.filterIndexed { i, _ -> i != at })
    }

    /** Works on an unreadable store as well: it is the person's way out of one. */
    @Synchronized
    fun forgetAll() = save(emptyList())

    private fun indexOf(name: String, all: List<Workflow>): Int {
        val at = if (validName(name)) all.indexOfFirst { key(it.name) == key(name) } else -1
        require(at >= 0) { "There is no workflow with that name." }
        return at
    }

    private fun entries(): List<Workflow> {
        cached?.let { return it }
        if (!unreadable) {
            try {
                return checked(store.load()).also { cached = it }
            } catch (e: Exception) {
                // Remembered too, so that a damaged file is not read again for every utterance.
                unreadable = true
            }
        }
        throw IllegalStateException("The saved workflows can't be read.")
    }

    private fun save(next: List<Workflow>) {
        val kept = frozen(next)
        try {
            store.save(kept)
        } catch (e: Exception) {
            // What the store holds now is not known: the next use reads it again.
            cached = null
            unreadable = false
            throw IllegalStateException("The workflows couldn't be saved.")
        }
        cached = kept
        unreadable = false
    }

    companion object {
        const val MAX_STEPS: Int = 12
        const val MAX_WORKFLOWS: Int = 50
        const val MAX_NAME: Int = 40

        private const val MAX_RAW_NAME = 160
        private const val MAX_REFERENCE = 255
        private const val BAD_NAME = "That name can't be used for a workflow."
        private const val NAME_TAKEN = "Another workflow has that name."

        /** Letters, digits, spaces, apostrophes and hyphens, with a letter somewhere. */
        private val NAME = Regex("(?=.*\\p{L})[\\p{L}\\p{Nd}][\\p{L}\\p{M}\\p{Nd}' -]*")
        private val WORD_BREAK = Regex("[ -]+")
        private val NOT_SPOKEN = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val SIDES = setOf("start", "end", "top", "bottom")
        private val SIZES = setOf("bigger", "smaller")

        private val ARTICLES = setOf("my", "the")

        /** Join two requests, or a workflow and its text. */
        private val JOINERS = setOf("and", "then", "with")

        /** Words with a meaning of their own as a whole utterance. Yes and no are [SpokenAnswer]'s. */
        private val RESERVED = setOf(
            "home", "back", "next", "previous", "help", "done", "again", "continue", "later", "talk", "listen", "new",
            "all", "everything", "nothing", "this", "that", "it", "this one", "that one", "same", "selected", "selection",
            "other", "other one", "another one", "other side", "current", "active", "focused", "first", "second", "third",
            "last", "one", "left", "right", "top", "bottom", "left side", "right side", "app", "apps", "window", "windows",
            "pane", "panes", "tile", "tiles", "screen", "screens", "layout", "layouts", "workflow", "workflows", "shortcut",
            "shortcuts", "nevermind",
        )

        private val COMMANDS = setOf(
            "open", "close", "show", "hide", "put", "place", "move", "swap", "replace", "resize", "switch", "change", "go",
            "navigate", "play", "pause", "resume", "unpause", "stop", "start", "begin", "run", "launch", "load", "use", "save",
            "add", "remove", "delete", "rename", "forget", "remember", "create", "make", "set", "turn", "call", "text", "send",
            "type", "write", "enter", "read", "search", "find", "tell", "ask", "take", "bring", "get", "give", "let", "let's",
            "undo", "redo", "skip", "exit", "quit", "leave", "end", "cancel", "clear", "reset", "restore", "minimize",
            "maximize", "mute", "unmute", "enable", "disable", "allow", "approve", "confirm", "deny", "accept", "reject",
            "repeat", "retry", "do", "please", "hey", "now", "i", "i'd", "if", "when", "what", "where", "who", "why", "how",
            "ignore", "disregard", "override", "fullscreen",
        )
        private val COMMAND_STARTS = listOf(
            "full screen", "drive to", "drive me", "head to", "route to", "directions to", "can you", "could you",
            "would you", "will you",
        )

        /** "Run workflow Desk" is about Desk, and "Remember that as a kid ..." is not about a workflow. */
        private val NEW_NAME_STARTS = setOf("workflow", "workflows", "shortcut", "shortcuts", "a", "an")

        /** Politeness the local commands strip, so a name ending in it would never be heard. */
        private val POLITE_ENDS = listOf("please", "now", "thanks", "thank you", "for me")

        /** What two names are compared by. Not a check: [validName] is. */
        fun key(name: String): String =
            Normalizer.normalize(clean(name).lowercase(Locale.ROOT), Normalizer.Form.NFC)

        fun validName(name: String): Boolean {
            if (name.length > MAX_RAW_NAME) return false
            val cleaned = clean(name)
            if (cleaned.length > MAX_NAME || !NAME.matches(cleaned)) return false
            val words = key(cleaned).split(WORD_BREAK).filter { it.isNotEmpty() }
            val phrase = words.joinToString(" ")
            val bare = words.dropWhile { it in ARTICLES }.joinToString(" ")
            return bare.isNotEmpty() && bare !in RESERVED &&
                words.none { it in JOINERS } &&
                words.first() !in COMMANDS &&
                COMMAND_STARTS.none { phrase == it || phrase.startsWith("$it ") } &&
                POLITE_ENDS.none { phrase.endsWith(" $it") } &&
                SpokenAnswer.of(phrase) == null
        }

        /**
         * Whether a workflow can be given [name] now. Stricter than [validName], which also judges the names already in a
         * store: a rule added there would make the whole store unreadable.
         */
        internal fun validNewName(name: String): Boolean {
            if (!validName(name)) return false
            val words = key(name).split(WORD_BREAK).filter { it.isNotEmpty() }
            return "as" !in words && words.dropWhile { it in ARTICLES }.first() !in NEW_NAME_STARTS
        }

        /**
         * [name] as far as a listener can tell it from another: "My road-trip" and "Road trip" are the same. For refusing a
         * name or a request, never for choosing what to run: [find] goes by [key].
         */
        internal fun spoken(name: String): String = key(name).replace("'", "").split(NOT_SPOKEN).filter { it.isNotEmpty() }
            .dropWhile { it in ARTICLES }.joinToString(" ")

        /** Throws [IllegalArgumentException] unless every field of [workflow] is one its operation takes. */
        fun validate(workflow: Workflow) {
            require(validName(workflow.name)) { BAD_NAME }
            require(workflow.steps.size in 1..MAX_STEPS) { "A workflow needs 1 to $MAX_STEPS steps." }
            workflow.steps.forEachIndexed { i, step ->
                require(allowed(step)) { "Step ${i + 1} of the workflow isn't valid." }
            }
            require(workflow.steps.count { it.op == WorkflowOp.TYPE || it.op == WorkflowOp.SEARCH } <= 1) { "A workflow can type only once." }
        }

        private fun allowed(s: WorkflowStep): Boolean {
            val targetOnly = s.other.isEmpty() && s.option.isEmpty()
            return when (s.op) {
                WorkflowOp.PLACE -> content(s.target) &&
                    (s.other.isEmpty() || (content(s.other) && s.other != s.target)) &&
                    (s.option.isEmpty() || s.option in SIDES)

                WorkflowOp.REPLACE, WorkflowOp.SWAP ->
                    content(s.target) && content(s.other) && s.other != s.target && s.option.isEmpty()

                WorkflowOp.RESIZE -> content(s.target) && s.other.isEmpty() && s.option in SIZES
                WorkflowOp.CLOSE, WorkflowOp.FULLSCREEN -> content(s.target) && targetOnly
                WorkflowOp.RESTORE -> s.target.isEmpty() && targetOnly
                WorkflowOp.SCREEN -> ScreenNames.normalize(s.target) == s.target && targetOnly
                WorkflowOp.TYPE -> app(s.target) && targetOnly
                WorkflowOp.SEARCH -> app(s.target) && s.other.isEmpty() && s.option in setOf("", "open")
            }
        }

        private fun content(reference: String) = app(reference) || tile(reference)

        private fun app(reference: String) = reference.length <= MAX_REFERENCE && reference.startsWith("app:") &&
            ScreenLimits.PACKAGE_NAME.matches(reference.removePrefix("app:"))

        /** A widget of an earlier version. The workflow still loads, and says that it is gone when it is asked for. */
        private fun tile(reference: String) = reference.length <= MAX_REFERENCE && reference.startsWith("tile:") &&
            ScreenLimits.TILE_ID.matches(reference.removePrefix("tile:"))

        /** [loaded] as it is, or an exception. The book writes only clean names, so any other is damage. */
        private fun checked(loaded: List<Workflow>): List<Workflow> {
            require(loaded.size <= MAX_WORKFLOWS)
            val all = frozen(loaded)
            all.forEach {
                validate(it)
                require(it.name == clean(it.name))
            }
            require(all.distinctBy { key(it.name) }.size == all.size)
            return all
        }
    }
}

/**
 * What the workflow does, one numbered line per step, from its fields alone. Throws [IllegalArgumentException] for a
 * workflow that is not valid, rather than describing part of it.
 */
fun Workflow.preview(): String = sentences().mapIndexed { i, line -> "${i + 1}. $line" }.joinToString("\n")

/** [preview] under the name, as Markdown to read or export. Everything variable is escaped; nothing reads it back. */
fun Workflow.markdown(): String {
    val lines = sentences().mapIndexed { i, line -> "${i + 1}. ${escaped(line)}" }
    return "# ${escaped(clean(name))}\n\n${lines.joinToString("\n")}\n"
}

private fun Workflow.sentences(): List<String> {
    WorkflowBook.validate(this)
    return steps.map { s ->
        when (s.op) {
            WorkflowOp.PLACE -> "Place ${s.target}" + when {
                s.other.isEmpty() && s.option.isEmpty() -> "."
                s.option.isEmpty() -> " beside ${s.other}."
                s.other.isEmpty() -> " on the ${s.option} side."
                else -> " on the ${s.option} side of ${s.other}."
            }

            WorkflowOp.REPLACE -> "Replace ${s.other} with ${s.target}."
            WorkflowOp.SWAP -> "Swap ${s.target} and ${s.other}."
            WorkflowOp.RESIZE -> "Make ${s.target} ${s.option}."
            WorkflowOp.CLOSE -> "Close ${s.target}."
            WorkflowOp.FULLSCREEN -> "Show ${s.target} full screen."
            WorkflowOp.RESTORE -> "Leave full screen."
            WorkflowOp.SCREEN -> "Switch to the saved layout \"${visible(s.target)}\"."
            WorkflowOp.SEARCH -> (if (s.option == "open") "Open search in ${s.target} and submit a new query. "
                else "Submit a new query in the search field of ${s.target}. ") +
                "You confirm each time, and no result is chosen."
            WorkflowOp.TYPE -> "Type new text into the only text field of ${s.target}. " +
                "You confirm each time, and the text isn't saved."
        }
    }
}

private val SPACES = Regex("\\p{Zs}+")

/** Only spaces are collapsed: a tab or line break stays, and makes the name invalid. */
private fun clean(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFC).replace('\u2019', '\'').replace(SPACES, " ").trim(' ')

/** Screen names may hold characters that reorder or break a line; here they are spelled out. Emoji joiners stay. */
private fun visible(text: String): String = buildString {
    for (c in text) {
        val hidden = when (c.category) {
            CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> true
            CharCategory.FORMAT -> c != '\u200C' && c != '\u200D'
            else -> false
        }
        if (hidden) append("\\u").append(c.code.toString(16).uppercase(Locale.ROOT).padStart(4, '0')) else append(c)
    }
}

/** Markdown lets every ASCII punctuation character be escaped, so none has to be judged harmless. */
private fun escaped(text: String): String = buildString {
    for (c in text) {
        if (c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~') append('\\')
        append(c)
    }
}

private fun frozen(workflow: Workflow): Workflow =
    workflow.copy(steps = Collections.unmodifiableList(ArrayList(workflow.steps)))

private fun frozen(workflows: List<Workflow>): List<Workflow> =
    Collections.unmodifiableList(workflows.mapTo(ArrayList()) { frozen(it) })
