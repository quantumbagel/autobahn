// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.AutobahnPort
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.OwnSetting
import dev.quantumbagel.autobahn.assistant.session.LocalCommands
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.WhatToSay
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Autobahn itself: the few settings a person changes by voice, whose messages come up, how the connection is, its pages on the phone,
 * and closing the car display. One tool for all of them, since each one costs a place in the model's list.
 *
 * What decides who sees, hears or may do something is not among the settings. It is changed by hand on the phone, and the answer says where
 * ([ByHand]). [own] is null for a host with nothing but a dashboard: then there is the edge.
 */
class AutobahnTool(host: DashboardHost, log: EditLog, private val own: AutobahnPort?) : EditTool(host, log), TakesBack {
    /** Not by voice, and where instead. */
    private enum class ByHand(val page: OwnPage) {
        APPS_WHILE_PHONE_LOCKED(OwnPage.CAR_DISPLAY),
        APP_WINDOWS(OwnPage.APP_WINDOWS),
        SHOWING_MESSAGES_AND_CALLS(OwnPage.APPS),
        WHEN_TO_ASK(OwnPage.WHEN_TO_ASK),
        PRIVATE_DATA(OwnPage.PRIVATE_DATA),
        APP_PERMISSIONS(OwnPage.APPS),
        ANDROID_PERMISSIONS(OwnPage.SETUP),
        PROVIDER_AND_KEY(OwnPage.PROVIDER_AND_KEY),
    }

