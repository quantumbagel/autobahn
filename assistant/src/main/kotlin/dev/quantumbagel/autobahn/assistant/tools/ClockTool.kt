// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.ClockAnswer
import dev.quantumbagel.autobahn.assistant.port.ClockPort
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime

/** Asks the phone's clock app for a timer or an alarm. The app answers nothing, so no more is said than that it was asked. */
internal class ClockTool(private val clock: ClockPort, private val hour24: () -> Boolean) : Tool {
    override val name = "clock"
    override val group = ToolGroup.TIME
    override val sayings = Sayings(Topic.TIME, "Set a timer for ten minutes", "Wake me at seven")
    override suspend fun suggestion() = Suggestion("Set a timer for ten minutes")
    override val plain = PlainWords("The phone's clock app was asked.", "asking the phone's clock app")
    override val outsideText = OutsideText.NAMES
    override val description = "Ask the phone's clock app for a new timer or an alarm. What is left of one, changing and stopping it is only in that app."
    override val params = listOf(
        Param("seconds", ParamType.INTEGER, "For a timer: how long.", required = false),
        Param("at", ParamType.STRING, "For an alarm: the local date and time within the next 24 hours, such as 2026-05-09T07:00. \"Wake me at seven\" is in the morning.", required = false),
        Param("days", ParamType.STRING, "For an alarm that repeats: every_day, weekdays, weekends, or days such as mon,wed.", required = false),
        Param("name", ParamType.STRING, "What it is for, if they said so.", required = false),
    )
    override val capability = ToolCapability.CLOCK
    override val sensitivity = Sensitivity.CHANGE
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        fun no(words: String) = ctx.result(this, ResultStatus.REJECTED, words)
        val name = args.string("name")
        args.long("seconds")?.let { s ->
            if (s !in 1..DAY_S) return no("A timer can run for up to 24 hours.")
            return told(ctx, clock.timer(s.toInt(), name), "a timer for ${DayWords.length(s)}")
        }
        val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(ctx.nowMs), clock.zone)
        val said = args.string("at") ?: return no("Say how long, or at what time.")
        val at = runCatching { LocalDateTime.parse(said) }.getOrNull()
            ?: runCatching { LocalTime.parse(said) }.getOrNull()?.let { t -> now.with(t).let { if (it > now) it else it.plusDays(1) } }
            ?: return no("Say a time, such as seven in the morning.")
        val days = args.string("days")?.let { days(it) ?: return no("Say the days, such as weekdays or Monday.") }.orEmpty()
        if (days.isEmpty() && (at <= now || at > now.plusDays(1))) return no("A clock app only takes a time within the next 24 hours, or days of the week. Nothing was set.")
        val day = if (days.isNotEmpty()) DayWords.days(days) else if (at.toLocalDate() == now.toLocalDate()) "today" else "tomorrow"
        return told(ctx, clock.alarm(at.toLocalTime(), days, name), "an alarm $day at ${DayWords.clock(at, hour24())}")
    }

    private fun told(ctx: ToolContext, answer: ClockAnswer, what: String): ToolResult = when (answer) {
        ClockAnswer.Set -> ctx.result(this, ResultStatus.OK, "Your phone's clock has $what.")
        ClockAnswer.HandedOver -> ctx.result(
            this, ResultStatus.OK, "I asked your clock app for $what.", verified = false, unverifiedReason = "The clock app doesn't say whether it did it.",
        )
        is ClockAnswer.No -> ctx.result(this, ResultStatus.UNAVAILABLE, answer.reason)
    }

    /** Null: not the name of any days. */
    private fun days(text: String): List<DayOfWeek>? = when (val t = text.trim().lowercase()) {
        "every_day" -> DayOfWeek.entries
        "weekdays" -> DayOfWeek.entries.take(5)
        "weekends" -> DayOfWeek.entries.drop(5)
        else -> t.split(',', ' ').filter { it.isNotBlank() }.map { d -> DayOfWeek.entries.firstOrNull { d.length >= 3 && it.name.lowercase().startsWith(d) } ?: return null }
            .distinct().ifEmpty { null }
    }

    private companion object {
        const val DAY_S = 86_400L
    }
}
