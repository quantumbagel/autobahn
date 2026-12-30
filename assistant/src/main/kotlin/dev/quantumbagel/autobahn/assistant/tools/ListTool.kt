// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayList
import dev.quantumbagel.autobahn.assistant.day.DayWords
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.ListEntry
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import kotlinx.serialization.json.JsonPrimitive

/** The person's lists by name, and their notes, which are one of them. Whatever is taken away can be brought back. */
class ListTool(day: Day) : DayTool(day) {
    private val book: ListBook = day.lists
    override val name = "list"
    override val group = ToolGroup.LISTS
    override val sayings = Sayings(Topic.TIME, "Add milk to the shopping list")
    override val plain = PlainWords("The list is taken care of.", "the list") { r ->
        when ((r.facts[DID] as? JsonPrimitive)?.content.takeIf { r.status == ResultStatus.OK }) {
            "added" -> "It was written down."
            "crossed_off" -> "It was crossed off."
            "removed" -> "It was removed, and can be brought back."
            "brought_back" -> "It was brought back."
            LOOKED -> "It was read out."
            "shared" -> "The person can choose on their phone where to send it."
            else -> null
        }
    }
    override val description = "The person's lists, such as shopping, and their notes (the list called notes). check marks things as done, " +
            "bring_back brings back what was removed or cleared last."
    override val params = listOf(
        Param(
            "action", ParamType.STRING, "What to do.",
            allowed = listOf("add", "read", "check", "uncheck", "remove", "clear", "delete", "bring_back", "share"),
        ),
        Param("list", ParamType.STRING, "Its name, such as shopping, or notes. Leave it out for the one used last. For read: all tells which there are.", required = false),
        Param("items", ParamType.STRING, "For add, check, uncheck and remove: the things or the note, in the person's words. Several with a line break between them.", required = false),
    )
    override val capability = ToolCapability("lists")
    override val ownFields = setOf(DID, "done", "open", "notes")
    override val outsideFields = setOf("text", "list")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = trying(ctx) {
        val action = args.string("action")!!
        val items = args.string("items")?.lines()?.map { it.trim().trimEnd('.', ',') }?.filter { it.isNotEmpty() }.orEmpty()
        val name = args.string("list")?.takeIf { ListBook.key(it) !in NO_NAME }
        if (action == "add") {
            if (items.isEmpty()) return ctx.result(this, ResultStatus.REJECTED, "Say what to write down.")
            val (list, added, undo) = book.add(name ?: book.recent()?.name ?: ListBook.DEFAULT, items) { ctx.own(it) }
            val words = when {
                list.isNotes -> "Noted: ${DayWords.and(added)}."
                added.isEmpty() -> "${cap(DayWords.and(items))} ${if (items.size == 1) "is" else "are"} already on ${list.spoken}."
                else -> "Added ${DayWords.and(added)} to ${list.spoken}."
            }
            return shown(ctx, words, list, if (added.isEmpty()) LOOKED else "added", undo.takeIf { added.isNotEmpty() })
        }
        if (action == "read" && name != null && ListBook.key(name) in ALL) return names(ctx)
        val list = if (name == null) book.recent() else book.find(name)
        if (list == null) {
            if (action == "bring_back" && name != null) return broughtBack(ctx, book.bringBack(name))
            val lists = book.view().filter { !it.isNotes }
            return when {
                name != null && ListBook.key(name) == ListBook.key(ListBook.NOTES) -> ctx.result(this, ResultStatus.EMPTY, "You have no notes.", facts = did(LOOKED))
                lists.isEmpty() -> ctx.result(this, ResultStatus.EMPTY, "You have no lists yet.", facts = did(LOOKED))
                else -> ctx.result(
                    this, ResultStatus.NEEDS_CLARIFICATION, "I don't have that list. Which one do you mean?",
                    clarification = lists.map { Candidate(it.name, it.name, detail = count(it)) },
                )
            }
        }
        when (action) {
            "read" -> {
                book.touched(list.name)
                if (list.entries.isEmpty()) return shown(ctx, "${cap(list.spoken)} ${if (list.isNotes) "are" else "is"} empty.", list, LOOKED)
                shown(ctx, read(list), list, LOOKED)
            }

            "bring_back" -> broughtBack(ctx, book.bringBack(list.name))
            "share" -> {
                if (day.device.onCar) return ctx.result(this, ResultStatus.UNSUPPORTED, "You can share it on your phone later.")
                if (list.entries.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "There is nothing in ${list.spoken} to share.", facts = did(LOOKED), outsideWords = true)
                if (day.device.share(list.name, list.text)) ctx.result(this, ResultStatus.OK, "Choose on your phone where to send it.", facts = did("shared"))
                else ctx.result(
                    this, ResultStatus.UNAVAILABLE,
                    "Your phone can't show what to send it with now. Unlock it and open Autobahn there, then ask again.",
                )
            }

            "clear", "delete" -> {
                if (unasked(ctx)) return notAsked(ctx)
                if (action == "clear" && list.entries.isEmpty()) return shown(ctx, "${cap(list.spoken)} ${if (list.isNotes) "are" else "is"} already empty.", list, LOOKED)
                val undo = if (action == "clear") book.clear(list).second else book.delete(list)
                val gone = if (action == "clear") (if (list.isNotes) "gone" else "empty now") else "deleted"
                shown(ctx, "${cap(list.spoken)} ${if (list.isNotes) "are" else "is"} $gone. Say undo to bring it back.", list.copy(entries = emptyList()), "removed", undo)
            }

            else -> entries(ctx, action, list, items, anyList = name == null)
        }
    }

