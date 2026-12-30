// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.prompt.Off
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolDeclaration
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import kotlinx.serialization.json.JsonObject

/**
 * Which tools the model is told of. Models choose worse the more there are, so a request has the [ToolGroup.CORE] tools and the
 * groups this conversation is about.
 *
 * A group comes when the person's words ask for it, when they say a name they gave to something in it, when there are results
 * its tools go on with, when one of its tools ran, or when the model asks for it ([answer]) because none of that was so. That
 * last way is the one that works in every language, and costs a request.
 *
 * It stays, so that a follow-up ("and make it louder") finds its tools whatever its words are, and goes at the end of the list,
 * so that what a service has cached of the list before it stays good. It leaves only when another group comes and there would be more than
 * [MOST] tools: the list changes then anyway. The one that was unused for longest goes first, and never one that this request or the
 * one before it was about. With the conversation all of them go.
 *
 * This is about what is declared and nothing else. A call of any tool runs, declared or not.
 */
internal class ToolScope(
    private val registry: ToolRegistry,
    private val onPhone: OnPhone,
    private val availability: (Tool) -> Availability,
    private val journal: Journal = Journal(),
) {
    /** What one request says of the tools: those it declares, and what is off. */
    class Offered(val tools: List<ToolDeclaration>, val off: List<Off>)

    /** The ids of the groups that are there, in the order they came, and the turn each was last wanted in. */
    private val here = LinkedHashMap<String, Long>()
    private var turn = 0L

    /** The person says [words]. */
    fun turn(words: String) {
        turn++
        want(registry.all.filter { t -> t.group.askedBy(words) || t.named.any { ToolGroup.names(words, it) } }, "words")
    }

    /** [tool] ran for a turn, whoever chose it. */
    fun used(tool: Tool?) = want(listOfNotNull(tool), "used")

    /** A new conversation. */
    fun clear() = here.clear()

    /** The group of each of [tools] comes, or stays. [why] is for the journal. */
    private fun want(tools: List<Tool>, why: String) {
        val ids = tools.map { it.group.id }.toSet() - ToolGroup.CORE.id
        val new = ids - here.keys
        ids.forEach { here[it] = turn }
        if (new.isEmpty()) return
        journal.note(Noted.TOOLS) { mapOf("groups" to new, "why" to why) }
        val sizes = registry.all.filter { availability(it) is Availability.Available }.groupingBy { it.group.id }.eachCount()
        while ((here.keys + ToolGroup.CORE.id).sumOf { sizes[it] ?: 0 } > MOST) {
            val idle = here.entries.filter { it.value < turn - 1 }.minByOrNull { it.value } ?: return
            here.remove(idle.key)
        }
    }

    /** For a request that is made now, while [selection] has these results. */
    fun offered(selection: SelectionView): Offered {
        val kinds = selection.activeSet?.items.orEmpty().map { it.kind }.toSet()
        if (kinds.isNotEmpty()) want(registry.all.filter { t -> t.group.results.any { it in kinds } }, "results")
        val state = registry.all.map { it to availability(it) }
        val groups = state.filter { it.second is Availability.Available }.map { it.first }.groupBy { it.group.id }
        val declared = (listOf(ToolGroup.CORE.id) + here.keys).flatMap { groups[it].orEmpty() }
        val missing = groups.filterKeys { it != ToolGroup.CORE.id && it !in here }.values.map { it.first().group }
        return Offered(
            registry.declarations(declared).zip(declared) { it, tool -> if (onPhone.keeps(tool)) OnPhone.declared(it) else it } +
                    listOfNotNull(more(missing)),
            state.mapNotNull { (tool, now) -> (now as? Availability.Unavailable)?.let { Off(tool.plain.about, it.reason) } }.distinctBy { it.why },
        )
    }

    private fun more(groups: List<ToolGroup>): ToolDeclaration? = if (groups.isEmpty()) null else ToolRegistry.declare(
        ToolRegistry.MORE_TOOLS,
        "Get the tools of one of these groups, when the request needs something that no tool here does. They stay for the conversation." +
                groups.joinToString("") { "\n${it.id}: ${it.about}" },
        listOf(Param("group", ParamType.STRING, "The group.", allowed = groups.map { it.id })),
    )

    /** The answer to a model that asked for a group; null when [call] is about something else. */
    fun answer(call: ToolCallRequest): JsonObject? {
        if (call.name != ToolRegistry.MORE_TOOLS) return null
        fun said(status: String, message: String) = obj("status" to status, "message" to message)
        val id = runCatching { AssistantJson.parseToJsonElement(call.argumentsJson) as JsonObject }.getOrNull()?.str("group")?.trim()?.lowercase()
        val others = registry.all.filter { it.group.id != ToolGroup.CORE.id }
        val asked = others.filter { it.group.id == id }.map { it to availability(it) }
        val usable = asked.filter { it.second is Availability.Available }.map { it.first }
        want(usable, ToolRegistry.MORE_TOOLS)
        return when {
            usable.isNotEmpty() -> said("ok", "You have these tools now: ${usable.joinToString { it.name }}. Go on with the request.")
            asked.isNotEmpty() -> said("unavailable", (asked.first().second as Availability.Unavailable).reason)
            else -> said("error", "There is no such group. The groups are ${others.map { it.group.id }.distinct().joinToString()}.")
        }
    }

    companion object {
        /** Vendors advise 20 to 50 tools at most, and fewer for small models. */
        const val MOST = 30
    }
}
