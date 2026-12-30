// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.examples

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Draft
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.result
import kotlinx.serialization.json.JsonPrimitive

/**
 * An example of a tool that asks with a draft: it says who gets which text, and sends its `text` argument, which by then is what
 * the person last saw. Nothing leaves the test.
 */
class SendNoteTool : Tool {
    val sent = ArrayList<Pair<String, String>>()
    override val name = "send_note"
    override val group = ToolGroup("notes", "notes to people", "note*", "tell")
    override val description = "Send a note to somebody the person knows."
    override val params = listOf(Param("to", ParamType.STRING, "Who gets it."), Param("text", ParamType.STRING, "What it says."))
    override val capability = ToolCapability("notes")
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("text")
    override val ownMessages = true

    override fun assess(args: ToolArgs, ctx: ToolContext) = Assessment(
        consequence = Consequence(
            ConsequenceKind.SEND_MESSAGE, "Send this note?", draft = Draft(args.string("to")!!, "+1 555 0100", args.string("text")!!),
        ),
    )

    override suspend fun execute(args: ToolArgs, ctx: ToolContext) = args.string("text")!!.let { text ->
        sent += args.string("to")!! to text
        ctx.result(this, ResultStatus.OK, "Sent.", facts = mapOf("text" to JsonPrimitive(text)))
    }
}

/** An example of a card that changes by itself and has a button: a timer, which its button stops by calling the same tool. */
class TimerTool : Tool {
    override val name = "example_timer"
    override val group = ToolGroup("timers", "timers", "timer*")
    override val description = "Start or stop the one timer there is."
    override val params = listOf(Param("minutes", ParamType.INTEGER, "How long. 0 stops it."))
    override val capability = ToolCapability("timers")
    override val sensitivity = Sensitivity.CHANGE
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext) = args.long("minutes")!!.let { minutes ->
        fun card(fact: Fact, stop: CardAction? = null) = Card("Timer", Card.Facts(listOf(fact)), action = stop, about = "timer")
        if (minutes == 0L) ctx.result(this, ResultStatus.OK, "Timer stopped.", card = card(Fact("Stopped")))
        else ctx.result(
            this, ResultStatus.OK, "Timer set.",
            card = card(Fact("Time's up", endsAtMs = ctx.nowMs + minutes * 60_000), CardAction("Stop", name, obj("minutes" to 0))),
        )
    }
}
