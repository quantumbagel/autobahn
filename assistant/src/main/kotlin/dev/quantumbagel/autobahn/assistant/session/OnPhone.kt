// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.bool
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.prompt.Disclosure
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.session.PlainResults.foundNothingOnPhone
import dev.quantumbagel.autobahn.assistant.session.PlainResults.looksAround
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SharingPort
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolDeclaration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Results that the person keeps on the phone ([Tool.holds], [SharingPort]). Code tells them ([Tool.told]), the card shows them, and
 * the model reads only that this was done and whether it worked. It can go on with one of them by the person's own words, "the
 * second one", which the phone resolves.
 *
 * Whether anything is left to do then, only the model can tell, in any language. So the declaration of such a tool has one
 * argument more ([COMPLETES]). With a yes the turn ends without another request; without one the model is asked again.
 */
internal class OnPhone(private val sharing: SharingPort) {
    fun keeps(tool: Tool?): Boolean {
        val holds = tool?.holds.orEmpty()
        if (holds.isEmpty()) return false
        val kept = try {
            sharing.kept()
        } catch (_: Exception) {
            PrivateData.entries.toSet()
        }
        return holds.any { it in kept }
    }

    companion object {
        const val COMPLETES = "completes_request"

        /** What the history says where the model has nothing to add. */
        const val ANSWERED = "(The phone answered this itself.)"

        private const val GO_ON = "The person sees it and hears it read out. They keep this kind of data on the phone, so you don't get it. " +
                "Don't say or guess what is in it. To go on with something in it, pass the person's own words for it, " +
                "such as 'that one' or 'the second one'."
        private const val WHICH_ONE = "The person sees the choices, you don't. When they have answered, call this again and pass their words as they are, " +
                "such as 'the second one'."

        fun declared(tool: ToolDeclaration): ToolDeclaration {
            val completes = obj(
                "type" to "boolean",
                "description" to "The result is shown and read to the person, and you don't get it. True if that is all they asked for. False if " +
                        "something has to follow, such as going to a place that was found.",
            )
            val properties = JsonObject((tool.parameters["properties"] as JsonObject) + (COMPLETES to completes))
            val required = JsonArray((tool.parameters["required"] as JsonArray) + JsonPrimitive(COMPLETES))
            return tool.copy(parameters = JsonObject(tool.parameters + mapOf("properties" to properties, "required" to required)))
        }

        /** The call as the tool declared it, and whether the model says that nothing has to follow. */
        fun read(call: ToolCallRequest): Pair<ToolCallRequest, Boolean> {
            val args = runCatching { AssistantJson.parseToJsonElement(call.argumentsJson) as JsonObject }.getOrNull() ?: return call to false
            return call.copy(argumentsJson = JsonObject(args - COMPLETES).toString()) to (args.bool(COMPLETES) == true)
        }

        /** All that a provider gets of [e]. */
        fun result(e: ToolExecution): JsonObject {
            val status = e.result.status
            val more = when {
                status.succeeded || status == ResultStatus.PARTIAL -> " $GO_ON"
                status == ResultStatus.NEEDS_CLARIFICATION -> " $WHICH_ONE"
                else -> ""
            }
            return obj(
                "result_id" to e.result.resultId,
                "status" to (if (e.foundNothingOnPhone) ResultStatus.OK else status).name.lowercase(),
                Disclosure.ON_PHONE to true,
                "message" to PlainResults.of(e) + more,
            )
        }

        /** Only the model can tell what this found: it read it, and it is more than a look at the layout or the apps. */
        private fun readByModel(e: ToolExecution) =
            !e.onPhone && e.definition?.sensitivity == Sensitivity.READ && e.result.status.succeeded && !e.looksAround()

        /**
         * The model said that nothing has to follow, and it holds: [ran] went well enough, and code has the words for all that
         * the turn did ([executions]).
         */
        fun endsWith(ran: List<ToolExecution>, executions: List<ToolExecution>): Boolean =
            ran.none { it.result.status == ResultStatus.ERROR || it.result.status == ResultStatus.REJECTED } && executions.none(::readByModel)

        /** What the person hears of the results that stayed on the phone. Empty without any. */
        fun told(executions: List<ToolExecution>): String =
            executions.filter { it.onPhone && it.result.status != ResultStatus.NEEDS_CLARIFICATION }.telling().joinToString(" ") { it.words() }

        /**
         * What the turn says, where a result stayed on the phone: first that, in code's words. The model's [words] follow only if it
         * read something else that nobody else can tell. It may not know what it wasn't given, and still say something about it,
         * and no check of its words can rule that out in every language ([Refusals]).
         */
        fun reply(executions: List<ToolExecution>, words: String): String = when {
            executions.none { it.onPhone } -> words
            executions.any(::readByModel) -> "${told(executions)} $words".trim()
            else -> executions.telling().joinToString(" ") { it.words() }
        }

        /** [words] as they go into the history: those that [reply] doesn't use were never said. */
        fun recorded(executions: List<ToolExecution>, words: String): String =
            if (executions.none { it.onPhone } || executions.any(::readByModel)) words else ANSWERED

        private fun ToolExecution.words() = definition?.told(result) ?: result.message
    }
}
