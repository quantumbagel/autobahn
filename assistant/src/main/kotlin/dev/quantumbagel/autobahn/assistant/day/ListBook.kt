// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.day

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.text.Normalizer

/** [said]: as in [Reminder]. */
@Serializable
data class ListEntry(val text: String, val done: Boolean = false, val said: Boolean = true)

/** [touchedMs]: when it was last changed or read, for "the list" and "it". */
@Serializable
data class DayList(val name: String, val entries: List<ListEntry> = emptyList(), val touchedMs: Long = 0) {
    val isNotes: Boolean get() = name == ListBook.NOTES

    /** "your notes", "the shopping list". */
    val spoken: String get() = if (isNotes) "your notes" else if (name.endsWith("list", true)) "the $name" else "the ${name.replaceFirstChar { it.lowercase() }} list"

    /** For sharing: one entry a line, what is done with a mark. */
    val text: String get() = entries.joinToString("\n") { (if (isNotes) "" else if (it.done) "\u2713 " else "- ") + it.text }
}

/**
 * The lists by name; notes are one of them. As [DayBook], a change is on the disk before it counts, and what is taken away can be brought back.
 */
class ListBook(private val file: KeptFile<List<DayList>>, private val nowMs: () -> Long) {
    private val mutable = MutableStateFlow<List<DayList>?>(null)
    val state: StateFlow<List<DayList>?> = mutable.asStateFlow()
    val lost: Boolean get() = file.lost
    private val steps = TakeBacks<String, DayList>()

    @Synchronized
    fun view(): List<DayList> = mutable.value ?: file.load().also { mutable.value = it }

    /** The list [name] stands for: "shopping", "the shopping list" and "Shopping" are one. */
    fun find(name: String): DayList? = key(name).let { k -> view().firstOrNull { key(it.name) == k } }

    /** What "the list" is while nobody names one: the one last used, or the only one. */
    fun recent(withinMs: Long = Long.MAX_VALUE): DayList? =
        view().filter { !it.isNotes && nowMs() - it.touchedMs in 0..withinMs }.maxByOrNull { it.touchedMs }

    private fun commit(name: String, next: DayList?): String {
        val all = view()
        val before = all.firstOrNull { it.name == name }
        val lists = when {
            next == null -> all.filter { it.name != name }
            before == null -> all + next
            else -> all.map { if (it.name == name) next else it }
        }
        file.save(lists)
        mutable.value = lists
        return steps.note(listOf(TakeBacks.Step(name, before, next)))
    }

    /** It is the one people now mean by "it". Not worth a sentence if it can't be saved. */
    @Synchronized
    fun touched(name: String) {
        mutable.value = view().map { if (it.name == name) it.copy(touchedMs = nowMs()) else it }
    }

    /** Adds what isn't there yet, and takes the mark off what is. Returns the list and what was new. */
    @Synchronized
    fun add(list: String, texts: List<String>, said: (String) -> Boolean = { true }): Triple<DayList, List<String>, String> {
        val old = find(list)
        val name = old?.name ?: clean(list)
        if (old == null && view().size >= MOST_LISTS) throw DayRefusal("You have $MOST_LISTS lists, which is the most there can be. Delete one first.")
        val new = texts.map { it.trim() }.filter { it.isNotEmpty() }
        if (new.isEmpty()) throw DayRefusal("Say what to write down.")
        if (new.any { it.length > MOST_TEXT }) throw DayRefusal("That is too long. Up to $MOST_TEXT characters fit in one ${if (name == NOTES) "note" else "line"}.")
        val before = old?.entries.orEmpty()
        val open = if (name == NOTES) emptySet() else before.filter { !it.done }.map { key(it.text) }.toSet()
        val added = new.distinctBy(::key).filter { key(it) !in open }
        val kept = if (name == NOTES) before else before.filterNot { e -> e.done && added.any { key(it) == key(e.text) } }
        val entries = kept + added.map { ListEntry(it, said = said(it)) }
        if (entries.size > MOST_ENTRIES) throw DayRefusal("A list can hold up to $MOST_ENTRIES things. Nothing was added.")
        val next = DayList(name, entries, nowMs())
        return Triple(next, added, commit(name, next))
    }

    /** The entries of [list] that [text] can mean: exactly those words, or else some that hold them. */
    fun matching(list: DayList, text: String, open: Boolean = false): List<ListEntry> {
        val k = key(text)
        val all = list.entries.filter { !open || !it.done }
        return all.filter { key(it.text) == k }.ifEmpty { all.filter { " $k " in " ${key(it.text)} " } }
    }

    @Synchronized
    fun mark(list: DayList, entries: List<ListEntry>, done: Boolean): Pair<DayList, String> =
        change(list) { all -> all.map { if (it in entries) it.copy(done = done) else it } }

    @Synchronized
    fun take(list: DayList, entries: List<ListEntry>): Pair<DayList, String> = change(list) { it - entries.toSet() }

    @Synchronized
    fun clear(list: DayList): Pair<DayList, String> = change(list) { emptyList() }

    @Synchronized
    fun delete(list: DayList): String = commit(list.name, null)

    private fun change(list: DayList, to: (List<ListEntry>) -> List<ListEntry>): Pair<DayList, String> {
        val now = view().firstOrNull { it.name == list.name } ?: throw DayRefusal("That list isn't there any more.")
        val next = now.copy(entries = to(now.entries), touchedMs = nowMs())
        return next to commit(list.name, next)
    }

    /** Brings back how it was before. What was added since stays. Null when it can't be any more. */
    @Synchronized
    fun takeBack(token: String): DayList? {
        val step = steps.take(token)?.single() ?: return null
        val now = view().firstOrNull { it.name == step.key }
        val since = now?.entries.orEmpty().filter { e -> step.after?.entries?.contains(e) != true }
        // Gone, or changed in another way than by adding to it: what "before" was can't be told apart from what came since.
        if (step.after != null && (now == null || !now.entries.containsAll(step.after.entries))) return null
        val back = step.before?.entries.orEmpty() + since
        val next = if (step.before == null && back.isEmpty()) null else DayList(step.key, back, nowMs())
        commit(step.key, next)
        return next ?: DayList(step.key)
    }

    /** [takeBack] of the last thing that was removed from [name], or of the list itself. */
    @Synchronized
    fun bringBack(name: String): DayList? = steps.last { s ->
        key(s.key) == key(name) && s.before != null && s.before.entries.any { b -> s.after?.entries?.none { it.text == b.text } != false }
    }?.let(::takeBack)

    private fun clean(name: String): String {
        val words = bare(name).replace(Regex("\\s+"), " ").trim().take(MOST_NAME)
        if (words.isEmpty()) return DEFAULT
        return words.replaceFirstChar { it.uppercase() }
    }

    companion object {
        const val NOTES: String = "Notes"

        /** Where things go while there is no list yet and none was named. */
        const val DEFAULT: String = "Shopping"
        const val MOST_LISTS: Int = 30
        const val MOST_ENTRIES: Int = 200
        const val MOST_TEXT: Int = 500
        const val MOST_NAME: Int = 40

        private val AROUND = Regex("^(?:the|my|our|a) | list$", RegexOption.IGNORE_CASE)

        private fun bare(name: String) = name.trim().replace(AROUND, "").replace(AROUND, "").trim()

        /** What makes two names, or two entries, the same. */
        fun key(text: String): String = Normalizer.normalize(bare(text).lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
            .replace(NOT_WORDS, " ").trim().let { if (it == "note") "notes" else it }

        private val MARKS = Regex("\\p{M}+")
        private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")
    }
}