    override val name = "autobahn"
    override val group = ToolGroup.AUTOBAHN
    override val sayings = Sayings(Topic.PHONE, "Use dark mode", "Only calls for this drive", "Why did the car disconnect?")
    override val capability = ToolCapability.AUTOBAHN
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val plain = PlainWords("That is done in Autobahn.", "changing that in Autobahn") { r ->
        if (r.status != ResultStatus.OK) null else when ((r.facts["action"] as? JsonPrimitive)?.content) {
            SETTINGS -> "I looked at the settings."
            STATUS -> "I looked at the connection. The answer is on the screen."
            EXIT -> "The car display is closing."
            ABILITIES -> "I said what I can do."
            else -> null
        }
    }
    override val description =
        "Autobahn itself. settings: each setting and what it is now. set: change one. alerts: whose messages come up, such as \"only calls\" or \"show Chat's messages again\". status: the car connection, why it last ended, and if the phone is too warm. " +
                "open_page: one of its settings pages on the phone. exit: close the car display. abilities: when they ask what you can do or what they can say. For windows use the window tools."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(SETTINGS, SET, ALERTS, STATUS, OPEN_PAGE, EXIT, ABILITIES)),
        Param(
            "setting", ParamType.STRING, "For set. Dark mode at night is theme auto. Icons go with text_size.", required = false,
            allowed = (OwnSetting.entries.map { it.name } + ByHand.entries.map { it.name }).map { it.lowercase() },
        ),
        Param(
            "value", ParamType.STRING,
            "For set: ${OwnSetting.entries.joinToString("; ") { "${it.name.lowercase()}: ${it.values.joinToString(", ")}" }}; text_size also bigger or smaller. " +
                    "For alerts: show, mute, or only_calls for all apps.",
            required = false,
        ),
        Param("app", ParamType.STRING, "For alerts: whose. Without it, everyone's.", required = false, ref = RefKind.APP),
        Param(
            "page", ParamType.STRING,
            "For open_page. " + OwnPage.entries.mapNotNull { p -> p.also?.let { "${p.name.lowercase()} is also: $it." } }.joinToString(" "),
            required = false, allowed = OwnPage.entries.map { it.name.lowercase() },
        ),
    )
    override val ownFields get() = EDIT_FACTS + setOf("action", "setting", "now", "values", "side", WAS, "connected", "phone_strained", ONLY_CALLS)

    override fun changed(result: ToolResult): Boolean = result.undo != null || "revision" in result.facts

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val back = if (args.string("action") == EXIT) own?.carComesBack() else null
        return if (back != null) Assessment(consequence = Consequence(ConsequenceKind.CLOSE_CAR_DISPLAY, "Close Autobahn on your car display. $back"))
        else Assessment(noConsequenceBecause = "It only looks, or can be set back.")
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = when (args.string("action")) {
        SET -> set(args, ctx)
        ALERTS -> alerts(args, ctx)
        STATUS -> status(ctx)
        OPEN_PAGE -> open(args, ctx)
        EXIT -> exit(ctx)
        ABILITIES -> abilities(ctx)
        else -> settings(ctx)
    }

    private fun ToolContext.no(status: ResultStatus, words: String) = result(this@AutobahnTool, status, words)

    // ------------------------------------------------------------------ settings

    private suspend fun now(): Map<OwnSetting, String> = own?.settings().orEmpty() + mapOf(
        OwnSetting.BUTTONS_SIDE to host.editor.live.rail.let { rail ->
            if (rail.autoDock) AUTOMATIC else DOCKS.entries.firstOrNull { it.value == rail.dock }?.key ?: AUTOMATIC
        },
    )

    private fun shown(value: String) = UNITS[value] ?: value.replace('_', ' ')

    private suspend fun settings(ctx: ToolContext): ToolResult {
        val now = now().toSortedMap()
        return ctx.result(
            this, ResultStatus.OK, now.entries.joinToString(", ", postfix = ".") { (s, v) -> "${s.says} is ${shown(v)}" }.replaceFirstChar { it.uppercase() },
            items = now.map { (s, v) ->
                val fields = mapOf("setting" to JsonPrimitive(s.name.lowercase()), "now" to JsonPrimitive(v), "values" to JsonArray(s.values.map { JsonPrimitive(it) }))
                ResultItem(s.name.lowercase(), "setting", fields)
            },
            facts = mapOf("action" to JsonPrimitive(SETTINGS)),
            card = Card("Settings", Card.Rows(now.map { (s, v) -> Row(s.says.removePrefix("the ").replaceFirstChar { it.uppercase() }, shown(v).replaceFirstChar { it.uppercase() }) }), about = "settings"),
        )
    }

    private suspend fun set(args: ToolArgs, ctx: ToolContext): ToolResult {
        val named = args.string("setting")?.uppercase() ?: return ctx.no(ResultStatus.REJECTED, "Which setting?")
        ByHand.entries.firstOrNull { it.name == named }?.let {
            return ctx.no(ResultStatus.UNSUPPORTED, "That is only changed by hand. You find it on your phone, in ${it.page.where}.")
        }
        val setting = OwnSetting.valueOf(named)
        val now = now()[setting] ?: return ctx.no(ResultStatus.UNAVAILABLE, "That can't be changed here now.")
        val said = args.string("value")?.lowercase()?.replace(Regex("[ -]"), "_")
            ?: return ctx.no(ResultStatus.REJECTED, "${setting.says.replaceFirstChar { it.uppercase() }} is ${shown(now)}. What should it be?")
        val value = value(setting, said, now)
            ?: return ctx.no(ResultStatus.REJECTED, "It can be ${setting.values.map(::shown).let { it.dropLast(1).joinToString(", ") + " or " + it.last() }}.")
        if (value == now) return ctx.no(ResultStatus.EMPTY, "${setting.says.replaceFirstChar { it.uppercase() }} is already ${shown(now)}.")
        val facts = mapOf("action" to JsonPrimitive(SET), "setting" to JsonPrimitive(named.lowercase()))
        if (setting == OwnSetting.BUTTONS_SIDE) return side(value, ctx, args, facts)
        own!!.set(setting, value)
        val then = now()[setting]
        // "Miles" is one of two systems, and which one is the host's to know.
        if (then == null || then == now) return ctx.no(ResultStatus.ERROR, "That didn't change. ${setting.says.replaceFirstChar { it.uppercase() }} is still ${shown(now)}.")
        return ctx.result(
            this, ResultStatus.OK, "Changed ${setting.says} to ${shown(then)}.", facts = facts + mapOf("now" to JsonPrimitive(then), WAS to JsonPrimitive(now)),
        ).copy(undo = "$SET:$named:$now")
    }

    private fun value(setting: OwnSetting, said: String, now: String): String? {
        val size = setting == OwnSetting.TEXT_SIZE
        val at = setting.values.indexOf(now)
        return when {
            said in setting.values -> said
            size && said in setOf("bigger", "up") -> setting.values.getOrElse(at + 1) { now }
            size && said in setOf("smaller", "down") -> setting.values.getOrElse(at - 1) { now }
            setting == OwnSetting.THEME -> mapOf("dark" to "night", "light" to "day", AUTOMATIC to "auto")[said]
            setting == OwnSetting.BUTTONS_SIDE && said == "auto" -> AUTOMATIC
            setting == OwnSetting.UNITS -> mapOf("metric" to "kilometers", "km" to "kilometers", "mph" to "miles", "auto" to AUTOMATIC)[said]
            else -> null
        }
    }

    private suspend fun side(word: String, ctx: ToolContext, args: ToolArgs, own: Map<String, JsonElement>): ToolResult {
        val facts = own + ("side" to JsonPrimitive(word))
        val side = DOCKS[word] ?: return edit(ctx, args, EditOp.UseDefaultDock, facts, Said("The edge follows the display's shape", outsideWords = false))
        return edit(ctx, args, EditOp.SetDockPosition(side), facts, Said("The edge moved to the $word", outsideWords = false))
    }

    // ------------------------------------------------------------------ whose messages come up

    private suspend fun alerts(args: ToolArgs, ctx: ToolContext): ToolResult {
        val own = own ?: return ctx.no(ResultStatus.UNAVAILABLE, "Autobahn shows no messages here.")
        val app = args.app("app")
        val said = args.string("value")?.lowercase()?.replace(' ', '_')
        val facts = mapOf("action" to JsonPrimitive(ALERTS))
        if (app == null) {
            val only = when (said) {
                // All of them at once: calls are what nobody means by that.
                "only_calls", "calls_only", MUTE -> true
                SHOW -> false
                else -> return ctx.no(ResultStatus.REJECTED, "Whose messages, and should they show or be muted?")
            }
            if (own.onlyCalls == only) return ctx.no(ResultStatus.EMPTY, if (only) "Only calls come up already." else messagesShow(own, "Messages come up already."))
            own.showOnlyCalls(only)
            val until = if (own.carComesBack() != null) "until you leave the car" else "until you ask me to show messages again"
            val words = if (!only) messagesShow(own, "Messages come up again.")
            else "Only calls come up $until. Messages wait in the list behind the time." + own.callsOff()?.let { " $it" }.orEmpty()
            return ctx.result(this, ResultStatus.OK, words, facts = facts + ("only_calls" to JsonPrimitive(only))).copy(undo = "$ONLY_CALLS:$ALL:${!only}")
        }
        val mute = when (said) {
            MUTE -> true
            SHOW -> false
            else -> return ctx.no(ResultStatus.REJECTED, "Should they show or be muted?")
        }
        val before = own.muted(app.packageName)
        if (before != mute) own.mute(app.packageName, mute)
        if (own.muted(app.packageName) != mute) return ctx.no(ResultStatus.ERROR, "That couldn't be changed. Try it in ${OwnPage.APPS.where}.")
        val words = if (mute) "${app.label} is muted in Autobahn. To take that back, ask me to show its messages again."
        else messagesShow(own, "Messages from ${app.label} come up here.")
        if (before == mute) return ctx.result(this, ResultStatus.EMPTY, words, outsideWords = true)
        return ctx.result(
            this, ResultStatus.OK, words, outsideWords = true,
            facts = facts + mapOf("now" to JsonPrimitive(if (mute) MUTE else SHOW), WAS to JsonPrimitive(if (before) MUTE else SHOW)),
        ).copy(undo = "$ALERTS:${app.packageName}:$before")
    }

    /** They may still not come up, for another reason. */
    private suspend fun messagesShow(own: AutobahnPort, words: String) = own.messagesOff() ?: if (own.onlyCalls) "$words But for now only calls do." else words

    // ------------------------------------------------------------------ the connection, pages, Exit

    private suspend fun status(ctx: ToolContext): ToolResult {
        val s = own?.status() ?: return ctx.no(ResultStatus.UNAVAILABLE, "Autobahn has no car display here.")
        return ctx.result(
            this, ResultStatus.OK, listOfNotNull(s.connection, s.lastEnd, s.load ?: "The phone isn't too warm.").joinToString(" "),
            facts = mapOf("action" to JsonPrimitive(STATUS), "connected" to JsonPrimitive(s.connected), "phone_strained" to JsonPrimitive(s.load != null)),
        )
    }

    private suspend fun open(args: ToolArgs, ctx: ToolContext): ToolResult {
        val page = OwnPage.entries.firstOrNull { it.name.equals(args.string("page"), ignoreCase = true) } ?: return ctx.no(ResultStatus.REJECTED, "Which page?")
        val own = own ?: return ctx.no(ResultStatus.UNAVAILABLE, "There is no such page here.")
        if (own.onCar) return ctx.no(
            ResultStatus.UNSUPPORTED, "That page is on your phone, under ${page.where}. In the car, tell me what you want changed: I can set the theme, text size, units and whose messages come up.",
        )
        return if (own.open(page)) ctx.result(this, ResultStatus.OK, "It's open: ${page.where}.", facts = mapOf("action" to JsonPrimitive(OPEN_PAGE)))
        else ctx.no(ResultStatus.ERROR, "It didn't open. You find it under ${page.where}.")
    }

    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? =
        if (WHAT_CAN_YOU_DO.matches(LocalCommands.command(words))) obj("action" to ABILITIES) else null

    /** Two sentences, and all of it on the phone's screen. In the car nobody reads a page: there it is what fits this moment. */
    private suspend fun abilities(ctx: ToolContext): ToolResult {
        val can = WhatToSay.inOneSentence(ctx.tools)
        val facts = mapOf("action" to JsonPrimitive(ABILITIES))
        if (own != null && !own.onCar && own.open(OwnPage.WHAT_CAN_I_SAY)) {
            return ctx.result(this, ResultStatus.OK, "$can You can see all of it on the screen now, in words to say.", facts = facts)
        }
        val now = WhatToSay.now(ctx.tools, MOST_SAID)
        return ctx.result(
            this, ResultStatus.OK, listOfNotNull(can, now.firstOrNull()?.let { "Try this: $it" }).joinToString(" "), facts = facts,
            // The name of an app or a window can be in them.
            outsideWords = now.isNotEmpty(), card = if (now.isEmpty()) null else Card("You can say", Card.Rows(now.map { Row(it) })),
        )
    }

    private fun exit(ctx: ToolContext): ToolResult {
        if (own?.carComesBack() == null) return ctx.no(ResultStatus.REJECTED, "There is no car display to close.")
        own.closeCar()
        return ctx.result(
            this, ResultStatus.OK, "Closing the car display.", verified = false, unverifiedReason = "It closes after this answer.",
            facts = mapOf("action" to JsonPrimitive(EXIT)),
        )
    }

    /** [token]: what was changed, of what, and how it was. The edge goes back with the layout. */
    override suspend fun takeBack(token: String): TakenBack {
        val stays = TakenBack(false, "What was changed in Autobahn stays.")
        val own = own ?: return stays
        val (what, of, was) = token.split(':')
        return when (what) {
            SET -> {
                val setting = OwnSetting.valueOf(of)
                // It can be so already: what the windows went back to has its theme and text size.
                if (own.settings()[setting] != was) own.set(setting, was)
                if (own.settings()[setting] == was) TakenBack(true, "${setting.says.replaceFirstChar { it.uppercase() }} is ${shown(was)} again.") else stays
            }

            ONLY_CALLS -> {
                own.showOnlyCalls(was == "true")
                TakenBack(true, if (own.onlyCalls) "Only calls come up again." else "Messages come up again.")
            }

            else -> {
                own.mute(of, was == "true")
                if (own.muted(of) == (was == "true")) TakenBack(true, "That app's messages are as they were.") else stays
            }
        }
    }

    companion object {
        const val SETTINGS: String = "settings"
        const val SET: String = "set"
        const val ALERTS: String = "alerts"
        const val STATUS: String = "status"
        const val OPEN_PAGE: String = "open_page"
        const val EXIT: String = "exit"
        const val ABILITIES: String = "abilities"

        private const val WAS = "was"
        private const val MOST_SAID = 3
        private val WHAT_CAN_YOU_DO = Regex(
            "what (?:all |else |things )?(?:can|could) you do(?: for me)?|what are you able to do|what (?:all |else )?(?:can|could|should|do) i (?:say|ask|ask you|say to you|tell you)|" +
                    "(?:how|what) can you help(?: me)?(?: with)?|what do you understand",
        )
        private const val ONLY_CALLS = "only_calls"
        private const val SHOW = "show"
        private const val MUTE = "mute"
        private const val ALL = "all"
        private const val AUTOMATIC = "automatic"

        /** Along the bottom it goes only by itself, on an upright display. */
        private val DOCKS = mapOf("left" to DockPosition.START, "right" to DockPosition.END)
        private val UNITS = mapOf("us" to "miles and Fahrenheit", "uk" to "miles and Celsius", "kilometers" to "kilometers and Celsius", "freedom" to "eagles per cheeseburger")
    }
}
