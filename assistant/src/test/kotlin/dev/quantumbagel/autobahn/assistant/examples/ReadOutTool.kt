// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.examples

import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import kotlinx.serialization.json.JsonPrimitive

/**
 * An example of a tool that reads something the person has: a list, messages, a calendar. It says what kind of text that is,
 * and nothing else about how to tell it, so it also shows what a tool gets that says no more.
 */
class ReadOutTool(
    override val name: String,
    override val outsideText: OutsideText = OutsideText.OTHER,
    private val texts: () -> List<String>,
) : Tool {
    override val description = "Read ${name.replace('_', ' ')}."
    override val params = emptyList<Param>()
    override val capability = ToolCapability(name)
    override val sensitivity = Sensitivity.READ
    override val outsideFields = setOf("title")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val items = texts().mapIndexed { i, text -> ResultItem("entry-$i", "entry", mapOf("title" to JsonPrimitive(text))) }
        return ctx.result(this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK, "${items.size} entries.", items = items)
    }
}
