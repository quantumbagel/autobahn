// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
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
import dev.quantumbagel.autobahn.assistant.tool.result
import kotlin.math.abs
import kotlinx.serialization.json.JsonPrimitive

/**
 * The phone's volume. Android can ignore a change without saying so, so it is read back and only what is so is said. What no app may
 * switch is answered with why.
 */
class PhoneTool(private val phone: PhoneControlsPort) : Tool, TakesBack {
    override val name = "phone_control"
    override val group = ToolGroup.PHONE
    override val sayings = Sayings(Topic.PHONE, "Louder", "Volume to 30 percent")
    override val plain = PlainWords("That is set on the phone.", "changing that on the phone")
    override val outsideText = OutsideText.NAMES
    override val description =
        "Change or read the phone's media volume. Also call it for Bluetooth, Wi-Fi, hotspot and airplane mode: it says why they can't be switched. " +
                "In the car your own voice and the car's radio follow only the car's volume knob."
    override val params = listOf(
        Param("what", ParamType.STRING, "What to change.", allowed = listOf(VOLUME) + LOCKED.keys),
        Param("to", ParamType.STRING, "up, down, mute, unmute, or a percentage such as 50. Without it, it is only read.", required = false),
    )
    override val capability = ToolCapability.PHONE_CONTROLS
    override val sensitivity = Sensitivity.CHANGE
    override val ownFields = setOf("what", "percent", "before", "sound_leaves_phone")
    override val ownMessages = true

    /** "Louder" twice is two steps. */
    override val repeatable = true

    /** How loud it was before it was muted. */
    private var loud: Int? = null

    override fun changed(result: ToolResult): Boolean = result.undo != null

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val what = args.string("what")!!.lowercase()
        LOCKED[what]?.let { return ctx.result(this, ResultStatus.UNSUPPORTED, locked(what, it)) }
        phone.obstacle()?.let { return ctx.result(this, ResultStatus.UNSUPPORTED, it) }
        val before = phone.volume()
        val to = args.string("to")?.lowercase()
            ?: return ctx.result(this, ResultStatus.OK, says(before), facts = mapOf("what" to JsonPrimitive(what), "percent" to JsonPrimitive(before)))
        val target = target(to, before) ?: return ctx.result(this, ResultStatus.REJECTED, "Say up, down, mute, or how many percent.")
        if (before == target) return ctx.result(this, ResultStatus.EMPTY, says(target).replace(" is ", " is already "))
        if (target == 0) loud = before
        phone.setVolume(target)
        val after = phone.volume()
        val now = phone.surroundings()
        val facts = mapOf(
            "what" to JsonPrimitive(what), "percent" to JsonPrimitive(after), "before" to JsonPrimitive(before),
            "sound_leaves_phone" to JsonPrimitive(now.soundLeavesPhone),
        )
        if (!near(after, target)) return ctx.result(this, ResultStatus.UNSUPPORTED, ignored(), facts = facts)
        val elsewhere = if (now.onCar && !now.soundLeavesPhone) " Its sound isn't going to your car, so for what you hear from the car, use the car's own volume." else ""
        return ctx.result(this, ResultStatus.OK, says(after) + elsewhere, facts = facts).copy(undo = "$before")
    }

    private fun target(to: String, now: Int): Int? = Regex("(\\d{1,3})\\s*(%|percent)?").matchEntire(to)?.groupValues?.get(1)?.toInt()?.coerceAtMost(100) ?: when (to) {
        "up" -> (now + STEP).coerceAtMost(100)
        "down" -> (now - STEP).coerceAtLeast(0)
        "half" -> 50
        "mute", "off" -> 0
        "unmute", "on" -> if (now > 0) now else loud ?: UNKNOWN_BEFORE
        else -> null
    }

    /** Android has steps of its own, so a number is met by the step nearest to it. */
    private fun near(is_: Int, wanted: Int): Boolean = (wanted == 0) == (is_ == 0) && abs(is_ - wanted) <= STEP / 2

    private fun says(percent: Int): String = if (percent == 0) "The phone is muted." else "The phone's volume is at $percent percent."

    /** It is not as it was asked to be, whatever Android answered. */
    private fun ignored(): String =
        "Android didn't let me change the volume from here. Use " + if (phone.surroundings().onCar) "your car's volume knob." else "the volume buttons."

    private fun locked(what: String, name: String): String = "Android doesn't let apps turn $name on or off." + when {
        what == "hotspot" -> ""
        phone.surroundings().carIsWireless -> " Your car display is connected without a cable, and turning it off would end that."
        else -> " If your car display ever connects without a cable, it needs Wi-Fi and Bluetooth."
    }

    /** [token]: how loud it was. */
    override suspend fun takeBack(token: String): TakenBack {
        val before = token.toInt()
        phone.setVolume(before)
        return if (near(phone.volume(), before)) TakenBack(true, says(before)) else TakenBack(false, ignored())
    }

    private companion object {
        const val VOLUME = "volume"

        /** Two of the fifteen steps most phones have: one can hardly be heard over a road. */
        const val STEP = 14
        const val UNKNOWN_BEFORE = 40

        /** What only the person can switch, and Android calls it. */
        val LOCKED = mapOf("bluetooth" to "Bluetooth", "wifi" to "Wi-Fi", "hotspot" to "the hotspot", "airplane_mode" to "airplane mode")
    }
}
