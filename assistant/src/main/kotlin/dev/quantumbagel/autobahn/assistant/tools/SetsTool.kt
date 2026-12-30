// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver.Companion.said
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import kotlinx.serialization.json.JsonPrimitive

/**
 * The sets of windows of a display: to another one, a new one, away with one, or away with everything. Closing a set closes no app, and
 * going to one changes nothing, so only `close_everything` has a question.
 */
class SetsTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "sets"
    override val sayings = Sayings(Topic.WINDOWS, "Go to the last set")
    override val plain = PlainWords("The set is on screen.", "the sets") {
        when ((it.facts["action"] as? JsonPrimitive)?.content) {
            "new" -> "There is a new set."
            "close" -> "The set is closed. Its apps are still open."
            EVERYTHING -> "Everything is closed."
            else -> null
        }
    }
    override val laterStepsNeedIt = true
    override val opensWindow = true
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val description =
        "Sets of windows. go: show another set. new: a set with the given apps. close: close one set, its apps stay open. close_everything: close every app and set and start over, only when the person says so, never to tidy or go back."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf("go", "new", "close", EVERYTHING)),
        Param("set", ParamType.STRING, "For go and close (close: default the one on screen).", required = false, ref = RefKind.SET),
        Param("apps", ParamType.STRING, "For new.", required = false, ref = RefKind.CONTENTS),
    )
    override val ownFields get() = EDIT_FACTS + "action"

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        if (!args.string("action").equals(EVERYTHING, ignoreCase = true)) return Assessment(noConsequenceBecause = "Every app stays open, and nothing is lost.")
        val where = host.display()?.let { " on $it" }.orEmpty()
        // A car's display has the phone's colors, which no edit there changes.
        val back = if (host.editor.ownsTheme) "the edge and the look go" else "the edge goes"
        return Assessment(
            consequence = Consequence(
                ConsequenceKind.RESET_LAYOUT,
                "Start over$where? Every app and set closes, and $back back to how a new installation starts. Saved layouts stay. You can undo this.",
                askedFor = CloseIntent.everything(ctx.userText),
            ),
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val action = args.string("action")!!.lowercase()
        val facts = mapOf("action" to JsonPrimitive(action))
        val sets = host.view().sets
        return when (action) {
            "go" -> {
                val set = args.set("set") ?: return ctx.ask("Which set?", sets.filterNot { it.current }.map { Candidate("${it.number}", it.said()) })
                log.went(ctx)
                if (set == host.editor.live.sets.current) return ctx.no(ResultStatus.EMPTY, "That set is already on screen.")
                val names = sets.first { it.id == set }.said()
                edit(ctx, args, EditOp.VisitSet(set), facts, Said("Your set with $names is on screen"))
            }

            "close" -> {
                val set = args.set("set") ?: host.editor.live.sets.current
                if (sets.size < 2) return ctx.no(ResultStatus.REJECTED, "It's the only set, so it stays. You can close its apps.")
                val names = sets.first { it.id == set }.said()
                if (log.closesTooMuch(ctx, said = false)) return ctx.no(ResultStatus.REJECTED, "Only one thing was to be closed, so the set stays.")
                val here = set == host.editor.live.sets.current
                edit(ctx, args, EditOp.CloseSet(set), facts, Said("The set with $names is closed") {
                    "Its apps are still open." + if (here) " " + nowOnScreen() else ""
                })
            }

            "new" -> new(ctx, args)
            else -> edit(ctx, args, EditOp.Reset, facts, Said("Everything is closed", outsideWords = false))
        }
    }

    /** The first app gets the set, and the others come into it as by a tap. */
    private suspend fun new(ctx: ToolContext, args: ToolArgs): ToolResult {
        val apps = args.contents("apps").map { host.asOpen(it.content) }
        if (apps.isEmpty()) return ctx.ask("Which app should the new set have?", emptyList())
        val doc = host.editor.live
        val most = host.profile().maxWindows
        if (apps.size > most) return ctx.no(ResultStatus.REJECTED, "A set holds at most $most windows.")
        fun into(app: Int): (ScreenDocument) -> EditOp? = { host.going(apps[app], here = true)?.op }
        val names = apps.map(host::label)
        // One that has a set of its own already is that set.
        val own = doc.allSets.firstOrNull { set -> set.layout.panes.singleOrNull()?.id == doc.paneIdFor(apps[0]) }
        val here = own != null && own.id == doc.sets.current
        if (here && apps.size == 1) return ctx.no(ResultStatus.EMPTY, "${names[0]} has this set to itself already.", outsideWords = true)
        val rest = apps.indices.drop(1).map(::into)
        val said = Said(if (here) "${said(names)} share this set" else "There's a new set with ${said(names)}")
        val facts = mapOf("action" to JsonPrimitive("new"))
        return if (here) edit(ctx, args, rest.first()(doc)!!, facts, said, then = rest.drop(1))
        else edit(ctx, args, EditOp.NewSet(apps[0]), facts, said, then = rest)
    }

    private companion object {
        const val EVERYTHING = "close_everything"
    }
}
