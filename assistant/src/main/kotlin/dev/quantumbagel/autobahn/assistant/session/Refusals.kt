// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.session.PlainResults.looksAround
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus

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

    fun any(executions: List<ToolExecution>): Boolean = executions.any { it.refused }

    /** [toProvider]: as it goes into the history, which is no data envelope, so without words from outside. */
    fun reply(executions: List<ToolExecution>, toProvider: Boolean): String {
        val (refused, others) = executions.partition { it.refused }
        val rest = others.telling()
        fun words(e: ToolExecution) = when {
            e.result.status == ResultStatus.DECLINED && executions.size > 1 -> "One action was not confirmed."
            toProvider -> if (e.result.outsideWords || e.onPhone) PlainResults.of(e) else e.result.message
            else -> e.definition?.told(e.result) ?: e.result.message
        }
        return (refused.map(::words).distinct().take(MOST) + rest.map(::words).distinct().take(MOST)).joinToString(" ").take(MOST_CHARS)
    }

    private val ToolExecution.refused get() = result.status in REFUSED
}

/** Those worth a word: a look around says nothing where something was done or found, and of a state only the last look counts. */
internal fun List<ToolExecution>.telling(): List<ToolExecution> = filterNot { it.looksAround() }.ifEmpty { this }
    .filter { e -> e.definition?.latestOnly != true || e === last { it.tool == e.tool } }