    private fun entries(ctx: ToolContext, action: String, named: DayList, items: List<String>, anyList: Boolean): ToolResult {
        if (items.isEmpty()) return ctx.result(this, ResultStatus.REJECTED, "Say what you mean on ${named.spoken}.", outsideWords = true)
        if (unasked(ctx)) return notAsked(ctx)
        val open = action == "check"
        // "Cross off milk" says no list: the one used last, or else the only one that has it.
        val list = if (!anyList || items.any { book.matching(named, it, open).isNotEmpty() }) named
        else book.view().filter { l -> !l.isNotes && items.any { book.matching(l, it, open).isNotEmpty() } }.singleOrNull() ?: named
        val found = LinkedHashSet<ListEntry>()
        val missing = ArrayList<String>()
        for (item in items.map { said -> (ctx.pointed(said, "list_entry")?.fields?.get("text") as? JsonPrimitive)?.content ?: said }) {
            val fits = book.matching(list, item, open)
            when {
                fits.isEmpty() -> missing += item
                fits.size == 1 -> found += fits
                else -> return ctx.result(
                    this, ResultStatus.NEEDS_CLARIFICATION, "Which one do you mean?",
                    clarification = fits.mapIndexed { i, e -> Candidate("entry-${i + 1}", e.text, detail = list.name) },
                    items = fits.mapIndexed(::item), selectable = true, textFrom = from(fits.all { it.said }),
                )
            }
        }
        if (found.isEmpty()) return shown(ctx, "I can't find ${DayWords.and(missing)} on ${list.spoken}.", list, LOOKED, status = ResultStatus.EMPTY)
        val (now, undo) = if (action == "remove") book.take(list, found.toList()) else book.mark(list, found.toList(), done = open)
        val what = cap(DayWords.and(found.map { it.text }))
        val are = if (found.size == 1) "is" else "are"
        val left = now.entries.count { !it.done }
        val words = when (action) {
            "remove" -> "$what $are removed from ${list.spoken}."
            "uncheck" -> "$what $are open again on ${list.spoken}."
            else -> "$what $are crossed off. ${if (left == 0) "That was the last thing." else "$left left."}"
        } + if (missing.isEmpty()) "" else " I can't find ${DayWords.and(missing)} there."
        return shown(
            ctx, words, now, if (action == "check") "crossed_off" else if (action == "remove") "removed" else "opened", undo,
            status = if (missing.isEmpty()) ResultStatus.OK else ResultStatus.PARTIAL,
        )
    }

