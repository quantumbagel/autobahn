// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.session.PlainResults.looksAround
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability

/**
 * What a turn says once something in it was refused or couldn't be had.
 *
 * The model may then claim to have done it all the same, and no check of its words can rule that out in every language. So the
 * reply of such a turn has none of its words. Code says what wasn't done, and every other call says for itself what it did or found
 * ([Tool.told][dev.quantumbagel.autobahn.assistant.tool.Tool.told]), so one refusal takes nothing from the rest.
 */
internal object Refusals {
    private val REFUSED = setOf(ResultStatus.UNSUPPORTED, ResultStatus.DECLINED, ResultStatus.UNAVAILABLE, ResultStatus.NOT_PERMITTED)
    private const val MOST = 3
    private const val MOST_CHARS = 600

    fun any(executions: List<ToolExecution>): Boolean = refused(executions).isNotEmpty()

    /** Without a look on the way to something that then was done: "that app can't be searched" is no answer once the song plays. */
    private fun refused(executions: List<ToolExecution>): List<ToolExecution> {
        val done = executions.indexOfLast { it.result.status == ResultStatus.OK && it.definition?.let { d -> d.sensitivity != Sensitivity.READ && d.changed(it.result) } == true }
        return executions.filterIndexed { i, e ->
            e.result.status in REFUSED && !(i < done && e.definition?.onTheWay == true) && !playsAfterAll(e, executions.drop(i + 1))
        }
    }

    /** The app takes no songs by name, and then one was started in its window. */
    private fun playsAfterAll(e: ToolExecution, later: List<ToolExecution>) = e.result.status == ResultStatus.UNSUPPORTED &&
            e.definition?.capability == ToolCapability.MEDIA_CONTROL && later.any { it.result.status == ResultStatus.OK && "playing" in it.result.dataFacts }

    /** [toProvider]: as it goes into the history, which is no data envelope, so without words from outside. */
    fun reply(executions: List<ToolExecution>, toProvider: Boolean): String {
        val refused = refused(executions)
        val rest = (executions - refused.toSet()).filterNot { it.result.status in REFUSED }.telling()
        fun words(e: ToolExecution) = when {
            e.result.status == ResultStatus.DECLINED && executions.size > 1 -> "One action was not confirmed."
            toProvider -> if (e.result.outsideWords || e.onPhone) PlainResults.of(e) else e.result.message
            else -> e.definition?.told(e.result) ?: e.result.message
        }
        return (refused.map(::words).distinct().take(MOST) + rest.map(::words).distinct().take(MOST)).filter { it.isNotBlank() }.joinToString(" ").take(MOST_CHARS)
    }
}

/** Those worth a word: a look around says nothing where something was done or found, and of a state only the last look counts. */
internal fun List<ToolExecution>.telling(): List<ToolExecution> = filterNot { it.looksAround() }.ifEmpty { this }
    .filter { e -> e.definition?.latestOnly != true || e === last { it.tool == e.tool } }
