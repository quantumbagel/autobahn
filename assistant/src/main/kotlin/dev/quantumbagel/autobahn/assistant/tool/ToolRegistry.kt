// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import dev.quantumbagel.autobahn.assistant.json.obj
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

/** A tool as a provider sees it: name, description and a JSON-schema object for the arguments. */
data class ToolDeclaration(val name: String, val description: String, val parameters: JsonObject)

/**
 * The registered tools. Immutable; [with] returns a new registry. Everything a provider or prompt needs about tools
 * is derived from here ([declarations]), and the session dispatches by [get], so a new tool is one class plus one
 * [with] where the app builds its registry.
 *
 * The set of tools is fixed, but a tool may compute its description, parameters or guidance. They are therefore read on
 * every call, and a declaration is reused only while they are equal to what it was built from.
 */
class ToolRegistry private constructor(private val byName: Map<String, Tool>) {
    val all: List<Tool> get() = byName.values.toList()

    operator fun get(name: String): Tool? = byName[name]

    fun with(tool: Tool): ToolRegistry {
        require(NAME.matches(tool.name)) { "tool name must match ${NAME.pattern}: ${tool.name}" }
        require(tool.name !in byName) { "a tool named ${tool.name} is already registered" }
        require(tool.name != MORE_TOOLS) { "$MORE_TOOLS is how a model asks for more tools" }
        require(tool.description.isNotBlank()) { "${tool.name}: description must not be blank" }
        val names = tool.params.map { it.name }
        require(names.size == names.toSet().size) { "${tool.name}: parameter names must be unique" }
        require(names.all { PARAM.matches(it) }) { "${tool.name}: parameter names must match ${PARAM.pattern}" }
        return ToolRegistry(byName + (tool.name to tool))
    }

    fun withAll(tools: List<Tool>): ToolRegistry = tools.fold(this) { r, t -> r.with(t) }

    private val declared = ConcurrentHashMap<String, DeclaredTool>()

    /** The declarations of [tools], in their order. */
    fun declarations(tools: Collection<Tool> = byName.values): List<ToolDeclaration> = tools.map { tool ->
        val name = tool.name
        val description = listOfNotNull(tool.description, tool.guidance).joinToString(" ")
        val params = tool.params
        val last = declared[name]?.takeIf { it.matches(description, params) }
        (last ?: DeclaredTool(name, description, params).also { declared[name] = it }).declaration
    }

    private class DeclaredTool(name: String, description: String, params: List<Param>) {
        /** Copied: a tool may hand out a list that it changes later, which must not change this side of the comparison. */
        private val params: List<Param> = params.map { it.copy(allowed = it.allowed.toList()) }
        val declaration: ToolDeclaration = declare(name, description, this.params)

        fun matches(description: String, params: List<Param>): Boolean = declaration.description == description && this.params == params
    }

    companion object {
        val EMPTY: ToolRegistry = ToolRegistry(emptyMap())

        /** Not a tool of the registry: the session answers it itself, with the tools of a group. */
        const val MORE_TOOLS: String = "more_tools"
        private val NAME = Regex("[a-z][a-z0-9_]{0,47}")
        private val PARAM = Regex("[a-z][a-z0-9_]{0,31}")

        fun of(tools: List<Tool>): ToolRegistry = EMPTY.withAll(tools)

        internal fun declare(name: String, description: String, params: List<Param>): ToolDeclaration {
            val offered = params.filter { it.offered }
            val properties = offered.associate { p ->
                val text = when {
                    p.ref == RefKind.NONE -> p.description
                    p.orName -> "${p.description} Accepts a name, or ${p.ref.accepts}."
                    else -> "${p.description} Accepts ${p.ref.accepts}."
                }
                p.name to obj(
                    "type" to p.type.schema,
                    "description" to text,
                    "enum" to p.allowed.takeIf { it.isNotEmpty() },
                    "items" to mapOf("type" to "string").takeIf { p.type == ParamType.STRINGS },
                ).let { o -> JsonObject(o.filterValues { it !is kotlinx.serialization.json.JsonNull }) }
            }
            val schema = obj(
                "type" to "object",
                "properties" to properties,
                "required" to offered.filter { it.required }.map { it.name },
                "additionalProperties" to false,
            )
            return ToolDeclaration(name, description, schema)
        }
    }
}
