// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import dev.quantumbagel.autobahn.assistant.json.obj
import kotlinx.serialization.json.JsonObject
import java.util.Collections

/** A tool as a provider sees it: name, description and a JSON-schema object for the arguments. */
data class ToolDeclaration(val name: String, val description: String, val parameters: JsonObject)

/**
 * The registered tools. Immutable; [with] returns a new registry. Everything a provider or prompt needs about tools
 * is derived from here ([declarations]), and the session dispatches by [get], so a new tool is one class plus one
 * [with] where the app builds its registry.
 *
 * The set of tools is fixed, but a tool may compute its description, parameters or guidance. They are therefore read on
 * every call, and what was built from them is reused only while they are equal to what it was built from.
 */
class ToolRegistry private constructor(private val byName: Map<String, Tool>) {
    val all: List<Tool> get() = byName.values.toList()

    operator fun get(name: String): Tool? = byName[name]

    fun with(tool: Tool): ToolRegistry {
        require(NAME.matches(tool.name)) { "tool name must match ${NAME.pattern}: ${tool.name}" }
        require(tool.name !in byName) { "a tool named ${tool.name} is already registered" }
        require(tool.description.isNotBlank()) { "${tool.name}: description must not be blank" }
        val names = tool.params.map { it.name }
        require(names.size == names.toSet().size) { "${tool.name}: parameter names must be unique" }
        require(names.all { PARAM.matches(it) }) { "${tool.name}: parameter names must match ${PARAM.pattern}" }
        return ToolRegistry(byName + (tool.name to tool))
    }

    fun withAll(tools: List<Tool>): ToolRegistry = tools.fold(this) { r, t -> r.with(t) }

    /** Snapshots are immutable and replaced whole, so a race between callers costs a rebuild, never a mixed result. */
    @Volatile
    private var declared: DeclaredTools? = null

    @Volatile
    private var listed: ListedTools? = null

    /** Every tool's declaration, in registration order. The list is shared between calls and cannot be modified. */
    fun declarations(): List<ToolDeclaration> {
        val last = declared
        var changed = last == null
        val tools = byName.values.mapIndexed { i, tool ->
            val name = tool.name
            val description = tool.description
            val params = tool.params
            last?.tools?.get(i)?.takeIf { it.matches(name, description, params) }
                ?: DeclaredTool(name, description, params).also { changed = true }
        }
        if (last != null && !changed) return last.declarations
        return DeclaredTools(tools).also { declared = it }.declarations
    }

    /** The prompt's tool list: for each tool a line break, its name and its guidance. Empty without tools. */
    internal fun promptLines(): String {
        val parts = ArrayList<String?>(byName.size * 2)
        for (tool in byName.values) {
            parts.add(tool.name)
            parts.add(tool.guidance)
        }
        listed?.let { if (it.parts == parts) return it.text }
        val text = buildString {
            for (i in parts.indices step 2) {
                append("\n- ").append(parts[i])
                parts[i + 1]?.let { append(": ").append(it) }
            }
        }.trimEnd()
        listed = ListedTools(parts, text)
        return text
    }

    private class ListedTools(val parts: List<String?>, val text: String)

    private class DeclaredTools(val tools: List<DeclaredTool>) {
        val declarations: List<ToolDeclaration> = Collections.unmodifiableList(tools.map { it.declaration })
    }

    private class DeclaredTool(name: String, description: String, params: List<Param>) {
        /** Copied: a tool may hand out a list that it changes later, which must not change this side of the comparison. */
        private val params: List<Param> = params.map { it.copy(allowed = it.allowed.toList()) }
        val declaration: ToolDeclaration = declare(name, description, this.params)

        fun matches(name: String, description: String, params: List<Param>): Boolean =
            declaration.name == name && declaration.description == description && this.params == params
    }

    companion object {
        val EMPTY: ToolRegistry = ToolRegistry(emptyMap())
        private val NAME = Regex("[a-z][a-z0-9_]{0,47}")
        private val PARAM = Regex("[a-z][a-z0-9_]{0,31}")

        fun of(tools: List<Tool>): ToolRegistry = EMPTY.withAll(tools)

        fun declaration(tool: Tool): ToolDeclaration = declare(tool.name, tool.description, tool.params)

        private fun declare(name: String, description: String, params: List<Param>): ToolDeclaration {
            val properties = params.associate { p ->
                val text =
                    if (p.ref == RefKind.NONE) p.description else "${p.description} Accepts ${p.ref.accepts}."
                p.name to obj(
                    "type" to p.type.schema,
                    "description" to text,
                    "enum" to p.allowed.takeIf { it.isNotEmpty() },
                ).let { o -> JsonObject(o.filterValues { it !is kotlinx.serialization.json.JsonNull }) }
            }
            val schema = obj(
                "type" to "object",
                "properties" to properties,
                "required" to params.filter { it.required }.map { it.name },
                "additionalProperties" to false,
            )
            return ToolDeclaration(name, description, schema)
        }
    }
}