    private fun names(ctx: ToolContext): ToolResult {
        val all = book.view().filter { it.entries.isNotEmpty() || !it.isNotes }
        if (all.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "You have no lists yet.", facts = did(LOOKED))
        return ctx.result(
            this, ResultStatus.OK, "You have ${DayWords.and(all.map { "${it.name}, ${count(it)}" })}.", facts = did(LOOKED), outsideWords = true,
            items = all.map { ResultItem(it.name, "list", mapOf("list" to JsonPrimitive(it.name), "open" to JsonPrimitive(it.entries.count { e -> !e.done }))) },
            card = Card("Lists", Card.Rows(all.map { Row(it.name, count(it), action = CardAction("Read", name, obj("action" to "read", "list" to it.name))) }), about = "lists"),
        )
    }

    private fun count(l: DayList) = l.entries.count { !it.done }.let { if (it == 0) "nothing open" else if (it == 1) "1 thing" else "$it things" }

    private fun broughtBack(ctx: ToolContext, list: DayList?): ToolResult =
        if (list == null) ctx.result(this, ResultStatus.REJECTED, "There is nothing to bring back.")
        else shown(ctx, "${cap(list.spoken)} ${if (list.isNotes) "are" else "is"} back as ${if (list.isNotes) "they were" else "it was"}.", list, "brought_back")

    /** What is still open, and how much is done. */
    private fun read(l: DayList): String {
        val open = l.entries.filter { !it.done }
        val done = l.entries.size - open.size
        val more = open.size - MOST_SAID
        val said = open.take(MOST_SAID).map { it.text }
        if (l.isNotes) return "${if (open.size == 1) "One note" else "${open.size} notes"}. ${said.joinToString(" ") { if (it.last() in ".!?") it else "$it." }}" + if (more > 0) " And $more more, on the screen." else ""
        if (open.isEmpty()) return "Everything on ${l.spoken} is done."
        return "On ${l.spoken}: ${if (more > 0) said.joinToString(", ") + " and $more more" else DayWords.and(said)}." + if (done > 0) " $done done." else ""
    }

    private fun shown(ctx: ToolContext, words: String, list: DayList, what: String, undo: String? = null, status: ResultStatus = ResultStatus.OK): ToolResult = ctx.result(
        this, status, words, facts = did(what), dataFacts = mapOf("list" to JsonPrimitive(list.name)), outsideWords = true,
        items = list.entries.mapIndexed(::item),
        card = card(list, removed = what == "removed"), textFrom = from(list.entries.all { it.said }),
    ).copy(undo = undo)

    private fun item(at: Int, e: ListEntry) = ResultItem("entry-${at + 1}", "list_entry", mapOf("text" to JsonPrimitive(e.text), "done" to JsonPrimitive(e.done)))

    /** Pressing a row crosses it off, or takes that back. */
    private fun card(l: DayList, removed: Boolean): Card {
        fun press(action: String, label: String, item: String? = null) =
            CardAction(label, name, if (item == null) obj("action" to action, "list" to l.name) else obj("action" to action, "list" to l.name, "items" to item))
        return Card(
            l.name,
            Card.Rows(
                l.entries.map { e -> Row(e.text, done = e.done, action = if (l.isNotes) null else press(if (e.done) "uncheck" else "check", if (e.done) "Open again" else "Cross off", e.text)) }
                    .ifEmpty { listOf(Row("Nothing on it")) },
            ),
            action = if (removed) press("bring_back", "Undo") else if (l.entries.isEmpty() || day.device.onCar) null else press("share", "Share"),
            about = "list:${ListBook.key(l.name)}",
        )
    }

    override suspend fun takeBack(token: String): TakenBack {
        val list = try {
            book.takeBack(token)
        } catch (_: java.io.IOException) {
            null
        } ?: return TakenBack(false, "The list stays as it is.")
        return TakenBack(true, "${cap(list.spoken)} ${if (list.isNotes) "are" else "is"} back as ${if (list.isNotes) "they were" else "it was"}.")
    }

    private fun cap(text: String) = text.replaceFirstChar { it.uppercase() }

    private companion object {
        const val MOST_SAID = 10
        val NO_NAME = setOf("", "list", "it", "that", "this")
        val ALL = setOf("all", "all lists", "lists", "everything")
    }
}
